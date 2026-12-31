package app.absentmotion.pc

import android.content.Desk
import android.net.Uri
import app.absentmotion.effects.EffectCatalog
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Smoothing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** Saves exported pictures of many small projects, so that two versions can be laid over each other. Only on request: tools/desk_compare.py. */
class PicturesTest {
    private val image = Uri.fromFile(File("../testdata/media/test-image.jpg").absoluteFile).toString()
    private val video = Uri.fromFile(File("../testdata/media/test-video.mp4").absoluteFile).toString()
    private val blur = """<effect id="absent.motionblur" hidden="false"/>"""

    private fun scene(body: String) = """<scene title="mb" width="1080" height="1920" fps="30" totalTime="1000" bgcolor="#ff000000">""" +
        """<media uri="$image" type="image/jpeg" width="1280" height="720"/><media uri="$video" type="video/mp4" width="1280" height="720" duration="5000000" fps="25"/>""" +
        body + "</scene>"

    private fun layer(id: Int, transform: String, size: String = "300,200", fill: String = "image", extra: String = "", attrs: String = "") =
        """<shape id="$id" startTime="0" endTime="999" ${when (fill) {
            "image" -> "fillType=\"media\" fillImage=\"$image\" mediaFillMode=\"stretch\""
            "video" -> "fillType=\"media\" fillVideo=\"$video\" outTime=\"1000\" mediaFillMode=\"stretch\""
            else -> "fillType=\"color\""
        }} s=".rect"$attrs><transform>$transform</transform><fillColor value="#ffffffff"/><property name="size" type="vec2" value="$size"/>$extra</shape>"""

    private val moving = """<location><kf t="0" v="300,960,0"/><kf t="1" v="780,960,0"/></location>"""


    private val shake = """<effect id="absent.autoshake" hidden="false"><property name="magnitude" type="float" value="60"/><property name="frequency" type="float" value="6"/></effect>"""
    private val zoom = """<location value="540,960,0"/><scale><kf t="0" v="1.2,1.2"/><kf t="1" v="2.4,2.4"/></scale>"""
    private val turn = """<location value="540,960,0"/><rotation><kf t="0" v="0"/><kf t="1" v="180"/></rotation>"""
    private val pan = """<location><kf t="0" v="140,960,0"/><kf t="1" v="940,960,0"/></location><scale value="1.6,1.6"/>"""
    private val flash = """<effect id="absent.blur" hidden="false"><property name="strength" type="float"><kf t="0.45" v="0"/><kf t="0.55" v="40"/></property></effect>"""

    private fun fx(vararg ids: String) = ids.joinToString("") { """<effect id="absent.$it" hidden="false"/>""" }
    private fun group(transform: String, inner: String, extra: String = blur) = """<embedScene id="10" label="Group" startTime="0" endTime="999"><transform>$transform</transform>""" +
        """<scene width="1080" height="1920" fps="30" totalTime="1000" bgcolor="#00000000">$inner</scene>$extra</embedScene>"""

    /** Motion Blur in the ways it is used in edits. */
    private fun blurs(): Map<String, String> = linkedMapOf(
        "picture moving" to layer(1, moving, extra = blur),
        "picture far and fast" to layer(1, """<location><kf t="0" v="-1500,960,0"/><kf t="1" v="2500,960,0"/></location>""", "540,500", extra = blur),
        "video zooming" to layer(1, zoom, "540,960", "video", blur),
        "video turning" to layer(1, turn, "540,960", "video", blur),
        "video panning" to layer(1, pan, "540,960", "video", blur),
        "video shaking" to layer(1, """<location value="540,960,0"/><scale value="1.3,1.3"/>""", "540,960", "video", shake + blur),
        "video fading in" to layer(1, pan + """<opacity><kf t="0.4" v="0"/><kf t="0.6" v="1"/></opacity>""", "540,960", "video", blur),
        "tiles and shake" to layer(1, """<location value="540,960,0"/>""", "540,960", "video", fx("tiles") + shake + blur),
        "tiles and zoom" to layer(1, zoom, "540,960", "video", fx("tiles") + blur),
        "deep glow and shake" to layer(1, """<location value="540,960,0"/>""", "540,960", "video", fx("deepglow") + shake + blur),
        "deep glow and zoom" to layer(1, zoom, "300,200", extra = fx("deepglow") + blur),
        "blur, colour and pan" to layer(1, pan, "540,960", "video", fx("huesaturation", "blur", "vignette") + blur),
        "wave warp and zoom" to layer(1, zoom, "540,960", "video", fx("wavewarp") + blur),
        "a flash while panning" to layer(1, pan, "540,960", "video", flash + blur),
        "glow while panning" to layer(1, moving, extra = fx("glow") + blur),
        "colour split and shake" to layer(1, """<location value="540,960,0"/>""", "540,960", "video", fx("rgbsplit") + shake + blur),
        "screen blend" to layer(2, """<location value="540,960,0"/>""", "540,960") + layer(1, moving, extra = fx("blur") + blur, attrs = " blending=\"screen\""),
        "group moving" to group(moving, layer(11, """<location value="540,960,0"/>""")),
        "group zooming, tiles inside" to group(zoom, layer(11, """<location value="540,960,0"/>""", "540,960", "video", fx("tiles"))),
        "group moving, movement inside" to group(moving, layer(11, turn)),
        "blurred in a group" to group("""<location value="540,960,0"/><scale value="0.8,0.8"/>""", layer(11, moving, extra = fx("blur") + blur), ""),
        "tiles blurred in a group" to group("""<location value="540,960,0"/><scale value="0.8,0.8"/>""", layer(11, pan, "540,960", "video", fx("tiles") + blur), ""),
        "text sized box" to layer(1, moving, "40,30", "color", blur),
    ).mapKeys { "blur: " + it.key }.mapValues { scene(it.value) }

    /** Every effect as it comes, on a video in the middle. */
    private fun effects(): Map<String, String> = EffectCatalog.read(Desk.context).definitions.map { it.key }.distinct().associate { key ->
        "effect: $key" to scene(layer(1, """<location value="540,960,0"/>""", "540,700", "video", """<effect id="absent.$key" hidden="false"/>"""))
    }

    private fun projects(): Map<String, String> = File("../testdata/scenes").listFiles().orEmpty().filter { it.extension == "xml" }.sorted().associate { file ->
        "project: ${file.nameWithoutExtension}" to file.readText().replace("\"testdata/", "\"" + File("../testdata").canonicalFile.toURI().toString().replaceFirst("file:/", "file:///") + "/")
    }

    @Test fun save() = runBlocking {
        val out = File(System.getenv("AM_PICTURES") ?: return@runBlocking assumeTrue("set AM_PICTURES to a folder to run", false)).also { it.mkdirs() }
        val only = System.getenv("AM_PICTURES_ONLY").orEmpty()
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val w = 540
            val h = 960
            for ((name, xml) in blurs() + projects() + effects()) {
                if (!name.startsWith(only)) continue
                val pixels = engine.exportSession(xml, Smoothing(), 30) {
                    still(467, w, h)
                    val started = System.nanoTime()
                    val drawn = still(500, w, h)
                    println("PICTURE\t$name\t%.1f".format((System.nanoTime() - started) / 1e6))
                    drawn
                }
                if (pixels == null) { println("PICTURE\t$name\tnone"); continue }
                val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    image.setRGB(x, y, (pixels[i + 3].toInt() and 255 shl 24) or (pixels[i].toInt() and 255 shl 16) or (pixels[i + 1].toInt() and 255 shl 8) or (pixels[i + 2].toInt() and 255))
                }
                ImageIO.write(image, "png", out.resolve(name.replace(Regex("[^A-Za-z0-9]+"), "-") + ".png"))
            }
        } finally { engine.close() }
    }
}
