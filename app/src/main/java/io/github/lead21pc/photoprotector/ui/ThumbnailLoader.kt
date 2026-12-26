package io.github.lead21pc.photoprotector.ui

import android.graphics.ImageDecoder
import android.graphics.Rect
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.lead21pc.photoprotector.storage.VaultStorage
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ThumbnailLoader(
    private val vaultStorage: VaultStorage,
    maxEntries: Int = 48
) {
    private val cache = LruCache<String, ImageBitmap>(maxEntries)

    /**
     * Loads a center-cropped thumbnail no larger than [targetSizePx] on either side, so memory stays
     * bounded for panoramas too. ImageDecoder applies EXIF orientation, which BitmapFactory ignores.
     */
    suspend fun load(vaultFileName: String, targetSizePx: Int = 224): ImageBitmap? {
        cache.get(vaultFileName)?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = vaultStorage.resolveVaultFile(vaultFileName) ?: return@withContext null
            if (!file.isFile) return@withContext null

            val bitmap = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    val scale = minOf(1f, targetSizePx.toFloat() / minOf(width, height))
                    val scaledWidth = (width * scale).roundToInt().coerceAtLeast(1)
                    val scaledHeight = (height * scale).roundToInt().coerceAtLeast(1)
                    val cropWidth = minOf(scaledWidth, targetSizePx)
                    val cropHeight = minOf(scaledHeight, targetSizePx)
                    val left = (scaledWidth - cropWidth) / 2
                    val top = (scaledHeight - cropHeight) / 2
                    decoder.setTargetSize(scaledWidth, scaledHeight)
                    decoder.crop = Rect(left, top, left + cropWidth, top + cropHeight)
                }.asImageBitmap()
            }.getOrNull() ?: return@withContext null

            cache.put(vaultFileName, bitmap)
            bitmap
        }
    }
}
