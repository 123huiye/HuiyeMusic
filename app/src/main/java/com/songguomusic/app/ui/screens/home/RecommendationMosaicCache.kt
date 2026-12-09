package com.songguomusic.app.ui.screens.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.graphics.drawable.toBitmap
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.DailyRecommendationRefresh
import com.songguomusic.app.data.remote.NeteaseRecommendationRefresh
import com.songguomusic.app.util.ArtworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import coil3.request.crossfade
import coil3.asDrawable

internal data class RecommendationMosaicIdentity(val source: String, val accountId: String, val windowDate: LocalDate)
internal data class RecommendationMosaicSnapshot(val identity: RecommendationMosaicIdentity, val songs: List<Song>)
internal val LocalRecommendationMosaicIdentity = staticCompositionLocalOf<RecommendationMosaicIdentity?> { null }

/** Account/window identity comes from a validated repository preview, never from a guessed date. */
internal fun recommendationMosaicKey(
    identity: RecommendationMosaicIdentity?, members: List<Pair<String, String>>,
    width: Int, height: Int, density: Float,
    currentWindow: LocalDate = when (identity?.source) {
        "NETEASE", "NETEASE_RADAR" -> NeteaseRecommendationRefresh.dailyWindowDate()
        else -> DailyRecommendationRefresh.currentWindowDate()
    },
): String? {
    if (identity == null || identity.accountId.isBlank() || identity.source.isBlank() ||
        identity.windowDate != currentWindow || members.isEmpty() || members.any { it.second.isBlank() } ||
        width <= 0 || height <= 0 || width.toLong() * height > 2_000_000L || !density.isFinite() || density <= 0f) return null
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    listOf("home-mosaic-v1", identity.source, identity.accountId, identity.windowDate.toString(),
        width.toString(), height.toString(), density.toRawBits().toString(), members.size.toString()).forEach(::field)
    members.forEach { (song, uri) -> field(song); field(uri) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Same equal weights/rounding as Row and Column; all original songs keep their ordered cell. */
internal fun recommendationMosaicSegments(total: Int, count: Int): List<IntRange> {
    if (total <= 0 || count <= 0) return emptyList()
    val rounded = (total.toFloat() / count).roundToInt()
    var remainder = total - rounded * count
    var start = 0
    return List(count) {
        val adjustment = remainder.sign
        remainder -= adjustment
        val size = rounded + adjustment
        (start until start + size).also { start += size }
    }
}

/** Bounded private derived cache. Misses never replace the existing individual-cover fallback. */
internal object RecommendationMosaicCache {
    private const val DIRECTORY = "recommendation-mosaics-v1"
    private val writes = Mutex()
    private val fileName = Regex("[a-f0-9]{64}\\.png")
    private fun file(context: Context, key: String): File {
        require(key.matches(Regex("[a-f0-9]{64}")))
        return File(File(context.cacheDir, DIRECTORY), "$key.png")
    }

    suspend fun restore(context: Context, key: String, width: Int, height: Int): File? = withContext(Dispatchers.IO) {
        val target = file(context, key)
        if (!target.isFile || target.length() == 0L) return@withContext null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(target.absolutePath, options)
        if (options.outWidth != width || options.outHeight != height) {
            target.delete()
            null
        } else {
            target.setLastModified(System.currentTimeMillis())
            target
        }
    }

    suspend fun create(context: Context, key: String, songs: List<Song>, width: Int, height: Int): File? =
        withContext(Dispatchers.IO) { writes.withLock {
            restore(context, key, width, height)?.let { return@withLock it }
            val columns = recommendationMosaicColumnCount(songs.size)
            if (columns == 0) return@withLock null
            val artworkUris = songs.map(Song::albumArtUri)
            val side = max((width.toFloat() / columns).roundToInt(), (height / 3f).roundToInt()).coerceAtLeast(1)
            val limiter = Semaphore(4)
            val bitmaps = coroutineScope {
                artworkUris.distinct().map { uri -> async {
                    limiter.withPermit {
                        // The visible slots use their own measured rectangles. Keep the square
                        // request used for the durable mosaic, once per distinct artwork URI.
                        val result = context.imageLoader.execute(ImageRequest.Builder(context)
                            .data(ArtworkRequest(uri)).size(side).crossfade(false).build())
                        uri to (result as? SuccessResult)?.image?.asDrawable(context.resources)?.toBitmap()
                    }
                } }.awaitAll().toMap()
            }
            val tiles = artworkUris.map(bitmaps::get)
            if (tiles.any { it == null }) return@withLock null
            currentCoroutineContext().ensureActive()
            val target = file(context, key)
            val temporary = File(target.parentFile, "$key.tmp")
            var composed: Bitmap? = null
            try {
                withContext(Dispatchers.Default) {
                    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    composed = output
                    val canvas = Canvas(output)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                    val rows = recommendationMosaicSegments(height, 3)
                    val cols = recommendationMosaicSegments(width, columns)
                    tiles.forEachIndexed { index, original ->
                        val bitmap = checkNotNull(original)
                        val software = if (bitmap.config == Bitmap.Config.HARDWARE)
                            checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) else bitmap
                        try {
                            val row = rows[index / columns]
                            val column = cols[index % columns]
                            val destination = RectF(column.first.toFloat(), row.first.toFloat(),
                                (column.last + 1).toFloat(), (row.last + 1).toFloat())
                            val scale = max(destination.width() / software.width, destination.height() / software.height)
                            canvas.save()
                            canvas.clipRect(destination)
                            canvas.translate(destination.centerX(), destination.centerY())
                            canvas.scale(scale, scale)
                            canvas.drawBitmap(software, -software.width / 2f, -software.height / 2f, paint)
                            canvas.restore()
                        } finally {
                            if (software !== bitmap) software.recycle()
                        }
                    }
                }
                check(target.parentFile?.mkdirs() == true || target.parentFile?.isDirectory == true)
                temporary.outputStream().use { check(checkNotNull(composed).compress(Bitmap.CompressFormat.PNG, 100, it)) }
                currentCoroutineContext().ensureActive()
                check(temporary.renameTo(target))
                prune(target.parentFile!!, target)
                target
            } finally {
                composed?.recycle()
                temporary.delete()
            }
        } }

    suspend fun invalidate(context: Context, key: String) = withContext(Dispatchers.IO) { file(context, key).delete() }

    private fun prune(directory: File, keep: File) {
        val files = directory.listFiles().orEmpty().filter { it.isFile && fileName.matches(it.name) }
            .sortedByDescending { it.lastModified() }
        var bytes = 0L
        files.forEachIndexed { index, entry ->
            bytes += entry.length()
            if (entry != keep && (index >= 18 || bytes > 16L * 1024 * 1024)) entry.delete()
        }
    }
}
