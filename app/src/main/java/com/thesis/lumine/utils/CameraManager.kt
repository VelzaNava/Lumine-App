package com.thesis.lumine.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Process
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private const val CAMERA_TAG = "CameraManager"

/** Tracking still reads a frame while the next one is drawn, so frames rotate through a pool. */
private const val FRAME_POOL = 4

/** Frames between checks of where the preview puts the camera picture. */
private const val VIEW_TRANSFORM_EVERY = 15

/** Frames between reflection updates for the jewelry. */
private const val ENVIRONMENT_EVERY = 6
private const val ENVIRONMENT_HEIGHT = 32

/** Runs the camera: shows the preview and hands upright frames to the tracking. */
class CameraManager(
    private val context: Context,
    private val previewView: PreviewView,
    private val lifecycleOwner: LifecycleOwner
) {
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
            } catch (e: Exception) {
                Log.w(CAMERA_TAG, "Couldn't raise the tracking thread's priority", e)
            }
            task.run()
        }, "LumineTracking")
    }

    var onFrameAvailable: ((MPImage, Long) -> Unit)? = null
    var onCameraFacingChanged: ((Boolean) -> Unit)? = null  // notifies UI when camera flips

    private var frameCount = 0
    private var cameraPixels: Bitmap? = null
    private val uprightFrames = arrayOfNulls<Bitmap>(FRAME_POOL)
    private val uprightCanvases = arrayOfNulls<Canvas>(FRAME_POOL)
    private val uprightMatrix = Matrix()

    @Volatile
    private var sensorToView: Matrix? = null
    private val frameToView = Matrix()
    private val uprightToBuffer = Matrix()
    private val bufferToSensor = Matrix()
    private val copyPaint = Paint().apply { isFilterBitmap = false }

    var useFrontCamera = true
        private set

    fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(context))
    }

    // Switch between the front and back camera, then rebind.
    fun switchCamera() {
        useFrontCamera = !useFrontCamera
        sensorToView = null
        mappingLogged = false
        onCameraFacingChanged?.invoke(useFrontCamera)
        cameraProvider?.let { bindCamera() }
    }

    private fun bindCamera() {
        val cameraProvider = cameraProvider ?: return

        val preview = Preview.Builder().build().also {
            it.setSurfaceProvider(previewView.surfaceProvider)
        }

        val imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .analysisSize(Size(480, 360))
            .build()
            .also {
                it.setAnalyzer(cameraExecutor) { imageProxy -> processFrame(imageProxy) }
            }

        val cameraSelector =
            if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA

        try {
            cameraProvider.unbindAll()
            camera = cameraProvider.bindToLifecycle(
                lifecycleOwner, cameraSelector, preview, imageAnalysis
            )
        } catch (e: Exception) {
            Log.e(CAMERA_TAG, "Couldn't start the camera", e)
        }
    }

    private fun processFrame(imageProxy: ImageProxy) {
        try {
            frameCount++
            val pixels = copyPixels(imageProxy)
            val frame = upright(pixels, imageProxy.imageInfo.rotationDegrees)
            if (pixels !== cameraPixels) pixels.recycle()

            val viewWidth = previewView.width
            val viewHeight = previewView.height
            UnityBridge.setViewMapping(frame.width, frame.height, viewWidth, viewHeight)
            if (frameCount % VIEW_TRANSFORM_EVERY == 1) refreshSensorToView()
            UnityBridge.setFrameToView(frameToViewMatrix(imageProxy))
            if (frameCount % ENVIRONMENT_EVERY == 0) sendEnvironment(frame, viewWidth, viewHeight)

            val mpImage = BitmapImageBuilder(frame).build()
            val timestamp = System.currentTimeMillis()
            onFrameAvailable?.invoke(mpImage, timestamp)
        } catch (e: Exception) {
            Log.e(CAMERA_TAG, "Couldn't convert a camera frame", e)
        } finally {
            imageProxy.close()
        }
    }

    /** The camera's pixels as a bitmap, reusing one when the rows have no padding. */
    private fun copyPixels(imageProxy: ImageProxy): Bitmap {
        val plane = imageProxy.planes[0]
        val width = imageProxy.width
        val height = imageProxy.height
        if (plane.pixelStride != 4 || plane.rowStride != width * 4) return imageProxy.toBitmap()

        var bitmap = cameraPixels
        if (bitmap == null || bitmap.width != width || bitmap.height != height) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            cameraPixels = bitmap
        }
        plane.buffer.rewind()
        bitmap.copyPixelsFromBuffer(plane.buffer)
        return bitmap
    }

    /** Rotates (and for the front camera, mirrors) each frame before it goes to MediaPipe. */
    private fun upright(pixels: Bitmap, rotationDegrees: Int): Bitmap {
        val sideways = rotationDegrees % 180 != 0
        val width = if (sideways) pixels.height else pixels.width
        val height = if (sideways) pixels.width else pixels.height

        val slot = frameCount % FRAME_POOL
        var frame = uprightFrames[slot]
        if (frame == null || frame.width != width || frame.height != height) {
            frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            uprightFrames[slot] = frame
            uprightCanvases[slot] = Canvas(frame)
        }

        uprightMatrix.reset()
        uprightMatrix.postRotate(rotationDegrees.toFloat())
        when (rotationDegrees) {
            90 -> uprightMatrix.postTranslate(pixels.height.toFloat(), 0f)
            180 -> uprightMatrix.postTranslate(pixels.width.toFloat(), pixels.height.toFloat())
            270 -> uprightMatrix.postTranslate(0f, pixels.width.toFloat())
        }
        // Front camera only: mirror to match CameraX's selfie preview.
        if (useFrontCamera) uprightMatrix.postScale(-1f, 1f, width / 2f, 0f)

        uprightCanvases[slot]!!.drawBitmap(pixels, uprightMatrix, copyPaint)
        return frame
    }

    private fun refreshSensorToView() {
        previewView.post {
            sensorToView = try {
                previewView.sensorToViewTransform?.let { Matrix(it) }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** Maps a point in the upright frame to the preview, or null while that isn't known yet. */
    private fun frameToViewMatrix(imageProxy: ImageProxy): Matrix? {
        val toView = sensorToView ?: return null
        val sensorToBuffer = imageProxy.imageInfo.sensorToBufferTransformMatrix
        if (sensorToBuffer.isIdentity) return null
        if (!sensorToBuffer.invert(bufferToSensor) || !uprightMatrix.invert(uprightToBuffer)) return null

        frameToView.set(uprightToBuffer)
        frameToView.postConcat(bufferToSensor)
        frameToView.postConcat(toView)
        logMappingOnce(imageProxy)
        return frameToView
    }

    private var mappingLogged = false

    private fun logMappingOnce(imageProxy: ImageProxy) {
        if (mappingLogged) return
        mappingLogged = true
        val frame = uprightFrames[frameCount % FRAME_POOL] ?: return
        val corners = floatArrayOf(0f, 0f, frame.width.toFloat(), frame.height.toFloat())
        frameToView.mapPoints(corners)
        Log.i(
            CAMERA_TAG,
            String.format(
                Locale.US,
                "Camera mapping: stream %dx%d (rotation %d), frame %dx%d -> preview (%.0f,%.0f)-(%.0f,%.0f), view %dx%d",
                imageProxy.width, imageProxy.height, imageProxy.imageInfo.rotationDegrees,
                frame.width, frame.height,
                corners[0], corners[1], corners[2], corners[3],
                previewView.width, previewView.height
            )
        )
    }

    /** Sends Unity a tiny copy of what the camera sees, so the metal reflects the real room. */
    private fun sendEnvironment(frame: Bitmap, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        try {
            // Only the part of the frame the preview shows.
            val scale = maxOf(viewWidth.toFloat() / frame.width, viewHeight.toFloat() / frame.height)
            val cropW = (viewWidth / scale).toInt().coerceIn(1, frame.width)
            val cropH = (viewHeight / scale).toInt().coerceIn(1, frame.height)
            val visible = Bitmap.createBitmap(
                frame, (frame.width - cropW) / 2, (frame.height - cropH) / 2, cropW, cropH
            )
            val height = ENVIRONMENT_HEIGHT
            val width = (height * viewWidth.toFloat() / viewHeight).toInt().coerceIn(8, 48)
            // Two steps down: one big step would skip pixels and flicker.
            val half = Bitmap.createScaledBitmap(visible, width * 4, height * 4, true)
            val thumb = Bitmap.createScaledBitmap(half, width, height, true)
            val pixels = IntArray(width * height)
            thumb.getPixels(pixels, 0, width, 0, 0, width, height)
            if (visible !== frame) visible.recycle()
            half.recycle()
            thumb.recycle()
            UnityBridge.sendEnvironment(pixels, width, height)
        } catch (e: Exception) {
            Log.w(CAMERA_TAG, "Couldn't sample the environment", e)
        }
    }

    fun shutdown() {
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
    }
}

// The AR placement was tuned against frames picked by this (deprecated) call; the
// newer ResolutionSelector chooses sizes differently, which would shift the jewelry.
@Suppress("DEPRECATION")
private fun ImageAnalysis.Builder.analysisSize(size: Size): ImageAnalysis.Builder =
    setTargetResolution(size)
