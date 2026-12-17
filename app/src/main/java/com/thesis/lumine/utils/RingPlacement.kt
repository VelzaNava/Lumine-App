package com.thesis.lumine.utils

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Works out where the ring sits and which way it faces from the 21 hand points. Values are smoothed
 * over several frames so the ring doesn't shake.
 */
class RingPlacement {

    /** Positions are 0..1 across the frame. The segment runs along the finger; dorsal is the back of the hand. */
    class Result(
        val x13: Float,
        val y13: Float,
        val x14: Float,
        val y14: Float,
        val x9: Float,
        val y9: Float,
        val averageZ: Float,
        val segmentX: Float,
        val segmentY: Float,
        val segmentZ: Float,
        val dorsalX: Float,
        val dorsalY: Float,
        val dorsalZ: Float,
        val widthRatio: Float
    )

    /** Above zero for a left hand, below for a right one. */
    private var handEvidence = 0f
    private var shiftFraction = 0f
    private var widthRatio = 0f
    private var framesWithoutHand = 0

    fun handLost() {
        framesWithoutHand += 1
        if (framesWithoutHand > FORGET_AFTER_FRAMES) reset()
    }

    fun reset() {
        handEvidence = 0f
        shiftFraction = 0f
        widthRatio = 0f
        framesWithoutHand = 0
    }

    fun update(
        xs: FloatArray,
        ys: FloatArray,
        zs: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        label: String?,
        score: Float,
        pixelAt: ((Int, Int) -> Int)?
    ): Result {
        val fresh = framesWithoutHand > 0 || widthRatio == 0f
        framesWithoutHand = 0

        val w = frameWidth.toFloat()
        val h = frameHeight.toFloat()
        fun px(i: Int) = xs[i] * w
        fun py(i: Int) = ys[i] * h
        fun pz(i: Int) = zs[i] * w

        // The palm's plane: wrist to index crossed with wrist to pinky.
        val ax = px(INDEX) - px(WRIST)
        val ay = py(INDEX) - py(WRIST)
        val az = pz(INDEX) - pz(WRIST)
        val bx = px(PINKY) - px(WRIST)
        val by = py(PINKY) - py(WRIST)
        val bz = pz(PINKY) - pz(WRIST)
        var nx = ay * bz - az * by
        var ny = az * bx - ax * bz
        var nz = ax * by - ay * bx
        val nLength = sqrt(nx * nx + ny * ny + nz * nz)
        if (nLength > 1e-6f) {
            nx /= nLength
            ny /= nLength
            nz /= nLength
        } else {
            nx = 0f
            ny = 0f
            nz = -1f
        }

        // That direction points out of the back of one hand and the palm of the other, so it
        // depends on which hand this is. Votes add up because single frames get it wrong.
        if (label != null) {
            val vote = if (label.equals("Left", ignoreCase = true)) score else -score
            handEvidence = (handEvidence + vote).coerceIn(-EVIDENCE_LIMIT, EVIDENCE_LIMIT)
        }
        val sign = when {
            handEvidence >= EVIDENCE_NEEDED -> 1f
            handEvidence <= -EVIDENCE_NEEDED -> -1f
            // Not sure yet: assume the back of the hand faces the camera.
            nz < 0f -> 1f
            else -> -1f
        }

        val x13 = px(RING_KNUCKLE)
        val y13 = py(RING_KNUCKLE)
        val x14 = px(RING_JOINT)
        val y14 = py(RING_JOINT)
        val x9 = px(MIDDLE_KNUCKLE)
        val y9 = py(MIDDLE_KNUCKLE)
        val length = hypot(x14 - x13, y14 - y13).coerceAtLeast(1f)
        val expected = FingerEdges.expectedWidth(x13, y13, x14, y14, x9, y9)

        val edges = pixelAt?.let {
            FingerEdges.refine(it, frameWidth, frameHeight, x13, y13, x14, y14, x9, y9)
        }
        val targetShift = if (edges != null) edges.shift / expected else shiftFraction * 0.9f
        val targetWidth = (edges?.width ?: expected) / length
        if (fresh) {
            shiftFraction = if (edges != null) targetShift else 0f
            widthRatio = targetWidth
        } else {
            shiftFraction += (targetShift - shiftFraction) * SHIFT_SMOOTHING
            widthRatio += (targetWidth - widthRatio) * WIDTH_SMOOTHING
        }

        // Slide the ring sideways onto the middle of the finger.
        val shift = shiftFraction * expected
        val moveX = -(y14 - y13) / length * shift
        val moveY = (x14 - x13) / length * shift

        return Result(
            x13 = (x13 + moveX) / w,
            y13 = (y13 + moveY) / h,
            x14 = (x14 + moveX) / w,
            y14 = (y14 + moveY) / h,
            x9 = xs[MIDDLE_KNUCKLE],
            y9 = ys[MIDDLE_KNUCKLE],
            averageZ = (zs[RING_KNUCKLE] + zs[RING_JOINT]) / 2f,
            segmentX = (x14 - x13) / length,
            segmentY = (y14 - y13) / length,
            segmentZ = (pz(RING_JOINT) - pz(RING_KNUCKLE)) / length,
            dorsalX = nx * sign,
            dorsalY = ny * sign,
            dorsalZ = nz * sign,
            widthRatio = widthRatio
        )
    }

    private companion object {
        // MediaPipe's numbers for the hand points.
        const val WRIST = 0
        const val INDEX = 5
        const val MIDDLE_KNUCKLE = 9
        const val RING_KNUCKLE = 13
        const val RING_JOINT = 14
        const val PINKY = 17

        const val EVIDENCE_NEEDED = 1.5f
        const val EVIDENCE_LIMIT = 6f

        const val SHIFT_SMOOTHING = 0.35f
        const val WIDTH_SMOOTHING = 0.25f

        /** About a second without a hand: the next one may be a different hand. */
        const val FORGET_AFTER_FRAMES = 30
    }
}
