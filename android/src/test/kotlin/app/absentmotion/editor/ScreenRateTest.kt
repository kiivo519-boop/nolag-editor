package app.absentmotion.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRateTest {
    private val phone = listOf(60.000004f, 90f)

    @Test fun sixtyFramesOnANinetyHertzScreenAskForSixty() {
        assertEquals(60f, screenRateFor(60.0, 90f, phone)!!, 0.1f)
        assertEquals(120f, screenRateFor(60.0, 90f, listOf(60f, 90f, 120f))!!, 0.1f)
    }

    @Test fun aScreenThatFitsIsLeftAsItIs() {
        assertNull(screenRateFor(60.0, 60.000004f, phone))
        assertNull(screenRateFor(60.0, 59.94f, listOf(59.94f, 90f)))
        assertNull(screenRateFor(30.0, 90f, phone))
        assertNull("half the speed of 60", screenRateFor(60 * 2 / 4.0, 90f, phone))
    }

    @Test fun aScreenThatHasNoFittingRateIsLeftToo() {
        assertNull(screenRateFor(24.0, 90f, phone))
        assertNull(screenRateFor(50.0, 90f, phone))
        assertNull(screenRateFor(120.0, 90f, phone))
    }

    /** What is seen of 60 frames a second on 90 and on 60 Hz, by the pacer that the preview uses. */
    @Test fun framesStayEquallyLongOnlyWhereTheRateFits() {
        fun stays(screen: Double): Map<Int, Int> {
            val pacer = PlayheadPacer(0)
            val frames = (1..600).map { k -> pacer.next(k / screen * 60, 60.0, (k / screen * 1e9).toLong()) }.drop(60)
            return frames.groupingBy { it }.eachCount().values.drop(1).dropLast(1).groupingBy { it }.eachCount()
        }
        val uneven = stays(90.0)
        assertTrue("$uneven", uneven.getValue(1) > 150 && uneven.getValue(2) > 150)
        assertEquals(setOf(1), stays(60.0).keys)
    }

    @Test fun theChangeInTheMiddleOfAPlayCostsHardlyAFrame() {
        val pacer = PlayheadPacer(0)
        var at = 0.0
        val frames = (1..400).map { k -> at += 1 / if (k < 60) 90.0 else 60.0; pacer.next(at * 60, 60.0, (at * 1e9).toLong()) }
        val after = frames.drop(59).zipWithNext { a, b -> b - a }
        assertTrue("$after", after.count { it != 1 } <= 3)
        assertEquals(at * 60, frames.last().toDouble(), 1.5)
    }
}
