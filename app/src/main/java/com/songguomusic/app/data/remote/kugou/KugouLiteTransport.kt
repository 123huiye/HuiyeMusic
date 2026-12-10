package com.songguomusic.app.data.remote.kugou

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal enum class KugouLiteSignature { DEFAULT, WEB, V5, NONE }

/** 一次待发送的概念版上游请求（不含签名，签名由传输层注入）。 */
internal class KugouLiteRequest(
    val path: String,
    val baseUrl: String = KugouLite.GATEWAY,
    val method: String = "GET",
    val params: LinkedHashMap<String, String> = linkedMapOf(),
    val jsonBody: String? = null,
    val router: String? = null,
    val signature: KugouLiteSignature = KugouLiteSignature.DEFAULT,
    val notSignature: Boolean = false,
    val clearDefaults: Boolean = false,
    val dfidOverride: String? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    fun param(key: String, value: String): KugouLiteRequest = apply { params[key] = value }
}

/** 上游响应：promoted 为"成功时把 data 提升到根"的视图，envelope 保留原始信封。 */
internal class KugouLiteResponse(
    val promoted: JsonObject,
    val envelope: JsonObject,
) {
    val status: Int get() = envelope.optInt("status") ?: promoted.optInt("status") ?: 0
    val errorCode: Int
        get() = envelope.optInt("error_code")
            ?: envelope.optInt("errcode")
            ?: promoted.optInt("error_code")
            ?: promoted.optInt("errcode")
            ?: 0
    val ok: Boolean get() = (status == 1 || status == 200) && errorCode == 0
    val message: String
        get() = envelope.text("msg") ?: envelope.text("message") ?: envelope.text("error")
            ?: promoted.text("msg") ?: promoted.text("message") ?: promoted.text("error") ?: ""
}

/**
 * 酷狗概念版传输层，逐项对齐时音 `kugou/transport.rs`：
 * 身份现算 → 注默认参数 → V5 key → 签名 → 查询串 → header → 发送。
 */
internal class KugouLiteTransport(
    private val client: OkHttpClient,
    private val json: Json,
) {
    suspend fun send(session: KugouLiteSession, request: KugouLiteRequest): KugouLiteResponse =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis() / 1000
            val dfid = request.dfidOverride?.takeIf(String::isNotBlank) ?: session.dfid.ifBlank { "-" }
            val (mid, uuid) = KugouLiteCrypto.deviceIdentity(dfid)

            val merged = LinkedHashMap<String, String>()
            merged.putAll(request.params)
            if (!request.clearDefaults) {
                merged.putIfAbsent("appid", KugouLite.APP_ID)
                merged.putIfAbsent("clientver", KugouLite.CLIENT_VER)
                merged.putIfAbsent("dfid", dfid)
                merged.putIfAbsent("mid", mid)
                merged.putIfAbsent("uuid", uuid)
                merged.putIfAbsent("userid", session.userid)
                merged.putIfAbsent("clienttime", now.toString())
                if (session.token.isNotEmpty()) merged.putIfAbsent("token", session.token)
            }
            if (request.signature == KugouLiteSignature.V5) {
                val hash = merged["hash"].orEmpty()
                if (hash.isNotEmpty()) {
                    merged["key"] = KugouLiteSigner.v5Key(
                        hash,
                        merged["userid"] ?: session.userid,
                        merged["mid"] ?: mid,
                    )
                }
            }
            if (!request.notSignature && request.signature != KugouLiteSignature.NONE) {
                val body = request.jsonBody.orEmpty()
                val signature = when (request.signature) {
                    KugouLiteSignature.WEB -> KugouLiteSigner.webSignature(merged)
                    else -> KugouLiteSigner.postSignature(merged, body, KugouLite.LITE_SALT)
                }
                if (signature.isNotEmpty()) merged["signature"] = signature
            }

            val base = request.baseUrl.trimEnd('/')
            val path = request.path.trimStart('/')
            val url = "$base/$path?${buildQuery(merged)}"

            val builder = Request.Builder().url(url)
            builder.header("User-Agent", KugouLite.USER_AGENT)
            builder.header("dfid", dfid)
            builder.header("mid", mid)
            merged["clienttime"]?.let { builder.header("clienttime", it) }
            builder.header("kg-rc", KugouLite.KG_RC)
            builder.header("kg-thash", KugouLite.KG_THASH)
            builder.header("kg-rec", KugouLite.KG_REC)
            builder.header("kg-rf", KugouLite.KG_RF)
            builder.header("Cookie", session.requestCookie())
            request.router?.let { builder.header("x-router", it) }
            request.extraHeaders.forEach { (key, value) -> builder.header(key, value) }

            val body = request.jsonBody
            if (body != null || request.method.equals("POST", ignoreCase = true)) {
                builder.post((body ?: "").toRequestBody(JSON))
            } else {
                builder.get()
            }

            client.newCall(builder.build()).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                check(response.isSuccessful) { "酷狗接口 HTTP ${response.code}" }
                val envelope = json.parseToJsonElement(raw) as? JsonObject
                    ?: error("酷狗接口返回格式无效")
                KugouLiteResponse(promote(envelope), envelope)
            }
        }

    /** 成功（status=1/200 且 error_code=0）时把 data 提升为根节点，保留 status/error_code。 */
    private fun promote(envelope: JsonObject): JsonObject {
        val status = envelope.int("status") ?: 0
        val errorCode = envelope.int("error_code") ?: envelope.int("errcode") ?: 0
        if (status != 1 && status != 200) return envelope
        if (errorCode != 0) return envelope
        val data = envelope["data"] as? JsonObject ?: return envelope
        return JsonObject(
            LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(data).apply {
                if (!containsKey("status")) put("status", JsonPrimitive(status))
                if (!containsKey("error_code") && !containsKey("errcode")) put("error_code", JsonPrimitive(0))
            },
        )
    }

    private fun buildQuery(params: Map<String, String>): String =
        params.entries.sortedBy { it.key }
            .joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }

    /** RFC3986：只保留 [A-Za-z0-9-._~]，其余 %HH（对齐 .NET Uri.EscapeDataString）。 */
    private fun encode(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xff
            val char = code.toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '.' || char == '_' || char == '~') {
                out.append(char)
            } else {
                out.append('%').append(HEX[code ushr 4]).append(HEX[code and 15])
            }
        }
        return out.toString()
    }

    private fun JsonObject.int(key: String): Int? = optInt(key)

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val HEX = "0123456789ABCDEF"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

internal fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() && it != "null" }

internal fun JsonObject.optInt(vararg keys: String): Int? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
}

/** 读取响应错误码（`error_code` / `errcode`），缺失视为 0。 */
internal fun JsonObject.errorCodeOrZero(): Int = optInt("error_code", "errcode") ?: 0
