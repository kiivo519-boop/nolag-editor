package app.absentmotion.editor

import app.absentmotion.model.DrawTool
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.Stroke
import app.absentmotion.model.StrokePoint
import app.absentmotion.model.XmlNode
import app.absentmotion.model.drawnByFrames
import app.absentmotion.model.shows
import app.absentmotion.model.strokes
import app.absentmotion.model.trimmedTo
import app.absentmotion.model.withStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawnFramesTest {
    private val layer = Layer(XmlNode("drawing", mapOf("id" to "1", "startTime" to "1000", "endTime" to "2999")))
    private val scene = Scene(XmlNode("scene", mapOf("width" to "1080", "height" to "1920", "totalTime" to "4000", "fps" to "25"), listOf(layer.node)))
    private fun stroke(shown: IntRange?) = Stroke(listOf(StrokePoint(1f, 2f, 1f)), 0xFF112233.toInt(), DrawTool.Pen, 5f, shown = shown)

    @Test fun framesTileTheLayerWithoutGapsOrOverlaps() {
        val spans = (0..7).map { scene.drawnFrame(layer, 25 + it, 2)!! }
        assertEquals(listOf(0 until 80, 0 until 80, 80 until 160, 80 until 160, 160 until 240, 160 until 240, 240 until 320, 240 until 320), spans)
        assertNull(scene.drawnFrame(layer, 25, 2, step = -1))
        assertEquals(0 until 80, scene.drawnFrame(layer, 27, 2, step = -1))
    }

    @Test fun aStrokeRemembersItsFrame() {
        val drawn = layer.withStroke(stroke(80 until 160)).withStroke(stroke(null))
        assertTrue(drawn.drawnByFrames)
        assertFalse(layer.withStroke(stroke(null)).drawnByFrames)
        val (framed, always) = drawn.strokes
        assertEquals(80 until 160, framed.shown)
        assertEquals(listOf(false, true, true, false), listOf(79, 80, 159, 160).map(framed::shows))
        assertTrue(always.shows(0) && always.shows(5000))
    }

    @Test fun trimmingTheStartKeepsEachDrawingAtItsMoment() {
        val drawn = layer.withStroke(stroke(80 until 160))
        assertEquals(-120 until -40, drawn.trimmedTo(1200, 2999).strokes.single().shown)
        assertEquals(180 until 260, drawn.trimmedTo(900, 2999).strokes.single().shown)
        assertEquals(80 until 160, drawn.trimmedTo(1000, 2000).strokes.single().shown)
    }
}
