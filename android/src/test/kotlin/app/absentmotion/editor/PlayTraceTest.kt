package app.absentmotion.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTraceTest {
    @Test fun tellsWhereFramesWereMissed() {
        PlayTrace.begin(60)
        for (frame in 0..200) if (frame !in 60..62 && frame != 120) PlayTrace.step((frame * 1000L / 60).toInt())
        val text = PlayTrace.take()
        assertTrue(text, "skipped at 1.00 s x3, 2.00 s x1" in text)
        assertEquals("a line tells only its own play", "", PlayTrace.take())
    }

    @Test fun preparedFramesCountAsShownAndAreToldApart() {
        PlayTrace.begin(60)
        for (frame in 0..99) PlayTrace.step((frame * 1000L / 60).toInt())
        for (frame in 100..159) PlayTrace.step(frame, true)
        for (frame in 162..200) PlayTrace.step((frame * 1000L / 60).toInt())
        val text = PlayTrace.take()
        assertTrue(text, "skipped at 2.67 s x2; prepared at 1.67-2.65 s" in text)
    }

    @Test fun goingBackIsNoSkip() {
        PlayTrace.begin(30)
        listOf(50, 51, 0, 1, 2).forEach { PlayTrace.step(it, true) }
        assertFalse("skipped" in PlayTrace.take())
    }

    @Test fun aProjectAtItsRatePlaysWithoutPreparedFrames() {
        assertTrue(playsAlone(60, 58.0))
        assertFalse(playsAlone(60, 51.0))
    }

    @Test fun tellsForHowManyRefreshesFramesStay() {
        PlayTrace.begin(60)
        listOf(0, 1, 1, 2, 3, 3, 4, 4, 4, 4, 4, 5, 6).forEach(PlayTrace::refreshed)
        val text = PlayTrace.take()
        assertTrue(text, "frames stay for 1 x3, 2 x2, 4+ x1 refreshes, longest 5" in text)
    }
}
