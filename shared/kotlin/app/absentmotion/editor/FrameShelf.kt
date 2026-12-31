package app.absentmotion.editor

import app.absentmotion.model.Scene
import java.io.File
import java.security.MessageDigest
import java.util.BitSet

/**
 * Prepared frames of a project on the disk, with notes on what they were drawn from: opened again later, also after the phone closed the app,
 * they are used on wherever the project still looks the same.
 */
internal class FrameShelf(private val folder: File, projectId: String) {
    class Found(val store: FrameStore, val light: BitSet, /** The notes already speak of the scene as it is now. */ val current: Boolean)

    private val name = PREFIX + MessageDigest.getInstance("SHA-256").digest(projectId.toByteArray()).joinToString("") { "%02x".format(it) }.take(20)
    private val frames = File(folder, "$name.bin")
    private val notes = File(folder, "$name.txt")
    val size: Long get() = frames.length()

    /** [print] names everything but the scene that the frames depend on. */
    fun open(print: String, scene: Scene, room: Long): Found {
        makeRoom()
        val old = read(print)
        if (old == null) {
            notes.delete()
            return Found(FrameStore(0, room, frames, lasting = true), BitSet(), false)
        }
        val (before, light) = old
        val dirty = previewDirtyRanges(before, scene)
        val store = FrameStore(0, room, frames, lasting = true, reopen = true)
        if (dirty.isNotEmpty() || before.lastFrame > scene.lastFrame) store.removeWhere { frame -> dirty.any { frame in it } || frame > scene.lastFrame }
        dirty.forEach { light.clear(it.first.coerceAtLeast(0), it.last.coerceAtLeast(0) + 1) }
        return Found(store, light, dirty.isEmpty())
    }

    /** Writes down that every frame on the disk shows [scene]; called before a frame of a changed scene is added. */
    fun note(print: String, scene: Scene, light: BitSet) {
        val fresh = File(folder, "$name.new")
        val quick = light.toLongArray().joinToString(",") { it.toString(16) }
        fresh.writeText("$FORMAT\n${digest(print)}\n$quick\n${scene.node.toXml()}")
        if (!fresh.renameTo(notes)) { notes.delete(); check(fresh.renameTo(notes)) }
    }

    fun delete() { frames.delete(); notes.delete() }

    private fun read(print: String): Pair<Scene, BitSet>? {
        if (!frames.isFile || !notes.isFile) return null
        return runCatching {
            val (format, key, quick, xml) = notes.readText().split('\n', limit = 4)
            if (format != FORMAT || key != digest(print)) return null
            Scene.parse(xml) to BitSet.valueOf(quick.split(',').filter { it.isNotEmpty() }.map { it.toLong(16) }.toLongArray())
        }.getOrNull()
    }

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Frames of other projects stay while they are few: the last ones worked on. */
    private fun makeRoom() {
        var total = 0L
        val others = folder.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(".bin") && f != frames }.orEmpty().sortedByDescending { it.lastModified() }
        for ((k, other) in others.withIndex()) {
            total += other.length()
            if (k >= OTHERS || total > OTHERS_BYTES) { other.delete(); File(folder, other.name.removeSuffix(".bin") + ".txt").delete() }
        }
    }

    companion object {
        const val PREFIX = CACHE_PREFIX + "of-"
        private const val FORMAT = "frames 1"
        private const val OTHERS = 3
        private const val OTHERS_BYTES = 512L shl 20
    }
}
