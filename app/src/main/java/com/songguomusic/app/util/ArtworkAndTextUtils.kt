package com.songguomusic.app.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import coil3.Extras
import com.github.houbb.opencc4j.util.ZhConverterUtil
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Completion ownership only; deliberately excluded from the decoded-image cache key. */
internal val ArtworkDisplaySourceUriKey = Extras.Key<String?>(null)

/** Serialize only identical downloads so later consumers can use Coil's completed disk entry. */
internal class ArtworkRequestGate {
    private class Lane(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val guard = Any()
    private val lanes = mutableMapOf<String, Lane>()

    suspend fun <T> withRequest(key: String, load: suspend () -> T): T {
        val lane = synchronized(guard) { lanes.getOrPut(key) { Lane() }.also { it.users++ } }
        try {
            return lane.mutex.withLock { load() }
        } finally {
            synchronized(guard) { if (--lane.users == 0) lanes.remove(key) }
        }
    }
}

/** Only the last successfully extracted stage tint, never placeholder or animation frames. */
internal class LastArtworkTint(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "last_artwork_tint", Context.MODE_PRIVATE,
    )

    fun read(): Int? = if (preferences.contains("argb")) {
        preferences.getInt("argb", 0).takeIf { (it ushr 24) == 255 }
    } else null

    /** Called on IO before publishing the new palette, so process death cannot lose the hue. */
    fun save(argb: Int) {
        if ((argb ushr 24) == 255 && read() != argb) {
            preferences.edit().putInt("argb", argb).commit()
        }
    }
}

/**
 * 繁简转换的安全封装：
 * opencc4j 在部分环境（资源加载受限）可能初始化失败，此时原样返回，绝不崩溃。
 */
object ZhConv {

    private val available: Boolean by lazy {
        try {
            ZhConverterUtil.toSimple("測試")
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun toSimple(text: String): String {
        if (!available) return text
        return try {
            ZhConverterUtil.toSimple(text)
        } catch (_: Throwable) {
            text
        }
    }
}

internal const val ArtworkDisplaySourceUriParameter = "song.display.sourceUri"

private val squareArtworkParam = Regex("param=([0-9]+)y([0-9]+)")

/**
 * A display key, never a download URL or a cache alias. Netease's public artwork may
 * change CDN shard during disk-to-network refresh while retaining the exact image path.
 * Keep that already-displayed request. Signed/unknown URLs retain their full identity.
 */
internal fun artworkDisplayIdentity(source: String): String {
    val uri = try { URI(source) } catch (_: URISyntaxException) { return source }
    if (uri.scheme != "https" || uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443) ||
        uri.rawFragment != null || !neteaseArtworkHost.matches(uri.host.orEmpty())
    ) return source
    val path = uri.rawPath.orEmpty()
    if (!neteaseArtworkExt.matches(path)) return source
    val query = uri.rawQuery
    if (query != null) {
        val square = squareArtworkParam.matchEntire(query) ?: return source
        val width = square.groupValues[1]
        if (width != square.groupValues[2] || (width.toIntOrNull() ?: 0) <= 0) return source
    }
    return "https://p1.music.126.net$path" + (query?.let { "?$it" } ?: "")
}

/**
 * Size-bucket-insensitive lookup key for reusing already-decoded Coil memory bitmaps across
 * list thumbnails (160px), collage tiles (300px) and larger covers of the exact same artwork.
 */
internal fun artworkMemoryMatchIdentity(source: String): String {
    val uri = try { URI(source) } catch (_: URISyntaxException) { return source }
    if (uri.scheme != "https" || uri.rawUserInfo != null || (uri.port != -1 && uri.port != 443) ||
        uri.rawFragment != null
    ) return source
    val host = uri.host.orEmpty()
    val path = uri.rawPath.orEmpty()
    val query = uri.rawQuery
    if (neteaseArtworkHost.matches(host) && neteaseArtworkExt.matches(path)) {
        if (query == null) return "https://p1.music.126.net$path"
        val square = squareArtworkParam.matchEntire(query)
        if (square != null && square.groupValues[1] == square.groupValues[2] &&
            (square.groupValues[1].toIntOrNull() ?: 0) > 0
        ) {
            return "https://p1.music.126.net$path"
        }
        return source
    }
    if (host.equals("y.gtimg.cn", ignoreCase = true) && query == null) {
        val match = qqArtworkPath.matchEntire(path)
        if (match != null && match.groupValues[2] == match.groupValues[3]) {
            return "https://y.gtimg.cn${match.groupValues[1]}0x0${match.groupValues[4]}"
        }
    }
    if (host.lowercase(Locale.US) in kugouArtworkHosts && query == null) {
        val match = kugouArtworkPath.matchEntire(path)
        if (match != null) {
            return "https://${host.lowercase(Locale.US)}${match.groupValues[1]}/0/${match.groupValues[3]}"
        }
    }
    return source
}

/** 是否有读取本地音频的权限 */
fun hasAudioPermission(context: Context): Boolean {
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/** 时长格式化 mm:ss / h:mm:ss */
fun formatTime(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

/** A resource's mutex and revision live as long as any operation can still use them. */
internal class KeyedRequestLanes<K : Any> {
    internal class Lane {
        val mutex = Mutex()
        val revision = AtomicLong()
        internal var users = 0
    }

    private val guard = Any()
    private val lanes = mutableMapOf<K, Lane>()

    val activeKeyCount: Int get() = synchronized(guard) { lanes.size }

    // Only older, in-flight operations need to observe an invalidation.
    fun invalidate(key: K) {
        synchronized(guard) { lanes[key]?.revision?.incrementAndGet() }
    }

    suspend fun <V> withLane(key: K, block: suspend (Lane) -> V): V {
        val lane = synchronized(guard) { lanes.getOrPut(key, ::Lane).also { it.users++ } }
        try {
            return block(lane)
        } finally {
            synchronized(guard) {
                if (--lane.users == 0) lanes.remove(key)
            }
        }
    }

    suspend fun <V> withLock(key: K, block: suspend () -> V): V =
        withLane(key) { lane -> lane.mutex.withLock { block() } }
}
