package app.absentmotion.pc

import app.absentmotion.library.Importer
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.cloud.CloudDevice
import app.absentmotion.library.cloud.CloudEngine
import app.absentmotion.library.cloud.CloudFiles
import app.absentmotion.library.cloud.DriveApi
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import app.absentmotion.ui.home.DeviceSend
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlin.random.Random

/** The exchange with the app's own project files, importer and packages: two devices, one Drive. */
class CloudProjectsTest {
    private val root = Files.createTempDirectory("cloud-projects").toFile()
    private val drive = FakeDrive()

    @After fun clean() { DeviceSend.importer = null; drive.close(); root.deleteRecursively() }

    private inner class Side(name: String, computer: Boolean) {
        val dir = File(root, name).apply { mkdirs() }
        val context = object : Context() {
            override val filesDir get() = File(dir, "files").apply { mkdirs() }
            override val cacheDir get() = File(dir, "cache").apply { mkdirs() }
        }
        val store = ProjectStore(context)
        val engine = CloudEngine(File(context.filesDir, "cloud"), CloudFiles(context, { null }, { false }), DriveApi({ "good" }, drive.base), CloudDevice(name, name, computer))

        fun sync() = runBlocking {
            DeviceSend.importer = { file -> Importer.forApp(context, store).import { file.inputStream() } }
            engine.flush()
            var rounds = 0
            while (engine.pass()) check(rounds++ < 20)
        }

        fun titles() = store.list().associate { it.title to it.id }
        fun scene(title: String): Scene = store.load(titles().getValue(title))!!
        fun change(title: String, change: (Scene) -> Scene) { val id = titles().getValue(title); store.save(id, change(store.load(id)!!)); engine.touched(id) }
    }

    private fun words(scene: Scene) = scene.node.children.single { it.name == "text" }.children.single { it.name == "content" }.text
    private fun Scene.saying(words: String) = Scene(node.copy(children = node.children.map { n -> if (n.name != "text") n else n.copy(children = n.children.map { if (it.name == "content") it.copy(text = words) else it }) }))
    private fun bytes(uri: String) = File(URI(uri)).readBytes()

    @Test fun projectsKeepTheirFilesAndWordsOnBothDevices() {
        val pc = Side("pc", true)
        val phone = Side("phone", false)
        val clip = File(root, "my clip.mp4").apply { writeBytes(Random(1).nextBytes(9 shl 20)) }
        val uri = clip.toURI().toString()
        val xml = """<scene title="Edit &amp; more" width="1080" height="1920" fps="30" totalTime="2000" bgcolor="#ff000000">""" +
            """<media uri="$uri" filename="my clip.mp4" type="video/mp4" size="${clip.length()}" width="1080" height="1920" duration="2000000" fps="30"/>""" +
            """<shape id="100" label="v" startTime="0" endTime="2000" fillType="media" mediaFillMode="fill" s=".rect" fillVideo="$uri" outTime="2000"><transform><location value="540,960"/></transform><property name="size" type="vec2" value="1080,1920"/></shape>""" +
            """<text id="200" label="t" startTime="0" endTime="2000" fillType="color" size="20" wrapWidth="900" align="center"><transform><location value="540,300"/></transform><fillColor value="#ffffffff"/><content>one</content></text></scene>"""
        pc.engine.touched(pc.store.create(Scene.parse(xml)))
        pc.sync()
        phone.sync()

        val arrived = phone.scene("Edit & more")
        assertEquals("one", words(arrived))
        val here = arrived.media.single()
        assertArrayEquals(clip.readBytes(), bytes(here.uri))
        assertEquals(clip.length(), here.size)
        assertFalse(arrived.isMissing(here.uri))
        assertEquals(here.uri, arrived.node.children.single { it.name == "shape" }["fillVideo"])
        assertTrue(phone.store.inMediaFolder(here.uri))

        phone.change("Edit & more") { it.saying("two") }
        phone.sync()
        pc.sync()
        assertEquals("two", words(pc.scene("Edit & more")))
        assertEquals("the computer goes on using its own file", uri, pc.scene("Edit & more").media.single().uri)
        assertEquals(1, pc.titles().size)

        pc.change("Edit & more") { it.saying("from pc") }
        phone.change("Edit & more") { it.saying("from phone") }
        pc.sync(); phone.sync(); pc.sync(); phone.sync()
        assertEquals(2, phone.titles().size)
        assertEquals("from phone", words(phone.scene("Edit & more")))
        val copy = phone.titles().keys.single { it != "Edit & more" }
        assertEquals("from pc", words(phone.scene(copy)))
        assertEquals(phone.titles().keys, pc.titles().keys)
        for (side in listOf(pc, phone)) for (title in side.titles().keys) assertArrayEquals("$title on ${side.dir.name}", clip.readBytes(), bytes(side.scene(title).media.single().uri))
        assertNotNull(phone.store.versions)

        // Deleting the first project leaves the copy its file.
        phone.store.delete(phone.titles().getValue("Edit & more"))
        assertArrayEquals(clip.readBytes(), bytes(phone.scene(copy).media.single().uri))
    }
}
