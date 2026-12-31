package app.absentmotion.media

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyPartsTest {
    private val second = 1_000_000L
    private val stamps = LongArray(401 * 60) { it * second / 60 }
    private fun keys(every: Int) = LongArray(401 / every + 1) { it * every * second }

    @Test fun aLongVideoIsCutAtItsKeyFrames() {
        val starts = CopyParts.starts(stamps, keys(4))
        assertEquals(0L, starts[0])
        assertTrue(starts.drop(1).all { it % (4 * second) == 0L })
        assertTrue(starts.toList().zipWithNext().all { (a, b) -> b - a in 10 * second..20 * second })
        assertTrue(starts.size in 25..41)
        assertEquals("a key frame only at the start: cut anywhere, at a frame", 0L, CopyParts.starts(stamps, longArrayOf(0L)).count { stamps.binarySearch(it) < 0 }.toLong())
        assertArrayEquals(longArrayOf(0L), CopyParts.starts(LongArray(600) { it * second / 60 }, keys(4)))
        assertEquals(0, CopyParts.starts(LongArray(0), LongArray(0)).size)
    }

    @Test fun thePartUnderThePlayheadComesFirstAndUnusedOnesLast() {
        val starts = LongArray(40) { it * 10 * second }
        val all = starts.indices.toList()
        val wish = Wish(listOf(95 * second..205 * second))
        assertEquals(listOf(9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20), CopyParts.shown(starts, all, wish))
        assertEquals(9, CopyParts.next(starts, all, wish))
        wish.nearUs = 153 * second
        assertEquals(15, CopyParts.next(starts, all, wish))
        assertEquals("after the end what lies before the playhead, nearest first", 14, CopyParts.next(starts, all - (15..20).toSet(), wish))
        assertEquals("then the rest", 21, CopyParts.next(starts, all - (9..20).toSet(), wish))
        assertNull(CopyParts.next(starts, emptyList(), wish))
        assertEquals(0, CopyParts.next(starts, all, null))
    }

    @Test fun partsAreFoundAgainByTheirNames() {
        val folder = File.createTempFile("parts", "").let { it.delete(); it.apply { mkdirs() } }
        try {
            CopyParts.file(folder, "abc", 1, 10 * second, Long.MAX_VALUE).writeText("x")
            CopyParts.file(folder, "abc", 0, 0, 10 * second).writeText("x")
            CopyParts.file(folder, "abcd", 0, 0, 10 * second).writeText("x")
            File(folder, "abc.mp4").writeText("x")
            val parts = CopyParts.read(folder, "abc")
            assertEquals(listOf(0, 1), parts.map { it.index })
            assertEquals("abc", CopyParts.keyOf(parts[0].file))
            assertTrue(-1L in parts[0] && 9 * second in parts[0])
            assertFalse(10 * second in parts[0])
            assertTrue(10 * second in parts[1])
        } finally { folder.deleteRecursively() }
    }

    @Test fun aPartMustHoldTheSameFrames() {
        val part = LongArray(600) { stamps[1200 + it] - 20 * second + it % 2 }
        assertTrue(CopyParts.sameFrames(stamps, 20 * second, 30 * second, part))
        assertFalse(CopyParts.sameFrames(stamps, 20 * second, 30 * second, part.copyOf(599)))
        assertFalse(CopyParts.sameFrames(stamps, 20 * second, 30 * second, LongArray(600) { part[it] + 5_000 }))
        val end = LongArray(stamps.size - 24_000) { stamps[24_000 + it] - 400 * second }
        assertTrue(CopyParts.sameFrames(stamps, 400 * second, Long.MAX_VALUE, end))
    }

    @Test fun aKeyPictureOfAnOpenGroupIsToldFromAWholeOne() {
        fun packet(vararg kinds: Int) = java.nio.ByteBuffer.wrap(kinds.flatMap { listOf(0, 0, 0, 1, it, 7, 7).map(Int::toByte) }.toByteArray())
        val avc = "video/avc"
        assertTrue(packet(0x67, 0x68, 0x65).let { it.standsAlone(avc, it.capacity()) })
        assertFalse(packet(0x67, 0x68, 0x06, 0x61).let { it.standsAlone(avc, it.capacity()) })
        assertTrue("other formats go by the mark of the file", packet(0x02).let { it.standsAlone("video/hevc", it.capacity()) })
    }
}
