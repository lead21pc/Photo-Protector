package io.github.lead21pc.photoprotector.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.lead21pc.photoprotector.storage.VaultStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ThumbnailLoader(
    private val vaultStorage: VaultStorage,
    maxEntries: Int = 48
) {
    private val cache = LruCache<String, ImageBitmap>(maxEntries)

    suspend fun load(vaultFileName: String, targetSizePx: Int = 160): ImageBitmap? {
        cache.get(vaultFileName)?.let { return it }
        return withContext(Dispatchers.IO) {
            val file = vaultStorage.resolveVaultFile(vaultFileName) ?: return@withContext null
            if (!file.isFile) return@withContext null

            val bitmap = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

                val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetSizePx)
                val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeFile(file.absolutePath, decodeOptions)?.asImageBitmap()
            }.getOrNull() ?: return@withContext null

            cache.put(vaultFileName, bitmap)
            bitmap
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqSize: Int): Int {
        var inSampleSize = 1
        if (height > reqSize || width > reqSize) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqSize && (halfWidth / inSampleSize) >= reqSize) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }
}
