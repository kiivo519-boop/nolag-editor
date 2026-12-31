package app.absentmotion.editor

import app.absentmotion.model.Scene
import java.io.File
import java.util.BitSet
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameShelfTest {
    private val folder = File.createTempFile("shelf", "").apply { delete(); mkdirs() }
    private val room = 1L shl 20

    @After fun clean() { folder.deleteRecursively() }

    private fun scene(second: String = "", extra: String = "") = Scene.parse("<scene width=\"100\" height=\"100\" fps=\"30\" totalTime=\"5999\">" +
        "<shape id=\"1\" startTime=\"0\" endTime=\"2999\"/><shape id=\"2\" startTime=\"4000\" endTime=\"5999\">$second</shape>$extra</scene>")

    private fun picture(frame: Int, size: Int = 100 + frame % 7) = ByteArray(size) { (frame + it).toByte() }

    private fun filled(print: String = "a", scene: Scene = scene(), project: String = "p"): FrameStore {
        val shelf = FrameShelf(folder, project)
        val found = shelf.open(print, scene, room)
        shelf.note(print, scene, BitSet().apply { set(100, 104) })
        for (frame in 0..90) assertTrue(found.store.put(frame, picture(frame)))
        for (frame in 130..179) assertTrue(found.store.put(frame, picture(frame)))
        return found.store
    }

    @Test fun framesAreThereAgainAfterTheAppWasKilled() {
        filled() // Never closed, as when the phone ends the app.
        val found = FrameShelf(folder, "p").open("a", scene(), room)
        assertTrue(found.current)
        assertEquals(141, found.store.count)
        assertEquals(listOf(0..90, 130..179), found.store.runs())
        for (frame in listOf(0, 45, 90, 130, 179)) assertArrayEquals(picture(frame), found.store[frame])
        assertTrue(found.light[102] && !found.light[104])
    }

    @Test fun theyAreThereAgainAfterTheProjectWasClosed() {
        filled().close(delete = false)
        assertEquals(141, FrameShelf(folder, "p").open("a", scene(), room).store.count)
        assertEquals("another project has its own", 0, FrameShelf(folder, "q").open("a", scene(), room).store.count)
        assertEquals(141, FrameShelf(folder, "p").open("a", scene(), room).store.count)
    }

    @Test fun onlyWhatChangedSinceIsMissing() {
        filled().close(delete = false)
        val now = scene("<fillColor value=\"#ff00ff00\"/>", "<audio id=\"9\" startTime=\"0\" endTime=\"900\"/>")
        val found = FrameShelf(folder, "p").open("a", now, room)
        assertEquals(listOf(0..90), found.store.runs())
        assertFalse(found.current)
        // Killed before the notes were renewed: a frame of the new scene must not pass for one of the old.
        assertTrue(found.store.put(150, picture(1)))
        assertNull(FrameShelf(folder, "p").open("a", now, room).store[150])
        assertEquals(listOf(0..90), FrameShelf(folder, "p").open("a", scene(), room).store.runs().take(1))
    }

    @Test fun anotherSettingBeginsAnew() {
        filled().close(delete = false)
        assertEquals(0, FrameShelf(folder, "p").open("b", scene(), room).store.count)
        assertEquals(0, FrameShelf(folder, "p").open("a", scene(), room).store.count)
    }

    @Test fun roomOfTakenOutFramesIsUsedAgainAndMarkedSo() {
        val store = filled()
        store.removeWhere { it in 10..20 }
        for (frame in 300..305) assertTrue(store.put(frame, picture(frame, 90)))
        val again = FrameShelf(folder, "p").open("a", Scene.parse(scene().node.toXml().replace("5999", "20000")), room).store
        assertFalse(15 in again)
        assertArrayEquals(picture(21), again[21])
        val same = File(folder, "x.bin")
        FrameStore(0, room, same, lasting = true).use { }
        assertFalse(same.exists())
    }

    @Test fun aFileThatBreaksOffIsUsedUpToThere() {
        filled()
        val file = folder.listFiles()!!.first { it.name.endsWith(".bin") }
        java.io.RandomAccessFile(file, "rw").use { it.setLength(file.length() - 50) }
        val found = FrameShelf(folder, "p").open("a", scene(), room).store
        assertEquals(140, found.count)
        assertTrue(found.put(179, picture(179)))
        assertArrayEquals(picture(179), FrameShelf(folder, "p").open("a", scene(), room).store[179])
    }

    @Test fun framesOfOldProjectsDoNotPileUp() {
        for (k in 1..8) filled(project = "p$k").close(delete = false)
        assertTrue(folder.listFiles()!!.count { it.name.endsWith(".bin") } <= 4)
        assertEquals(folder.listFiles()!!.count { it.name.endsWith(".bin") }, folder.listFiles()!!.count { it.name.endsWith(".txt") })
    }
}
