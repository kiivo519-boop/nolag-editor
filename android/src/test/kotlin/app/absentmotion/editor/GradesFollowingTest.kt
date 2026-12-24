package app.absentmotion.editor

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Test

class GradesFollowingTest {
    private fun layer(id: Int, end: Int, kind: String = "shape", start: Int = 0, all: Boolean = false) =
        Layer(XmlNode(kind, listOfNotNull("id" to "$id", "startTime" to "$start", "endTime" to "$end", if (all) "gradesAll" to "true" else null).toMap()))

    private fun scene(vararg layers: Layer) = layers.fold(Scene.parse("""<scene width="100" height="100" fps="30" totalTime="0"/>""")) { s, l -> s.add(l) }
    private fun Scene.order() = layers.map { it.id.toInt() }
    private fun Scene.end(id: Long) = layer(id)!!.endTime

    @Test fun staysOverRowsThatAreAddedAndGrowsWithTheEdit() {
        val before = scene(layer(1, 3000), layer(9, 3000, all = true))
        val after = before.add(layer(2, 5000)).withGradesFollowing(before)
        assertEquals(listOf(1, 2, 9), after.order())
        assertEquals(5000, after.end(9))
        assertEquals(5000, after.totalTime)
        val longer = after.update(1) { it.withTimes(0, 8000) }.withGradesFollowing(after)
        assertEquals(8000, longer.end(9))
        val shorter = longer.update(1) { it.withTimes(0, 2000) }.withGradesFollowing(longer)
        assertEquals(5000, shorter.end(9))
        assertEquals(5000, shorter.totalTime)
    }

    @Test fun soundDoesNotGoUnderIt() {
        val before = scene(layer(1, 3000), layer(9, 3000, all = true))
        val after = before.add(layer(2, 3000, "audio")).withGradesFollowing(before)
        assertEquals(listOf(1, 9, 2), after.order())
    }

    @Test fun oneThatWasMovedOrCutByHandIsLeftAlone() {
        val before = scene(layer(1, 3000), layer(9, 3000, all = true))
        val cut = before.update(9) { it.withTimes(0, 1000) }.withGradesFollowing(before)
        assertEquals(1000, cut.end(9))
        assertEquals(1000, cut.add(layer(2, 5000)).withGradesFollowing(cut).end(9))
        val under = scene(layer(1, 3000), layer(9, 3000, all = true), layer(3, 3000))
        assertEquals(listOf(1, 9, 3, 4), under.add(layer(4, 3000)).withGradesFollowing(under).order())
        val dragged = under.withLayers(under.layers.sortedBy { it.id })
        assertEquals(listOf(1, 3, 9), dragged.order())
        assertEquals(listOf(1, 9, 3), under.withGradesFollowing(dragged).order())
    }
}
