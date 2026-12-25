package app.absentmotion.pc

import app.absentmotion.library.cloud.CloudDevice
import app.absentmotion.library.cloud.CloudEngine
import app.absentmotion.library.cloud.CloudFailure
import app.absentmotion.library.cloud.CloudLink
import app.absentmotion.library.cloud.CloudMedia
import app.absentmotion.library.cloud.CloudNews
import app.absentmotion.library.cloud.CloudPacked
import app.absentmotion.library.cloud.CloudProjects
import app.absentmotion.library.cloud.DriveApi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import kotlin.random.Random

/** Two devices and one Drive. A project here is a text file: its title, its words, then one line for each file it uses. */
class CloudEngineTest {
    private val root = Files.createTempDirectory("cloud").toFile()
    private val drive = FakeDrive()

    @After fun clean() { drive.close(); root.deleteRecursively() }

    private inner class Side(val name: String, computer: Boolean) : CloudProjects {
        val dir = File(root, name).apply { mkdirs() }
        val heard = ArrayList<CloudNews>()
        var clock = 0L
        var editor: String? = null
        var wifi = true
        var next = 0
        var engine = make(computer)

        fun make(computer: Boolean) = CloudEngine(File(dir, "cloud"), this, DriveApi({ drive.token }, drive.base), CloudDevice(name, name, computer), { heard += it }, now = { System.currentTimeMillis() + clock })

        fun file(id: String) = File(dir, "$id.txt")
        fun save(id: String, title: String, words: String, vararg uris: String) {
            file(id).writeText((listOf(title, words) + uris).joinToString("\n"))
            file(id).setLastModified(file(id).lastModified() + Random.nextInt(100_000))
            engine.touched(id)
        }
        fun clip(name: String, bytes: Int): String = File(dir, name).apply { writeBytes(Random(bytes).nextBytes(bytes)) }.toURI().toString()
        fun lines(id: String) = file(id).readLines()
        fun words() = dir.listFiles { f -> f.name.endsWith(".txt") }!!.associate { it.readLines().let { l -> l[0] to l[1] } }
        fun id(title: String) = dir.listFiles { f -> f.name.endsWith(".txt") }!!.single { it.readLines()[0] == title }.nameWithoutExtension
        fun sync() = runBlocking { engine.flush(); var i = 0; while (engine.pass()) check(i++ < 20) }

        override fun exists(id: String) = file(id).isFile
        override fun stamp(id: String) = file(id).takeIf { it.isFile }?.let { "${it.length()}:${it.lastModified()}" }
        override fun hash(id: String) = file(id).takeIf { it.isFile }?.readText()
        override fun isOpen(id: String) = editor == id
        override fun media(id: String) = lines(id).drop(2).map { CloudMedia(it, it.substringAfterLast('/'), if (".mp4" in it) "video/mp4" else "image/png", runCatching { File(URI(it)).length() }.getOrDefault(0)) }
        override suspend fun pack(id: String, names: Map<String, String>, out: File): CloudPacked {
            val lines = lines(id)
            out.writeText((lines.take(2) + lines.drop(2).map { names[it] ?: it }).joinToString("\n"))
            return CloudPacked(lines[0], media(id))
        }
        override suspend fun unpack(pack: File): String = "new${next++}".also { pack.copyTo(file(it)) }
        override fun link(id: String, links: Map<String, CloudLink>) = lines(id).let { l -> file(id).writeText((l.take(2) + l.drop(2).map { links[it]?.uri ?: it }).joinToString("\n")) }
        override fun arrived(id: String, uri: String) = Unit
        override suspend fun replace(id: String, from: String): Boolean { if (isOpen(id)) return false; file(from).copyTo(file(id), overwrite = true); file(from).delete(); return true }
        override fun rename(id: String, title: String) = file(id).writeText((listOf(title) + lines(id).drop(1)).joinToString("\n"))
        override fun delete(id: String) { file(id).delete() }
        override fun fileFor(id: String, name: String) = File(dir, "media/$id/$name")
        override fun thumbnail(id: String) = File(dir, "$id.png")
        override fun version(uri: String) = runCatching { File(URI(uri)) }.getOrNull()?.takeIf { it.isFile }?.let { "${it.length()}:${it.lastModified()}" }
        override fun open(uri: String) = runCatching { File(URI(uri)) }.getOrNull()?.takeIf { it.isFile }?.inputStream()
        override fun light(media: CloudMedia, out: File): Boolean { out.writeBytes("small ${media.name}".toByteArray()); return true }
        override fun freeBytes() = 1L shl 40
        override fun bigFiles() = wifi
        override fun copyTitle(title: String, fromComputer: Boolean) = title + if (fromComputer) " (PC)" else " (phone)"
    }

    private val pc = Side("pc", true)
    private val phone = Side("phone", false)
    private fun bytes(uri: String) = File(URI(uri)).readBytes()

    @Test fun `a project and its files reach the other device and come back changed`() {
        val clip = pc.clip("clip one.mp4", 14 shl 20)
        val picture = pc.clip("p.png", 300)
        phone.sync()
        assertEquals("nothing is in Drive yet", 0, phone.engine.shared)
        pc.save("a", "Edit", "one", clip, picture)
        pc.sync()
        phone.sync()
        assertEquals(listOf(1, 1), listOf(pc.engine.shared, phone.engine.shared))
        val id = phone.id("Edit")
        assertEquals("one", phone.lines(id)[1])
        assertArrayEquals(bytes(picture), bytes(phone.lines(id)[3]))
        assertArrayEquals("the original follows the small copy", bytes(clip), bytes(phone.lines(id)[2]))
        assertTrue(phone.engine.waiting.isEmpty())
        phone.save(id, "Edit", "two", *phone.lines(id).drop(2).toTypedArray())
        phone.sync()
        pc.sync()
        assertEquals("the computer keeps its own files", listOf("Edit", "two", clip, picture), pc.lines("a"))
        assertEquals(1, drive.files.values.count { it.properties.optString("part") == "full" && it.name == "clip%20one.mp4" })
        phone.sync(); pc.sync()
        assertEquals(mapOf("Edit" to "two"), pc.words())
        assertEquals(mapOf("Edit" to "two"), phone.words())
    }

    @Test fun `mobile internet brings the small copy only and it is never sent on as the original`() {
        val clip = pc.clip("c.mp4", 14 shl 20)
        pc.save("a", "Edit", "one", clip)
        pc.sync()
        phone.wifi = false
        phone.sync()
        val id = phone.id("Edit")
        val here = phone.lines(id)[2]
        assertEquals("small c.mp4", bytes(here).toString(Charsets.UTF_8))
        assertEquals(setOf(here), phone.engine.waiting)
        val copy = File(phone.dir, "copy.mp4").apply { writeBytes(bytes(here)) }.toURI().toString()
        phone.save("b", "Copy", "x", copy)
        phone.save(id, "Edit", "two", here)
        phone.sync()
        pc.sync()
        assertEquals(clip, pc.lines("a")[2])
        assertEquals("a copied small file still stands for the original", clip, pc.lines(pc.id("Copy"))[2])
        phone.wifi = true
        phone.editor = id
        phone.sync()
        assertEquals("nothing changes under an open project", "small c.mp4", bytes(here).toString(Charsets.UTF_8))
        phone.editor = null
        phone.sync()
        assertArrayEquals(bytes(clip), bytes(here))
        assertEquals(1, drive.files.values.count { it.properties.optString("part") == "full" })
    }

    @Test fun `changes on both devices keep both versions`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        val id = phone.id("Edit")
        pc.save("a", "Edit", "from pc")
        phone.save(id, "Edit", "from phone")
        pc.sync(); phone.sync(); pc.sync(); phone.sync(); pc.sync()
        assertEquals(mapOf("Edit" to "from phone", "Edit (PC)" to "from pc"), phone.words())
        assertEquals(phone.words(), pc.words())
        assertEquals(1, phone.heard.count { it is CloudNews.KeptBoth })
        assertEquals(0, pc.heard.count { it is CloudNews.KeptBoth })
        pc.save("a", "Edit", "later"); pc.sync(); phone.sync()
        assertEquals("later", phone.words()["Edit"])
    }

    @Test fun `both devices finding the clash at once settle down`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        val id = phone.id("Edit")
        pc.save("a", "Edit", "from pc"); phone.save(id, "Edit", "from phone")
        val before = drive.files.toMap()
        pc.sync()
        val fromPc = drive.files.toMap()
        // The phone sent its version without having seen the computer's.
        drive.files.clear(); drive.files += before; phone.sync()
        drive.files += fromPc
        pc.sync(); phone.sync(); pc.sync(); phone.sync(); pc.sync()
        val all = phone.words().values + pc.words().values
        assertTrue("from pc" in all && "from phone" in all)
        val count = drive.files.size
        repeat(3) { pc.sync(); phone.sync() }
        assertEquals("no endless copies", count, drive.files.size)
        assertEquals(phone.words().keys, pc.words().keys)
    }

    @Test fun `an open project is left alone and later work on it is kept beside`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        val id = phone.id("Edit")
        phone.editor = id
        pc.save("a", "Edit", "two"); pc.sync(); phone.sync(); phone.sync()
        assertEquals("one", phone.words()["Edit"])
        assertEquals(1, phone.heard.count { it is CloudNews.Newer })
        phone.save(id, "Edit", "mine"); phone.sync()
        assertEquals(mapOf("Edit" to "mine", "Edit (PC)" to "two"), phone.words())
    }

    @Test fun `an open project that is closed as it was gives way to the newer one`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        val id = phone.id("Edit")
        phone.editor = id
        pc.save("a", "Edit", "two"); pc.sync(); phone.sync()
        // The editor saves once more when it closes, with the same content.
        phone.save(id, "Edit", "one"); phone.sync()
        assertEquals(mapOf("Edit" to "one"), phone.words())
        phone.editor = null
        phone.sync(); pc.sync(); phone.sync()
        assertEquals(mapOf("Edit" to "two"), phone.words())
        assertEquals(mapOf("Edit" to "two"), pc.words())
    }

    @Test fun `a project opened just before it was replaced loses nothing`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        val id = phone.id("Edit")
        val seen = phone.hash(id)!!
        pc.save("a", "Edit", "two"); pc.sync(); phone.sync()
        assertEquals("two", phone.words()["Edit"])
        phone.engine.opened(id, seen)
        phone.save(id, "Edit", "one and more"); phone.sync()
        assertEquals(setOf("one and more", "two"), phone.words().values.toSet())
    }

    @Test fun `a cut upload goes on from where it stopped`() {
        val clip = pc.clip("c.mp4", 14 shl 20)
        pc.save("a", "Edit", "one", clip)
        drive.cutAfter = 5_000_000
        assertThrows(IOException::class.java) { pc.sync() }
        assertTrue("the project itself went first", drive.files.values.any { it.properties.optString("kind") == "head" })
        pc.engine = pc.make(true)
        pc.sync()
        assertEquals("the same upload was continued", 1, drive.sessions.values.count { it.properties.optString("part") == "full" })
        assertArrayEquals(bytes(clip), drive.files.values.single { it.properties.optString("part") == "full" }.bytes)
    }

    @Test fun `a project waits for its files, and comes without them when they stay away`() {
        val clip = pc.clip("c.mp4", 14 shl 20)
        pc.save("a", "Edit", "one", clip)
        drive.cutAfter = 5
        assertThrows(IOException::class.java) { pc.sync() }
        phone.sync()
        assertTrue(phone.words().isEmpty())
        phone.clock = 11 * 60_000
        phone.sync()
        val id = phone.id("Edit")
        assertFalse(File(URI(phone.lines(id)[2])).exists())
        phone.save(id, "Edit", "two", phone.lines(id)[2]); phone.sync()
        pc.sync()
        assertEquals("the file is known by its content although the phone never had it", listOf("Edit", "two", clip), pc.lines("a"))
        phone.sync()
        assertArrayEquals(bytes(clip), bytes(phone.lines(id)[2]))
    }

    @Test fun `a deleted project stays away until someone works on it`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        phone.delete(phone.id("Edit")); phone.sync(); phone.sync()
        assertTrue(phone.words().isEmpty())
        assertEquals("one", pc.words()["Edit"])
        pc.save("a", "Edit", "two"); pc.sync(); phone.sync()
        assertEquals("two", phone.words()["Edit"])
    }

    @Test fun `a third device takes the newest of several copies`() {
        pc.save("a", "Edit", "one"); pc.sync(); phone.sync()
        phone.save(phone.id("Edit"), "Edit", "two"); phone.sync()
        val other = Side("tablet", false)
        other.sync()
        assertEquals(mapOf("Edit" to "two"), other.words())
    }

    @Test fun `a head deleted in Drive is written anew and a refused token is renewed`() {
        pc.save("a", "Edit", "one"); pc.sync()
        drive.files.clear()
        pc.save("a", "Edit", "two"); pc.sync()
        assertEquals(1, drive.files.values.count { it.properties.optString("kind") == "head" })
        var renewed = 0
        drive.token = "fresh"
        val api = DriveApi({ again -> if (again) { renewed++; "fresh" } else "old" }, drive.base)
        assertEquals("someone@example.com", api.account().email)
        assertEquals(60L, api.account().free)
        assertEquals(2, renewed)
        assertTrue(assertThrows(CloudFailure::class.java) { DriveApi({ "bad" }, drive.base).list() }.signedOut)
    }
}
