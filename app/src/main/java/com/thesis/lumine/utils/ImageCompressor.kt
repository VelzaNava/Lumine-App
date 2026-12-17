package com.thesis.lumine.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Prepares a gallery photo for upload: applies its EXIF rotation, scales it down and
 * re-encodes it as JPEG, trying smaller sizes and lower quality until it fits
 * [MAX_UPLOAD_BYTES].
 */
object ImageCompressor {

    const val MAX_PRODUCT_PHOTO_MB = 100
    const val MAX_PROFILE_PHOTO_MB = 10

    /** Longest side to try, biggest first, then how hard to compress. */
    private val DIMENSIONS = intArrayOf(1280, 1024, 800)
    private val JPEG_QUALITIES = intArrayOf(85, 75, 65, 50)

    /** Largest file to send after compression. */
    private const val MAX_UPLOAD_BYTES = 960 * 1024

    const val UNREADABLE_MESSAGE = "That photo couldn't be read. Please choose another one."

    fun tooLargeMessage(maxMb: Int) = "That photo is over $maxMb MB. Please choose a smaller one."

    sealed interface Result {
        class Ready(val part: MultipartBody.Part) : Result
        object TooLarge : Result
        object Unreadable : Result
    }

    /**
     * Builds the multipart "file" part for an upload. Blocking: call it from a
     * background dispatcher.
     */
    fun prepare(context: Context, uri: Uri, fileName: String, maxSourceMb: Int): Result {
        val size = sourceSize(context, uri)
        if (size != null && size > maxSourceMb * 1024L * 1024) return Result.TooLarge

        val jpeg = try {
            toJpeg(context, uri)
        } catch (e: IOException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
        if (jpeg != null) {
            return Result.Ready(
                MultipartBody.Part.createFormData(
                    "file", "$fileName.jpg", jpeg.toRequestBody("image/jpeg".toMediaType())
                )
            )
        }

        // Undecodable here (e.g. HEIC on Android 8): send the original if it's small enough and
        // let the server validate it.
        if (size == null || size > MAX_UPLOAD_BYTES) return Result.Unreadable
        val original = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: IOException) {
            null
        } ?: return Result.Unreadable
        val type = context.contentResolver.getType(uri) ?: "application/octet-stream"
        return Result.Ready(
            MultipartBody.Part.createFormData(
                "file", fileName, original.toRequestBody(type.toMediaType())
            )
        )
    }

    /** The photo's size in bytes, or null when the app it comes from doesn't say. */
    private fun sourceSize(context: Context, uri: Uri): Long? {
        val resolver = context.contentResolver
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.length >= 0) return descriptor.length
            }
        } catch (e: Exception) {
            // Ask for the size instead.
        }
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (column >= 0 && cursor.moveToFirst() && !cursor.isNull(column)) cursor.getLong(column) else null
            }
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun toJpeg(context: Context, uri: Uri): ByteArray? {
        val resolver = context.contentResolver

        // Read the size first, so a huge photo is never fully loaded.
        // decodeStream returns null here even when it works, so check the bounds, not its result.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // Decode at the coarsest power-of-two step that still keeps enough detail.
        val largest = DIMENSIONS.first()
        var sampleSize = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= largest) sampleSize *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sampleSize })
        } ?: return null

        val scaled = scaleDown(decoded, largest)
        if (scaled !== decoded) decoded.recycle()
        val upright = rotateUpright(context, uri, scaled)
        if (upright !== scaled) scaled.recycle()

        try {
            val output = ByteArrayOutputStream()
            for (dimension in DIMENSIONS) {
                val sized = scaleDown(upright, dimension)
                try {
                    for (quality in JPEG_QUALITIES) {
                        output.reset()
                        sized.compress(Bitmap.CompressFormat.JPEG, quality, output)
                        if (output.size() <= MAX_UPLOAD_BYTES) return output.toByteArray()
                    }
                } finally {
                    if (sized !== upright) sized.recycle()
                }
            }
            return null
        } finally {
            upright.recycle()
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxDimension: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDimension) return bitmap
        val ratio = maxDimension.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).roundToInt(),
            (bitmap.height * ratio).roundToInt(),
            true
        )
    }

    /** Phone cameras store portrait photos sideways plus an EXIF rotation flag. */
    private fun rotateUpright(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = try {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (e: IOException) {
            null
        }
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
