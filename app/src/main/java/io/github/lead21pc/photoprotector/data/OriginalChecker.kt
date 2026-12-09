package io.github.lead21pc.photoprotector.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

class OriginalChecker(
    private val context: Context,
    private val ioExecutor: ExecutorService = DEFAULT_EXECUTOR
) {
    enum class OriginalStatus {
        UNCHECKED,
        AVAILABLE,
        INACCESSIBLE
    }

    /**
     * Checks whether the original [originalUri] is currently readable.
     *
     * Without library-wide permissions, SAF grants cannot reliably distinguish deletion from
     * revoked/expired permissions, so any failure, missing cursor row, provider error, or
     * timeout honestly reports [OriginalStatus.INACCESSIBLE].
     */
    suspend fun check(originalUri: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): OriginalStatus {
        if (originalUri.isBlank()) return OriginalStatus.INACCESSIBLE
        val uri = runCatching { Uri.parse(originalUri) }.getOrNull()
            ?: return OriginalStatus.INACCESSIBLE
        if (uri.scheme != "content" || uri.authority.isNullOrBlank()) {
            return OriginalStatus.INACCESSIBLE
        }

        return runInterruptible(Dispatchers.IO) {
            val future = ioExecutor.submit<OriginalStatus> { queryAndProbeRead(uri) }
            try {
                future.get(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                OriginalStatus.INACCESSIBLE
            } catch (interrupted: InterruptedException) {
                future.cancel(true)
                throw interrupted
            } catch (_: Exception) {
                future.cancel(true)
                OriginalStatus.INACCESSIBLE
            }
        }
    }

    private fun queryAndProbeRead(uri: Uri): OriginalStatus {
        return try {
            val resolver = context.contentResolver
            val present = resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                val extras = cursor.extras
                if (extras != null && (
                        extras.getBoolean(DocumentsContract.EXTRA_LOADING, false) ||
                            extras.containsKey(DocumentsContract.EXTRA_ERROR)
                        ) ||
                    cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME) < 0
                ) {
                    return OriginalStatus.INACCESSIBLE
                }
                cursor.moveToFirst()
            } ?: return OriginalStatus.INACCESSIBLE

            if (!present) return OriginalStatus.INACCESSIBLE

            resolver.openInputStream(uri)?.use { stream ->
                if (stream.read() < 0) {
                    return OriginalStatus.INACCESSIBLE
                }
            } ?: return OriginalStatus.INACCESSIBLE

            OriginalStatus.AVAILABLE
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            OriginalStatus.INACCESSIBLE
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val IO_POOL_SIZE = 4
        private val DEFAULT_EXECUTOR: ExecutorService = Executors.newFixedThreadPool(IO_POOL_SIZE) { runnable ->
            Thread(runnable, "OriginalChecker-IO").apply { isDaemon = true }
        }
    }
}
