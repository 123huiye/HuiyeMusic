package com.songguomusic.app.data.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal val Context.spotifyDataStore: DataStore<Preferences> by preferencesDataStore(name = "spotify_session")

@Singleton
class SpotifyRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val json: Json,
) {
    data class Status(val configured: Boolean, val loggedIn: Boolean)
    data class Playlist(
        val id: String,
        val name: String,
        val trackCount: Int,
        val artworkUrl: String = "",
        val writable: Boolean = true,
    )

    private object Keys {
        val CLIENT_ID = stringPreferencesKey("client_id")
        val ACCESS_TOKEN = stringPreferencesKey("access_token")
        val REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        val EXPIRES_AT = longPreferencesKey("expires_at")
        val VERIFIER = stringPreferencesKey("pkce_verifier")
        val STATE = stringPreferencesKey("oauth_state")
    }

    val status: Flow<Status> = context.spotifyDataStore.data.map {
        Status(clientId(it).isNotBlank(), !it[Keys.ACCESS_TOKEN].isNullOrBlank())
    }

    val clientId: Flow<String> = context.spotifyDataStore.data.map(::clientId)

    suspend fun saveClientId(value: String) {
        context.spotifyDataStore.edit { prefs ->
            val normalized = value.trim()
            if (normalized.isBlank()) prefs.remove(Keys.CLIENT_ID) else prefs[Keys.CLIENT_ID] = normalized
        }
    }

    suspend fun beginLogin(): String? {
        val clientId = clientId(context.spotifyDataStore.data.first())
        if (clientId.isBlank()) return "请先在 local.properties 配置 spotify.clientId"
        val verifier = randomUrlSafe(64)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomUrlSafe(24)
        context.spotifyDataStore.edit {
            it[Keys.VERIFIER] = verifier
            it[Keys.STATE] = state
        }
        val uri = Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("state", state)
            .appendQueryParameter("scope", SCOPES)
            .build()
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return null
    }

    suspend fun handleRedirect(uri: Uri): String? {
        if (uri.scheme != "songguo" || uri.host != "spotify-callback") return null
        uri.getQueryParameter("error")?.let { return "Spotify 授权失败：$it" }
        val code = uri.getQueryParameter("code") ?: return "Spotify 授权回调缺少 code"
        val stored = context.spotifyDataStore.data.first()
        if (uri.getQueryParameter("state") != stored[Keys.STATE]) return "Spotify 授权状态校验失败"
        val verifier = stored[Keys.VERIFIER] ?: return "Spotify 授权会话已过期"
        return runCatching {
            withContext(Dispatchers.IO) { exchangeToken(code, verifier) }
            null
        }.getOrElse { "Spotify 登录失败：${it.message ?: "未知错误"}" }
    }

    suspend fun logout() {
        context.spotifyDataStore.edit { prefs ->
            val configured = prefs[Keys.CLIENT_ID]
            prefs.clear()
            configured?.let { prefs[Keys.CLIENT_ID] = it }
        }
    }

    suspend fun isLiked(song: Song): Boolean = withContext(Dispatchers.IO) {
        val id = song.remoteId ?: return@withContext false
        val token = validToken() ?: error("请先登录 Spotify")
        val url = Uri.parse("$API_BASE/me/tracks/contains").buildUpon()
            .appendQueryParameter("ids", id).build().toString()
        val response = client.newCall(Request.Builder().url(url).bearer(token).get().build()).execute()
        response.use {
            val text = it.body?.string().orEmpty()
            check(it.isSuccessful) { spotifyError(it.code, text) }
            (json.parseToJsonElement(text) as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull == "true"
        }
    }

    suspend fun setLiked(song: Song, liked: Boolean) = withContext(Dispatchers.IO) {
        val id = song.remoteId ?: error("缺少 Spotify 歌曲 ID")
        val token = validToken() ?: error("请先登录 Spotify")
        val url = Uri.parse("$API_BASE/me/tracks").buildUpon()
            .appendQueryParameter("ids", id).build().toString()
        val empty = "".toRequestBody(null)
        val builder = Request.Builder().url(url).bearer(token)
        val request = if (liked) builder.put(empty).build() else builder.delete(empty).build()
        client.newCall(request).execute().use {
            val text = it.body?.string().orEmpty()
            check(it.isSuccessful) { spotifyError(it.code, text) }
        }
    }

    suspend fun loadPlaylists(): List<Playlist> = withContext(Dispatchers.IO) {
        val token = validToken() ?: error("请先登录 Spotify")
        val playlists = mutableListOf<Playlist>()
        var url: String? = "$API_BASE/me/playlists?limit=50"
        while (url != null && playlists.size < 300) {
            val root = executeJson(Request.Builder().url(url).bearer(token).get().build())
            root.array("items").orEmpty().mapNotNullTo(playlists) { raw ->
                val item = raw as? JsonObject ?: return@mapNotNullTo null
                val id = item.string("id") ?: return@mapNotNullTo null
                Playlist(
                    id = id,
                    name = item.string("name").orEmpty(),
                    trackCount = item.obj("tracks")?.long("total")?.toInt() ?: 0,
                    artworkUrl = item.array("images")?.firstOrNull()
                        ?.let { it as? JsonObject }?.string("url").orEmpty(),
                )
            }
            url = root.string("next")
        }
        playlists
    }

    suspend fun addToPlaylist(playlistId: String, song: Song) = withContext(Dispatchers.IO) {
        val id = song.remoteId ?: error("缺少 Spotify 歌曲 ID")
        val token = validToken() ?: error("请先登录 Spotify")
        val body = buildJsonObject {
            put("uris", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("spotify:track:$id")) })
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("$API_BASE/playlists/${Uri.encode(playlistId)}/tracks")
            .bearer(token).post(body).build()
        client.newCall(request).execute().use {
            val text = it.body?.string().orEmpty()
            check(it.isSuccessful) { spotifyError(it.code, text) }
        }
    }

    suspend fun search(query: String, limit: Int): List<Song> = withContext(Dispatchers.IO) {
        val token = validToken() ?: return@withContext emptyList()
        val url = Uri.parse("$API_BASE/search").buildUpon()
            .appendQueryParameter("q", query)
            .appendQueryParameter("type", "track")
            .appendQueryParameter("limit", limit.coerceIn(1, 50).toString())
            .build().toString()
        val root = executeJson(Request.Builder().url(url).bearer(token).get().build())
        root.obj("tracks")?.array("items").orEmpty().mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val id = item.string("id") ?: return@mapNotNull null
            val album = item.obj("album")
            val artists = item.array("artists")
                ?.mapNotNull { (it as? JsonObject)?.string("name") }
                .orEmpty().joinToString("/")
            val artwork = album?.array("images")?.firstOrNull()?.let { (it as? JsonObject)?.string("url") }
            Song(
                id = stableLong("SPOTIFY:$id"),
                title = item.string("name").orEmpty(),
                artist = artists,
                album = album?.string("name").orEmpty(),
                albumId = stableLong("SPOTIFY_ALBUM:${album?.string("id").orEmpty()}"),
                durationMs = item.long("duration_ms") ?: 0L,
                path = null,
                dateAddedSec = 0,
                track = 0,
                source = MusicSource.SPOTIFY,
                remoteId = id,
                remoteArtworkUrl = artwork,
                externalPlaybackUri = item.string("uri") ?: "spotify:track:$id",
            )
        }
    }

    /** 官方 Web API 控制用户 Spotify 播放器；音频不进入本应用的 Media3。 */
    suspend fun play(song: Song): String? = withContext(Dispatchers.IO) {
        val token = validToken() ?: return@withContext "请先登录 Spotify"
        val uri = song.externalPlaybackUri ?: "spotify:track:${song.remoteId ?: return@withContext "缺少 Spotify ID"}"
        val body = "{\"uris\":[\"$uri\"]}".toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder().url("$API_BASE/me/player/play").bearer(token).put(body).build()
        client.newCall(request).execute().use { response ->
            when (response.code) {
                204 -> null
                404 -> "Spotify 没有可用播放设备，请先打开 Spotify App"
                403 -> "当前 Spotify 账号或开发应用没有播放权限"
                else -> "Spotify 播放失败（HTTP ${response.code}）"
            }
        }
    }

    private suspend fun validToken(): String? {
        val prefs = context.spotifyDataStore.data.first()
        val access = prefs[Keys.ACCESS_TOKEN]
        if (!access.isNullOrBlank() && (prefs[Keys.EXPIRES_AT] ?: 0L) > System.currentTimeMillis() + 60_000L) {
            return access
        }
        val refresh = prefs[Keys.REFRESH_TOKEN] ?: return null
        return refreshToken(refresh)
    }

    private suspend fun exchangeToken(code: String, verifier: String) {
        val body = FormBody.Builder()
            .add("client_id", clientId(context.spotifyDataStore.data.first()))
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", verifier)
            .build()
        saveToken(executeJson(Request.Builder().url(TOKEN_URL).post(body).build()))
    }

    private suspend fun refreshToken(refresh: String): String? {
        val body = FormBody.Builder()
            .add("client_id", clientId(context.spotifyDataStore.data.first()))
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .build()
        return runCatching {
            val token = executeJson(Request.Builder().url(TOKEN_URL).post(body).build())
            saveToken(token, fallbackRefresh = refresh)
            token.string("access_token")
        }.getOrNull()
    }

    private suspend fun saveToken(root: JsonObject, fallbackRefresh: String? = null) {
        val access = root.string("access_token") ?: error("Spotify token response missing access_token")
        val refresh = root.string("refresh_token") ?: fallbackRefresh
        val expires = root.long("expires_in") ?: 3_600L
        context.spotifyDataStore.edit {
            it[Keys.ACCESS_TOKEN] = access
            refresh?.let { value -> it[Keys.REFRESH_TOKEN] = value }
            it[Keys.EXPIRES_AT] = System.currentTimeMillis() + expires * 1_000L
            it.remove(Keys.VERIFIER)
            it.remove(Keys.STATE)
        }
    }

    private fun executeJson(request: Request): JsonObject = client.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        check(response.isSuccessful) { "HTTP ${response.code}: $text" }
        json.parseToJsonElement(text).let { it as JsonObject }
    }

    private fun spotifyError(code: Int, body: String): String = when (code) {
        401 -> "Spotify 登录已过期，请重新登录"
        403 -> "Spotify 授权范围不足，请重新登录并允许资料库/歌单写入"
        else -> "Spotify 请求失败（HTTP $code）：$body"
    }

    private fun Request.Builder.bearer(token: String): Request.Builder = header("Authorization", "Bearer $token")
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull

    private fun randomUrlSafe(size: Int): String = ByteArray(size).also(SecureRandom()::nextBytes).let(::base64Url)
    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun stableLong(value: String): Long {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        var result = 0L
        for (index in 0 until 8) result = (result shl 8) or (bytes[index].toLong() and 0xff)
        return result and Long.MAX_VALUE
    }

    private fun clientId(prefs: Preferences): String = prefs[Keys.CLIENT_ID].orEmpty().ifBlank { BuildConfig.SPOTIFY_CLIENT_ID }

    private companion object {
        const val REDIRECT_URI = "songguo://spotify-callback"
        const val AUTH_URL = "https://accounts.spotify.com/authorize"
        const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        const val API_BASE = "https://api.spotify.com/v1"
        const val SCOPES =
            "user-read-private playlist-read-private playlist-read-collaborative " +
                "user-library-read user-library-modify playlist-modify-private playlist-modify-public " +
                "user-modify-playback-state user-read-playback-state"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
