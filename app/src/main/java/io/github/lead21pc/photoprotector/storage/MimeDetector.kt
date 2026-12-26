package io.github.lead21pc.photoprotector.storage

import java.util.Locale

object MimeDetector {

    fun detect(headerBytes: ByteArray, length: Int, fallbackMime: String? = null): String {
        val len = length.coerceAtMost(headerBytes.size)
        if (len >= 3 &&
            headerBytes[0] == 0xFF.toByte() &&
            headerBytes[1] == 0xD8.toByte() &&
            headerBytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (len >= 8 &&
            headerBytes[0] == 0x89.toByte() &&
            headerBytes[1] == 0x50.toByte() &&
            headerBytes[2] == 0x4E.toByte() &&
            headerBytes[3] == 0x47.toByte() &&
            headerBytes[4] == 0x0D.toByte() &&
            headerBytes[5] == 0x0A.toByte() &&
            headerBytes[6] == 0x1A.toByte() &&
            headerBytes[7] == 0x0A.toByte()
        ) {
            return "image/png"
        }
        if (len >= 12 &&
            headerBytes[0] == 'R'.code.toByte() &&
            headerBytes[1] == 'I'.code.toByte() &&
            headerBytes[2] == 'F'.code.toByte() &&
            headerBytes[3] == 'F'.code.toByte() &&
            headerBytes[8] == 'W'.code.toByte() &&
            headerBytes[9] == 'E'.code.toByte() &&
            headerBytes[10] == 'B'.code.toByte() &&
            headerBytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        if (len >= 6 &&
            headerBytes[0] == 'G'.code.toByte() &&
            headerBytes[1] == 'I'.code.toByte() &&
            headerBytes[2] == 'F'.code.toByte() &&
            headerBytes[3] == '8'.code.toByte() &&
            (headerBytes[4] == '7'.code.toByte() || headerBytes[4] == '9'.code.toByte()) &&
            headerBytes[5] == 'a'.code.toByte()
        ) {
            return "image/gif"
        }
        if (len >= 2 &&
            headerBytes[0] == 'B'.code.toByte() &&
            headerBytes[1] == 'M'.code.toByte()
        ) {
            return "image/bmp"
        }
        if (len >= 12 &&
            headerBytes[4] == 'f'.code.toByte() &&
            headerBytes[5] == 't'.code.toByte() &&
            headerBytes[6] == 'y'.code.toByte() &&
            headerBytes[7] == 'p'.code.toByte()
        ) {
            val brand = String(headerBytes, 8, 4, Charsets.US_ASCII)
            when (brand) {
                "avif", "avis" -> return "image/avif"
                "heic", "heix", "heim", "heis" -> return "image/heic"
                "mif1", "msf1", "hevc", "hevx" -> return "image/heif"
            }
        }
        val normalizedFallback = fallbackMime
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
        if (normalizedFallback != null && IMAGE_MIME_REGEX.matches(normalizedFallback)) {
            return normalizedFallback
        }
        return "image/jpeg"
    }

    fun extensionForMime(mimeType: String): String? = when (mimeType.lowercase(Locale.ROOT)) {
        "image/jpeg", "image/jpg" -> ".jpg"
        "image/png" -> ".png"
        "image/webp" -> ".webp"
        "image/gif" -> ".gif"
        "image/heic" -> ".heic"
        "image/heif" -> ".heif"
        "image/avif" -> ".avif"
        "image/bmp", "image/x-ms-bmp" -> ".bmp"
        "image/tiff" -> ".tif"
        "image/x-adobe-dng" -> ".dng"
        "image/svg+xml" -> ".svg"
        else -> null
    }

    fun ensureFileNameWithExtension(rawDisplayName: String, mimeType: String): String {
        val sanitized = rawDisplayName
            .filterNot { it.isISOControl() || it == '/' || it == '\\' }
            .trim()
            .take(120)
            .ifBlank { "photo" }
        val expectedExt = extensionForMime(mimeType)
        val dot = sanitized.lastIndexOf('.')
        if (dot > 0 && dot < sanitized.length - 1) {
            val currentExt = sanitized.substring(dot).lowercase(Locale.ROOT)
            if (currentExt in KNOWN_IMAGE_EXTENSIONS) {
                return sanitized
            }
            // Types without a known extension (camera RAW variants) keep the one they came with.
            if (expectedExt == null) return sanitized
        }
        return sanitized + (expectedExt ?: ".jpg")
    }

    private val IMAGE_MIME_REGEX = Regex("^image/[a-z0-9.+\\-]+$")
    private val KNOWN_IMAGE_EXTENSIONS = setOf(
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".avif", ".bmp",
        ".tif", ".tiff", ".dng", ".svg"
    )
}
