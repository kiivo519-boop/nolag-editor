package app.absentmotion.editor

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effects
import app.absentmotion.model.isMask
import app.absentmotion.model.leansOnBelow
import app.absentmotion.model.walkForEngine

internal fun previewOrder(last: Int, playhead: Int, run: Int = 1): List<Int> {
    val end = last.coerceAtLeast(0)
    val at = playhead.coerceIn(0, end)
    val step = run.coerceAtLeast(1)
    return buildList {
        var ahead = at + 1
        var behind = at - 1
        while (ahead <= end || behind >= 0) {
            repeat(2 * step) { if (ahead <= end) add(ahead++) }
            if (behind >= 0) {
                val from = maxOf(0, behind - step + 1)
                for (frame in from..behind) add(frame)
                behind = from - 1
            }
        }
    }
}

/** What only the sound of a layer knows: changing it leaves every picture as it is. Inside an effect the same names mean colours and angles. */
private val SoundTags = setOf("gain", app.absentmotion.audio.AUDIO_FX_TAG)

private fun XmlNode.visual(): XmlNode {
    val layer = name in Scene.LAYER_TAGS
    return copy(attrs = attrs - (if (layer) setOf("label", "lock", "keepPitch") else setOf("label", "lock")),
        children = children.mapNotNull { if (layer && it.name in SoundTags) null else it.visual() })
}

private fun sameVisual(a: XmlNode?, b: XmlNode?): Boolean = a === b || a != null && b != null && a.visual() == b.visual()

private fun Scene.visualLayers(): List<Layer> = layers.filter { it.kind != "audio" }

private fun Scene.visualHeader(): XmlNode = node.copy(
    attrs = node.attrs - setOf("title", "modifiedTime", "totalTime", "createdTime"),
    // The list of the project's files grows with every sound that is added; it shows nothing by itself.
    children = node.children.filter { it.name !in Scene.LAYER_TAGS && it.name != "bookmark" && it.name != "media" },
)

private val MediaShape = listOf("width", "height", "orientation", "type", "missing")

/** A file that both scenes know lies another way round or has another size. */
private fun mediaTurned(before: Scene, after: Scene): Boolean {
    if (before.media === after.media) return false
    val old = before.media.associateBy { it.uri }
    return after.media.any { now -> old[now.uri]?.let { was -> MediaShape.any { was.node[it] != now.node[it] } } == true }
}

/** The stretches in which a layer needs pictures, fonts or 3D models, which can come in or change later than the project itself. */
internal fun Scene.resourceRanges(): List<IntRange> = visualLayers().filter { it.node.needsResources() }.map { framesOf(it) }

private fun XmlNode.needsResources(): Boolean = walkForEngine().let { it.fonts.isNotEmpty() || it.images.isNotEmpty() || it.models.isNotEmpty() }

private fun Scene.framesOf(layer: Layer): IntRange = lastFrame.coerceAtLeast(0).let { last ->
    (frameAt(layer.startTime) - 1).coerceIn(0, last)..(frameAt(layer.endTime) + 1).coerceIn(0, last)
}

private val PlainParts = setOf("transform", "property", "fillColor", "media", "speedMap") + SoundTags
private const val PLAIN_VIDEOS = 2

/** A picture, a video or a plain area as it is: nothing that would take the graphics more than a moment. */
private val Layer.plain: Boolean
    get() = kind == "shape" && node["clippingMask"] != "true" && node["blending"].let { it == null || it == "normal" } && node["pathLayer"] == null &&
        node.children.all { it.name in PlainParts || it.name == "effect" && it["hidden"] == "true" }

/** The frames that may take long to draw. The others only show videos, pictures and areas as they are, which play live on any phone. */
internal fun Scene.costlyFrames(): java.util.BitSet {
    val out = java.util.BitSet()
    val shown = visualLayers().filter { it.node["hidden"] != "true" }
    for (layer in shown) if (!layer.plain) framesOf(layer).let { out.set(it.first, it.last + 1) }
    val videos = shown.filter { it.plain && it.mediaFill?.video == true }.map { framesOf(it) }
    for (run in videos) for (frame in listOf(run.first, run.last)) {
        // Neighbours of a cut touch each other for three frames, which is not yet a collage.
        val over = videos.filter { frame in it.first + 2..it.last - 2 }
        if (over.size >= PLAIN_VIDEOS) over.forEach { other -> maxOf(run.first, other.first).let { from -> minOf(run.last, other.last).let { to -> if (from <= to) out.set(from, to + 1) } } }
    }
    return out
}

private fun Layer.drivesEverything(): Boolean = kind == "camera" || kind == "light"

private fun XmlNode.references(): Set<String> = buildSet {
    fun walk(node: XmlNode) {
        for (key in listOf("parent", "pathLayer")) node[key]?.takeIf { it != "0" }?.let(::add)
        if (node.name == "valueLink") node["layer"]?.let(::add)
        node.children.forEach(::walk)
    }
    walk(this@references)
}

private fun XmlNode.innerIds(): List<String> = children.flatMap { c -> listOfNotNull(c["id"]?.takeIf { c.name in Scene.LAYER_TAGS }) + c.innerIds() }

private val BeatReaders = setOf("absent.particles", "absent.schizomax", "absent.hitpresets", "absent.breakcore", "absent.strobe", "absent.fireaura", "absent.neonaura", "absent.liveoutline", "absent.blobtrack")

/** Whether the effect listens to the project's beat marks. */
internal fun readsBeats(effect: String): Boolean = effect.startsWith("absent.beat") || effect in BeatReaders

private fun XmlNode.followsBeats(): Boolean = children.any { c ->
    c.name == "effect" && c["hidden"] != "true" && c["id"]?.let(::readsBeats) == true || c.followsBeats()
}

private val Layer.readsBelow: Boolean
    get() = leansOnBelow || effects.any { it["hidden"] != "true" && it["id"] == "absent.displacementmap" }

private fun Scene.addBelowUsers(users: HashMap<String, MutableSet<String>>) {
    val list = layers
    for ((i, layer) in list.withIndex()) {
        if (!layer.readsBelow) continue
        var j = i - 1
        while (j >= 0) {
            users.getOrPut(list[j].id.toString()) { mutableSetOf() } += layer.id.toString()
            if (list[j].kind != "audio" && !list.isMask(j)) break
            j--
        }
    }
}

internal fun previewDirtyRanges(before: Scene, after: Scene): List<IntRange> {
    val whole = listOf(0..maxOf(before.lastFrame, after.lastFrame))
    if (before.visualHeader() != after.visualHeader() || mediaTurned(before, after)) return whole
    if (before.bookmarks != after.bookmarks && (before.node.followsBeats() || after.node.followsBeats())) return whole
    val old = before.visualLayers()
    val next = after.visualLayers()
    if (old.size == next.size && old.indices.all { sameVisual(old[it].node, next[it].node) }) return emptyList()
    val oldIds = old.map { it.id }
    val newIds = next.map { it.id }
    if (oldIds.filter { it in newIds } != newIds.filter { it in oldIds }) return whole
    val previous = old.associateBy { it.id.toString() }
    val current = next.associateBy { it.id.toString() }
    val users = HashMap<String, MutableSet<String>>()
    for (layer in old + next) for (ref in layer.node.references()) users.getOrPut(ref) { mutableSetOf() } += layer.id.toString()
    before.addBelowUsers(users)
    after.addBelowUsers(users)
    val dirty = (previous.keys + current.keys).filter { !sameVisual(previous[it]?.node, current[it]?.node) }.toMutableSet()
    val queue = ArrayDeque(dirty.flatMap { id -> listOf(id) + listOfNotNull(previous[id], current[id]).flatMap { it.node.innerIds() } })
    while (queue.isNotEmpty()) users[queue.removeFirst()]?.forEach { if (dirty.add(it)) queue.addLast(it) }
    if (dirty.any { id -> listOfNotNull(previous[id], current[id]).any { it.drivesEverything() } }) return whole
    val last = maxOf(before.lastFrame, after.lastFrame)
    if (last < 0) return emptyList()
    return dirty.flatMap { id ->
        listOfNotNull(previous[id]?.let { before to it }, current[id]?.let { after to it }).map { (scene, layer) ->
            (scene.frameAt(layer.startTime) - 1).coerceIn(0, last)..(scene.frameAt(layer.endTime) + 1).coerceIn(0, last)
        }
    }
}
