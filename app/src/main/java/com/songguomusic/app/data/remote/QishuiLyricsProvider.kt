package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** 汽水歌词保持同源，依次尝试公开 SEO、登录态 PC track_v2 与公开详情。 */
@Singleton
class QishuiLyricsProvider @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val accounts: PlatformAccountRepository,
) : PlatformLyricsProvider {
    override val source = MusicSource.QISHUI

    override suspend fun fetch(song: Song): PlatformLyricsPayload? = withContext(Dispatchers.IO) {
        if (song.source != source) return@withContext null
        val id = song.remoteId?.trim()?.takeIf(String::isNotBlank)
            ?: song.platformData["item_id"]?.trim()?.takeIf(String::isNotBlank)
            ?: return@withContext null

        val seoUrl = SEO_TRACK.toHttpUrl().newBuilder()
            .addQueryParameter("track_id", id)
            .addQueryParameter("id", id)
            .addQueryParameter("device_platform", "web")
            .build()
        val seo = executeJson(
            Request.Builder().url(seoUrl)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", WEB_USER_AGENT)
                .header("Referer", "https://www.douyin.com/")
                .get().build(),
        )?.let { extractQishuiLyrics(it, json) }?.toPayloadOrNull()
        if (seo?.wordTimedLyrics != null) return@withContext seo

        val cookie = readAttemptOrNull { accounts.cookieOrNull(MusicSource.QISHUI) }
        if (!cookie.isNullOrBlank()) {
            val now = System.currentTimeMillis().toString()
            val trackUrl = PC_TRACK.toHttpUrl().newBuilder()
                .addQueryParameter("aid", "386088")
                .addQueryParameter("app_name", "luna_pc")
                .addQueryParameter("region", "cn")
                .addQueryParameter("geo_region", "cn")
                .addQueryParameter("os_region", "cn")
                .addQueryParameter("device_id", now)
                .addQueryParameter("iid", (now.toLong() + 1L).toString())
                .addQueryParameter("version_name", "3.3.0")
                .addQueryParameter("version_code", "30030000")
                .addQueryParameter("channel", "official")
                .addQueryParameter("device_platform", "windows")
                .addQueryParameter("device_type", "Windows")
                .addQueryParameter("os_version", "Windows 11")
                .addQueryParameter("track_id", id)
                .addQueryParameter("media_type", "track")
                .build()
            val request =
                Request.Builder().url(trackUrl)
                    .header("Accept", "application/json,text/plain,*/*")
                    .header("User-Agent", PC_USER_AGENT)
                    .header("Referer", "https://www.qishui.com/")
                    .header("Cookie", cookie)
                    .get().build()
            val response = if (seo == null) executeJson(request)
                else withTimeoutOrNull(1_500L) { executeJson(request) }
            val account = response?.let { extractQishuiLyrics(it, json) }?.toPayloadOrNull()
            mergeQishuiLyrics(seo, account)?.let { return@withContext it }
        }
        if (seo != null) return@withContext seo

        val detailUrl = PUBLIC_DETAIL.toHttpUrl().newBuilder()
            .addQueryParameter("sources", "qishui")
            .addQueryParameter("need_author", "true")
            .addQueryParameter("need_album", "true")
            .addQueryParameter("need_ugc", "true")
            .addQueryParameter("need_stat", "true")
            .addQueryParameter("item_ids", id)
            .build()
        executeJson(
            Request.Builder().url(detailUrl)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", "Mineradio/2.1.0 (Qishui public catalog bridge)")
                .header("Referer", "https://www.qishui.com/")
                .get().build(),
        )?.let { extractQishuiLyrics(it, json) }?.toPayloadOrNull()
    }

    private suspend fun executeJson(request: Request): JsonElement? = readAttemptOrNull {
        client.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) return@readCancellable null
            response.body?.string()?.takeIf(String::isNotBlank)?.let(json::parseToJsonElement)
        }
    }

    private companion object {
        const val SEO_TRACK = "https://beta-luna.douyin.com/luna/h5/seo_track"
        const val PC_TRACK = "https://api.qishui.com/luna/pc/track_v2"
        const val PUBLIC_DETAIL = "https://api-vehicle.volcengine.com/v2/custom/contents"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/136.0 Safari/537.36"
        const val PC_USER_AGENT = "LunaPC/3.3.0(359450208)"
    }
}

internal data class QishuiLyricFields(val lyric: String = "", val translation: String = "")

internal fun extractQishuiLyrics(root: JsonElement, parser: Json = Json): QishuiLyricFields {
    var original = ""
    var translation = ""
    var visited = 0

    fun preferWordTiming(values: Sequence<String>): String {
        var fallback = ""
        for (value in values) {
            if (value.isBlank()) continue
            if (qishuiHasWordTimings(value)) return value
            if (fallback.isBlank()) fallback = value
        }
        return fallback
    }

    fun lyricText(element: JsonElement?, depth: Int = 0): String {
        if (element == null || depth > 5) return ""
        return when (element) {
            is JsonPrimitive -> {
                val raw = element.contentOrNull.orEmpty().normalizeLyricText()
                if (raw.startsWith("{") || raw.startsWith("[")) {
                    val parsed = runCatching { parser.parseToJsonElement(raw) }.getOrNull()
                    if (parsed != null) {
                        lyricText(parsed, depth + 1)
                    } else {
                        raw.takeIf(::isUsableTimedLyrics).orEmpty()
                    }
                } else {
                    raw.takeUnless { it.startsWith("http://", true) || it.startsWith("https://", true) }
                        ?.takeIf(::isUsableTimedLyrics)
                        .orEmpty()
                }
            }
            is JsonArray -> preferWordTiming(element.asSequence().take(120).map { lyricText(it, depth + 1) })
            is JsonObject -> {
                val preferred = listOf(
                    "lyric_entity", "lyricEntity", "original_lyric", "originalLyric",
                    "lyric_info", "lyricInfo", "lyrics",
                    "content", "lyric_text", "lyricText", "text",
                    "original_content", "originalContent", "lyric",
                )
                preferWordTiming(preferred.asSequence().map { lyricText(element[it], depth + 1) })
            }
        }
    }

    fun visit(element: JsonElement?, path: String, depth: Int) {
        if (element == null || depth > 7 || visited >= 600 ||
            (qishuiHasWordTimings(original) && translation.isNotBlank())) return
        visited += 1
        when (element) {
            is JsonObject -> element.entries.take(120).forEach { (key, child) ->
                val childPath = if (path.isBlank()) key else "$path.$key"
                if (LYRIC_KEY.containsMatchIn(key)) {
                    val text = lyricText(child)
                    if (text.isNotBlank()) {
                        if (TRANSLATION_KEY.containsMatchIn(childPath)) {
                            if (translation.isBlank()) translation = text
                        } else if (original.isBlank() ||
                            (!qishuiHasWordTimings(original) && qishuiHasWordTimings(text))) {
                            original = text
                        }
                    }
                }
                if (!SKIPPED_BRANCH.matches(key)) visit(child, childPath, depth + 1)
            }
            is JsonArray -> element.take(120).forEach { visit(it, path, depth + 1) }
            is JsonPrimitive -> Unit
        }
    }

    visit(root, "", 0)
    return QishuiLyricFields(original, translation)
}

internal fun QishuiLyricFields.toPayloadOrNull(): PlatformLyricsPayload? {
    val originalLrc = lyric.takeIf(::isUsableTimedLyrics)?.let(::convertWordTimedLyricsToLrc)
        ?.takeIf(String::isNotBlank)
        ?: return null
    val translatedLrc = translation.takeIf(::isUsableTimedLyrics)?.let(::convertWordTimedLyricsToLrc)
        ?.takeIf(String::isNotBlank)
    val words = lyric.takeIf(::qishuiHasWordTimings)
    return PlatformLyricsPayload(originalLrc, translatedLrc,
        wordTimedLyrics = words, wordTimingFormat = words?.let(::qishuiWordTimingFormat))
}

/** The same track's PC response can carry timing that the public preview omits. */
internal fun mergeQishuiLyrics(publicPayload: PlatformLyricsPayload?, account: PlatformLyricsPayload?): PlatformLyricsPayload? {
    val preferred = account?.takeIf { it.wordTimedLyrics != null } ?: publicPayload ?: account ?: return null
    return preferred.copy(
        translationLrc = preferred.translationLrc ?: publicPayload?.translationLrc ?: account?.translationLrc,
    )
}

private fun qishuiHasWordTimings(lyric: String): Boolean = lyric.isNotBlank() &&
    WordTimedLyricsParser.containsWordTimings(lyric, qishuiWordTimingFormat(lyric))

internal fun qishuiWordTimingFormat(lyric: String): LyricWordTimingFormat =
    if (QISHUI_RELATIVE_WORD_LINE.containsMatchIn(lyric)) LyricWordTimingFormat.KRC else LyricWordTimingFormat.YRC

private fun String.normalizeLyricText(): String = replace("\r\n", "\n").replace('\r', '\n').trim()

private val LYRIC_KEY = Regex("lyric|lyrics|tlyric|translation", RegexOption.IGNORE_CASE)
private val TRANSLATION_KEY = Regex("translat|tlyric|lang_translation|translated", RegexOption.IGNORE_CASE)
private val QISHUI_RELATIVE_WORD_LINE = Regex("""(?m)^\s*\[\d+,\d+]\s*<\d+,\d+,\d+>""")
private val SKIPPED_BRANCH = Regex(
    "album_tracks|artist_tracks|chart_tracks|comments|prompts|recommend_media_list",
    RegexOption.IGNORE_CASE,
)
