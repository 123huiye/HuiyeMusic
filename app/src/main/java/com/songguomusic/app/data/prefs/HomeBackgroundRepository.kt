package com.songguomusic.app.data.prefs

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.ExifOrientationStrategy
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import coil3.request.allowHardware
import coil3.asDrawable

data class BackgroundImageDraft(
    val sourceName: String,
    val bitmap: Bitmap,
    val temporarySource: Boolean,
    val initialCrop: BackgroundCropRect? = null,
)

/** Confirmed images keep a private normalized source; picker grants are never retained. */
@Singleton
class HomeBackgroundRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    private val directory = File(context.filesDir, "home-background")
    private val lock = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ownedName = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png")

    val image: Flow<Uri?> = settings.homeBackgroundImageName.map { name ->
        ownedFile(name)?.takeIf { it.isFile && it.length() > 0L }?.let(Uri::fromFile)
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Preparing a photo never changes the displayed image or the persisted selection. */
    suspend fun prepareImage(uri: Uri): BackgroundImageDraft = lock.withLock {
        withContext(Dispatchers.IO) {
            check(directory.isDirectory || directory.mkdirs()) { "无法保存图片，请检查剩余存储空间" }
            val id = UUID.randomUUID().toString()
            val input = File(directory, "$id.source")
            val sourceFile = File(directory, "$id.png")
            var prepared = false
            try {
                val mime = context.contentResolver.getType(uri)
                require(mime == null || mime.startsWith("image/")) { "请选择图片文件" }
                context.contentResolver.openInputStream(uri)?.use { source ->
                    input.outputStream().use { target ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            bytes += count
                            require(bytes <= MAX_INPUT_BYTES) { "请选择小于25MB的图片" }
                            target.write(buffer, 0, count)
                        }
                        require(bytes > 0L) { "这张图片无法读取，请换一张重试" }
                    }
                } ?: error("这张图片无法读取，请换一张重试")
                val bitmap = decode(input)
                currentCoroutineContext().ensureActive()
                prepared = true
                // The editor draws this decoded bitmap, not the normalized source file.
                // Reserve its owned name now; PNG encoding belongs to explicit confirmation.
                BackgroundImageDraft(sourceFile.name, bitmap, temporarySource = true)
            } finally {
                input.delete()
                if (!prepared) sourceFile.delete()
            }
        }
    }

    /** Re-edit the normalized source, including images saved before crop support. */
    suspend fun prepareCurrent(): BackgroundImageDraft = lock.withLock {
        withContext(Dispatchers.IO) {
            val saved = settings.homeBackgroundSelection.first()
            val original = ownedFile(saved.sourceName)?.takeIf(File::isFile)
            val file = original ?: ownedFile(saved.imageName)?.takeIf(File::isFile)
                ?: error("当前图片无法读取，请重新选择")
            BackgroundImageDraft(file.name, decode(file), temporarySource = false,
                initialCrop = saved.crop.takeIf { original != null })
        }
    }

    suspend fun saveCrop(draft: BackgroundImageDraft, crop: BackgroundCropRect) = lock.withLock {
        withContext(Dispatchers.IO) {
            require(crop.valid()) { "裁剪范围无效，请重新调整" }
            val sourceFile = ownedFile(draft.sourceName)
                ?: error("原图无法读取，请重新选择")
            val sourceExists = sourceFile.isFile && sourceFile.length() > 0L
            check(sourceExists || draft.temporarySource) { "原图无法读取，请重新选择" }
            val bitmap = draft.bitmap
            val left = floor(crop.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
            val top = floor(crop.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
            val right = ceil(crop.right * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
            val bottom = ceil(crop.bottom * bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
            var rendered: Bitmap? = null
            val output = File(directory, "${UUID.randomUUID()}.png")
            val pendingSource = if (sourceExists) null else File(directory, "${sourceFile.name}.pending")
            var createdSource = false
            var committed = false
            try {
                // New drafts stay in memory while editing. Stage their full-quality source
                // only on confirmation, before publishing either filename to settings.
                pendingSource?.let { pending ->
                    write(bitmap, pending)
                    currentCoroutineContext().ensureActive()
                    check(pending.renameTo(sourceFile)) { "图片保存失败，请重试" }
                    createdSource = true
                }
                rendered = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
                write(rendered, output)
                val previous = settings.homeBackgroundSelection.first()
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    settings.setHomeBackgroundSelection(output.name, draft.sourceName, crop)
                    committed = true
                    deletePrevious(previous, setOf(output.name, draft.sourceName))
                }
            } finally {
                pendingSource?.delete()
                if (!committed) {
                    output.delete()
                    if (createdSource) sourceFile.delete()
                }
                if (rendered !== bitmap) rendered?.recycle()
            }
        }
    }

    /** Cleanup survives closing Settings, and never deletes a committed source. */
    fun discardDraft(draft: BackgroundImageDraft) {
        if (!draft.temporarySource) return
        cleanupScope.launch {
            lock.withLock {
                val saved = settings.homeBackgroundSelection.first()
                if (draft.sourceName != saved.sourceName && draft.sourceName != saved.imageName) {
                    ownedFile(draft.sourceName)?.delete()
                }
            }
        }
    }

    suspend fun restoreDefault() = lock.withLock {
        withContext(Dispatchers.IO) {
            val previous = settings.homeBackgroundSelection.first()
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                settings.setHomeBackgroundSelection(null, null, null)
                deletePrevious(previous, emptySet())
            }
        }
    }

    private fun deletePrevious(previous: BackgroundImageSelection, keep: Set<String>) {
        listOfNotNull(previous.imageName, previous.sourceName).distinct()
            .filterNot(keep::contains).forEach { ownedFile(it)?.delete() }
    }

    private suspend fun decode(file: File): Bitmap {
        val result = context.imageLoader.execute(
            ImageRequest.Builder(context).data(file).size(MAX_SIDE)
                .scale(Scale.FIT).precision(Precision.EXACT).allowHardware(false)
                .decoderFactory(BitmapFactoryDecoder.Factory(exifOrientationStrategy = ExifOrientationStrategy.RESPECT_ALL))
                .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build(),
        ) as? SuccessResult ?: error("这张图片无法读取，请换一张重试")
        return result.image.asDrawable(context.resources).toBitmap().also { bitmap ->
            require(bitmap.width > 0 && bitmap.height > 0 && bitmap.width <= MAX_SIDE && bitmap.height <= MAX_SIDE) {
                "这张图片无法读取，请换一张重试"
            }
            // Called on the preparation worker, before the first full-screen Canvas draw.
            bitmap.prepareToDraw()
        }
    }

    private fun write(bitmap: Bitmap, file: File) {
        file.outputStream().use { stream ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "图片保存失败，请重试" }
        }
    }

    private fun ownedFile(name: String?): File? = name?.takeIf(ownedName::matches)?.let { File(directory, it) }

    private companion object {
        const val MAX_SIDE = 2048
        const val MAX_INPUT_BYTES = 25L * 1024 * 1024
    }
}
