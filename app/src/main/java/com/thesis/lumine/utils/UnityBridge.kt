package com.thesis.lumine.utils

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.lang.reflect.Method
import java.util.Locale
import kotlin.math.hypot

/**
 * Sends MediaPipe landmarks to JewelryTracker.cs in Unity.
 *
 * UnitySendMessage is called through reflection so the app still runs when the Unity
 * library isn't in the build. Numbers use Locale.US so the decimal separator is always "."
 */
object UnityBridge {

    private const val TAG = "UnityBridge"
    private const val GAME_OBJECT = "JewelryTracker"   // GameObject name in the Unity scene

    // must match the public methods in JewelryTracker.cs
    private const val METHOD_SET_ACTIVE_MODEL = "SetActiveModel"
    private const val METHOD_ADD_MODEL = "AddModel"
    private const val METHOD_REMOVE_MODEL = "RemoveModel"
    private const val METHOD_SHOW_RING = "ShowRing"
    private const val METHOD_HIDE_RING = "HideRing"
    private const val METHOD_SHOW_EARRINGS = "ShowEarrings"
    private const val METHOD_HIDE_EARRINGS = "HideEarrings"
    private const val METHOD_SHOW_BRACELET = "ShowBracelet"
    private const val METHOD_HIDE_BRACELET = "HideBracelet"
    private const val METHOD_SHOW_NECKLACE = "ShowNecklace"
    private const val METHOD_HIDE_NECKLACE = "HideNecklace"
    private const val METHOD_SET_ENVIRONMENT = "SetEnvironment"
    private const val METHOD_SET_VIEW_ASPECT = "SetViewAspect"

    /** Ring messages between repeats of the view's shape. Unity drops messages while it starts. */
    private const val VIEW_ASPECT_EVERY = 90

    private var isUnityAvailable = false
    private var unitySendMessage: Method? = null

    // Places in [mayBeVisible].
    private const val RING = 0
    private const val EARRINGS = 1
    private const val BRACELET = 2
    private const val NECKLACE = 3

    /** Which items Unity may be showing, so "hide" is sent once and not on every empty frame. */
    private val mayBeVisible = booleanArrayOf(true, true, true, true)

    private val ringPlacement = RingPlacement()
    private val handX = FloatArray(21)
    private val handY = FloatArray(21)
    private val handZ = FloatArray(21)

    @Volatile
    private var frameWidth = 0

    @Volatile
    private var frameHeight = 0

    // Size multipliers, sent with each message. Unity applies them after placing the model, so
    // they change the size without moving it, on top of the scale multipliers set in the
    // JewelryTracker Inspector. The necklace has none: Unity sizes it from the face width sent
    // by sendNecklacePosition().
    private const val RING_SCALE_OVERRIDE = 1.1f
    private const val EARRING_SCALE_OVERRIDE = 3f
    private const val BRACELET_SCALE_OVERRIDE = 3f

    // tragus landmarks, used for the earrings and to measure face width for the necklace
    private const val LM_LEFT_TRAGUS = 234
    private const val LM_RIGHT_TRAGUS = 454

    /** Looks for Unity. Call once its player exists, and again for every new AR screen. */
    fun initialize() {
        unitySendMessage = try {
            Class.forName("com.unity3d.player.UnityPlayer").getMethod(
                "UnitySendMessage", String::class.java, String::class.java, String::class.java
            )
        } catch (e: ReflectiveOperationException) {
            null
        }
        isUnityAvailable = unitySendMessage != null
        if (isUnityAvailable) {
            Log.d(TAG, "Unity runtime found, bridge active")
        } else {
            Log.w(TAG, "Unity runtime not found, running 2D only")
        }
        mayBeVisible.fill(true)
        ringPlacement.reset()
    }

    // Models

    /**
     * Tells Unity which model to show, as "type|identifier", e.g. "ring|wedding ring handmade".
     * Uses the item's modelUrl when it has one, since display names can repeat.
     */
    fun setActiveModel(type: String, name: String, modelUrl: String? = null) {
        if (!isUnityAvailable) return
        val identifier = (modelUrl?.takeIf { it.isNotBlank() } ?: name).trim().lowercase()
        val message = "${type.trim().lowercase()}|$identifier"
        sendMessage(GAME_OBJECT, METHOD_SET_ACTIVE_MODEL, message)
        mayBeVisible.fill(true)
    }

    /** Adds a second item (Try More) without removing the first. */
    fun addModel(type: String, name: String, modelUrl: String? = null) {
        if (!isUnityAvailable) return
        val identifier = (modelUrl?.takeIf { it.isNotBlank() } ?: name).trim().lowercase()
        sendMessage(GAME_OBJECT, METHOD_ADD_MODEL, "${type.trim().lowercase()}|$identifier")
    }

    fun removeModel(type: String) {
        if (!isUnityAvailable) return
        sendMessage(GAME_OBJECT, METHOD_REMOVE_MODEL, type.trim().lowercase())
    }

    // Ring

    /**
     * Ring position from landmarks 13 (ring finger knuckle) and 14 (first joint), with 9, the
     * middle finger knuckle next to it, steadied and fitted to the finger by [RingPlacement].
     *
     * Format: "k13x,k13y,k14x,k14y,avgZ,m9x,m9y,size,segX,segY,segZ,dorsalX,dorsalY,dorsalZ,widthRatio"
     */
    fun sendRingPosition(result: HandLandmarkerResult, frame: Bitmap? = null) {
        if (!isUnityAvailable) return
        val hand = result.landmarks().firstOrNull()
        if (hand == null) {
            ringPlacement.handLost()
            hideOnce(RING, METHOD_HIDE_RING)
            return
        }
        if (hand.size < 21) {
            Log.w(TAG, "Unexpected hand landmark count: ${hand.size}")
            return
        }
        val width = frame?.width ?: frameWidth
        val height = frame?.height ?: frameHeight
        if (width <= 0 || height <= 0) return

        for (i in 0 until 21) {
            handX[i] = hand[i].x()
            handY[i] = hand[i].y()
            handZ[i] = hand[i].z()
        }
        val handedness = result.handedness().firstOrNull()?.firstOrNull()
        val pixelAt: ((Int, Int) -> Int)? = frame?.let { bitmap -> { x, y -> bitmap.getPixel(x, y) } }
        val p = ringPlacement.update(
            handX, handY, handZ, width, height,
            handedness?.categoryName(), handedness?.score() ?: 0f, pixelAt
        )

        val k13 = toScreen(p.x13, p.y13)
        val k14 = toScreen(p.x14, p.y14)
        val m9 = toScreen(p.x9, p.y9)
        val message = String.format(
            Locale.US,
            "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
            k13[0], k13[1], k14[0], k14[1], p.averageZ, m9[0], m9[1], RING_SCALE_OVERRIDE,
            p.segmentX, p.segmentY, p.segmentZ, p.dorsalX, p.dorsalY, p.dorsalZ, p.widthRatio
        )
        mayBeVisible[RING] = true
        keepViewAspectFresh()
        sendMessage(GAME_OBJECT, METHOD_SHOW_RING, message)
    }

    // Where things are on the screen. The preview crops the camera picture, and Unity's view may
    // not cover the same area as the preview, so points go frame -> preview -> Unity.

    @Volatile
    private var previewLeft = 0

    @Volatile
    private var previewTop = 0

    @Volatile
    private var previewWidth = 0

    @Volatile
    private var previewHeight = 0

    @Volatile
    private var unityLeft = 0

    @Volatile
    private var unityTop = 0

    @Volatile
    private var unityWidth = 0

    @Volatile
    private var unityHeight = 0

    @Volatile
    private var messagesSinceAspect = 0

    fun setViewMapping(frameWidth: Int, frameHeight: Int, viewWidth: Int, viewHeight: Int) {
        if (frameWidth <= 0 || frameHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return
        this.frameWidth = frameWidth
        this.frameHeight = frameHeight
        previewWidth = viewWidth
        previewHeight = viewHeight
    }

    fun setPreviewOrigin(left: Int, top: Int) {
        previewLeft = left
        previewTop = top
    }

    fun setUnityBounds(left: Int, top: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        unityLeft = left
        unityTop = top
        unityWidth = width
        unityHeight = height
        messagesSinceAspect = 0
    }

    private fun sendViewAspect() {
        val width = unityWidth
        val height = unityHeight
        if (width <= 0 || height <= 0) return
        sendMessage(
            GAME_OBJECT, METHOD_SET_VIEW_ASPECT,
            String.format(Locale.US, "%.5f", width.toFloat() / height)
        )
    }

    private fun keepViewAspectFresh() {
        if (messagesSinceAspect++ % VIEW_ASPECT_EVERY == 0) sendViewAspect()
    }

    /** CameraX's own mapping from frame to preview, as 9 matrix values. Null until it's known. */
    @Volatile
    private var frameToView: FloatArray? = null

    fun setFrameToView(matrix: Matrix?) {
        frameToView = matrix?.let { m -> FloatArray(9).also { m.getValues(it) } }
    }

    /** A point in the frame (0..1) as a point in Unity's view (0..1). */
    private fun toScreen(x: Float, y: Float): FloatArray {
        val viewX: Float
        val viewY: Float
        val m = frameToView
        val fw = frameWidth
        val fh = frameHeight
        if (m != null && fw > 0 && fh > 0) {
            val px = x * fw
            val py = y * fh
            viewX = m[0] * px + m[1] * py + m[2]
            viewY = m[3] * px + m[4] * py + m[5]
        } else {
            // Work it out like the preview does: fill the view and crop what sticks out.
            val vw = previewWidth
            val vh = previewHeight
            if (vw <= 0 || vh <= 0 || fw <= 0 || fh <= 0) return floatArrayOf(x, y)
            val scale = maxOf(vw.toFloat() / fw, vh.toFloat() / fh)
            viewX = x * fw * scale - (fw * scale - vw) / 2f
            viewY = y * fh * scale - (fh * scale - vh) / 2f
        }
        val uw = unityWidth
        val uh = unityHeight
        return if (uw > 0 && uh > 0) {
            floatArrayOf(
                (previewLeft + viewX - unityLeft) / uw,
                (previewTop + viewY - unityTop) / uh
            )
        } else {
            floatArrayOf(viewX / previewWidth.coerceAtLeast(1), viewY / previewHeight.coerceAtLeast(1))
        }
    }

    // Reflections

    /** Sends a small picture as text: width, height, then six hex digits per pixel. */
    fun sendEnvironment(pixels: IntArray, width: Int, height: Int) {
        if (!isUnityAvailable || pixels.size < width * height) return
        val text = StringBuilder(16 + width * height * 6)
        text.append(width).append(',').append(height).append(',')
        for (i in 0 until width * height) {
            val c = pixels[i]
            appendHex(text, c shr 16 and 255)
            appendHex(text, c shr 8 and 255)
            appendHex(text, c and 255)
        }
        sendMessage(GAME_OBJECT, METHOD_SET_ENVIRONMENT, text.toString())
    }

    private const val HEX = "0123456789abcdef"

    private fun appendHex(text: StringBuilder, value: Int) {
        text.append(HEX[value shr 4]).append(HEX[value and 15])
    }

    fun hideRing() = hide(RING, METHOD_HIDE_RING)

    // Earrings

    /**
     * Earlobe positions. X is the tragus (234 left, 454 right); Y is blended 45/55 with the
     * jaw landmark below it so the earring hangs from the lobe, not the cartilage above.
     * The Z values let Unity hide the earring on the side turned away from the camera.
     *
     * Format: "lx,ly,rx,ry,lz,rz,size"
     */
    fun sendEarringPositions(result: FaceLandmarkerResult) {
        if (!isUnityAvailable) return
        if (result.faceLandmarks().isEmpty()) {
            hideOnce(EARRINGS, METHOD_HIDE_EARRINGS)
            return
        }
        mayBeVisible[EARRINGS] = true
        val face = result.faceLandmarks()[0]
        val leftTragus = face[LM_LEFT_TRAGUS]
        val rightTragus = face[LM_RIGHT_TRAGUS]
        // jaw angle just below each ear
        val leftJawEar = face[132]
        val rightJawEar = face[361]

        val lx = leftTragus.x()
        val ly = leftTragus.y() * 0.45f + leftJawEar.y() * 0.55f
        val rx = rightTragus.x()
        val ry = rightTragus.y() * 0.45f + rightJawEar.y() * 0.55f
        val lz = leftTragus.z()
        val rz = rightTragus.z()

        val message = String.format(
            Locale.US, "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
            lx, ly, rx, ry, lz, rz, EARRING_SCALE_OVERRIDE
        )
        sendMessage(GAME_OBJECT, METHOD_SHOW_EARRINGS, message)
    }

    fun hideEarrings() = hide(EARRINGS, METHOD_HIDE_EARRINGS)

    // Bracelet

    /**
     * Wrist (0) and the index (5), pinky (17) and middle (9) knuckles, with depth, so Unity
     * can size the bracelet to the hand and turn it with the wrist.
     *
     * Format: "wx,wy,i5x,i5y,p17x,p17y,wz,i5z,p17z,m9x,m9y,m9z,size"
     */
    fun sendBraceletPosition(result: HandLandmarkerResult) {
        if (!isUnityAvailable) return
        if (result.landmarks().isEmpty()) {
            hideOnce(BRACELET, METHOD_HIDE_BRACELET)
            return
        }
        mayBeVisible[BRACELET] = true
        val hand = result.landmarks()[0]
        if (hand.size < 21) return
        val wrist = hand[0]
        val indexMcp = hand[5]
        val middleMcp = hand[9]
        val pinkyMcp = hand[17]
        val message = String.format(
            Locale.US,
            "%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f,%.4f",
            wrist.x(), wrist.y(),
            indexMcp.x(), indexMcp.y(),
            pinkyMcp.x(), pinkyMcp.y(),
            wrist.z(), indexMcp.z(), pinkyMcp.z(),
            middleMcp.x(), middleMcp.y(), middleMcp.z(),
            BRACELET_SCALE_OVERRIDE
        )
        sendMessage(GAME_OBJECT, METHOD_SHOW_BRACELET, message)
    }

    fun hideBracelet() = hide(BRACELET, METHOD_HIDE_BRACELET)

    // Necklace

    /**
     * Chin (152) plus face width. Unity hangs the necklace below the chin by a fraction of the
     * face width, so it stays on the collarbone at any distance from the camera.
     *
     * Format: "x,y,z,faceWidth"
     */
    fun sendNecklacePosition(result: FaceLandmarkerResult) {
        if (!isUnityAvailable) return
        if (result.faceLandmarks().isEmpty()) {
            hideOnce(NECKLACE, METHOD_HIDE_NECKLACE)
            return
        }
        mayBeVisible[NECKLACE] = true
        val face = result.faceLandmarks()[0]
        val chin = face[152]
        // tragus to tragus; hypot so a tilted head doesn't read as a narrower face
        val lTragus = face[LM_LEFT_TRAGUS]
        val rTragus = face[LM_RIGHT_TRAGUS]
        val faceWidthNorm = hypot(rTragus.x() - lTragus.x(), rTragus.y() - lTragus.y())
        val message = String.format(
            Locale.US, "%.4f,%.4f,%.4f,%.4f", chin.x(), chin.y(), chin.z(), faceWidthNorm
        )
        sendMessage(GAME_OBJECT, METHOD_SHOW_NECKLACE, message)
    }

    fun hideNecklace() = hide(NECKLACE, METHOD_HIDE_NECKLACE)

    // Sending

    private fun hideOnce(kind: Int, method: String) {
        if (mayBeVisible[kind]) hide(kind, method)
    }

    private fun hide(kind: Int, method: String) {
        mayBeVisible[kind] = false
        sendMessage(GAME_OBJECT, method, "")
    }

    private fun sendMessage(gameObject: String, method: String, data: String) {
        val send = unitySendMessage ?: return
        try {
            send.invoke(null, gameObject, method, data)
        } catch (e: Exception) {
            Log.e(TAG, "UnitySendMessage failed: ${e.message}")
        }
    }
}
