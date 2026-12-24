package app.absentmotion.library

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkLogTest {
    @Test fun theNewestWholeLinesAreKept() {
        assertEquals("one\ntwo\n", newestLines("one\ntwo\n", 100))
        assertEquals("three\n", newestLines("one\ntwo\nthree\n", 9))
        assertEquals("", newestLines("a line without an end", 5))
    }
}
