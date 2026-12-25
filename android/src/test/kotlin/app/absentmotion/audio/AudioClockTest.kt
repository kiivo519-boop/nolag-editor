package app.absentmotion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioClockTest {
    private val ms = 1_000_000L

    @Test fun aRevisedTimestampNeverMovesThePlayheadBack() {
        val clock = AudioClock(1000.0, 48_000)
        assertNull(clock.positionMs(5 * ms))
        clock.stamp(0, 10 * ms)
        assertEquals(1060.0, clock.positionMs(70 * ms)!!, 1e-6)
        clock.stamp(2400, 75 * ms)
        assertEquals(1060.0, clock.positionMs(76 * ms)!!, 1e-6)
        assertEquals(1080.0, clock.positionMs(105 * ms)!!, 1e-6)
    }

    @Test fun aStoppedClockStaysWhereItWasLastShown() {
        val clock = AudioClock(1000.0, 48_000)
        clock.stamp(0, 0)
        assertEquals(1100.0, clock.positionMs(100 * ms)!!, 1e-6)
        clock.stamp(2400, 95 * ms)
        clock.stop(96 * ms)
        assertEquals(1100.0, clock.positionMs(500 * ms)!!, 1e-6)
        assertEquals(1100.0, clock.positionMs(900 * ms)!!, 1e-6)
    }

    @Test fun aKnownOutputLatencyHoldsThePictureUntilTheSoundIsHeard() {
        val clock = AudioClock(2000.0, 48_000)
        clock.latencyNs = 80 * ms
        clock.wallStart = 100 * ms
        assertEquals(2000.0, clock.positionMs(150 * ms)!!, 1e-6)
        assertEquals(2000.0, clock.positionMs(180 * ms)!!, 1e-6)
        assertEquals(2050.0, clock.positionMs(230 * ms)!!, 1e-6)
        clock.stamp(48 * 60, 240 * ms)
        assertEquals(2080.0, clock.positionMs(260 * ms)!!, 1e-6)
    }

    @Test fun withoutAnEstimateThePictureWaitsForTheFirstTimestamp() {
        val clock = AudioClock(0.0, 48_000)
        clock.wallStart = 100 * ms
        assertNull(clock.positionMs(400 * ms))
        clock.stamp(48 * 50, 300 * ms)
        assertEquals(150.0, clock.positionMs(400 * ms)!!, 1e-6)
    }

    @Test fun theFirstPresentedFrameMeasuresTheStartLatency() {
        assertEquals(100 * ms, AudioClock.startLatency(4800, 300 * ms, 100 * ms, 48_000))
        assertEquals(0L, AudioClock.startLatency(48_000, 300 * ms, 100 * ms, 48_000))
        assertEquals(AudioClock.MAX_LATENCY_NS, AudioClock.startLatency(0, 5000 * ms, 100 * ms, 48_000))
        val before = HashMap(AudioClock.learned)
        try {
            AudioClock.learned.clear()
            val clock = AudioClock(0.0, 44_100)
            clock.route = 7
            clock.wallStart = 1000 * ms
            clock.stamp(0, 1010 * ms)
            assertEquals(null, AudioClock.learned[7])
            clock.stamp(4410, 1170 * ms)
            assertEquals(70 * ms, AudioClock.learned[7])
            clock.stamp(8820, 1290 * ms)
            assertEquals(70 * ms, AudioClock.learned[7])
            assertEquals(null, AudioClock.learned[8])
        } finally {
            AudioClock.learned.clear()
            AudioClock.learned.putAll(before)
        }
    }

    @Test fun anEarlyEstimateNeverMakesThePictureStepBack() {
        val clock = AudioClock(0.0, 48_000)
        clock.latencyNs = 0
        clock.wallStart = 100 * ms
        assertEquals(100.0, clock.positionMs(200 * ms)!!, 1e-6)
        clock.stamp(48 * 50, 200 * ms)
        assertEquals(100.0, clock.positionMs(210 * ms)!!, 1e-6)
        assertEquals(110.0, clock.positionMs(260 * ms)!!, 1e-6)
    }

    @Test fun switchingFromTheWallClockToTheAudioClockDoesNotStepBack() {
        val clock = AudioClock(0.0, 48_000)
        clock.wallStart = 100 * ms
        clock.failed = true
        assertEquals(1600.0, clock.positionMs(1700 * ms)!!, 1e-6)
        clock.failed = false
        clock.stamp(48_000 * 3 / 2, 1700 * ms)
        assertEquals(1600.0, clock.positionMs(1710 * ms)!!, 1e-6)
    }

    @Test fun aStalledWriterCannotAdvancePastTheSubmittedAudio() {
        val clock = AudioClock(1000.0, 48_000)
        clock.submittedFrames = 4800
        clock.stamp(4320, 90 * ms)
        assertEquals(1100.0, clock.positionMs(3000 * ms)!!, 1e-6)
        clock.submittedFrames = 9600
        clock.stamp(5280, 3010 * ms)
        assertEquals(1120.0, clock.positionMs(3020 * ms)!!, 1e-6)
    }

    @Test fun changingThePlaybackSpeedWhilePlayingKeepsSoundAndPictureContinuous() {
        val pace = PlaySpeed(1000.0, 1.0)
        val starts = (0 until 8).map { block ->
            if (block == 4) pace.wanted = 0.5
            pace.block(block * 480L, 48_000, 480)
        }
        assertEquals(listOf(1000.0, 1010.0, 1020.0, 1030.0, 1040.0, 1045.0, 1050.0, 1055.0), starts)
        assertEquals(1030.0, pace.projectMs(1030.0), 1e-9)
        assertEquals(1040.0, pace.projectMs(1040.0), 1e-9)
        assertEquals(1045.0, pace.projectMs(1050.0), 1e-9)
        assertEquals(1055.0, pace.projectMs(1070.0), 1e-9)
    }

    /** Every refresh of a 90 Hz screen for two seconds, with the sound coming [late] ms after it was expected. */
    private fun picture(late: Int): List<Pair<Double, Double>> {
        val clock = AudioClock(0.0, 48_000)
        clock.latencyNs = 60 * ms
        clock.wallStart = 1000 * ms
        clock.route = 99
        try {
            var stamped = 0.0
            return (0..180).map { k ->
                val at = k * 1000 / 90.0
                if (at > 180 && at - stamped > 21) { stamped = at; clock.stamp(((at - 60 - late) * 48).toLong().coerceAtLeast(1), ((1000 + at) * 1e6).toLong()) }
                clock.pictureMs(((1000 + at) * 1e6).toLong())!! to (at - 60 - late).coerceAtLeast(0.0)
            }
        } finally { AudioClock.learned.remove(99) }
    }

    @Test fun soundThatComesLaterThanExpectedDoesNotStopThePicture() {
        for (late in listOf(120, 40, -30)) {
            val shown = picture(late).map { it.first }.dropWhile { it <= 0.0 }
            val steps = shown.zipWithNext { a, b -> b - a }
            assertEquals("$late ms: no step back or stop", true, steps.all { it > 9.0 })
            assertEquals("$late ms: no jump", true, steps.all { it < 13.0 })
            val (picture, sound) = picture(late).last()
            assertEquals("$late ms: together again", sound, picture, 1.0)
        }
    }

    @Test fun thePictureStillWaitsForSoundThatIsNotThere() {
        val clock = AudioClock(1000.0, 48_000)
        clock.submittedFrames = 4800
        clock.stamp(4320, 90 * ms)
        clock.pictureMs(95 * ms)
        assertEquals(1100.0, clock.pictureMs(300 * ms)!!, 1e-6)
        assertEquals(1100.0, clock.pictureMs(3000 * ms)!!, 1e-6)
        clock.stop(3000 * ms)
        assertEquals(1100.0, clock.pictureMs(3500 * ms)!!, 1e-6)
    }

    @Test fun theNextStartIsTimedByALaterMeasurement() {
        val before = HashMap(AudioClock.learned)
        try {
            val clock = AudioClock(0.0, 48_000)
            clock.route = 7
            clock.wallStart = 1000 * ms
            clock.stamp(480, 1020 * ms)
            assertEquals(10 * ms, AudioClock.learned[7])
            clock.stamp(48 * 500, 1600 * ms)
            assertEquals(100 * ms, AudioClock.learned[7])
        } finally {
            AudioClock.learned.clear()
            AudioClock.learned.putAll(before)
        }
    }
}
