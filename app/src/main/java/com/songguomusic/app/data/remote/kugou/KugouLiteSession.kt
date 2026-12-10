package com.songguomusic.app.data.remote.kugou

/**
 * 酷狗概念版会话：设备身份 + 登录态。
 *
 * 对齐时音 `kugou/session.rs`：设备身份一律由 dfid 现算（不读缓存 mid），
 * 这就是松果原来"登录后数据全空"的根因——它把 mid 从 userid 派生、uuid 写死 "-"，
 * 三次下发互相矛盾，被风控当成假设备。
 */
internal data class KugouLiteSession(
    val userid: String = "0",
    val token: String = "",
    val vipType: String = "0",
    val vipToken: String = "",
    val dfid: String = "-",
    val installGuid: String = "",
    val installMac: String = "",
    val installDev: String = "",
    val t1: String = "",
) {
    val mid: String get() = KugouLiteCrypto.calcNewMid(dfid)

    val uuid: String get() = KugouLiteCrypto.md5(dfid + mid)

    val loggedIn: Boolean get() = userid != "0" && token.isNotEmpty()

    /** Cookie 头：userid/token/vip_type/vip_token（时音 transport.rs 同款）。 */
    fun requestCookie(): String =
        "userid=$userid; token=$token; vip_type=$vipType; vip_token=$vipToken"

    companion object {
        const val KEY_USERID = "userid"
        const val KEY_TOKEN = "token"
        const val KEY_VIP_TYPE = "vip_type"
        const val KEY_VIP_TOKEN = "vip_token"
        const val KEY_DFID = "kg_dfid"
        const val KEY_GUID = "KUGOU_API_GUID"
        const val KEY_MAC = "KUGOU_API_MAC"
        const val KEY_DEV = "KUGOU_API_DEV"
        const val KEY_T1 = "kg_t1"

        /** 从松果现有的 cookie 字段表恢复会话（登录结果就存在这套字段里）。 */
        fun fromCookies(fields: Map<String, String>): KugouLiteSession {
            fun first(vararg keys: String): String =
                keys.firstNotNullOfOrNull { key -> fields[key]?.trim()?.takeIf(String::isNotBlank) }.orEmpty()
            val dfid = first(KEY_DFID, "dfid").ifBlank { "-" }
            return KugouLiteSession(
                userid = first(KEY_USERID, "UserId", "KugooID").filter(Char::isDigit).ifBlank { "0" },
                token = first(KEY_TOKEN, "Token", "t"),
                vipType = first(KEY_VIP_TYPE, "viptype").ifBlank { "0" },
                vipToken = first(KEY_VIP_TOKEN, "viptoken"),
                dfid = dfid,
                installGuid = first(KEY_GUID),
                installMac = first(KEY_MAC),
                installDev = first(KEY_DEV),
                t1 = first(KEY_T1, "t1"),
            )
        }
    }
}

/** 登录成功后可直接写回 cookie 的凭证（时音 `persist_login` 同款字段集合）。 */
internal data class KugouLiteLogin(
    val userid: String,
    val token: String,
    val vipType: String,
    val vipToken: String,
    val t1: String,
)

internal data class KugouLiteQrTicket(
    val key: String,
    val content: String,
    val session: KugouLiteSession,
)

internal enum class KugouLiteQrStatus { WAITING, SCANNED, EXPIRED, SUCCESS, FAILED }

internal data class KugouLiteQrCheck(
    val status: KugouLiteQrStatus,
    val message: String = "",
    val login: KugouLiteLogin? = null,
)
