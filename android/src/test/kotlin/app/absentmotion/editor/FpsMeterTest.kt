package app.absentmotion.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class FpsMeterTest {
    private val quarter = 250_000_000L

    @Test fun smoothPlaybackReadsTheProjectsRateAndDropsNothing() {
        val meter = FpsMeter(30, 0, 100, 0)
        var last = meter.read(8, 108, quarter)
        for (k in 2..12) last = meter.read(k * 15 / 2, 100L + k * 15 / 2, k * quarter)
        assertEquals(30, last.fps)
        assertEquals(30, last.projectFps)
        assertEquals(0, last.dropped)
    }

    @Test fun slowPlaybackReadsWhatWasShown() {
        val meter = FpsMeter(30, 0, 0, 0)
        var last = meter.read(0, 0, 1)
        for (k in 1..8) last = meter.read(k * 15 / 2, k * 2L, k * quarter)
        assertEquals(8, last.fps)
        assertEquals(60 - 16, last.dropped)
    }

    @Test fun redrawingOneFrameIsNotCountedAsNewFrames() {
        val meter = FpsMeter(30, 0, 0, 0)
        assertEquals(4, meter.read(0, 50, quarter).fps)
        assertEquals(0, meter.read(0, 51, quarter * 2).dropped)
    }

    @Test fun aLoopAndANewSourceOfFramesDoNotBreakTheCount() {
        val meter = FpsMeter(30, 80, 500, 0)
        meter.read(88, 508, quarter)
        meter.read(2, 510, quarter * 2)
        val last = meter.read(9, 3, quarter * 3)
        assertEquals(6, last.dropped)
    }
}
