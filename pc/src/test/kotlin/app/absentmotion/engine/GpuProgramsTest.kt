package app.absentmotion.engine

import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GpuProgramsTest {
    private fun scene(layers: String) = Scene.parse("<scene width=\"640\" height=\"360\" fps=\"60\" totalTime=\"20000\">$layers</scene>")
    private fun shape(id: Int, from: Int, to: Int) = "<shape id=\"$id\" label=\"s\" startTime=\"$from\" endTime=\"$to\" s=\".rect\"><transform><location value=\"320,180,0\"/></transform></shape>"

    @Test fun everyLayerIsSeenAndWhatPlaysNextComesFirst() {
        val moments = warmMoments(scene(shape(1, 0, 4000) + shape(2, 9000, 9400) + shape(3, 15000, 20000)), 8000)
        assertTrue("$moments", moments.size in 4..WARM_MOMENTS)
        assertTrue("$moments", moments.first() >= 8000 && moments.last() < 8000)
        for (part in listOf(0..4000, 9000..9400, 15000..20000)) assertTrue("$part in $moments", moments.any { it in part })
        assertEquals(moments.distinct(), moments)
    }

    @Test fun aLongProjectIsOnlySampled() {
        val moments = warmMoments(scene((1..200).joinToString("") { shape(it, it * 90, it * 90 + 80) }), 0)
        assertEquals(WARM_MOMENTS, moments.size)
        assertTrue(moments.first() < 1000 && moments.last() > 15000)
    }

    @Test fun anEmptyProjectIsFine() = assertTrue(warmMoments(scene(""), 0).size <= 1)
}
