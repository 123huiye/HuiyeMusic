package com.songguomusic.app.data.remote.kugou

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * 酷狗概念版接口集合，逐项对齐时音 `rust/src/services/` 下的各文件。
 *
 * 这里只做"请求 + 解析"，UI/播放/歌单缓存仍走松果原有代码。
 */
internal class KugouLiteApi(
    private val transport: KugouLiteTransport,
    private val json: Json,
) {
    // ===== 设备身份 =====

    /** 新建一套设备指纹（登录前需要 guid/mac/dev 参与 t2）。 */
    fun newDeviceSession(): KugouLiteSession = KugouLiteSession(
        dfid = "-",
        installGuid = KugouLiteCrypto.randomString(32).lowercase(),
        installMac = KugouLiteCrypto.randomString(32).lowercase(),
        installDev = KugouLiteCrypto.randomString(16),
    )

    // ===== 登录 =====

    suspend fun sendSmsCode(session: KugouLiteSession, mobile: String): KugouLiteResponse =
        transport.send(
            session,
            KugouLiteRequest(
                path = "/v7/send_mobile_code",
                baseUrl = KugouLite.LOGIN_HOST,
                method = "POST",
                router = KugouLite.LOGIN_ROUTER,
                jsonBody = buildJsonObject {
                    put("businessid", 5)
                    put("mobile", mobile)
                    put("plat", 3)
                }.toString(),
            ),
        )

    /**
     * 短信验证码登录：`/v7/login_by_verifycode`。
     *
     * 返回已解密的凭证；多账号(34175)返回 null 并在 [KugouLiteLoginException] 里带候选账号信息。
     */
    suspend fun loginByVerifyCode(
        session: KugouLiteSession,
        mobile: String,
        code: String,
        userid: String? = null,
    ): KugouLiteLogin {
        val dateMs = System.currentTimeMillis()
        val t1 = KugouLiteCrypto.aesEncryptHex(
            "|$dateMs",
            KugouLite.LITE_T1_KEY,
            KugouLite.LITE_T1_IV,
        )
        val t2 = KugouLiteCrypto.aesEncryptHex(
            "${session.installGuid}|${KugouLite.T2_FIXED_HASH}|${session.installMac}|${session.installDev}|$dateMs",
            KugouLite.LITE_T2_KEY,
            KugouLite.LITE_T2_IV,
        )
        val payload = KugouLiteCrypto.aesEncryptRandomKey(
            buildJsonObject {
                put("mobile", mobile)
                put("code", code)
            }.toString(),
        )
        val pk = KugouLiteCrypto.rsaEncryptNoPadding(
            buildJsonObject {
                put("clienttime_ms", dateMs)
                put("key", payload.tempKey)
            }.toString(),
            KugouLite.CLIENT_RSA_MODULUS,
        )
        val masked = if (mobile.length > 10) "${mobile.take(2)}*****${mobile[10]}" else mobile
        val body = buildJsonObject {
            put("plat", 1)
            put("support_multi", 1)
            put("t1", t1)
            put("t2", t2)
            put("clienttime_ms", dateMs)
            put("mobile", masked)
            put("key", KugouLiteSigner.loginKey(dateMs))
            put("pk", pk)
            put("params", payload.cipherText)
            put("dfid", session.dfid.ifBlank { "-" })
            put("dev", session.installDev)
            put("gitversion", "5f0b7c4")
            val loginUserid = userid?.takeIf { it.isNotBlank() && it != "0" } ?: session.userid
            if (loginUserid.isNotEmpty() && loginUserid != "0") put("userid", loginUserid)
        }
        val response = transport.send(
            session,
            KugouLiteRequest(
                path = "/v7/login_by_verifycode",
                baseUrl = KugouLite.LOGIN_RETRY_HOST,
                method = "POST",
                router = KugouLite.LOGIN_ROUTER,
                jsonBody = body.toString(),
                extraHeaders = mapOf("support-calm" to "1"),
            ),
        )
        val decrypted = decryptSecu(response, payload.tempKey)
        return credentials(decrypted)
            ?: throw KugouLiteLoginException(
                message = multiAccountMessage(decrypted),
                errorCode = decrypted.errorCodeOrZero(),
                requiresUserSelection = decrypted.errorCodeOrZero() == KugouLite.MULTI_ACCOUNT_ERROR_CODE,
                accounts = multiAccounts(decrypted),
            )
    }

    /**
     * 扫码成功后补全会话：`/v5/login_by_token`。
     *
     * 时音 `refresh_token` 同款实现。**这一步不能省**：扫码只回 userid/token，
     * 漏掉它拿不到 t1/vip_type/vip_token，随后所有带 token 的接口都会返回空数据。
     */
    suspend fun completeSession(session: KugouLiteSession): KugouLiteLogin {
        check(session.token.isNotEmpty() && session.userid != "0") { "本地无有效 Token，无法补全会话" }
        val dateMs = System.currentTimeMillis()
        val clienttimeSec = dateMs / 1000
        val t1Source = if (session.t1.isEmpty()) "|$dateMs" else "${session.t1}|$dateMs"
        val t1 = KugouLiteCrypto.aesEncryptHex(t1Source, KugouLite.LITE_T1_KEY, KugouLite.LITE_T1_IV)
        val t2 = KugouLiteCrypto.aesEncryptHex(
            "${session.installGuid}|${KugouLite.T2_FIXED_HASH}|${session.installMac}|${session.installDev}|$dateMs",
            KugouLite.LITE_T2_KEY,
            KugouLite.LITE_T2_IV,
        )
        val p3 = KugouLiteCrypto.aesEncryptHex(
            buildJsonObject {
                put("clienttime", clienttimeSec)
                put("token", session.token)
            }.toString(),
            KugouLite.LITE_APP_KEY,
            KugouLite.LITE_APP_IV,
        )
        val params = KugouLiteCrypto.aesEncryptRandomKey("{}")
        val pk = KugouLiteCrypto.rsaEncryptNoPadding(
            buildJsonObject {
                put("clienttime_ms", dateMs)
                put("key", params.tempKey)
            }.toString(),
            KugouLite.CLIENT_RSA_MODULUS,
        )
        val body = buildJsonObject {
            put("dfid", session.dfid.ifBlank { "-" })
            put("p3", p3)
            put("plat", 1)
            put("t1", t1)
            put("t2", t2)
            put("t3", KugouLite.T3_CONSTANT)
            put("pk", pk)
            put("params", params.cipherText)
            put("userid", session.userid)
            put("clienttime_ms", dateMs)
            put("dev", session.installDev)
        }
        val response = transport.send(
            session,
            KugouLiteRequest(
                path = "/v5/login_by_token",
                baseUrl = KugouLite.LOGIN_HOST,
                method = "POST",
                router = KugouLite.LOGIN_ROUTER,
                jsonBody = body.toString(),
            ),
        )
        val decrypted = decryptSecu(response, params.tempKey)
        return credentials(decrypted)
            ?: throw KugouLiteLoginException(
                message = decrypted.text("msg") ?: decrypted.text("error") ?: "会话补全失败，请重新登录",
                errorCode = decrypted.errorCodeOrZero(),
            )
    }

    /** 扫码取 key：`login-user.kugou.com/v2/qrcode`，Web 签名。 */
    suspend fun createQr(session: KugouLiteSession): KugouLiteQrTicket {
        val request = KugouLiteRequest(
            path = "/v2/qrcode",
            baseUrl = KugouLite.WEB_HOST,
            signature = KugouLiteSignature.WEB,
        )
        request.param("appid", "1001")
        request.param("clientver", "11040")
        request.param("type", "1")
        request.param("plat", "4")
        request.param("srcappid", "2919")
        request.param("qrcode_txt", "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=${KugouLite.APP_ID}&")
        val response = transport.send(session, request)
        val key = response.promoted.text("qrcode")
            ?: (response.promoted["data"] as? JsonObject)?.text("qrcode")
            ?: throw IllegalStateException(response.message.ifBlank { "酷狗二维码创建失败" })
        return KugouLiteQrTicket(
            key = key,
            content = "https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=$key",
            session = session,
        )
    }

    /** 轮询扫码状态：`login-user.kugou.com/v2/get_userinfo_qrcode`。 */
    suspend fun checkQr(session: KugouLiteSession, key: String): KugouLiteQrCheck {
        val request = KugouLiteRequest(
            path = "/v2/get_userinfo_qrcode",
            baseUrl = KugouLite.WEB_HOST,
            signature = KugouLiteSignature.WEB,
        )
        request.param("plat", "4")
        request.param("appid", KugouLite.APP_ID)
        request.param("srcappid", "2919")
        request.param("qrcode", key)
        val response = transport.send(session, request)
        val data = (response.envelope["data"] as? JsonObject) ?: response.promoted
        return when (qrStatus(data)) {
            1 -> KugouLiteQrCheck(KugouLiteQrStatus.WAITING)
            2, 3 -> KugouLiteQrCheck(KugouLiteQrStatus.SCANNED)
            4 -> {
                val login = credentials(response.promoted) ?: credentials(data)
                if (login == null) {
                    KugouLiteQrCheck(
                        KugouLiteQrStatus.FAILED,
                        response.message.ifBlank { "酷狗扫码成功，但账号票据不完整" },
                    )
                } else {
                    KugouLiteQrCheck(KugouLiteQrStatus.SUCCESS, login = login)
                }
            }
            else -> KugouLiteQrCheck(KugouLiteQrStatus.EXPIRED)
        }
    }

    private fun qrStatus(data: JsonObject): Int =
        (data["status"] as? JsonPrimitive)?.let { it.contentOrNull?.toIntOrNull() } ?: -1

    // ===== 数据 =====

    /** 我的/收藏歌单：`/v7/get_all_list`。 */
    suspend fun playlists(session: KugouLiteSession, page: Int = 1, pageSize: Int = 50): KugouLiteResponse =
        transport.send(
            session,
            KugouLiteRequest(
                path = "/v7/get_all_list",
                method = "POST",
                router = "cloudlist.service.kugou.com",
                params = linkedMapOf("plat" to "1", "userid" to session.userid, "token" to session.token),
                jsonBody = buildJsonObject {
                    put("userid", session.userid)
                    put("token", session.token)
                    put("total_ver", 979)
                    put("type", 2)
                    put("page", page)
                    put("pagesize", pageSize)
                }.toString(),
            ),
        )

    /** 自建云歌单曲目：`/v4/get_list_all_file`。 */
    suspend fun cloudPlaylistTracks(
        session: KugouLiteSession,
        listId: String,
        page: Int,
        pageSize: Int,
    ): KugouLiteResponse = transport.send(
        session,
        KugouLiteRequest(
            path = "/v4/get_list_all_file",
            method = "POST",
            router = "cloudlist.service.kugou.com",
            jsonBody = buildJsonObject {
                put("listid", listId)
                put("userid", session.userid)
                put("area_code", 1)
                put("show_relate_goods", 0)
                put("pagesize", pageSize)
                put("allplatform", 1)
                put("show_cover", 1)
                put("type", 0)
                put("token", session.token)
                put("page", page)
            }.toString(),
        ),
    )

    /** 收藏/他人歌单曲目：`/pubsongs/v2/get_other_list_file_nofilt`。 */
    suspend fun playlistTracks(
        session: KugouLiteSession,
        globalCollectionId: String,
        beginIdx: Int,
        pageSize: Int,
    ): KugouLiteResponse {
        val request = KugouLiteRequest(path = "/pubsongs/v2/get_other_list_file_nofilt")
        request.param("area_code", "1")
        request.param("begin_idx", beginIdx.toString())
        request.param("plat", "1")
        request.param("type", "1")
        request.param("mode", "1")
        request.param("personal_switch", "1")
        request.param("extend_fields", "abtags,hot_cmt,popularization")
        request.param("pagesize", pageSize.toString())
        request.param("global_collection_id", globalCollectionId)
        return transport.send(session, request)
    }

    /** 每日推荐：`/everyday_song_recommend`。 */
    suspend fun dailySongs(session: KugouLiteSession): KugouLiteResponse =
        transport.send(
            session,
            KugouLiteRequest(
                path = "/everyday_song_recommend",
                method = "POST",
                router = "everydayrec.service.kugou.com",
                jsonBody = buildJsonObject {
                    put("platform", "android")
                    put("userid", session.userid)
                }.toString(),
            ),
        )

    /** 搜索：网关 `/v3/search/song`（x-router complexsearch）。 */
    suspend fun searchSongs(
        session: KugouLiteSession,
        keyword: String,
        page: Int = 1,
        pageSize: Int = 30,
    ): KugouLiteResponse {
        val request = KugouLiteRequest(
            path = "/v3/search/song",
            router = "complexsearch.kugou.com",
        )
        request.param("keyword", keyword)
        request.param("page", page.toString())
        request.param("pagesize", pageSize.toString())
        request.param("platform", "AndroidFilter")
        request.param("iscorrection", "1")
        return transport.send(session, request)
    }

    /**
     * 播放地址：`/v5/url`。
     *
     * hash 必须小写；VIP 歌曲靠会话 userid/token 放行，dfid 为空时按时音做法
     * 生成一次性 24 字符 dfid，并让 mid/uuid 由同一 dfid 现算。
     */
    suspend fun playUrl(
        session: KugouLiteSession,
        hash: String,
        quality: String,
        albumId: String?,
        albumAudioId: String?,
        freePart: Boolean = false,
    ): KugouLiteResponse {
        val dfid = session.dfid.takeIf { it.isNotBlank() && it != "-" }
            ?: KugouLiteCrypto.randomString(24)
        val request = KugouLiteRequest(
            path = "/v5/url",
            router = "trackercdn.kugou.com",
            signature = KugouLiteSignature.V5,
            dfidOverride = dfid,
        )
        request.param("album_id", albumId?.takeIf(String::isNotBlank) ?: "0")
        request.param("area_code", "1")
        request.param("hash", hash.lowercase())
        request.param("ssa_flag", "is_fromtrack")
        request.param("version", KugouLite.PLAYBACK_CLIENT_VER)
        request.param("page_id", "967177915")
        request.param("quality", quality)
        request.param("album_audio_id", albumAudioId?.takeIf(String::isNotBlank) ?: "0")
        request.param("behavior", "play")
        request.param("pid", "411")
        request.param("cmd", "26")
        request.param("pidversion", "3001")
        request.param("IsFreePart", if (freePart) "1" else "0")
        request.param("ppage_id", "356753938,823673182,967485191")
        request.param("cdnBackup", "1")
        request.param("module", "")
        request.param("clientver", KugouLite.PLAYBACK_CLIENT_VER)
        return transport.send(session, request)
    }

    /** 每日领取一天概念版 VIP：`/youth/v1/recharge/receive_vip_listen_song?source_id=90139`。 */
    suspend fun receiveDailyVip(session: KugouLiteSession): KugouLiteResponse {
        check(session.loggedIn) { "领取 VIP 需要先登录" }
        val request = KugouLiteRequest(
            path = "/youth/v1/recharge/receive_vip_listen_song",
            method = "POST",
        )
        request.param("source_id", "90139")
        request.param("receive_day", LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE))
        return transport.send(session, request)
    }

    // ===== 响应处理 =====

    /** 解密根级或 data 级 `secu_params` 并合并回同一对象（登录响应专用）。 */
    private fun decryptSecu(response: KugouLiteResponse, tempKey: String): JsonObject {
        decryptInto(response.envelope, tempKey)?.let { return it }
        val data = response.envelope["data"] as? JsonObject
        if (data != null) decryptInto(data, tempKey)?.let { return it }
        return response.promoted
    }

    private fun decryptInto(container: JsonObject, tempKey: String): JsonObject? {
        val secu = container.text("secu_params") ?: return null
        val plain = KugouLiteCrypto.aesDecryptHexOrNull(secu, tempKey) ?: return null
        val decrypted = runCatching { json.parseToJsonElement(plain) as? JsonObject }.getOrNull() ?: return null
        return JsonObject(LinkedHashMap(container).apply { putAll(decrypted) })
    }

    private fun credentials(root: JsonObject): KugouLiteLogin? {
        val userid = (root["userid"] as? JsonPrimitive)?.contentOrNull
            ?.substringBefore('.')?.filter(Char::isDigit)?.takeIf { it.isNotBlank() && it != "0" }
            ?: return null
        val token = root.text("token") ?: return null
        return KugouLiteLogin(
            userid = userid,
            token = token,
            vipType = root.text("vip_type") ?: root.text("viptype") ?: "0",
            vipToken = root.text("vip_token") ?: root.text("viptoken") ?: "",
            t1 = root.text("t1") ?: "",
        )
    }

    private fun multiAccountMessage(root: JsonObject): String =
        (root["data"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            ?: root.text("msg")
            ?: root.text("message")
            ?: "该手机号绑定了多个账号，请选择要登录的账号"

    private fun multiAccounts(root: JsonObject): List<KugouLiteAccount> {
        val list = ((root["data"] as? JsonObject)?.get("info_list") ?: root["info_list"]) as? kotlinx.serialization.json.JsonArray
            ?: return emptyList()
        return list.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val id = (item["userid"] as? JsonPrimitive)?.contentOrNull?.filter(Char::isDigit)
                ?.takeIf { it.isNotBlank() && it != "0" } ?: return@mapNotNull null
            KugouLiteAccount(
                userid = id,
                nickname = item.text("nickname") ?: item.text("name") ?: "",
                avatar = item.text("pic") ?: item.text("avatar") ?: "",
            )
        }
    }
}

internal data class KugouLiteAccount(val userid: String, val nickname: String, val avatar: String)

internal class KugouLiteLoginException(
    override val message: String,
    val errorCode: Int = 0,
    val requiresUserSelection: Boolean = false,
    val accounts: List<KugouLiteAccount> = emptyList(),
) : Exception(message)
