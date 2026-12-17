package com.thesis.lumine.utils

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Finds the real left and right edges of the ring finger in the camera picture. Tracking gives the
 * middle of the finger only roughly; the skin's edge shows exactly where it is and how wide.
 */
object FingerEdges {

    /** A finger is about this wide compared with the gap between two knuckles. */
    const val GAP_TO_WIDTH = 0.92f

    /** And about this wide compared with the bone between knuckle and joint. */
    const val SEGMENT_TO_WIDTH = 0.4f

    /** How far the color has to move from the skin's before it counts as an edge. */
    private const val CHROMA_THRESHOLD = 14f
    private const val LUMA_CHANGE = 0.4f

    /** Pixels in a row that must differ, so one noisy pixel isn't an edge. */
    private const val RUN = 3

    /** Where along the bone to look, from knuckle (0) to joint (1). */
    private val SAMPLES = floatArrayOf(0.35f, 0.45f, 0.55f, 0.65f, 0.75f, 0.85f)

    /** Where to look for an edge, in finger widths from the middle. */
    private const val NEAREST_EDGE = 0.25f
    private const val FARTHEST_EDGE = 0.8f

    /** A measured width outside this range is something else, like the finger next to it. */
    private const val MIN_PLAUSIBLE = 0.7f
    private const val MAX_PLAUSIBLE = 1.3f
    private const val MIN_WIDTH = 0.75f
    private const val MAX_WIDTH = 1.2f

    /** [shift] is how far the finger's middle is from the tracked line, in pixels. */
    class Result(val shift: Float, val width: Float, val measuredWidth: Boolean)

    /** Finger width guessed from the knuckles alone, in pixels. */
    fun expectedWidth(
        x13: Float, y13: Float, x14: Float, y14: Float, x9: Float, y9: Float
    ): Float = max(
        GAP_TO_WIDTH * hypot(x13 - x9, y13 - y9),
        SEGMENT_TO_WIDTH * hypot(x14 - x13, y14 - y13)
    )

    fun refine(
        pixelAt: (Int, Int) -> Int,
        width: Int,
        height: Int,
        x13: Float, y13: Float, x14: Float, y14: Float, x9: Float, y9: Float
    ): Result? {
        val segX = x14 - x13
        val segY = y14 - y13
        val length = hypot(segX, segY)
        if (length < 4f) return null
        val fx = segX / length
        val fy = segY / length
        val perpX = -fy
        val perpY = fx
        val expected = expectedWidth(x13, y13, x14, y14, x9, y9)

        fun inside(x: Float, y: Float) = x >= 0f && y >= 0f && x < width && y < height

        val shifts = ArrayList<Float>(SAMPLES.size)
        val widths = ArrayList<Float>(SAMPLES.size)
        val leftOnly = ArrayList<Int>(SAMPLES.size)
        val rightOnly = ArrayList<Int>(SAMPLES.size)

        for (t in SAMPLES) {
            val cx = x13 + segX * t
            val cy = y13 + segY * t

            // The skin color here, averaged across the middle of the finger.
            var refY = 0f
            var refCb = 0f
            var refCr = 0f
            var count = 0
            val k = max(1, (expected * 0.16f).toInt())
            for (d in -k..k) {
                val x = cx + perpX * d
                val y = cy + perpY * d
                if (inside(x, y)) {
                    val c = pixelAt(x.toInt(), y.toInt())
                    refY += luma(c)
                    refCb += cb(c)
                    refCr += cr(c)
                    count++
                }
            }
            if (count == 0) continue
            refY /= count
            refCb /= count
            refCr /= count
            val lumaLimit = LUMA_CHANGE * max(refY, 32f)

            /** Walks outward until the color stays different; returns the distance, or null. */
            fun edge(sign: Int): Int? {
                var run = 0
                var d = (expected * NEAREST_EDGE).toInt()
                val last = (expected * FARTHEST_EDGE).toInt()
                while (d <= last) {
                    val x = cx + perpX * sign * d
                    val y = cy + perpY * sign * d
                    if (!inside(x, y)) return null
                    val c = pixelAt(x.toInt(), y.toInt())
                    val differs = abs(cb(c) - refCb) + abs(cr(c) - refCr) > CHROMA_THRESHOLD ||
                        abs(luma(c) - refY) > lumaLimit
                    run = if (differs) run + 1 else 0
                    if (run >= RUN) return d - RUN + 1
                    d++
                }
                return null
            }

            val left = edge(-1)
            val right = edge(1)
            if (left != null && right != null) {
                val w = (left + right).toFloat()
                if (w >= MIN_PLAUSIBLE * expected && w <= MAX_PLAUSIBLE * expected) {
                    shifts.add((right - left) / 2f)
                    widths.add(w)
                }
            } else if (left != null) {
                leftOnly.add(left)
            } else if (right != null) {
                rightOnly.add(right)
            }
        }
        if (shifts.isEmpty() && leftOnly.isEmpty() && rightOnly.isEmpty()) return null

        val measured = widths.isNotEmpty()
        val fingerWidth =
            if (measured) median(widths).coerceIn(MIN_WIDTH * expected, MAX_WIDTH * expected) else expected

        // With one edge visible, the width tells where the other one must be.
        val half = fingerWidth / 2f
        for (left in leftOnly) shifts.add(half - left)
        for (right in rightOnly) shifts.add(right - half)

        val shift = median(shifts).coerceIn(-0.35f * expected, 0.35f * expected)
        return Result(shift, fingerWidth, measured)
    }

    private fun median(values: List<Float>): Float {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    private fun luma(c: Int): Float =
        0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)

    private fun cb(c: Int): Float =
        -0.169f * (c shr 16 and 255) - 0.331f * (c shr 8 and 255) + 0.5f * (c and 255)

    private fun cr(c: Int): Float =
        0.5f * (c shr 16 and 255) - 0.419f * (c shr 8 and 255) - 0.081f * (c and 255)
}
