package com.thesis.lumine.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FingerEdgesTest {

    private val skin = 0xFFC8A082.toInt()
    private val table = 0xFF1E3CA0.toInt()
    private val darkSkin = 0xFF5A3C3C.toInt()
    private val paleWall = 0xFFDCD2BE.toInt()

    private val width = 300
    private val height = 400

    private val expected = FingerEdges.expectedWidth(105f, 300f, 105f, 100f, 167f, 300f)

    private fun refine(pixelAt: (Int, Int) -> Int) =
        FingerEdges.refine(pixelAt, width, height, 105f, 300f, 105f, 100f, 167f, 300f)

    /** An upright finger covering the columns [from, until). */
    private fun finger(from: Int, until: Int, inside: Int = skin, outside: Int = table): (Int, Int) -> Int =
        { x, _ -> if (x in from until until) inside else outside }

    @Test
    fun centresTheRingBetweenBothEdges() {
        val result = refine(finger(80, 160))
        assertNotNull(result)
        assertEquals(14.5f, result!!.shift, 1f)
        assertEquals(80f, result.width, 2f)
        assertTrue(result.measuredWidth)
    }

    @Test
    fun usesTheExpectedWidthWhenOneSideTouchesAnotherFinger() {
        val result = refine(finger(80, width))
        assertNotNull(result)
        assertFalse(result!!.measuredWidth)
        assertEquals(expected, result.width, 0.01f)
        assertEquals(expected / 2f - 26f, result.shift, 1f)
    }

    @Test
    fun givesNoCorrectionWhenTheBackgroundIsSkinColouredToo() {
        assertNull(refine { _, _ -> skin })
    }

    @Test
    fun doesNotTakeTheFarSideOfTheNextFingersForAnEdge() {
        assertNull(refine(finger(40, 240)))
    }

    @Test
    fun seesADarkHandAgainstAPaleWall() {
        val result = refine(finger(80, 160, darkSkin, paleWall))
        assertNotNull(result)
        assertTrue(result!!.measuredWidth)
        assertEquals(80f, result.width, 2f)
    }

    @Test
    fun believesAFingerWiderThanExpected() {
        val result = refine(finger(75, 167))
        assertNotNull(result)
        assertTrue(result!!.measuredWidth)
        assertEquals(93f, result.width, 1f)
    }

    @Test
    fun aMeasuredWidthOnlyAdjustsTheExpectedWidth() {
        val result = refine(finger(65, 165))
        assertNotNull(result)
        assertEquals(expected * 1.2f, result!!.width, 0.01f)
    }

    @Test
    fun measuresTheFingerHigherUpWhereItStandsFree() {
        // Below row 180 the next finger touches it on the right.
        val result = refine { x, y ->
            val free = y <= 180
            if (x < 75 || (x >= 167 && free)) table else skin
        }
        assertNotNull(result)
        assertTrue(result!!.measuredWidth)
        assertEquals(93f, result.width, 1f)
        assertEquals(15.5f, result.shift, 1f)
    }

    @Test
    fun ignoresEdgesThatWouldMakeTheFingerImplausiblyThin() {
        assertNull(refine(finger(100, 112)))
    }

    @Test
    fun staysInsideTheFrameNearItsBorder() {
        val result = FingerEdges.refine(
            { x, _ -> if (x < 40) skin else table },
            width, height, 12f, 300f, 12f, 100f, 74f, 300f
        )
        assertNotNull(result)
        assertFalse(result!!.measuredWidth)
    }
}
