package app.absentmotion.pc

import androidx.compose.ui.unit.IntSize
import app.absentmotion.editor.PlayTrace
import app.absentmotion.engine.EngineThread
import app.absentmotion.engine.PreviewView
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** An edit of many short cuts, played for the first time: how long its picture stands still. Only on request, for comparing two versions. */
class CutsTimingTest {
    private val out = File("build/cuts").canonicalFile.also { it.mkdirs() }

    private fun clip(name: String, codec: List<String>, seconds: Int): File = out.resolve(name).also { file ->
        if (!file.isFile) check(ProcessBuilder(listOf(app.absentmotion.Judge.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30:duration=$seconds") + codec + listOf("-pix_fmt", "yuv420p", file.path)).start().waitFor() == 0)
    }

    private fun scene(files: List<File>, cuts: Int, length: Int): String {
        val layers = (0 until cuts).joinToString("\n") { k ->
            val file = files[k % files.size]
            """<shape id="${k + 1}" startTime="${k * length}" endTime="${(k + 1) * length - 1}" fillType="media" fillVideo="${file.absolutePath}" inTime="${(k * 7919) % 18_000}" outTime="${(k * 7919) % 18_000 + length}" mediaFillMode="fill" s=".rect">
    <transform><location value="960,540,0" /></transform><property name="size" type="vec2" value="1920,1080" /></shape>"""
        }
        return """<scene title="Cuts" width="1920" height="1080" bgcolor="#ff000000" totalTime="${cuts * length - 1}" fps="60">
${files.joinToString("\n") { """<media uri="${it.absolutePath}" type="video/mp4" orientation="0" duration="20000000" width="1920" height="1080" />""" }}
$layers
</scene>"""
    }

    @Test fun firstPlayOfManyCuts() {
        assumeTrue("set AM_TIMING=1 to run", System.getenv("AM_TIMING") != null)
        val h264 = listOf("-c:v", "libx264", "-preset", "fast", "-g", "60")
        val one = clip("one.mp4", h264, 20)
        val two = clip("two.mp4", listOf("-c:v", "libx264", "-preset", "fast", "-g", "30", "-vf", "hue=h=90"), 20)
        val three = clip("three.mp4", listOf("-c:v", "libx264", "-preset", "fast", "-g", "90", "-vf", "hue=h=200"), 20)
        for ((name, files) in listOf("one file" to listOf(one), "three files" to listOf(one, two, three))) for (length in listOf(400, 200)) {
            val cuts = 6000 / length
            val engine = EngineThread(0xff000000.toInt())
            try {
                engine.setScene(Scene.parse(scene(files, cuts, length)))
                engine.attachDesktop(this, 1, IntSize(960, 540))
                runBlocking { engine.awaitMedia() }
                fun view(k: Int) = engine.setView(PreviewView(k * 1000 / 60, 0.5f, 0f, 0f, handles = 0))
                val first = view(0)
                val until = System.nanoTime() + 20_000_000_000L
                while (engine.rendered.value.serial < first && System.nanoTime() < until) Thread.sleep(1)
                Thread.sleep(300)
                engine.setPlaying(true)
                val start = System.nanoTime()
                var late = 0
                var still = 0
                var longest = 0
                var slowest = 0L
                val frames = cuts * length * 60 / 1000
                var shown = 0
                for (k in 0 until frames) {
                    if (System.nanoTime() - start > 30_000_000_000L) break
                    shown++
                    val before = PlayTrace.late
                    val serial = view(k)
                    val asked = System.nanoTime()
                    val next = start + (k + 1) * 1_000_000_000L / 60
                    while (System.nanoTime() < next || engine.rendered.value.serial < serial && System.nanoTime() - asked < 250_000_000L) Thread.sleep(0, 200_000)
                    slowest = maxOf(slowest, System.nanoTime() - asked)
                    if (PlayTrace.late > before) { late++; still++ } else still = 0
                    longest = maxOf(longest, still)
                }
                val took = (System.nanoTime() - start) / 1e9
                println("CUTS $name, a cut every $length ms: $shown of $frames frames in %.1f s, %d late, longest stand %d frames, slowest frame %.0f ms".format(took, late, longest, slowest / 1e6))
            } finally {
                engine.close()
            }
        }
    }
}
