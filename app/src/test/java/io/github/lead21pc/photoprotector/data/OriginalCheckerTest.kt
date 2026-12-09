package io.github.lead21pc.photoprotector.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OriginalCheckerTest {

    private lateinit var checker: OriginalChecker

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        checker = OriginalChecker(context)
        FakeOriginalProvider.register()
        FakeOriginalProvider.releaseHangLatch = CountDownLatch(1)
    }

    @Test
    fun readableContentUriReturnsAvailable() = runTest {
        val status = checker.check("content://${FakeOriginalProvider.AUTHORITY}/ok")
        assertEquals(OriginalChecker.OriginalStatus.AVAILABLE, status)
    }

    @Test
    fun emptyLoadingErrorRevokedOrInvalidUriAllReturnInaccessible() = runTest {
        val cases = listOf(
            "",
            "file:///sdcard/photo.jpg",
            "content:///missing_authority",
            "content://${FakeOriginalProvider.AUTHORITY}/empty_cursor",
            "content://${FakeOriginalProvider.AUTHORITY}/loading",
            "content://${FakeOriginalProvider.AUTHORITY}/error_extra",
            "content://${FakeOriginalProvider.AUTHORITY}/security",
            "content://${FakeOriginalProvider.AUTHORITY}/missing_stream"
        )
        for (uri in cases) {
            assertEquals("Expected INACCESSIBLE for $uri", OriginalChecker.OriginalStatus.INACCESSIBLE, checker.check(uri))
        }
    }

    @Test
    fun hangingProviderRespectsTimeoutAndReturnsInaccessibleWithoutBlockingCaller() = runTest {
        val startMs = System.currentTimeMillis()
        val status = checker.check(
            originalUri = "content://${FakeOriginalProvider.AUTHORITY}/hang",
            timeoutMs = 150L
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        FakeOriginalProvider.releaseHangLatch.countDown()
        assertEquals(OriginalChecker.OriginalStatus.INACCESSIBLE, status)
        assertTrue("Expected fast timeout under 1500ms, took ${elapsedMs}ms", elapsedMs < 1_500L)
    }

    class FakeOriginalProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            return when (uri.lastPathSegment) {
                "security" -> throw SecurityException("Permission revoked")
                "hang" -> {
                    try {
                        releaseHangLatch.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                    }
                    MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                }
                "empty_cursor" -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                "loading" -> object : MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)) {
                    override fun getExtras(): Bundle = Bundle().apply {
                        putBoolean(DocumentsContract.EXTRA_LOADING, true)
                    }
                }.apply { addRow(arrayOf("photo.jpg")) }
                "error_extra" -> object : MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)) {
                    override fun getExtras(): Bundle = Bundle().apply {
                        putString(DocumentsContract.EXTRA_ERROR, "Remote offline")
                    }
                }.apply { addRow(arrayOf("photo.jpg")) }
                else -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                    addRow(arrayOf("photo.jpg"))
                }
            }
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (uri.lastPathSegment == "missing_stream") {
                throw FileNotFoundException("Not readable")
            }
            val tmp = File.createTempFile("orig_ok_", ".bin").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
                deleteOnExit()
            }
            val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            return AssetFileDescriptor(pfd, 0, tmp.length())
        }

        override fun getType(uri: Uri): String = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            const val AUTHORITY = "io.github.lead21pc.photoprotector.test.original"
            @Volatile var releaseHangLatch = CountDownLatch(1)

            fun register() {
                Robolectric.buildContentProvider(FakeOriginalProvider::class.java).create(AUTHORITY)
            }
        }
    }
}
