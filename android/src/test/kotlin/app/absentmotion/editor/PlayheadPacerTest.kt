package app.absentmotion.editor

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayheadPacerTest {
    private class Played(val shown: Int, val skipped: Int, val farthest: Double)

    /** A minute of playing on a screen that tells of its refreshes up to a few milliseconds early or late. */
    private fun play(fps: Int, screen: Double, jitterMs: Double, stepping: (Double, Long) -> Int): Played {
        val random = Random(7)
        var frame = 0
        var shown = 1
        var skipped = 0
        var farthest = 0.0
        for (k in 1..(screen * 60).toInt()) {
            val seconds = k / screen + random.nextGaussian() * jitterMs / 1000 + 0.02
            val passed = seconds * fps
            val next = stepping(passed, (seconds * 1e9).toLong())
            assertTrue("the picture never goes back", next >= frame)
            if (next > frame) { shown++; skipped += next - frame - 1 }
            frame = next
            farthest = maxOf(farthest, abs(passed - 0.5 - frame))
        }
        return Played(shown, skipped, farthest)
    }

    private fun paced(fps: Int, screen: Double, jitterMs: Double) = PlayheadPacer(0).let { p -> play(fps, screen, jitterMs) { passed, now -> p.next(passed, fps.toDouble(), now) } }

    @Test fun aProjectAsFastAsTheScreenShowsEveryFrame() {
        val straight = play(60, 59.94, 3.0) { passed, _ -> (passed + 0.25).toInt() }
        assertTrue("taken straight from the clock it skips: ${straight.skipped}", straight.skipped > 200)
        for (screen in listOf(59.94, 60.0, 60.02)) for (jitter in listOf(0.0, 1.0, 3.0)) {
            val now = paced(60, screen, jitter)
            assertTrue("$screen Hz, $jitter ms: skipped ${now.skipped}", now.skipped <= 8)
            assertTrue("$screen Hz, $jitter ms: ${now.farthest} frames off", now.farthest < 2.0)
        }
    }

    @Test fun otherSpeedsKeepAllFramesToo() {
        for ((fps, screen) in listOf(30 to 60.0, 24 to 60.0, 25 to 59.94, 60 to 75.0, 60 to 144.0, 60 to 90.0)) {
            val now = paced(fps, screen, 2.0)
            assertTrue("$fps on $screen: skipped ${now.skipped}", now.skipped <= 2)
            assertTrue("$fps on $screen: ${now.farthest} frames off", now.farthest < 2.0)
        }
    }

    @Test fun aSlowScreenShowsWhatItCan() {
        val now = paced(60, 30.0, 2.0)
        assertEquals(1800.0, now.shown.toDouble(), 10.0)
        assertTrue(now.farthest < 3.0)
    }

    @Test fun afterAStandstillThePictureIsAtTheClockAgain() {
        val pacer = PlayheadPacer(100)
        var at = 0L
        for (k in 1..60) { at = k * 16_666_667L; pacer.next(at / 1e9 * 60, 60.0, at) }
        at += 500_000_000L
        val passed = at / 1e9 * 60
        assertEquals(100 + passed, pacer.next(passed, 60.0, at).toDouble(), 1.5)
    }
}
