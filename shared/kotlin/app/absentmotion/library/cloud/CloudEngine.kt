package app.absentmotion.library.cloud

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A file a project uses, as the project names it. */
class CloudMedia(val uri: String, val name: String, val type: String, val size: Long)

class CloudPacked(val title: String, val media: List<CloudMedia>)

class CloudLink(val uri: String, val size: Long, val present: Boolean)

/** What the exchange needs from the app that holds the projects. */
interface CloudProjects {
    fun exists(id: String): Boolean
    /** Changes whenever the saved project does; null when there is none. */
    fun stamp(id: String): String?
    fun hash(id: String): String?
    fun isOpen(id: String): Boolean
    fun media(id: String): List<CloudMedia>
    /** Writes the project without its files; each file named in [names] is written as that name. */
    suspend fun pack(id: String, names: Map<String, String>, out: File): CloudPacked
    /** Brings a packed project in as a new one and answers its id. */
    suspend fun unpack(pack: File): String
    /** Points the names given to [pack] at files on this device. */
    fun link(id: String, links: Map<String, CloudLink>)
    fun arrived(id: String, uri: String)
    /** Puts the project [from] in the place of [id], keeping an earlier version of it; false when it has been opened meanwhile. */
    suspend fun replace(id: String, from: String): Boolean
    fun rename(id: String, title: String)
    fun delete(id: String)
    fun fileFor(id: String, name: String): File
    fun thumbnail(id: String): File
    fun version(uri: String): String?
    fun open(uri: String): InputStream?
    /** Makes a small copy with the same frames and sound; false when this file has none. */
    fun light(media: CloudMedia, out: File): Boolean
    fun freeBytes(): Long
    /** Whether whole originals may travel over the present network. */
    fun bigFiles(): Boolean
    fun copyTitle(title: String, fromComputer: Boolean): String
}

class CloudDevice(val id: String, val name: String, val computer: Boolean)

sealed interface CloudNews {
    class Arrived(val title: String) : CloudNews
    class KeptBoth(val title: String, val copy: String) : CloudNews
    class Newer(val title: String, val computer: Boolean) : CloudNews
}

enum class CloudWork { Idle, Projects, LightUp, OriginalUp, Down }

class CloudProgress(val work: CloudWork, val done: Long, val total: Long)

/** Thrown inside a pass to start it again, for a project that has just changed. */
private class Hurry : RuntimeException()

/**
 * Keeps projects the same on all devices of one account, through files this app makes in the user's Drive.
 *
 * Each device writes only its own copy of a project, with the list of versions that copy grew from. A device takes
 * over another's copy when its own is one of those versions; when both changed, both stay, one of them as a new project.
 */
class CloudEngine(
    private val dir: File, private val projects: CloudProjects, private val drive: DriveApi, private val device: CloudDevice,
    private val news: (CloudNews) -> Unit = {}, private val progress: (CloudProgress) -> Unit = {}, private val checkStop: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val state = CloudState(File(dir, "state.json"))
    private val incoming = File(dir, "incoming")
    private val work = File(dir, "work")
    private val touched = ConcurrentHashMap<String, Touch>()
    private val opened = ConcurrentHashMap<String, String>()
    private val told = HashSet<String>()

    init { listOf(incoming, work).forEach { it.mkdirs() }; work.listFiles()?.forEach { it.delete() }; incoming.listFiles()?.filter { now() - it.lastModified() > KEEP_PARTS_MS }?.forEach { it.delete() } }

    /** The project [id] was saved; it takes part from now on. */
    fun touched(id: String) { touched.compute(id) { _, was -> Touch(was?.first ?: now(), now()) } }

    /** The editor holds the project [id] with this content. */
    fun opened(id: String, hash: String) { opened[id] = hash }

    fun flush() { touched.keys.forEach { touched[it] = Touch(0L, 0L) } }

    /** A project is sent once it rests, and now and then while it is being changed without a pause. */
    private class Touch(val first: Long, val last: Long)

    private fun due(touch: Touch): Boolean = now() - touch.last >= SETTLE_MS || now() - touch.first >= AT_MOST_MS

    val restless: Boolean get() = touched.isNotEmpty()
    /** A project has changes that are not sent yet. */
    val owes: Boolean get() = restless || sending
    @Volatile private var sending = false
    /** Files are still to be sent. */
    @Volatile var busy = false
        private set

    /** How many of the projects here are also in Drive. */
    @Volatile var shared = 0
        private set

    fun hurried(): Boolean = touched.values.any(::due)

    /** Files of which this device has no original yet. */
    val waiting: Set<String> get() = state.waiting

    private fun hurry() { checkStop(); if (hurried()) throw Hurry() }

    /** One round: send what changed, take what others changed, then move files. Answers whether it wants another round at once. */
    suspend fun pass(): Boolean = try {
        checkStop()
        beforeReplacing()
        forgetDeleted()
        sendProjects()
        progress(CloudProgress(CloudWork.Projects, 0, 0))
        val shelf = Shelf(drive.list())
        shelf.heads.forEach { (project, heads) -> take(project, heads, shelf) }
        sendProjects(shelf)
        files(shelf)
        shared = state.tracks.values.count { it.version.isNotEmpty() }
        progress(CloudProgress(CloudWork.Idle, 0, 0))
        false
    } catch (_: Hurry) { true }

    private inner class Shelf(files: List<DriveFile>) {
        var folder: String? = files.firstOrNull { it.properties["kind"] == "folder" }?.id
        val heads: Map<String, List<DriveFile>> = files.filter { it.properties["kind"] == "head" && !it.properties["p"].isNullOrEmpty() && !it.properties["v"].isNullOrEmpty() }.groupBy { it.properties.getValue("p") }
        val full = HashMap<String, DriveFile>()
        val light = HashMap<String, DriveFile>()

        init {
            for (file in files) if (file.properties["kind"] == "media") {
                val sha = file.properties["sha"] ?: continue
                if (file.properties["part"] == "light") light[sha] = file else if (file.sha256 == sha) full[sha] = file
            }
        }
    }

    private fun folder(shelf: Shelf?): String =
        shelf?.folder ?: (shelf ?: Shelf(drive.list())).folder ?: drive.folder(FOLDER).also { shelf?.folder = it }

    // Which projects changed here

    private fun beforeReplacing() {
        for ((id, hash) in opened.entries.map { it.key to it.value }) {
            opened.remove(id, hash)
            val track = state.tracks[id] ?: continue
            val before = track.before ?: continue
            if (hash == before.hash && hash != track.hash) {
                track.version = before.version
                track.hash = before.hash
                track.history = LinkedHashSet(before.history)
                track.before = null
                track.stamp = ""
                state.save()
            }
        }
    }

    private fun forgetDeleted() {
        val lost = state.tracks.keys.filter { !projects.exists(it) }
        for (id in lost) state.tracks.remove(id)?.let { state.gone[it.project] = LinkedHashSet(it.history) }
        if (lost.isNotEmpty()) state.save()
    }

    private fun changed(id: String, track: Track): Boolean {
        val stamp = projects.stamp(id) ?: return false
        if (stamp == track.stamp) return false
        val hash = projects.hash(id) ?: return false
        if (hash != track.hash) return true
        track.stamp = stamp
        return false
    }

    private fun mint(id: String, track: Track) {
        track.version = newVersion()
        track.history += track.version
        track.hash = projects.hash(id).orEmpty()
        track.stamp = projects.stamp(id).orEmpty()
        track.sent = false
        while (track.history.size > HISTORY) track.history.remove(track.history.first())
    }

    private suspend fun sendProjects(shelf: Shelf? = null) {
        val ready = touched.filterValues(::due).toMap()
        if (ready.isNotEmpty()) sending = true
        for ((id, at) in ready) {
            if (projects.exists(id) && id !in state.tracks) state.tracks[id] = Track(UUID.randomUUID().toString().replace("-", ""))
            touched.remove(id, at)
        }
        for ((id, track) in state.tracks.entries.map { it.key to it.value }) {
            checkStop()
            if (!touched.containsKey(id) && (track.version.isEmpty() || changed(id, track))) mint(id, track)
            if (!track.sent) { sending = true; send(id, track, shelf) }
        }
        sending = false
        state.save()
    }

    private suspend fun send(id: String, track: Track, shelf: Shelf?) {
        if (!projects.exists(id) || track.version.isEmpty()) return
        val shas = LinkedHashMap<String, Pair<CloudMedia, String>>()
        val held = projects.media(id)
        for (media in held) shaOf(media)?.let { shas[media.uri] = media to it }
        track.uses = held.mapTo(LinkedHashSet()) { it.uri }
        state.save()
        val pack = File(work, "project.absproj")
        val zip = File(work, "head.zip")
        try {
            val packed = projects.pack(id, shas.mapValues { (_, v) -> NAME + v.second }, pack)
            val about = JSONObject().put("format", 1).put("project", track.project).put("version", track.version).put("history", JSONArray(track.history.toList()))
                .put("title", packed.title).put("device", device.name).put("computer", device.computer)
                .put("media", JSONArray(shas.values.distinctBy { it.second }.map { (media, sha) ->
                    JSONObject().put("sha", sha).put("name", media.name).put("type", media.type).put("size", state.held[media.uri]?.size?.takeIf { it > 0 } ?: media.size)
                }))
            ZipOutputStream(zip.outputStream().buffered()).use { out ->
                out.add("sync.json") { it.write(about.toString().toByteArray()) }
                out.add("project.absproj") { o -> pack.inputStream().use { it.copyTo(o) } }
                projects.thumbnail(id).takeIf { it.isFile }?.let { picture -> out.add("picture.png") { o -> picture.inputStream().use { it.copyTo(o) } } }
            }
            val properties = mapOf("kind" to "head", "p" to track.project, "v" to track.version, "d" to device.id)
            val name = packed.title.take(80) + " (" + device.name.take(40) + ").softmotion"
            val home = if (track.head.isEmpty()) folder(shelf) else ""
            val file = try {
                drive.put(track.head.ifEmpty { null }, home, name, properties, zip)
            } catch (e: CloudFailure) {
                if (!e.lost || track.head.isEmpty()) throw e
                drive.put(null, folder(shelf), name, properties, zip)
            }
            track.head = file.id
            track.sent = true
            state.save()
        } finally { pack.delete(); zip.delete() }
    }

    /** The original's name by content, also where only a small copy of it is here. */
    private fun shaOf(media: CloudMedia): String? {
        val held = state.held[media.uri]
        if (held?.have == Have.None && projects.version(media.uri) == null) return held.sha
        val stamp = projects.version(media.uri) ?: return held?.sha
        if (held != null && held.stamp == stamp) return held.sha
        val found = projects.open(media.uri)?.use(::digest) ?: return null
        val original = state.lights[found]
        val size = if (original == null) media.size else state.held.values.firstOrNull { it.sha == original && it.size > 0 }?.size ?: 0L
        state.held[media.uri] = Held(original ?: found, stamp, if (original == null) Have.Full else Have.Light, media.name, media.type, size)
        return original ?: found
    }

    private fun digest(input: InputStream): String {
        val sum = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 17)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            sum.update(buffer, 0, n)
            checkStop()
        }
        return sum.digest().joinToString("") { "%02x".format(it) }
    }

    // What other devices changed

    private class Bundle(val zip: File, val about: JSONObject, val head: DriveFile) {
        val version: String = head.properties.getValue("v")
        val history: Set<String> = about.optJSONArray("history").strings().toSet() + version
        val title: String = about.optString("title")
        val computer: Boolean = about.optBoolean("computer")
        val media: List<CloudMedia> = about.optJSONArray("media")?.let { list -> (0 until list.length()).map { list.getJSONObject(it) } }.orEmpty()
            .filter { Sha.matches(it.optString("sha")) }.map { CloudMedia(it.optString("sha"), it.optString("name"), it.optString("type"), it.optLong("size")) }
    }

    private fun read(head: DriveFile): Bundle? {
        val zip = File(incoming, "head-${safe(head.id)}-${safe(head.properties.getValue("v"))}.zip")
        if (!zip.isFile) {
            val part = File(incoming, zip.name + ".part")
            part.delete()
            drive.download(head.id, part) { checkStop() }
            if (head.sha256.isNotEmpty() && part.inputStream().use(::digest) != head.sha256) { part.delete(); return null }
            if (!part.renameTo(zip)) throw IOException("Cannot keep ${zip.name}")
        }
        return runCatching {
            ZipFile(zip).use { file -> Bundle(zip, JSONObject(file.getInputStream(file.getEntry("sync.json")).use { it.readBytes().toString(Charsets.UTF_8) }), head) }
        }.getOrElse { zip.delete(); null }
    }

    private suspend fun take(project: String, heads: List<DriveFile>, shelf: Shelf) {
        val here = state.tracks.entries.firstOrNull { it.value.project == project }
        val known: Set<String> = here?.value?.history ?: state.gone[project] ?: emptySet()
        val bundles = heads.filter { it.properties["v"] !in known }.mapNotNull { hurry(); read(it) }.distinctBy { it.version }
        val newest = bundles.filter { a -> bundles.none { b -> b !== a && a.version in b.history } }
        for (bundle in newest) apply(project, bundle, shelf)
        bundles.filter { b -> state.tracks.values.any { it.project == project && b.version in it.history } }.forEach { it.zip.delete() }
    }

    private suspend fun apply(project: String, bundle: Bundle, shelf: Shelf) {
        hurry()
        val id = state.tracks.entries.firstOrNull { it.value.project == project }?.key
        val track = id?.let { state.tracks.getValue(it) }
        if (track != null && bundle.version in track.history) return
        val follows = track != null && track.version in bundle.history && !changed(id, track)
        if (follows && projects.isOpen(id)) {
            if (told.add(bundle.version)) news(CloudNews.Newer(bundle.title, bundle.computer))
            return
        }
        val here = HashMap<String, String>()
        val pieces = HashMap<String, Piece>()
        var waiting = false
        for (media in bundle.media) {
            val sha = media.uri
            val mine = state.held.entries.filter { it.value.sha == sha && it.value.have != Have.None && it.value.stamp == projects.version(it.key) }.minByOrNull { if (it.value.have == Have.Full) 0 else 1 }
            if (mine != null) here[sha] = mine.key
            else piece(media, shelf)?.let { pieces[sha] = it } ?: run { waiting = true }
        }
        if (waiting && now() - age(bundle.head) < WAIT_FOR_FILES_MS) return
        val files = HashMap<String, File>()
        for ((sha, piece) in pieces) files[sha] = fetch(piece, sha)
        val pack = File(work, "arriving.absproj")
        ZipFile(bundle.zip).use { zip -> zip.getInputStream(zip.getEntry("project.absproj")).use { input -> pack.outputStream().use { input.copyTo(it) } } }
        val fresh = try { projects.unpack(pack) } finally { pack.delete() }
        var done = false
        try {
            val target = if (follows) id else fresh
            val links = bundle.media.associate { media ->
                val sha = media.uri
                val uri = here[sha] ?: run {
                    val file = projects.fileFor(target, sha.take(10) + "_" + media.name)
                    val piece = pieces[sha]
                    if (piece != null) land(files.getValue(sha), file)
                    val uri = file.toURI().toString()
                    state.held[uri] = Held(sha, projects.version(uri).orEmpty(), piece?.have ?: Have.None, media.name, media.type, media.size)
                    uri
                }
                NAME + sha to CloudLink(uri, media.size, state.held[uri]?.have != Have.None)
            }
            projects.link(fresh, links)
            ZipFile(bundle.zip).use { zip -> zip.getEntry("picture.png")?.let { entry -> runCatching { zip.getInputStream(entry).use { input -> projects.thumbnail(fresh).outputStream().use { input.copyTo(it) } } } } }
            val uses = links.values.mapTo(LinkedHashSet()) { it.uri }
            when {
                follows -> {
                    if (changed(id, track) || !projects.replace(id, fresh)) return
                    track.before = Before(track.version, track.hash, track.history.toList())
                    track.version = bundle.version
                    track.history.addAll(bundle.history)
                    track.sent = true
                    settled(id, track, uses)
                    news(CloudNews.Arrived(bundle.title))
                }
                track != null -> {
                    val title = projects.copyTitle(bundle.title, bundle.computer)
                    projects.rename(fresh, title)
                    val copy = Track(UUID.randomUUID().toString().replace("-", ""))
                    settled(fresh, copy, uses)
                    copy.version = newVersion()
                    copy.history += copy.version
                    state.tracks[fresh] = copy
                    if (changed(id, track)) mint(id, track)
                    track.history.addAll(bundle.history)
                    track.sent = false
                    news(CloudNews.KeptBoth(bundle.title, title))
                }
                else -> {
                    val next = Track(project)
                    next.version = bundle.version
                    next.history.addAll(state.gone.remove(project).orEmpty())
                    next.history.addAll(bundle.history)
                    next.sent = true
                    settled(fresh, next, uses)
                    state.tracks[fresh] = next
                    news(CloudNews.Arrived(bundle.title))
                }
            }
            done = true
            state.save()
        } finally {
            if (!done) runCatching { projects.delete(fresh) }
        }
    }

    private fun settled(id: String, track: Track, uses: Set<String>) {
        track.hash = projects.hash(id).orEmpty()
        track.stamp = projects.stamp(id).orEmpty()
        track.uses = LinkedHashSet(uses)
    }

    private fun age(head: DriveFile): Long = runCatching { Instant.parse(head.modified).toEpochMilli() }.getOrDefault(0L)

    // Files

    private class Piece(val file: DriveFile, val have: Have)

    private fun piece(media: CloudMedia, shelf: Shelf): Piece? {
        val full = shelf.full[media.uri]
        if (full != null && full.size <= SMALL) return Piece(full, Have.Full)
        shelf.light[media.uri]?.let { return Piece(it, Have.Light) }
        return full?.takeIf { projects.bigFiles() }?.let { Piece(it, Have.Full) }
    }

    private fun fetch(piece: Piece, sha: String): File {
        val out = File(incoming, "$sha.${if (piece.have == Have.Full) "full" else "light"}")
        val size = piece.file.size
        if (projects.freeBytes() < size - out.length() + ROOM) throw NoRoom()
        if (out.length() > size) out.delete()
        if (out.length() < size) drive.download(piece.file.id, out) { done -> progress(CloudProgress(CloudWork.Down, done, size)); hurry() }
        val got = out.inputStream().use(::digest)
        val wanted = if (piece.have == Have.Full) sha else piece.file.sha256
        if (got != wanted) { out.delete(); throw IOException("A file arrived damaged") }
        if (piece.have == Have.Light) { state.lights[got] = sha; state.save() }
        return out
    }

    private fun land(from: File, to: File) {
        to.parentFile?.mkdirs()
        runCatching { java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
            .recoverCatching { java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }.getOrThrow()
    }

    private class Up(val key: String, val uri: String, val sha: String, val held: Held, val light: Boolean, val size: Long)

    private suspend fun files(shelf: Shelf) {
        val used = LinkedHashMap<String, Held>()
        state.tracks.forEach { (id, track) -> if (projects.exists(id)) track.uses.forEach { uri -> state.held[uri]?.let { used[uri] = it } } }
        val mine = used.entries.filter { it.value.have == Have.Full && it.value.stamp == projects.version(it.key) }.distinctBy { it.value.sha }
        for ((uri, held) in mine) if (held.sha !in shelf.light && held.sha !in shelf.full && held.sha !in state.plain && held.type.startsWith("video/") && held.size > LIGHT_FROM) {
            hurry()
            sendLight(uri, held, shelf)
        }
        fill(used, shelf, false)
        val big = projects.bigFiles()
        val left = mine.filter { it.value.sha !in shelf.full && (big || it.value.size <= SMALL) }.sortedBy { it.value.size }
        val total = left.sumOf { it.value.size }
        var sent = 0L
        busy = left.isNotEmpty()
        for ((uri, held) in left) {
            val file = upload("full-${held.sha}", held.name, mapOf("kind" to "media", "sha" to held.sha, "part" to "full"), held.type, sizeOf(uri, held), held.stamp, shelf, CloudWork.OriginalUp, sent, total) { projects.open(uri) }
            if (file.sha256 == held.sha) shelf.full[held.sha] = file
            sent += held.size
        }
        busy = false
        fill(used, shelf, true)
    }

    private fun sizeOf(uri: String, held: Held): Long = runCatching { File(java.net.URI(uri)).length() }.getOrNull()?.takeIf { it > 0 } ?: held.size

    private fun sendLight(uri: String, held: Held, shelf: Shelf) {
        val out = File(incoming, "${held.sha}.made")
        progress(CloudProgress(CloudWork.LightUp, 0, 0))
        if (!out.isFile) {
            val part = File(incoming, "${held.sha}.making.mp4")
            part.delete()
            val made = try { projects.light(CloudMedia(uri, held.name, held.type, held.size), part) && part.length() in 1..(held.size * 6 / 10) } finally { checkStop() }
            if (!made) { part.delete(); state.plain += held.sha; state.save(); return }
            if (!part.renameTo(out)) throw IOException("Cannot keep the small copy")
        }
        val name = held.name.substringBeforeLast('.') + " (480p).mp4"
        val file = upload("light-${held.sha}", name, mapOf("kind" to "media", "sha" to held.sha, "part" to "light"), "video/mp4", out.length(), "", shelf, CloudWork.LightUp, 0, out.length()) { out.inputStream() }
        shelf.light[held.sha] = file
        out.delete()
    }

    private fun upload(
        key: String, name: String, properties: Map<String, String>, type: String, size: Long, stamp: String, shelf: Shelf, kind: CloudWork, before: Long, total: Long, open: () -> InputStream?,
    ): DriveFile {
        var at = 0L
        val old = state.uploads[key]?.takeIf { it.size == size && it.stamp == stamp }
        var session = old?.address
        if (session != null) try {
            val held = drive.sent(session, size)
            held.file?.let { state.uploads.remove(key); state.save(); return it }
            at = held.next
        } catch (e: CloudFailure) { if (e.code !in 400..499 || e.code == 429) throw e; session = null }
        if (session == null) {
            session = drive.startUpload(folder(shelf), name, properties, type.ifEmpty { "application/octet-stream" }, size)
            state.uploads[key] = Upload(session, size, stamp)
            state.save()
            at = 0
        }
        var step = FIRST_STEP
        while (true) {
            hurry()
            val count = minOf(step, size - at)
            val started = System.nanoTime()
            val sent = (open() ?: throw IOException("Cannot read a file of the project")).use { input ->
                input.skipExactly(at)
                drive.send(session, at, count, size) { out -> input.copyExactly(out, count) { checkStop(); progress(CloudProgress(kind, before + at + it, total)) } }
            }
            sent.file?.let { state.uploads.remove(key); state.save(); return it }
            at = sent.next
            val ms = (System.nanoTime() - started) / 1_000_000
            step = if (ms < 3_000) minOf(step * 2, MOST_STEP) else if (ms > 9_000) maxOf(step / 2, LEAST_STEP) else step
        }
    }

    /** Fetches what is missing or only small here, for projects that are not open. */
    private fun fill(used: Map<String, Held>, shelf: Shelf, originals: Boolean) {
        for ((uri, held) in used) {
            if (held.have == Have.Full) continue
            val owners = state.tracks.filter { uri in it.value.uses && projects.exists(it.key) }
            if (owners.isEmpty() || owners.keys.any(projects::isOpen)) continue
            val best = shelf.full[held.sha]?.takeIf { originals && projects.bigFiles() || it.size <= SMALL }?.let { Piece(it, Have.Full) }
            val piece = best ?: shelf.light[held.sha]?.takeIf { held.have == Have.None }?.let { Piece(it, Have.Light) } ?: continue
            hurry()
            val file = fetch(piece, held.sha)
            if (owners.keys.any(projects::isOpen)) continue
            runCatching { land(file, File(java.net.URI(uri))) }.onFailure { return@fill }
            val was = held.have
            state.held[uri] = Held(held.sha, projects.version(uri).orEmpty(), piece.have, held.name, held.type, held.size)
            if (was == Have.None) for ((id, track) in owners) {
                val clean = !changed(id, track)
                projects.arrived(id, uri)
                if (clean) settled(id, track, track.uses)
            }
            state.save()
        }
    }

    class NoRoom : IOException("Not enough free storage")

    companion object {
        const val NAME = "cloud:"
        private const val FOLDER = "Soft Motion"
        private const val SETTLE_MS = 5_000L
        private const val AT_MOST_MS = 25_000L
        private const val KEEP_PARTS_MS = 14L * 24 * 3_600_000
        private const val WAIT_FOR_FILES_MS = 10 * 60_000L
        private const val HISTORY = 600
        private const val LIGHT_FROM = 12L shl 20
        private const val SMALL = 8L shl 20
        private const val ROOM = 400L shl 20
        private const val LEAST_STEP = 256L shl 10
        private const val FIRST_STEP = 1L shl 20
        private const val MOST_STEP = 32L shl 20
        private val Sha = Regex("[0-9a-f]{64}")

        private fun newVersion() = UUID.randomUUID().toString().replace("-", "").take(16)
        private fun safe(text: String) = text.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        private fun ZipOutputStream.add(name: String, write: (OutputStream) -> Unit) { putNextEntry(ZipEntry(name)); write(this); closeEntry() }
    }
}

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

internal enum class Have { None, Light, Full }

internal class Held(val sha: String, val stamp: String, val have: Have, val name: String, val type: String, val size: Long)

internal class Upload(val address: String, val size: Long, val stamp: String)

internal class Before(val version: String, val hash: String, val history: List<String>)

internal class Track(val project: String) {
    var version = ""
    var hash = ""
    var stamp = ""
    var history = LinkedHashSet<String>()
    var head = ""
    var sent = false
    var uses: Set<String> = emptySet()
    var before: Before? = null
}

internal class CloudState(private val file: File) {
    val tracks = LinkedHashMap<String, Track>()
    val gone = LinkedHashMap<String, LinkedHashSet<String>>()
    val held = LinkedHashMap<String, Held>()
    val lights = LinkedHashMap<String, String>()
    val plain = LinkedHashSet<String>()
    val uploads = LinkedHashMap<String, Upload>()
    @Volatile var waiting: Set<String> = emptySet()
        private set

    init {
        val json = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        json.each("tracks") { id, t ->
            tracks[id] = Track(t.getString("project")).apply {
                version = t.optString("version")
                hash = t.optString("hash")
                stamp = t.optString("stamp")
                history = LinkedHashSet(t.optJSONArray("history").strings())
                head = t.optString("head")
                sent = t.optBoolean("sent")
                uses = LinkedHashSet(t.optJSONArray("uses").strings())
                before = t.optJSONObject("before")?.let { Before(it.optString("version"), it.optString("hash"), it.optJSONArray("history").strings()) }
            }
        }
        json.optJSONObject("gone")?.let { all -> all.keys().forEach { gone[it] = LinkedHashSet(all.optJSONArray(it).strings()) } }
        json.each("held") { uri, h -> held[uri] = Held(h.getString("sha"), h.optString("stamp"), Have.valueOf(h.getString("have")), h.optString("name"), h.optString("type"), h.optLong("size")) }
        json.optJSONObject("lights")?.let { all -> all.keys().forEach { lights[it] = all.getString(it) } }
        plain += json.optJSONArray("plain").strings()
        json.each("uploads") { key, u -> uploads[key] = Upload(u.getString("address"), u.optLong("size"), u.optString("stamp")) }
        lookForWaiting()
    }

    private fun lookForWaiting() { waiting = held.filterValues { it.have != Have.Full }.keys.toHashSet() }

    private fun JSONObject.each(name: String, read: (String, JSONObject) -> Unit) {
        val all = optJSONObject(name) ?: return
        all.keys().forEach { key -> runCatching { read(key, all.getJSONObject(key)) } }
    }

    @Synchronized fun save() {
        lookForWaiting()
        val json = JSONObject()
        json.put("tracks", JSONObject().also { all ->
            tracks.forEach { (id, t) ->
                all.put(id, JSONObject().put("project", t.project).put("version", t.version).put("hash", t.hash).put("stamp", t.stamp).put("history", JSONArray(t.history.toList()))
                    .put("head", t.head).put("sent", t.sent).put("uses", JSONArray(t.uses.toList()))
                    .also { o -> t.before?.let { b -> o.put("before", JSONObject().put("version", b.version).put("hash", b.hash).put("history", JSONArray(b.history))) } })
            }
        })
        json.put("gone", JSONObject().also { all -> gone.forEach { (p, h) -> all.put(p, JSONArray(h.toList())) } })
        json.put("held", JSONObject().also { all -> held.forEach { (u, h) -> all.put(u, JSONObject().put("sha", h.sha).put("stamp", h.stamp).put("have", h.have.name).put("name", h.name).put("type", h.type).put("size", h.size)) } })
        json.put("lights", JSONObject().also { all -> lights.forEach { (l, s) -> all.put(l, s) } })
        json.put("plain", JSONArray(plain.toList()))
        json.put("uploads", JSONObject().also { all -> uploads.forEach { (k, u) -> all.put(k, JSONObject().put("address", u.address).put("size", u.size).put("stamp", u.stamp)) } })
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        java.io.FileOutputStream(temp).use { it.write(json.toString().toByteArray()); it.fd.sync() }
        runCatching { java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) }
            .recoverCatching { java.nio.file.Files.move(temp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }.getOrThrow()
    }
}
