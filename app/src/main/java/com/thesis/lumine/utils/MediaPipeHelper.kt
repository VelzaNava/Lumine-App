package com.thesis.lumine.utils

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapExtractor
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.Locale

/**
 * Finds the face or hand in each camera frame. It runs on the GPU where that works and falls back
 * to the CPU. A GPU driver can crash the whole app, so "trying the GPU" is saved before each try:
 * if the app dies in the middle, the next start finds the note and stays on the CPU for good.
 */
class MediaPipeHelper(context: Context) {

    private val applicationContext = context.applicationContext
    private val prefs = applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()

    @Volatile
    private var faceLandmarker: FaceLandmarker? = null

    @Volatile
    private var handLandmarker: HandLandmarker? = null

    @Volatile
    private var faceOnGpu = false

    @Volatile
    private var handOnGpu = false

    @Volatile
    private var faceGpuFailed = false

    @Volatile
    private var handGpuFailed = false

    @Volatile
    private var closed = false

    var onFaceDetected: ((FaceLandmarkerResult) -> Unit)? = null

    /** The frame comes along so the ring can be fitted to the finger's real edges. */
    var onHandDetected: ((HandLandmarkerResult, Bitmap?) -> Unit)? = null

    val usingGpu: Boolean
        get() = (faceLandmarker == null || faceOnGpu) && (handLandmarker == null || handOnGpu)

    /** Loads the models ahead of the first frame. */
    fun warmUp(face: Boolean, hand: Boolean) {
        if (closed) return
        synchronized(lock) {
            if (face && faceLandmarker == null) createFace()
            if (hand && handLandmarker == null) createHand()
        }
    }

    fun detectFace(image: MPImage, timestampMs: Long) {
        if (closed) return
        if (faceGpuFailed && faceOnGpu) recreateFaceOnCpu()
        val landmarker = faceLandmarker ?: synchronized(lock) { faceLandmarker ?: createFace() } ?: return
        landmarker.detectAsync(image, timestampMs)
    }

    fun detectHand(image: MPImage, timestampMs: Long) {
        if (closed) return
        if (handGpuFailed && handOnGpu) recreateHandOnCpu()
        val landmarker = handLandmarker ?: synchronized(lock) { handLandmarker ?: createHand() } ?: return
        landmarker.detectAsync(image, timestampMs)
    }

    fun close() {
        synchronized(lock) {
            // Leaving the screen normally is not a crash.
            prefs.edit().putBoolean(KEY_GPU_PENDING, false).apply()
            closed = true
            faceLandmarker?.close()
            handLandmarker?.close()
            faceLandmarker = null
            handLandmarker = null
        }
    }

    private fun createFace(): FaceLandmarker? {
        if (closed) return null
        val tryGpu = gpuAllowed
        val created = (if (tryGpu) buildFace(gpu = true) else null) ?: buildFace(gpu = false)
        faceOnGpu = tryGpu && created != null && lastBuildUsedGpu
        faceLandmarker = created
        return created
    }

    private fun createHand(): HandLandmarker? {
        if (closed) return null
        val tryGpu = gpuAllowed
        val created = (if (tryGpu) buildHand(gpu = true) else null) ?: buildHand(gpu = false)
        handOnGpu = tryGpu && created != null && lastBuildUsedGpu
        handLandmarker = created
        return created
    }

    private fun recreateFaceOnCpu() {
        synchronized(lock) {
            if (closed || !faceOnGpu) return@synchronized
            Log.w(TAG, "Face tracking failed on the GPU, switching to the CPU")
            faceLandmarker?.close()
            faceLandmarker = buildFace(gpu = false)
            faceOnGpu = false
        }
    }

    private fun recreateHandOnCpu() {
        synchronized(lock) {
            if (closed || !handOnGpu) return@synchronized
            Log.w(TAG, "Hand tracking failed on the GPU, switching to the CPU")
            handLandmarker?.close()
            handLandmarker = buildHand(gpu = false)
            handOnGpu = false
        }
    }

    private var lastBuildUsedGpu = false

    private fun buildFace(gpu: Boolean): FaceLandmarker? = build(gpu, "Face") {
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(baseOptions("face_landmarker.task", gpu))
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setResultListener { result, _ ->
                if (gpu) markGpuWorking()
                countResult()
                onFaceDetected?.invoke(result)
            }
            .setErrorListener { error ->
                Log.e(TAG, "Face tracking failed", error)
                if (gpu) faceGpuFailed = true
            }
            .setNumFaces(1)
            // 0.5 rather than 0.3: lower values found "faces" in clothing and wallpaper
            // patterns, which kept the necklace and earrings on screen.
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        FaceLandmarker.createFromOptions(applicationContext, options)
    }

    private fun buildHand(gpu: Boolean): HandLandmarker? = build(gpu, "Hand") {
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions("hand_landmarker.task", gpu))
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setResultListener { result, image ->
                if (gpu) markGpuWorking()
                countResult()
                val frame = try {
                    BitmapExtractor.extract(image)
                } catch (e: Exception) {
                    null
                }
                onHandDetected?.invoke(result, frame)
            }
            .setErrorListener { error ->
                Log.e(TAG, "Hand tracking failed", error)
                if (gpu) handGpuFailed = true
            }
            // One hand only: try-on uses a single hand, and tracking two doubles the CPU cost.
            .setNumHands(1)
            // 0.5 for the same reason: at 0.3 the ring and bracelet stayed on screen after
            // the hand left the frame.
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        HandLandmarker.createFromOptions(applicationContext, options)
    }

    private inline fun <T> build(gpu: Boolean, what: String, create: () -> T): T? {
        // commit, not apply: the note has to be on disk before the driver gets a chance to crash.
        if (gpu) prefs.edit().putBoolean(KEY_GPU_PENDING, true).commit()
        return try {
            create().also {
                lastBuildUsedGpu = gpu
                Log.i(TAG, "$what tracking runs on the ${if (gpu) "GPU" else "CPU"}")
            }
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Couldn't load the ${what.lowercase()} tracking model on the ${if (gpu) "GPU" else "CPU"}",
                e
            )
            if (gpu) prefs.edit().putBoolean(KEY_GPU_PENDING, false).commit()
            null
        } catch (e: LinkageError) {
            Log.w(TAG, "Tracking isn't available on this device", e)
            if (gpu) prefs.edit().putBoolean(KEY_GPU_PENDING, false).commit()
            null
        }
    }

    private fun baseOptions(model: String, gpu: Boolean): BaseOptions =
        BaseOptions.builder()
            .setModelAssetPath(model)
            .setDelegate(if (gpu) Delegate.GPU else Delegate.CPU)
            .build()

    private val gpuAllowed: Boolean = when {
        prefs.getBoolean(KEY_GPU_DISABLED, false) -> false
        prefs.getBoolean(KEY_GPU_PENDING, false) -> {
            Log.w(TAG, "The GPU didn't work last time, using the CPU from now on")
            prefs.edit()
                .putBoolean(KEY_GPU_DISABLED, true)
                .putBoolean(KEY_GPU_PENDING, false)
                .apply()
            false
        }
        else -> true
    }

    private var resultCount = 0
    private var rateWindowStart = 0L

    /** Logs the tracking speed every two seconds. */
    private fun countResult() {
        val now = SystemClock.elapsedRealtime()
        if (rateWindowStart == 0L) rateWindowStart = now
        resultCount++
        if (now - rateWindowStart >= 2000) {
            val perSecond = resultCount * 1000f / (now - rateWindowStart)
            Log.i(
                TAG,
                String.format(
                    Locale.US, "Tracking: %.1f updates/s on the %s", perSecond, if (usingGpu) "GPU" else "CPU"
                )
            )
            resultCount = 0
            rateWindowStart = now
        }
    }

    @Volatile
    private var gpuConfirmed = false

    /** A result came back, so the GPU didn't crash. */
    private fun markGpuWorking() {
        if (gpuConfirmed) return
        gpuConfirmed = true
        prefs.edit().putBoolean(KEY_GPU_PENDING, false).apply()
    }

    private companion object {
        const val TAG = "MediaPipeHelper"
        const val PREFS = "lumine_tracking"
        const val KEY_GPU_PENDING = "gpu_pending"
        const val KEY_GPU_DISABLED = "gpu_disabled"
    }
}
