package com.songguomusic.app.util

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.graphics.drawable.toBitmap
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class CoverSaveCategory(
    val folderName: String,
    val displayLabel: String,
) {
    PLAYLIST("歌单封面", "歌单"),
    ALBUM("专辑封面", "专辑"),
}

internal data class CoverSaveResult(
    val displayFolder: String,
    val fileName: String,
)

/**
 * Fetch the full-resolution original artwork for [uri] and persist it into the app's dedicated
 * cover directory (`Pictures/HuiyeMusic/歌单封面` or `Pictures/HuiyeMusic/专辑封面` on API 29+, or the
 * app-scoped external Pictures directory on API 26–28) without requiring legacy storage permissions.
 */
internal suspend fun saveCoverImageToAppFolder(
    context: Context,
    uri: Uri,
    title: String,
    category: CoverSaveCategory,
): Result<CoverSaveResult> = withContext(Dispatchers.IO) {
    runCatching {
        val appContext = context.applicationContext
        val originalUri = resolveOriginalCoverUri(uri)
        val bitmap: Bitmap = decodeOriginalCoverBitmap(appContext, originalUri)
            ?: (if (originalUri != uri) decodeOriginalCoverBitmap(appContext, uri) else null)
            ?: throw IOException("无法获取高清封面图片")

        val safeTitle = sanitizeCoverFileName(title, category.displayLabel)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "${safeTitle}_${stamp}.jpg"
        val relativeFolder = "HuiyeMusic/${category.folderName}"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaMediaStore(appContext, bitmap, fileName, "${Environment.DIRECTORY_PICTURES}/$relativeFolder")
        } else {
            saveToAppExternalDir(appContext, bitmap, fileName, relativeFolder)
        }
        CoverSaveResult(displayFolder = relativeFolder, fileName = fileName)
    }
}

private fun resolveOriginalCoverUri(uri: Uri): Uri {
    val raw = uri.toString()
    if (uri.scheme != "http" && uri.scheme != "https") return uri
    val original = artworkRequestPlan(raw, 2048).original
    return if (original.isNotBlank() && original != raw) Uri.parse(original) else uri
}

private suspend fun decodeOriginalCoverBitmap(context: Context, uri: Uri): Bitmap? {
    val request = ImageRequest.Builder(context)
        .data(ArtworkRequest(uri))
        .size(Size.ORIGINAL)
        .allowHardware(false)
        .crossfade(false)
        .build()
    val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
    val drawable = result.image.asDrawable(context.resources)
    val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: runCatching { drawable.toBitmap() }.getOrNull()
    return bitmap?.takeUnless { it.isRecycled || it.width <= 0 || it.height <= 0 }
}

private fun sanitizeCoverFileName(raw: String, fallback: String): String {
    val cleaned = raw.trim()
        .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
        .replace(Regex("""_+"""), "_")
        .trim('_', '.', ' ')
        .take(40)
    return cleaned.ifBlank { fallback }
}

private fun saveViaMediaStore(
    context: Context,
    bitmap: Bitmap,
    fileName: String,
    relativePath: String,
) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("无法创建封面文件")
    try {
        resolver.openOutputStream(itemUri)?.use { stream ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 96, stream)) {
                throw IOException("封面编码失败")
            }
            stream.flush()
        } ?: throw IOException("无法写入封面文件")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(itemUri, done, null, null)
        }
    } catch (error: Throwable) {
        runCatching { resolver.delete(itemUri, null, null) }
        throw error
    }
}

private fun saveToAppExternalDir(
    context: Context,
    bitmap: Bitmap,
    fileName: String,
    relativeFolder: String,
) {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        ?: File(context.filesDir, "Pictures")
    val targetDir = File(base, relativeFolder).apply { mkdirs() }
    val targetFile = File(targetDir, fileName)
    FileOutputStream(targetFile).use { stream ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 96, stream)) {
            throw IOException("封面编码失败")
        }
        stream.flush()
    }
}
