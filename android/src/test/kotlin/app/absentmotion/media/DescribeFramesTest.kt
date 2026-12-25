package app.absentmotion.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DescribeFramesTest {
    @Test fun evenFrames() = assertEquals("60.00 frames a second, key frames up to 8.3 s apart, frames even", describeFrames(LongArray(600) { it * 1_000_000L / 60 }, 8_300_000))

    @Test fun heldFramesAreToldWithTheirPlaces() {
        val stamps = LongArray(600) { it * 1_000_000L / 60 }.filterIndexed { i, _ -> i !in 120..121 && i != 300 }.toLongArray()
        val text = describeFrames(stamps, 1_000_000)
        assertTrue(text, "in 2 places, up to 50 ms: at 2.0 5.0 s" in text)
    }

    @Test fun nothingToTell() { assertTrue(describeFrames(LongArray(0), Long.MAX_VALUE).isNotEmpty()); assertTrue(describeFrames(longArrayOf(5), 0).isNotEmpty()) }
}
