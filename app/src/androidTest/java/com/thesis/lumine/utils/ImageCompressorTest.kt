package com.thesis.lumine.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class ImageCompressorTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val maxUpload = 960 * 1024

    @Test
    fun noiseThatNeedsSeveralTriesStillFits() {
        val bitmap = noise(1280, 1280)
        val firstTry = jpegSize(bitmap, 85)
        assertTrue("first try is only $firstTry bytes", firstTry > maxUpload)

        val source = save(bitmap, Bitmap.CompressFormat.PNG, 100, "noise.png")
        val upload = uploadOf(prepareProfilePhoto(source))
        assertTrue("upload is ${upload.size} bytes", upload.size <= maxUpload)
        assertTrue(longestSide(upload) in 800..1280)
    }

    @Test
    fun aNearlyTenMegabytePhotoUploadsUnderOneMegabyte() {
        val source = noisyJpegUnder(10L * 1024 * 1024)
        assertTrue("source is only ${source.length()} bytes", source.length() > 7L * 1024 * 1024)

        val upload = uploadOf(prepareProfilePhoto(source))
        assertTrue("upload is ${upload.size} bytes", upload.size <= maxUpload)
        assertTrue(longestSide(upload) in 800..1280)
    }

    @Test
    fun anOrdinaryPhotoKeepsFullSize() {
        val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
        val row = IntArray(4000)
        for (y in 0 until 3000) {
            for (x in 0 until 4000) {
                row[x] = (0xFF shl 24) or ((x * 255 / 4000) shl 16) or ((y * 255 / 3000) shl 8) or 128
            }
            bitmap.setPixels(row, 0, 4000, 0, y, 4000, 1)
        }
        val source = save(bitmap, Bitmap.CompressFormat.JPEG, 95, "gradient.jpg")

        val upload = uploadOf(prepareProfilePhoto(source))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(upload, 0, upload.size, bounds)
        assertEquals(1280, bounds.outWidth)
        assertEquals(960, bounds.outHeight)
    }

    @Test
    fun aProfilePhotoOverTenMegabytesIsTurnedAway() {
        val file = File(context.cacheDir, "eleven-mb.jpg")
        file.writeBytes(ByteArray(11 * 1024 * 1024))
        assertEquals(ImageCompressor.Result.TooLarge, prepareProfilePhoto(file))
    }

    private fun prepareProfilePhoto(file: File) =
        ImageCompressor.prepare(context, Uri.fromFile(file), "avatar", ImageCompressor.MAX_PROFILE_PHOTO_MB)

    private fun uploadOf(result: ImageCompressor.Result): ByteArray {
        assertTrue("expected a ready upload, got $result", result is ImageCompressor.Result.Ready)
        val buffer = Buffer()
        (result as ImageCompressor.Result.Ready).part.body.writeTo(buffer)
        return buffer.readByteArray()
    }

    private fun longestSide(jpeg: ByteArray): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        return maxOf(bounds.outWidth, bounds.outHeight)
    }

    /** Random pixels, the hardest thing to compress. Seeded, so every run is the same. */
    private fun noise(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val random = Random(7)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in 0 until width) row[x] = (0xFF shl 24) or random.nextInt(0x1000000)
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return bitmap
    }

    /** A noisy photo just under [maxBytes], found by shrinking until it fits. */
    private fun noisyJpegUnder(maxBytes: Long): File {
        var width = 4000
        while (true) {
            val file = save(noise(width, width * 3 / 4), Bitmap.CompressFormat.JPEG, 92, "noise.jpg")
            if (file.length() <= maxBytes) return file
            width = width * 19 / 20
        }
    }

    private fun save(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int, name: String): File {
        val file = File(context.cacheDir, name)
        FileOutputStream(file).use { bitmap.compress(format, quality, it) }
        bitmap.recycle()
        return file
    }

    private fun jpegSize(bitmap: Bitmap, quality: Int): Int {
        val buffer = Buffer()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer.outputStream())
        return buffer.size.toInt()
    }
}
