package io.github.lead21pc.photoprotector.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThumbnailLoaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** EXIF APP1 segment holding only the orientation tag; 6 means "rotate 90 degrees clockwise". */
    private fun withExifOrientation(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = byteArrayOf(0x4D, 0x4D, 0, 0x2A, 0, 0, 0, 8) +
            byteArrayOf(0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0, 0, 0, 0, 0)
        val body = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, (body.size + 2).toByte()) + body
        return jpeg.copyOfRange(0, 2) + app1 + jpeg.copyOfRange(2, jpeg.size)
    }

    /** Left half red, right half blue. */
    private fun jpeg(width: Int, height: Int): ByteArray {
        val pixels = IntArray(width * height) { if (it % width < width / 2) Color.RED else Color.BLUE }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private suspend fun load(bytes: ByteArray): Bitmap {
        val dir = tempFolder.newFolder()
        val storage = VaultStorage(dir) { }
        val name = storage.vaultFileNameFor(UUID.randomUUID())
        File(dir, name).writeBytes(bytes)
        return ThumbnailLoader(storage).load(name, targetSizePx = 100)!!.asAndroidBitmap()
            .copy(Bitmap.Config.ARGB_8888, false)
    }

    @Test
    fun exifOrientationIsApplied() = runTest {
        val thumbnail = load(withExifOrientation(jpeg(400, 400), orientation = 6))

        val top = thumbnail.getPixel(50, 10)
        val bottom = thumbnail.getPixel(50, 90)
        assertTrue("Left (red) half must end up on top", Color.red(top) > 200 && Color.blue(top) < 60)
        assertTrue("Right (blue) half must end up at the bottom", Color.blue(bottom) > 200 && Color.red(bottom) < 60)
    }

    @Test
    fun panoramaThumbnailIsCroppedToBoundedSize() = runTest {
        val thumbnail = load(jpeg(3000, 200))
        assertEquals(100, thumbnail.width)
        assertEquals(100, thumbnail.height)
    }

    @Test
    fun smallImageIsNotUpscaled() = runTest {
        val thumbnail = load(jpeg(40, 30))
        assertEquals(40, thumbnail.width)
        assertEquals(30, thumbnail.height)
    }
}
