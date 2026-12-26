package io.github.lead21pc.photoprotector.worker

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.SyncFailedException
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Writes [source] to [destination], then reads the destination back and returns the SHA-256 of what is
 * really stored there. Returns null if the destination cannot be reopened. The caller compares the hash.
 */
internal suspend fun ContentResolver.copyAndHashDestination(source: File, destination: Uri): String? {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    currentCoroutineContext().ensureActive()
    openOutputStream(destination)?.use { output ->
        source.inputStream().use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                output.write(buffer, 0, count)
            }
        }
        output.flush()
        try {
            // Matters for removable storage, which may be unplugged right after success is reported.
            (output as? FileOutputStream)?.fd?.sync()
        } catch (_: SyncFailedException) {
            // Some providers hand out a pipe, which cannot be synced.
        }
    } ?: throw IOException("Failed to open destination for writing")

    currentCoroutineContext().ensureActive()
    return openInputStream(destination)?.use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}
