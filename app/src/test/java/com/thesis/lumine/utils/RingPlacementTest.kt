package com.thesis.lumine.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RingPlacementTest {

    private val xs = FloatArray(21)
    private val ys = FloatArray(21)
    private val zs = FloatArray(21)

    init {
        // An upright hand: wrist, the four knuckles and the ring finger's middle joint.
        set(0, 0.5f, 0.8f)
        set(5, 0.65f, 0.5f)
        set(9, 0.55f, 0.49f)
        set(13, 0.45f, 0.5f)
        set(14, 0.46f, 0.35f)
        set(17, 0.35f, 0.52f)
    }

    private fun set(i: Int, x: Float, y: Float, z: Float = 0f) {
        xs[i] = x
        ys[i] = y
        zs[i] = z
    }

    private fun RingPlacement.frame(label: String?, score: Float = 1f) =
        update(xs, ys, zs, 360, 480, label, score, null)

    @Test
    fun leftLabelWithThisLayoutMeansTheBackOfTheHandFacesTheCamera() {
        val result = RingPlacement().frame("Left")
        assertTrue(result.dorsalZ < -0.9f)
    }

    @Test
    fun rightLabelWithTheSameLayoutMeansThePalmFacesTheCamera() {
        val placement = RingPlacement()
        repeat(3) { placement.frame("Right") }
        assertTrue(placement.frame("Right").dorsalZ > 0.9f)
    }

    @Test
    fun oneUnsureFrameIsNotEnoughToTurnTheRingOver() {
        val result = RingPlacement().frame("Right", score = 0.6f)
        assertTrue(result.dorsalZ < -0.9f)
    }

    @Test
    fun aSingleWrongLabelDoesNotFlipAnEstablishedHand() {
        val placement = RingPlacement()
        repeat(5) { placement.frame("Left") }
        assertTrue(placement.frame("Right").dorsalZ < -0.9f)
    }

    @Test
    fun startsFreshAfterTheHandHasBeenGoneForASecond() {
        val placement = RingPlacement()
        repeat(5) { placement.frame("Right") }
        repeat(31) { placement.handLost() }
        assertTrue(placement.frame(null).dorsalZ < -0.9f)
    }

    @Test
    fun withoutTheFrameItKeepsMediaPipesPointsAndTheExpectedWidth() {
        val result = RingPlacement().frame("Left")
        assertEquals(0.45f, result.x13, 1e-4f)
        assertEquals(0.35f, result.y14, 1e-4f)

        val length = hypot(0.01f * 360, 0.15f * 480)
        val expected = FingerEdges.expectedWidth(
            0.45f * 360, 0.5f * 480, 0.46f * 360, 0.35f * 480, 0.55f * 360, 0.49f * 480
        )
        assertEquals(expected / length, result.widthRatio, 1e-3f)
    }

    @Test
    fun aFingerPointingAwayFromTheCameraTipsTheSegment() {
        set(14, 0.46f, 0.35f, 0.1f)
        assertTrue(RingPlacement().frame("Left").segmentZ > 0.2f)
    }
}
