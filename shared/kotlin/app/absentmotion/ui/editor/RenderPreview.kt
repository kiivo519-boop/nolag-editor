package app.absentmotion.ui.editor

import app.absentmotion.library.projectSummary
import app.absentmotion.library.WorkLog
import app.absentmotion.media.VideoProxies
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.FpsMeter
import app.absentmotion.editor.PreviewCache
import app.absentmotion.engine.RenderedView
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Presence
import app.absentmotion.ui.theme.presence
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import app.absentmotion.ui.home.DialogPill
import app.absentmotion.ui.home.AccentPill

const val RENDER_PREVIEW_TAG = "render_preview"

internal class LiveHandoff {
    var requested by mutableLongStateOf(0L)
    var handoff by mutableLongStateOf(0L)
    var cached by mutableStateOf(false)
    var cachedFrom by mutableIntStateOf(-1)
    var cachedTo by mutableIntStateOf(-1)

    fun onCached(frame: Int) {
        if (!cached) {
            cachedFrom = frame
            cachedTo = frame
            cached = true
        } else {
            cachedFrom = minOf(cachedFrom, frame)
            cachedTo = maxOf(cachedTo, frame)
        }
    }

    fun noteCached(frame: Int) {
        if (cached) {
            cachedFrom = minOf(cachedFrom, frame)
            cachedTo = maxOf(cachedTo, frame)
        }
    }

    fun onLive(serial: Long) {
        requested = serial
        if (cached) {
            handoff = serial
            cached = false
        }
    }

    fun active(playing: Boolean, timeMs: Int, covered: Boolean, rendered: RenderedView): Boolean =
        (covered && playing) || handing(playing, covered, rendered.serial) ||
            (covered && !playing && rendered.serial < requested && rendered.timeMs != timeMs)

    fun draws(playing: Boolean, frame: Int, timeMs: Int, covered: Boolean, rendered: RenderedView, shownFrame: Int?): Boolean {
        if (shownFrame == null || !active(playing, timeMs, covered, rendered)) return false
        return shownFrame == frame || ((cached || handing(playing, covered, rendered.serial)) && shownFrame in cachedFrom..cachedTo)
    }

    private fun handing(playing: Boolean, covered: Boolean, renderedSerial: Long): Boolean =
        !(covered && playing) && (cached || renderedSerial < handoff)
}

internal fun cacheMatches(state: EditorState, resources: Long): Boolean =
    PreviewCache.phase == PreviewCache.Phase.Ready && !PreviewCache.paused && PreviewCache.key == PreviewCache.keyOf(state, resources) && state.soloMode == 0 && !state.pixelMode &&
        !state.gridMode && state.canvasZoom == 1f && state.canvasPan == Offset.Zero && (state.selectedId == null || state.playing) && state.drawing == null && state.panel != EditorPanel.EditText &&
        (state.cameraMode || state.scene.layers.none { it.kind == "camera" })

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PreRenderCell(state: EditorState, modifier: Modifier) {
    val context = LocalContext.current
    val scope = LocalEditorScope.current
    val resources by state.engine.mediaRevision.collectAsState()
    val status by remember(state, resources) { derivedStateOf { PreviewCache.preRender(state, resources) } }
    val label = stringResource(if (status == PreviewCache.PreRender.Rendering) R.string.preview_cache_cancel_render else R.string.prerender)
    val described = when (status) {
        PreviewCache.PreRender.Ready -> stringResource(R.string.preview_cache_state_ready)
        PreviewCache.PreRender.Outdated -> stringResource(R.string.preview_cache_state_outdated)
        else -> null
    }
    val removeCopy = {
        if (status == PreviewCache.PreRender.Ready) {
            PreviewCache.remove()
            Toast.makeText(context, app.absentmotion.i18n.AppText.get(R.string.preview_cache_removed), Toast.LENGTH_SHORT).show()
        }
    }
    Box(
        modifier.fillMaxWidth().testTag(RENDER_PREVIEW_TAG).semantics { contentDescription = label; if (described != null) stateDescription = described }.rightClick(removeCopy).combinedClickable(
            onLongClick = removeCopy,
            onClick = {
                when (status) {
                    PreviewCache.PreRender.Rendering -> if (PreviewCache.rushing) PreviewCache.stopRushing() else PreviewCache.cancel()
                    PreviewCache.PreRender.Ready -> if (PreviewCache.rushing) PreviewCache.stopRushing() else PreviewCache.pause()
                    PreviewCache.PreRender.Outdated -> PreviewCache.forget()
                    else -> if (PreviewCache.heavyOnly && preparable(state)) PreviewCache.rush() else PreviewCache.render(state, context, scope)
                }
            },
        ),
        Alignment.Center,
    ) {
        Text(
            if (status == PreviewCache.PreRender.Rendering) "${((if (PreviewCache.rushing) PreviewCache.preparing ?: 0f else PreviewCache.progress) * 100).roundToInt()}%" else stringResource(R.string.prerender),
            color = when (status) {
                PreviewCache.PreRender.Rendering, PreviewCache.PreRender.Ready -> Am.Accent
                PreviewCache.PreRender.Outdated -> Am.Warning
                PreviewCache.PreRender.None -> Color.White
            },
            fontSize = 10.sp, lineHeight = 11.sp, maxLines = 2, textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun PreRenderBadge(cachedPlaying: State<Boolean>, modifier: Modifier) {
    Presence(cachedPlaying.value && !PreviewCache.automatic) {
        Row(
            modifier.presence().padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB3222222)).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(Am.Accent))
            Text(stringResource(R.string.prerender_playing), Modifier.padding(start = 5.dp), color = Am.OnDark, fontSize = 11.sp, maxLines = 1)
        }
    }
}

/** Tells how much of a heavy preview is ready while it is being prepared. */
@Composable
internal fun PreparingBadge(state: EditorState, modifier: Modifier) {
    val share = PreviewCache.preparing?.takeIf { !state.playing } ?: return
    Text(
        stringResource(R.string.prerender) + " ${(share * 100).toInt()}%",
        modifier.padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB3222222)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Am.OnDark, fontSize = 11.sp, maxLines = 1,
    )
}

/** Counts the frames that reach the screen, whether drawn now or prepared before. */
private class ShownFrames(private val state: EditorState) {
    private var player = PreviewCache.player
    private var before = player?.shows ?: 0L
    var cached = 0L
        private set
    private val liveFrom = state.engine.moments
    private val hiddenFrom = PreviewCache.hidden.count(liveFrom)
    val live: Long get() = state.engine.moments.let { it - liveFrom - (PreviewCache.hidden.count(it) - hiddenFrom) }.coerceAtLeast(0L)

    fun count(): Long {
        val now = PreviewCache.player
        val shows = now?.shows ?: 0L
        if (now === player) cached += (shows - before).coerceAtLeast(0L)
        player = now
        before = shows
        return live + cached
    }
}

private var fpsReading by app.absentmotion.globalState { mutableStateOf<FpsMeter.Reading?>(null) }

/** Measures every playback: for the counter on the preview and, in one line after a stop, for the work log. */
@Composable
private fun PlaybackWatch(state: EditorState) {
    LaunchedEffect(state.playing) {
        if (!state.playing) return@LaunchedEffect
        // Until the sound is open the playhead stands still; that wait is told apart from frames that are missing.
        val pressed = System.nanoTime()
        val from = state.frame
        app.absentmotion.editor.PlayTrace.pressed(!app.absentmotion.platform.PlatformFeatures.desktop && state.scene.layers.any { it.kind != "audio" && it.mediaFill?.video == true })
        snapshotFlow { state.frame }.first { it != from }
        val waitedMs = (System.nanoTime() - pressed) / 1e6
        val shown = ShownFrames(state)
        PreviewCache.player?.takeUnpackMs()
        app.absentmotion.editor.PlayTrace.begin(state.scene.fps)
        val meter = FpsMeter(state.scene.fps, state.frame, shown.count(), System.nanoTime())
        val started = System.nanoTime()
        var slowest = 0.0
        var lowest = Int.MAX_VALUE
        var highest = 0
        var last: FpsMeter.Reading? = null
        val bySecond = ArrayList<Int>()
        var reads = 0
        var liveSeconds = 0.0
        var liveFrames = 0L
        var lastLive = shown.live
        var lastCached = shown.cached
        var lastAt = started
        try {
            while (true) {
                delay(250)
                val reading = meter.read(state.frame, shown.count(), System.nanoTime())
                last = reading
                val now = System.nanoTime()
                // The rate without prepared frames, also when some were shown in the same play.
                if (shown.cached == lastCached) { liveSeconds += (now - lastAt) / 1e9; liveFrames += shown.live - lastLive }
                lastLive = shown.live
                lastCached = shown.cached
                lastAt = now
                if (++reads % 4 == 0 && bySecond.size < 8) bySecond += reading.fps
                slowest = maxOf(slowest, state.engine.lastRenderMs)
                if (System.nanoTime() - started > 1_000_000_000L) { lowest = minOf(lowest, reading.fps); highest = maxOf(highest, reading.fps) }
                if (state.settings.fpsCounter) fpsReading = reading
            }
        } finally {
            val seconds = (System.nanoTime() - started) / 1e9
            last?.let { reading ->
                val total = shown.live + shown.cached
                if (liveSeconds >= 1) PreviewCache.notePace(PreviewCache.keyOf(state).projectId, state.scene.fps, liveFrames / liveSeconds)
                WorkLog.add("played %.1f s at frame %d: %.1f of %d FPS, from %s to %d, by second %s, moved after %.0f ms, dropped %d, prepared %d (%.1f ms to unpack), drawn now %d, slowest %.0f ms%s, quality %s, copies %s; %s".format(java.util.Locale.ROOT,
                    seconds, state.frame, total / seconds, reading.projectFps, if (lowest == Int.MAX_VALUE) "?" else "$lowest", highest, bySecond.joinToString(" ").ifEmpty { "?" }, waitedMs, reading.dropped, shown.cached, PreviewCache.player?.takeUnpackMs() ?: 0.0, shown.live, slowest, app.absentmotion.editor.PlayTrace.take(),
                    state.settings.previewQuality.name, if (state.settings.useProxies) "on" else "off", projectSummary(state.scene).replace('\n', ' ')))
            }
        }
    }
}

/** How many frames a second the preview really shows; the last reading stays after a stop. */
@Composable
internal fun FpsCounter(modifier: Modifier) {
    val now = fpsReading ?: return
    val color = if (now.fps * 10 >= now.projectFps * 9) Am.OnDark else Am.Warning
    Text(
        stringResource(R.string.fps_reading, now.fps.toString(), now.projectFps.toString(), now.dropped.toString()),
        modifier.padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB3222222)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = color, fontSize = 11.sp, maxLines = 1,
    )
}

@Composable
internal fun CachedFrame(state: EditorState, usable: Boolean, live: LiveHandoff, left: Float, top: Float, width: Float, height: Float) {
    val player = PreviewCache.player
    if (!usable || player == null) return
    LaunchedEffect(player) {
        snapshotFlow { state.frame to state.playing }.collect { (frame, playing) ->
            val kept = if (playing) PreviewCache.playable(frame) else frame.takeIf { PreviewCache.covers(it) }
            if (kept != null) {
                if (playing) live.noteCached(kept)
                player.want(kept, playing)
            }
        }
    }
    val rendered = state.engine.rendered.collectAsState()
    val background = Am.PreviewBg
    Canvas(Modifier.fillMaxSize()) {
        val shown = player.shown ?: return@Canvas
        val frame = state.frame
        if (!live.draws(state.playing, frame, state.timeMs, if (state.playing) PreviewCache.playable(frame) != null else PreviewCache.covers(frame), rendered.value, shown.frame)) return@Canvas
        drawRect(background)
        drawImage(
            shown.image, dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
            dstSize = IntSize(width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1)), filterQuality = FilterQuality.Low,
        )
    }
}

@Composable
internal fun RenderPreviewNotes(state: EditorState, cachedPlaying: State<Boolean>, modifier: Modifier) {
    AutomaticPreview(state)
    PlaybackWatch(state)
    LaunchedEffect(state.playing) {
        if (!state.playing) return@LaunchedEffect
        val startNs = System.nanoTime()
        val startFrame = state.frame
        val startRenders = state.engine.renders
        val startShows = PreviewCache.player?.shows ?: 0L
        var cachedTime = false
        try {
            while (true) {
                delay(250)
                val cached = cachedPlaying.value
                cachedTime = cachedTime || cached
            }
        } finally {
            Log.i("AMCache", "play cached=%b frames=%d renders=%d cachedShows=%d ms=%d".format(
                cachedTime, state.frame - startFrame, state.engine.renders - startRenders, (PreviewCache.player?.shows ?: 0L) - startShows,
                (System.nanoTime() - startNs) / 1_000_000))
        }
    }
    LaunchedEffect(state.exportOpen) {
        if (state.exportOpen) PreviewCache.cancel()
    }
    val context = LocalContext.current
    val scope = LocalEditorScope.current
    val resources by state.engine.mediaRevision.collectAsState()
    val outdated by remember(state, resources) { derivedStateOf { PreviewCache.preRender(state, resources) == PreviewCache.PreRender.Outdated } }
    var stale by remember { mutableStateOf(false) }
    LaunchedEffect(outdated, state.playing) {
        stale = outdated
        if (outdated) {
            delay(STALE_NOTE_MS)
            stale = false
        }
    }
    val rendering = PreviewCache.phase == PreviewCache.Phase.Rendering
    Box(modifier.padding(top = 10.dp)) {
        Presence(stale && !rendering) {
            Note(Modifier.presence(rise = (-8).dp)) {
                Text(stringResource(R.string.prerender_outdated), Modifier.weight(1f), color = Am.OnDark, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2)
                DialogPill(stringResource(R.string.prerender_again), Modifier.padding(start = 8.dp)) { stale = false; PreviewCache.render(state, context, scope) }
            }
        }
        Presence(rendering) {
            Note(Modifier.presence(rise = (-8).dp)) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.prerender_progress, (PreviewCache.progress * 100).roundToInt()), color = Am.OnDark, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Am.OnDark.copy(alpha = 0.2f))) {
                        Box(Modifier.fillMaxWidth(PreviewCache.progress.coerceIn(0f, 1f)).height(3.dp).background(Am.Accent))
                    }
                }
                AccentPill(stringResource(R.string.cancel), Modifier.padding(start = 8.dp), primary = false) { PreviewCache.cancel() }
            }
        }
    }
}

private const val STALE_NOTE_MS = 5_000L

private data class PreparationRequest(val key: app.absentmotion.editor.CacheKey, val frame: Int, val eligible: Boolean, val fit: Float, val cell: Float, val rush: Boolean)

private fun preparable(state: EditorState): Boolean = state.settings.backgroundPreview &&
    !state.exportOpen && state.soloMode == 0 && !state.pixelMode && !state.gridMode && state.canvasZoom == 1f && state.canvasPan == Offset.Zero &&
    state.drawing == null && state.panel != EditorPanel.EditText && (state.cameraMode || state.scene.layers.none { it.kind == "camera" })

@Composable
private fun AutomaticPreview(state: EditorState) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resources by state.engine.mediaRevision.collectAsState()
    val thermal = remember(context) { app.absentmotion.export.ThermalMonitor.of(context) }
    val enabled = state.settings.backgroundPreview
    LaunchedEffect(enabled) { if (!enabled && PreviewCache.automatic) PreviewCache.clear(forget = true) }
    LaunchedEffect(state, lifecycle, resources, enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            thermal.start()
            try {
                snapshotFlow {
                    PreparationRequest(PreviewCache.keyOf(state), state.frame,
                        !state.playing && preparable(state), PreviewCache.fit, PreviewCache.checkerCell, PreviewCache.rushing)
                }.collectLatest { request ->
                    delay(100)
                    PreviewCache.follow(request.key)
                    if (!request.eligible) return@collectLatest
                    if (!request.rush) delay(PreviewCache.idleMs - 100)
                    fun current() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && (request.rush || PreviewCache.idle() && !thermal.hot) &&
                        !state.playing && !state.exportOpen && state.scene == request.key.scene && state.frame == request.frame &&
                        state.settings.fullMotionBlur == request.key.accurateBlur && state.settings.emojiCacheKey == request.key.emoji &&
                        state.settings.previewQuality.divisor == request.key.divisor &&
                        state.soloMode == 0 && !state.pixelMode && !state.gridMode && state.canvasZoom == 1f && state.canvasPan == Offset.Zero && state.drawing == null && state.panel != EditorPanel.EditText
                    // A touch or a hot phone only holds the preparation up; it goes on by itself afterwards.
                    var pause = 200L
                    var idle = 0
                    while (true) {
                        while (!request.rush && (!PreviewCache.idle() || thermal.hot)) delay(80)
                        if (!current()) break
                        val began = System.nanoTime()
                        PreviewCache.prepare(state, context, ::current)
                        if (!PreviewCache.unfinished) break
                        val copying = VideoProxies.progress.value.isNotEmpty()
                        idle = if (PreviewCache.lastDrawn > 0 || copying || PreviewCache.waits) 0 else idle + 1
                        if (idle >= 8) break
                        pause = if (System.nanoTime() - began > 1_000_000_000L) 200L else (pause * 2).coerceAtMost(3_000L)
                        delay(pause)
                    }
                }
            } finally { thermal.stop() }
        }
    }
}

@Composable
private fun Note(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier.padding(horizontal = 16.dp).widthIn(max = 280.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.clip(RoundedCornerShape(14.dp)).background(Color(0xE6222222))
            .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}
