package app.absentmotion.editor

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBeatMarksTest {
    private fun sound(id: Int, length: Int, vararg more: Pair<String, String>) =
        XmlNode("audio", mapOf("id" to "$id", "src" to "file:///$id.mp3", "startTime" to "0", "endTime" to "$length") + more)

    private fun scene(vararg nodes: XmlNode) = Scene(XmlNode("scene", mapOf("width" to "1080", "height" to "1920", "totalTime" to "9000", "fps" to "30"), nodes.toList()))

    @Test fun theLongestAudibleSongIsMarkedForEffectsThatFollowBeats() {
        val s = scene(sound(1, 900), sound(2, 8000), sound(3, 9000, "hidden" to "true"))
        assertEquals(2L, s.musicToMark("absent.schizomax")?.id)
        assertEquals(2L, s.musicToMark("absent.beatshake")?.id)
        assertNull(s.musicToMark("absent.blur"))
    }

    @Test fun marksTheUserAlreadyHasAreLeftAlone() {
        assertNull(scene(XmlNode("bookmark", mapOf("t" to "500")), sound(2, 8000)).musicToMark("absent.schizomax"))
        assertNull(scene().musicToMark("absent.schizomax"))
        assertTrue(readsBeats("absent.particles"))
    }
}
