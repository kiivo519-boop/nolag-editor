package app.absentmotion.editor

import app.absentmotion.R
import app.absentmotion.ai.BeatModel
import app.absentmotion.audio.AttackMeter
import app.absentmotion.audio.BeatAnalysis
import app.absentmotion.audio.BeatBand
import app.absentmotion.audio.BeatHit
import app.absentmotion.audio.BeatMode
import app.absentmotion.audio.Beats
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.soundUri
import app.absentmotion.export.FloatMix
import app.absentmotion.i18n.AppText
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.platform.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

fun EditorState.toggleBookmark() = edit { it.withBookmarkToggled(frame) }

fun EditorState.removeAllBookmarks() = edit { it.withoutBookmarks() }

internal fun hasBookmarkNear(sorted: List<Int>, time: Int, tolerance: Double): Boolean {
    val at = sorted.binarySearch(time)
    if (at >= 0) return true
    val next = -at - 1
    return next < sorted.size && abs(sorted[next] - time) <= tolerance || next > 0 && abs(sorted[next - 1] - time) <= tolerance
}

internal fun Scene.isClipBeat(layer: Layer, t: Int): Boolean = frameAt(t) in frameAt(layer.startTime)..frameAt(layer.endTime)

private const val READING_SHARE = 0.25f

private class HeardBeats(val layer: XmlNode, val bands: Boolean, val beats: BeatAnalysis)

@Volatile private var lastHeard: HeardBeats? = null

internal suspend fun analyzeLayerBeats(context: Context, scene: Scene, layer: Layer, bands: Boolean = false, progress: (Float) -> Unit = {}): BeatAnalysis {
    if (layer.soundUri == null) error(AppText.get(R.string.edit_beats_select_layer))
    val lengthMs = layer.endTime - layer.startTime
    if (lengthMs <= 0) error(AppText.get(R.string.edit_beats_no_sound))
    val own = layer.node.with("hidden", null).let { node -> node.copy(children = node.children.filterNot { it.name == "gain" }) }
    lastHeard?.takeIf { it.bands == bands && it.layer == own }?.let { return it.beats }
    val alone = Scene(scene.node.copy(children = scene.node.children.filter { it.name !in Scene.LAYER_TAGS } + own))
    var told = 0f
    fun tell(share: Float) {
        if (share <= told) return
        told = share
        progress(share)
    }
    suspend fun listen(rate: Int, quality: Int, hear: suspend (FloatArray, Int) -> Unit) {
        val mix = withContext(Dispatchers.IO) { OfflineMix.of(context, alone, quality, rate = rate) }
            ?: error(AppText.get(R.string.edit_beats_no_sound))
        val floatMix = mix as? FloatMix
        try {
            withContext(Dispatchers.IO) {
                val stepMs = 1000
                var cursor = layer.startTime
                val end = layer.endTime
                var mono = FloatArray(rate + 256)
                while (cursor < end) {
                    coroutineContext.ensureActive()
                    val next = min(end, cursor + stepMs)
                    val startUs = cursor * 1000L
                    val endUs = next * 1000L
                    if (floatMix != null) {
                        val stereo = floatMix.floats(startUs, endUs)
                        val frames = stereo.size / 2
                        if (frames > mono.size) mono = FloatArray(frames)
                        for (i in 0 until frames) mono[i] = 0.5f * (stereo[2 * i] + stereo[2 * i + 1])
                        if (frames > 0) hear(mono, frames)
                    } else {
                        val stereo = mix(startUs, endUs)
                        val frames = stereo.size / 2
                        if (frames > mono.size) mono = FloatArray(frames)
                        for (i in 0 until frames) mono[i] = (stereo[2 * i] + stereo[2 * i + 1]) / 65536f
                        if (frames > 0) hear(mono, frames)
                    }
                    cursor = next
                    tell((cursor - layer.startTime) * READING_SHARE / lengthMs)
                }
            }
        } finally {
            (mix as? Closeable)?.close()
        }
    }
    val found = withContext(Dispatchers.IO) {
        BeatModel.open(context)?.use { model ->
            val stream = Beats.Stream(BeatModel.RATE, bands)
            val meter = AttackMeter(BeatModel.RATE)
            try {
                listen(BeatModel.RATE, Resampler.ULTRA) { pcm, count ->
                    stream.add(pcm, count)
                    meter.add(pcm, count)
                    model.add(pcm, count)
                }
                withContext(Dispatchers.Default) {
                    val attacks = meter.attacks()
                    val grid = model.find(attacks, lengthMs / 1000.0) { tell(READING_SHARE + it * (1 - READING_SHARE)) }
                    stream.analyze(grid, attacks::singles)
                }
            } catch (e: IllegalStateException) {
                if (e is CancellationException) throw e
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }
    val beats = if (found != null && (bands || found.bpm > 0)) found else {
        val stream = Beats.Stream(Beats.ANALYSIS_RATE)
        listen(Beats.ANALYSIS_RATE, Resampler.HIGH, stream::add)
        withContext(Dispatchers.Default) { stream.analyze().takeIf { found == null || it.even } } ?: found!!
    }
    lastHeard = HeardBeats(own, bands, beats)
    return beats
}

internal fun Scene.beatFrame(layer: Layer, atMs: Double): Int? =
    ((layer.startTime + atMs) * fps / 1000.0).roundToInt().takeIf { it in frameAt(layer.startTime)..frameAt(layer.endTime) }

internal fun EditorState.applyBeatMarkers(
    layer: Layer,
    hits: List<BeatHit>,
    replaceInClip: Boolean = true,
): Int {
    val fps = scene.fps
    val frames = hits.mapNotNull { scene.beatFrame(layer, it.atMs) }.distinct()
    var added = 0
    edit { s ->
        val base = if (replaceInClip) {
            Scene(
                s.node.copy(
                    children = s.node.children.filterNot { c ->
                        c.name == "bookmark" && c["beat"] == "1" && c["t"]?.toIntOrNull()?.let { s.isClipBeat(layer, it) } == true
                    },
                ),
            )
        } else s
        val existing = base.bookmarks
        val times = frames.map(base::frameStart).filter { t -> !hasBookmarkNear(existing, t, 1000.0 / fps) }
        added = times.size
        base.withBookmarks(times, beat = true)
    }
    return added
}

internal fun EditorState.clearClipBookmarks(layer: Layer): Int {
    var removed = 0
    edit { s ->
        val filtered = s.node.children.filterNot { c ->
            val drop = c.name == "bookmark" && c["beat"] == "1" && c["t"]?.toIntOrNull()?.let { s.isClipBeat(layer, it) } == true
            if (drop) removed++
            drop
        }
        if (removed == 0) s else Scene(s.node.copy(children = filtered))
    }
    return removed
}

suspend fun EditorState.markBeatsNote(context: Context): String = try {
    markBeats(context).let {
        if (it == 0) context.getString(R.string.menu_no_new_beats)
        else context.resources.getQuantityString(R.plurals.menu_beats_marked, it, it.toString())
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    app.absentmotion.i18n.failureText(context.getString(R.string.menu_beats_not_found), e)
}

suspend fun EditorState.markBeats(
    context: Context,
    band: BeatBand = BeatBand.All,
    mode: BeatMode = BeatMode.Beats,
    sensitivity: Float = 0.5f,
): Int {
    val layer = selectedId?.let(scene::layer)?.takeIf { it.soundUri != null } ?: error(AppText.get(R.string.edit_beats_select_layer))
    val path = groupPath
    val analysis = analyzeLayerBeats(context, scene, layer, bands = true)
    val hits = analysis.pick(band, mode, sensitivity)
    if (groupPath != path) return 0
    return applyBeatMarkers(layer, hits, replaceInClip = false)
}

/** The clip whose beats an effect should follow: the longest audible audio layer, when nothing is marked yet. */
internal fun Scene.musicToMark(effect: String): Layer? =
    if (!readsBeats(effect) || bookmarks.isNotEmpty()) null
    else layers.filter { it.kind == "audio" && it.soundUri != null && it.node["hidden"] != "true" }.maxByOrNull { it.endTime - it.startTime }

private val beatMarking by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }

/** Marks the music's beats when an effect that follows them is added, so it moves with the song and not with a fixed tempo. */
fun EditorState.markBeatsFor(context: Context, effect: String) {
    if (inGroup) return
    val layer = scene.musicToMark(effect) ?: return
    beatMarking.launch {
        val hits = try {
            analyzeLayerBeats(context, scene, layer, bands = true).takeIf { it.rhythmic }?.pick().orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@launch
        }
        val now = scene.layer(layer.id)
        if (hits.isEmpty() || inGroup || scene.bookmarks.isNotEmpty() || now?.node != layer.node) return@launch
        val added = applyBeatMarkers(layer, hits, replaceInClip = false)
        if (added > 0) app.absentmotion.platform.Toast.makeText(context, context.resources.getQuantityString(R.plurals.menu_beats_marked, added, added.toString()),
            app.absentmotion.platform.Toast.LENGTH_SHORT).show()
    }
}
