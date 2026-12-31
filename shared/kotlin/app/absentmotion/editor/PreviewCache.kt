package app.absentmotion.editor

import app.absentmotion.library.WorkLog
import app.absentmotion.media.VideoProxies
import android.app.ActivityManager
import app.absentmotion.globalState
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.rawFrameImage
import app.absentmotion.platform.releaseFrameImage
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Smoothing
import app.absentmotion.model.Scene
import app.absentmotion.model.imageUris
import app.absentmotion.media.shownStretches
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay

private const val MIB = 1L shl 20
private const val MAX_BUDGET = 256 * MIB
private const val MAX_DISK_BUDGET = 1024 * MIB
private const val DISK_RESERVE = 1024 * MIB
internal const val CACHE_PREFIX = "preview-cache-"
private const val MAX_SIDE = 1920
private const val ESTIMATE_PER_MILLE = 150L
private const val QUALITY = 85
private const val AHEAD = 4
private const val POOL = AHEAD + 3
private const val TAG = "AMCache"

fun previewCacheBudget(memoryClassMb: Int, lowRam: Boolean, compatible: Boolean): Long {
    val percent = when { lowRam -> 8; compatible -> 12; else -> 15 }
    return minOf(MAX_BUDGET, memoryClassMb.coerceAtLeast(16) * MIB * percent / 100)
}

const val LOW_RAM_BYTES = 8704 * MIB

fun rawStoreBudget(heapMax: Long, physical: Long): Long =
    minOf(4096 * MIB, heapMax * 2 / 5, if (physical > 0) physical / (if (physical <= LOW_RAM_BYTES) 16 else 8) else Long.MAX_VALUE)

fun storeBudget(budget: Long, width: Int, height: Int): Long = maxOf(budget / 4, budget - POOL * 4L * width * height)

fun cacheFrameSize(sceneWidth: Int, sceneHeight: Int, fit: Float, divisor: Int): Pair<Int, Int> {
    val longest = maxOf(sceneWidth, sceneHeight, 1)
    val cap = minOf(1f, MAX_SIDE.toFloat() / longest)
    val scale = if (fit > 0f) minOf(fit / divisor.coerceAtLeast(1), cap) else cap / divisor.coerceAtLeast(1)
    return maxOf(1, (sceneWidth * scale).roundToInt()) to maxOf(1, (sceneHeight * scale).roundToInt())
}

fun framesThatFit(budget: Long, width: Int, height: Int): Int =
    (budget / maxOf(1L, width.toLong() * height * ESTIMATE_PER_MILLE / 1000)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

fun renderRange(lastFrame: Int, playhead: Int, maxFrames: Int): IntRange {
    val total = lastFrame.coerceAtLeast(0) + 1
    if (maxFrames >= total) return 0 until total
    val count = maxFrames.coerceAtLeast(1)
    val start = playhead.coerceIn(0, total - count)
    return start until start + count
}

fun previewRange(lastFrame: Int, playhead: Int, budget: Long, width: Int, height: Int): IntRange =
    renderRange(lastFrame, playhead, framesThatFit(budget, width, height))

fun flattenOnChecker(rgba: ByteArray, width: Int, height: Int, cell: Float): Boolean {
    val size = cell.coerceAtLeast(1f)
    var translucent = false
    var i = 3
    for (y in 0 until height) {
        val row = ((height - y - 0.5f) / size).toInt()
        for (x in 0 until width) {
            val a = rgba[i].toInt() and 0xff
            if (a != 0xff) {
                translucent = true
                val base = if ((((x + 0.5f) / size).toInt() + row) and 1 == 1) 0xcc else 0xe5
                for (c in 1..3) rgba[i - c] = (((rgba[i - c].toInt() and 0xff) * a + base * (255 - a) + 127) / 255).toByte()
                rgba[i] = -1
            }
            i += 4
        }
    }
    return translucent
}

/**
 * Encoded frames of the preview, in the memory or in a [file]. With [lasting] the file tells by itself what it holds, so that it can be
 * opened again after the app was closed; [reopen] does that, and a file that breaks off somewhere is used up to there.
 */
class FrameStore(val first: Int, val budget: Long, private val file: java.io.File? = null, val raw: Boolean = false, private val lasting: Boolean = false, reopen: Boolean = false) : java.io.Closeable {
    private data class Record(val data: ByteArray?, val offset: Long, val size: Int, val room: Int = size)
    private val holes = java.util.TreeMap<Int, ArrayDeque<Long>>()
    private val records = java.util.TreeMap<Int, Record>()
    private val disk = file?.let { java.io.RandomAccessFile(it, "rw").apply { if (!reopen) setLength(0) } }
    private val head = if (lasting && file != null) HEAD else 0
    private var end = 0L
    private var closed = false
    @Volatile var bytes = 0L
        private set
    @Volatile var count = 0
        private set
    private var runsDirty = true
    private var runsCache: List<IntRange> = emptyList()
    val last: Int get() = synchronized(this) { records.lastKeyOrNull() ?: first - 1 }
    val onDisk: Boolean get() = disk != null

    init { if (reopen && lasting && disk != null) runCatching { load(disk) } }

    private fun load(from: java.io.RandomAccessFile) {
        val length = from.length()
        val bytes = ByteArray(HEAD)
        var at = 0L
        while (at + HEAD <= length) {
            from.seek(at)
            from.readFully(bytes)
            val head = java.nio.ByteBuffer.wrap(bytes)
            val magic = head.getInt()
            val frame = head.getInt()
            val size = head.getInt()
            val room = head.getInt()
            if (magic != MAGIC || head.getInt() != sum(frame, size, room) || room <= 0 || size !in 0..room || at + HEAD + room > length) break
            val offset = at + HEAD
            if (frame >= first) {
                records.put(frame, Record(null, offset, size, room))?.let { this.bytes -= it.size; free(it) }
                this.bytes += size
            } else free(offset, room)
            at = offset + room
        }
        end = at
        count = records.size
    }

    private fun mark(offset: Long, frame: Int, size: Int, room: Int) {
        val target = disk ?: return
        target.seek(offset - HEAD)
        target.write(java.nio.ByteBuffer.allocate(HEAD).putInt(MAGIC).putInt(frame).putInt(size).putInt(room).putInt(sum(frame, size, room)).array())
    }

    private fun sum(frame: Int, size: Int, room: Int) = (frame * 31 + size) * 31 + room xor MAGIC

    @Synchronized fun add(frame: ByteArray): Boolean = put(first + count, frame)

    @Synchronized fun put(index: Int, frame: ByteArray): Boolean {
        if (closed || index < first || bytes - (records[index]?.size ?: 0) + frame.size > budget) return false
        val target = disk
        val hole = if (target == null) null else holes.ceilingKey(frame.size)
        val room = hole ?: frame.size
        val offset = hole?.let { size -> holes.getValue(size).let { free -> free.removeFirst().also { if (free.isEmpty()) holes.remove(size) } } } ?: (end + head)
        if (target != null) {
            // The mark comes last: until it is there, a file that breaks off here holds nothing at this place.
            try { target.seek(offset); target.write(frame); if (head > 0) mark(offset, index, frame.size, room) }
            catch (_: java.io.IOException) { free(offset, hole ?: 0); return false }
            if (hole == null) end = offset + frame.size
        }
        records[index]?.let { bytes -= it.size; free(it) }
        records[index] = Record(if (target == null) frame else null, offset, frame.size, room)
        bytes += frame.size
        count = records.size
        runsDirty = true
        return true
    }

    private fun free(record: Record) {
        if (head > 0) runCatching { mark(record.offset, -1, 0, record.room) }
        free(record.offset, if (disk == null) 0 else record.room)
    }

    private fun free(offset: Long, room: Int) { if (room > 0) holes.getOrPut(room) { ArrayDeque() }.addLast(offset) }

    @Synchronized fun removeWhere(remove: (Int) -> Boolean) {
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next()
            if (remove(record.key)) { bytes -= record.value.size; free(record.value); iterator.remove() }
        }
        count = records.size
        runsDirty = true
    }

    @Synchronized fun evictFarther(at: Int, frame: Int): Boolean {
        if (records.isEmpty()) return false
        fun distance(f: Int) = if (f >= at) (f - at).toLong() else 2L * (at - f)
        val victim = if (distance(records.firstKey()) >= distance(records.lastKey())) records.firstKey() else records.lastKey()
        if (distance(victim) <= distance(frame)) return false
        records.remove(victim)!!.let { bytes -= it.size; free(it) }
        count = records.size
        runsDirty = true
        return true
    }

    @Synchronized fun runs(): List<IntRange> {
        if (!runsDirty) return runsCache
        val out = ArrayList<IntRange>()
        var start = -1
        var end = -2
        for (k in records.keys) {
            if (k != end + 1) { if (start >= 0) out += start..end; start = k }
            end = k
        }
        if (start >= 0) out += start..end
        runsCache = out
        runsDirty = false
        return out
    }

    @Synchronized operator fun contains(frame: Int): Boolean = !closed && records.containsKey(frame)

    @Synchronized operator fun get(frame: Int): ByteArray? {
        if (closed) return null
        val record = records[frame] ?: return null
        record.data?.let { return it }
        return try {
            ByteArray(record.size).also { disk!!.seek(record.offset); disk.readFully(it) }
        } catch (_: java.io.IOException) { null }
    }

    @Synchronized override fun close() = close(delete = true)

    /** Closes the store; without [delete] a lasting one can be opened again. */
    @Synchronized fun close(delete: Boolean) {
        if (closed) return
        closed = true
        runCatching { disk?.close() }
        records.clear()
        holes.clear()
        bytes = 0L
        count = 0
        runsDirty = true
        if (delete || !lasting) file?.delete()
    }

    private companion object {
        const val HEAD = 20
        const val MAGIC = 0x534D4652
    }

    private fun <K, V> java.util.TreeMap<K, V>.lastKeyOrNull(): K? = if (isEmpty()) null else lastKey()
}

const val HEAVY_SIDE = 480

/** The same for every size of the preview on the screen: opening a panel makes that smaller, and the frames must outlive it. */
fun heavyFrameSize(sceneWidth: Int, sceneHeight: Int): Pair<Int, Int> {
    val (width, height) = cacheFrameSize(sceneWidth, sceneHeight, 0f, 1)
    val scale = minOf(1f, HEAVY_SIDE.toFloat() / minOf(width, height).coerceAtLeast(1))
    return maxOf(1, (width * scale).roundToInt()) to maxOf(1, (height * scale).roundToInt())
}

/** A frame of an unfinished preview may stand in for this many frames after it. */
const val HEAVY_STRIDE = 3

/**
 * The order in which heavy frames are prepared: one after another from the playhead on and then from the start, so that what is
 * ready plays at the project's own rate. With [sparse] every third one comes first, and the whole project soon plays at a third
 * of its rate: only good where drawing is slower than that. A stretch that is quick to draw is only sampled, unless [all] frames
 * are wanted.
 */
internal class HeavyFrames(last: Int, at: Int, fps: Int, private val all: Boolean = false, private val sparse: Boolean = false, easy: Boolean = false) {
    private val end = last.coerceAtLeast(0)
    private val from = at.coerceIn(0, end)
    /** With [easy] the project has just played live at its own rate, so only what is clearly slower than that is prepared. */
    private val limitMs = if (easy) (600.0 / fps.coerceAtLeast(1)).coerceAtMost(16.0) else (250.0 / fps.coerceAtLeast(1)).coerceAtMost(8.0)
    private val state = ByteArray(end + 1)
    private var settled = 0
    private var filling = false
    private var step = 0
    private var within = false
    private val samples = if (sparse) ((from..end step HEAVY_STRIDE).toList() + end + (0 until from step HEAVY_STRIDE)).distinct() else emptyList()

    val progress: Float get() = settled.toFloat() / state.size

    fun next(): Int? {
        if (!filling) {
            (if (sparse) sampled() else walked())?.let { return it }
            filling = true
            step = 0
        }
        while (step <= end) {
            val frame = frameAt(step)
            if (state[frame] == UNKNOWN) {
                if (all || beside(frame, -1) == HEAVY || beside(frame, 1) == HEAVY) return frame
                settle(frame, SKIPPED)
            }
            step++
        }
        return null
    }

    private fun frameAt(offset: Int): Int = (from + offset) % (end + 1)

    private fun sampled(): Int? {
        while (step < samples.size) if (state[samples[step]] == UNKNOWN) return samples[step] else step++
        return null
    }

    private fun walked(): Int? {
        while (step <= end) {
            val frame = frameAt(step)
            when (state[frame]) {
                UNKNOWN -> return frame
                HEAVY -> {
                    // The part began between two samples.
                    for (k in 1 until HEAVY_STRIDE) if (step >= k && state[frameAt(step - k)] == UNKNOWN) return frameAt(step - k)
                    step++
                }
                else -> step = if (all) step + 1 else if (step < end) minOf(step + HEAVY_STRIDE, end) else end + 1
            }
        }
        return null
    }

    private fun beside(frame: Int, way: Int): Byte {
        var k = frame + way
        while (k in 0..end) { if (state[k] == LIGHT || state[k] == HEAVY) return state[k]; k += way }
        return LIGHT
    }

    private fun settle(frame: Int, kind: Byte) {
        if (state[frame] == UNKNOWN) settled++
        state[frame] = kind
    }

    /** Frames whose time swings around the limit stay together: every change between prepared and live frames costs a hitch. */
    fun heavy(ms: Double): Boolean {
        within = ms > limitMs || within && ms > limitMs * 0.7
        return all || within
    }

    fun done(frame: Int, heavy: Boolean) = settle(frame, if (heavy) HEAVY else LIGHT)

    private companion object { const val UNKNOWN: Byte = 0; const val LIGHT: Byte = 1; const val HEAVY: Byte = 2; const val SKIPPED: Byte = 3 }
}

/**
 * Whether drawing is so slow that playing every third frame prepared looks clearly better: [liveFps] as measured, or else [drawMs] a frame.
 * Playing takes about two thirds of the time that a frame takes to prepare, as it need not wait for the picture to be read back.
 */
internal fun standInsHelp(fps: Int, liveFps: Double?, drawMs: Double?): Boolean {
    val slow = fps.coerceAtLeast(1) / HEAVY_STRIDE.toDouble() / 2
    return if (liveFps != null) liveFps < slow else drawMs != null && 1400.0 / drawMs.coerceAtLeast(0.1) < slow
}

/** Whether live frames alone play the project at its rate, as measured in the last play. */
internal fun playsAlone(fps: Int, liveFps: Double): Boolean = liveFps >= fps * 0.95

/** Counts the live frames that were drawn unseen under prepared ones, to have the videos running when those end. */
internal class HiddenRenders {
    private var past = 0L
    private var since = -1L
    val active: Boolean @Synchronized get() = since >= 0
    @Synchronized fun start(renders: Long) { if (since < 0) since = renders }
    @Synchronized fun stop(renders: Long) { if (since >= 0) { past += (renders - since).coerceAtLeast(0L); since = -1L } }
    @Synchronized fun count(renders: Long): Long = past + if (since < 0) 0L else (renders - since).coerceAtLeast(0L)
}

/** Runs of kept frames with the short gaps that a kept frame before them can fill. */
internal fun bridged(runs: List<IntRange>): List<IntRange> {
    val out = ArrayList<IntRange>()
    for (run in runs) {
        val before = out.lastOrNull()
        if (before != null && run.first - before.last <= HEAVY_STRIDE) out[out.lastIndex] = before.first..run.last else out += run
    }
    return out
}

fun diskBudget(free: Long): Long = minOf(MAX_DISK_BUDGET, (free - DISK_RESERVE) / 4).coerceAtLeast(0L)

data class CacheKey(val projectId: String, val scene: Scene, val divisor: Int, val emoji: String, val resources: Long = 0, val accurateBlur: Boolean = true, val group: List<Long> = emptyList(), val proxies: Boolean = true)

internal fun cacheBarShows(cached: CacheKey, now: CacheKey, catchingUp: Boolean): Boolean =
    cached.projectId == now.projectId && (cached.scene.node === now.scene.node || catchingUp && cached.copy(scene = now.scene) == now)

class FramePlayer internal constructor(private val store: FrameStore, val width: Int, val height: Int) {
    class Shown(val frame: Int, val image: ImageBitmap, val at: Long)
    private class Decoded(val bitmap: Bitmap?, val image: ImageBitmap)

    var shown by mutableStateOf<Shown?>(null)
        private set
    @Volatile var shows = 0L
        private set
    private val unpacked = java.util.concurrent.atomic.AtomicLong()
    private val unpackingNs = java.util.concurrent.atomic.AtomicLong()

    /** How long a prepared frame took to unpack on average since the last call, for the work log. */
    fun takeUnpackMs(): Double {
        val count = unpacked.getAndSet(0)
        val spent = unpackingNs.getAndSet(0)
        return if (count == 0L) 0.0 else spent / 1e6 / count
    }
    private val thread = HandlerThread("am-cache-decode").apply { start() }
    private val handler = Handler(thread.looper)
    private val decoded = HashMap<Int, Decoded>()
    private val recent = ArrayDeque<Int>()
    @Volatile private var wanted = -1
    @Volatile private var ahead = false
    @Volatile private var closed = false
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val work = Runnable { decodeWanted() }

    // One thread cannot always unpack a picture within a frame on a weak phone, so a second one takes every other frame ahead.
    private val helperThread = if (store.raw) null else HandlerThread("am-cache-decode-2").apply { start() }
    private val helper = helperThread?.let { Handler(it.looper) }
    private val help = Runnable { decodeAhead(2) }
    private val inWork = HashSet<Int>()
    private val reach = if (store.raw) 2 else AHEAD

    fun want(frame: Int, playing: Boolean) {
        if (closed) return
        val version = epoch.get()
        wanted = frame
        ahead = playing
        val ready = synchronized(this) { decoded[frame] }
        if (ready != null) show(frame, ready.image, version)
        if (ready == null || playing) {
            handler.removeCallbacks(work)
            handler.post(work)
            if (playing) helper?.let { it.removeCallbacks(help); it.post(help) }
        }
    }

    private fun show(frame: Int, image: ImageBitmap, version: Long) {
        synchronized(this) {
            if (closed || epoch.get() != version) return
            if (recent.lastOrNull() != frame) { recent.addLast(frame); shows++; PlayTrace.step(frame, true) }
            while (recent.size > 2) recent.removeFirst()
            shown = Shown(frame, image, System.nanoTime())
        }
    }

    private fun decodeWanted() {
        val version = epoch.get()
        val target = wanted
        if (target < 0 || closed) return
        decode(target, version)?.let { if (wanted == target || ahead && target <= wanted && (shown?.frame ?: -1) !in target..wanted) show(target, it.image, version) }
        if (ahead) decodeAhead(1)
    }

    /** Unpacks the coming frames; with a helper each thread takes every other one, starting [from] frames ahead. */
    private fun decodeAhead(from: Int) {
        val version = epoch.get()
        val target = wanted
        if (target < 0 || !ahead) return
        for (k in from..reach step (if (helper == null) 1 else 2)) {
            if (wanted != target || closed || epoch.get() != version) return
            val frame = target + k
            val made = decode(frame, version) ?: continue
            if (wanted == frame) show(frame, made.image, version)
        }
    }

    private fun decode(frame: Int, version: Long): Decoded? {
        synchronized(this) {
            decoded[frame]?.let { return it }
            if (!inWork.add(frame)) return null
        }
        try { return unpack(frame, version) } finally { synchronized(this) { inWork.remove(frame) } }
    }

    private fun unpack(frame: Int, version: Long): Decoded? {
        if (!current(frame, version)) return null
        val bytes = store[frame] ?: return null
        if (!current(frame, version)) return null
        val reuse = synchronized(this) { victim() }
        val began = System.nanoTime()
        val made = if (store.raw) {
            Decoded(null, (try { rawFrameImage(bytes, width, height) } catch (_: OutOfMemoryError) { null }) ?: return null)
        } else {
            val bitmap = decodeEncoded(bytes, reuse) ?: return null
            Decoded(bitmap, bitmap.asImageBitmap())
        }
        unpackingNs.addAndGet(System.nanoTime() - began)
        unpacked.incrementAndGet()
        synchronized(this) {
            if (closed || version != epoch.get()) {
                made.bitmap?.recycle()
                return null
            }
            decoded[frame] = made
        }
        return made
    }

    private fun current(frame: Int, version: Long): Boolean {
        if (closed || version != epoch.get()) return false
        val now = wanted
        return frame == now || (ahead && frame in now..now + reach)
    }

    private fun decodeEncoded(bytes: ByteArray, reuse: Bitmap?): Bitmap? {
        val options = BitmapFactory.Options().apply { inMutable = true; inBitmap = reuse }
        val bitmap = try {
            try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
            catch (_: IllegalArgumentException) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inMutable = true })
            }
        } catch (_: OutOfMemoryError) { null }
        return bitmap
    }

    private fun victim(): Bitmap? {
        if (decoded.size < reach + 3) return null
        val target = wanted
        val frame = decoded.keys.filter { it !in recent && it !in target..target + reach }.maxByOrNull { abs(it - target) } ?: return null
        val removed = decoded.remove(frame) ?: return null
        if (store.raw) releaseFrameImage(removed.image)
        return removed.bitmap
    }

    internal fun drop() {
        epoch.incrementAndGet()
        val gone = synchronized(this) { decoded.values.toList().also { decoded.clear(); recent.clear() } }
        shown = null
        if (store.raw) gone.forEach { releaseFrameImage(it.image) }
    }

    internal fun close() {
        closed = true
        handler.removeCallbacks(work)
        thread.quitSafely()
        helperThread?.quitSafely()
        drop()
    }
}

object PreviewCache {
    enum class Phase { Empty, Rendering, Ready }
    enum class PreRender { None, Rendering, Ready, Outdated }
    private enum class Outcome { Done, Full, Stopped, Failed, NoMemory }

    var phase by globalState { mutableStateOf(Phase.Empty) }
        private set
    var progress by globalState { mutableFloatStateOf(0f) }
        private set
    var key by globalState { mutableStateOf<CacheKey?>(null) }
        private set
    var player by globalState { mutableStateOf<FramePlayer?>(null) }
        private set
    private var rendered by globalState { mutableStateOf<CacheKey?>(null) }
    var paused by globalState { mutableStateOf(false) }
        private set
    private var resumable = false
    private var storeSize = 0 to 0
    @Volatile private var store: FrameStore? = null
    @Volatile private var stopRequested = false
    @Volatile private var memoryStopped = false
    @Volatile private var building: FrameStore? = null
    private var job: Job? = null
    private var generation = 0
    var revision by globalState { mutableLongStateOf(0L) }
        private set
    private var revisedNs = 0L
    private fun revise(force: Boolean = false) {
        val now = System.nanoTime()
        if (force || now - revisedNs > 100_000_000L) { revisedNs = now; revision++ }
    }
    fun runs(): List<IntRange> = if (!paused && (automatic || phase == Phase.Ready)) store?.runs()?.let { if (heavyOnly && sparse) bridged(it) else it }.orEmpty() else emptyList()
    fun runsFor(state: EditorState): List<IntRange> =
        if (key?.let { cacheBarShows(it, keyOf(state), automatic && phase != Phase.Rendering) } == true) runs() else emptyList()
    var fit by globalState { mutableFloatStateOf(0f) }
    var checkerCell by globalState { mutableFloatStateOf(25f) }
    var automatic = false
        private set
    val heavyOnly: Boolean get() = automatic && !PlatformFeatures.desktop

    /** The user asked for the whole project to be prepared, without waiting for a pause in the work. */
    var rushing by globalState { mutableStateOf(false) }
        private set

    /** How far the preparation of the preview is, while heavy frames are being drawn. */
    var preparing by globalState { mutableStateOf<Float?>(null) }
        private set
    private var prepared by globalState { mutableStateOf(false) }

    /** The preparation was cut short, by a touch or because the engine was busy, and is to go on. */
    var unfinished = false
        private set

    /** How many frames the last round of the preparation drew. */
    var lastDrawn = 0
        private set
    private var saidWaiting = false
    private var saidCopies = false

    /** The last round did nothing because something else has to be ready first; asking again later is no failure. */
    var waits = false
        private set

    fun rush() {
        light.clear()
        prepared = false
        rushing = true
    }

    fun stopRushing() { rushing = false }

    /** Drawing is slower than a sixth of the project's rate, so a prepared frame also stands in for the two after it. */
    var sparse by globalState { mutableStateOf(false) }
        private set
    private var livePace: Double? = null
    /** The project whose last play needed no prepared frames. */
    private var smooth: String? = null
    internal val hidden = HiddenRenders()

    /** How many frames a second were drawn live while nothing prepared was shown. */
    fun notePace(project: String, fps: Int, liveFps: Double) {
        livePace = liveFps
        smooth = project.takeIf { playsAlone(fps, liveFps) }
        if (heavyOnly) sparse = standInsHelp(fps, liveFps, null)
    }

    /** The kept frame to show for [frame] while playing: itself, or one just before it until it is ready. */
    fun near(frame: Int): Int? {
        val kept = store ?: return null
        if (frame in kept) return frame
        if (!heavyOnly || !sparse || light[frame]) return null
        for (k in 1 until HEAVY_STRIDE) {
            if (frame - k < 0 || light[frame - k]) return null
            if (frame - k in kept) return frame - k
        }
        return null
    }

    private fun runAt(frame: Int): IntRange? = runs().firstOrNull { frame in it }

    /** Like [near], but not for a stretch shorter than half a second: changing to it and back costs more than it saves. */
    fun playable(frame: Int): Int? {
        // A project that already plays at its own rate gains nothing, and every change costs a hitch at the place where the user stops most.
        if (automatic && !heavyOnly && smooth != null && smooth == key?.projectId) return null
        val shown = near(frame) ?: return null
        val scene = key?.scene
        if (!automatic || scene == null) return shown
        val run = runAt(frame) ?: return null
        return shown.takeIf { run.last - run.first >= scene.fps / 2 || run.last >= scene.lastFrame }
    }

    /** The prepared stretch is about to end and live frames follow it. */
    fun runsOut(frame: Int): Boolean {
        val scene = key?.scene ?: return false
        if (!automatic) return false
        val run = runAt(frame) ?: return true
        return run.last < scene.lastFrame && run.last - frame <= scene.fps * 2 / 3
    }

    private val light = java.util.BitSet()
    private var preparedCell = 0f

    /** Some kept frame shows the checkerboard behind the project; only then does the size of its squares matter. */
    @Volatile private var checkered = false

    private fun resourcesOf(scene: Scene, revision: Long): Long {
        val known = resourced
        if (known != null && known.first === scene.node) return if (known.second) revision else 0L
        return (scene.resourceRanges().isNotEmpty()).also { resourced = scene.node to it }.let { if (it) revision else 0L }
    }
    @Volatile private var resourced: Pair<app.absentmotion.model.XmlNode, Boolean>? = null

    /** What makes the kept frames useless, or null while they can be used on. */
    private fun outdated(previous: CacheKey?, next: CacheKey, width: Int, height: Int, cell: Float): String? = when {
        !automatic || previous == null -> ""
        previous.projectId != next.projectId || previous.group != next.group -> "another project or group"
        previous.copy(scene = next.scene, resources = next.resources) != next -> "the settings of the preview"
        player?.width != width || player?.height != height -> "the size"
        checkered && abs(preparedCell - cell) > 0.5f -> "the checkerboard"
        else -> null
    }
    private var slowUntilNs = 0L
    @Volatile private var interactionNs = 0L
    fun interaction() { interactionNs = System.nanoTime() }
    val idleMs: Long get() = if (PlatformFeatures.desktop) 1_000L else 700L
    fun idle(): Boolean = System.nanoTime() - interactionNs >= idleMs * 1_000_000L

    suspend fun follow(next: CacheKey) {
        val previous = key ?: return
        if (!automatic || phase == Phase.Rendering || previous == next || previous.copy(scene = next.scene, resources = next.resources) != next) return
        val dirty = withContext(Dispatchers.Default) {
            (if (previous.scene == next.scene) emptyList() else previewDirtyRanges(previous.scene, next.scene)) +
                // A font or picture that came in later shows only where it is used.
                if (previous.resources == next.resources) emptyList() else next.scene.resourceRanges()
        }
        currentCoroutineContext().ensureActive()
        if (key !== previous) return
        val before = store?.count ?: 0
        val kept = store
        if (kept != null) withContext(Dispatchers.IO) { kept.removeWhere { frame -> dirty.any { frame in it } || frame > next.scene.lastFrame } }
        currentCoroutineContext().ensureActive()
        if (key !== previous) return
        (before - (store?.count ?: 0)).let { if (it > 0) WorkLog.add("prepared frames: $it of $before outdated by a change${if (previous.resources != next.resources) " of a font or picture" else ""}") }
        dirty.forEach { light.clear(it.first.coerceAtLeast(0), it.last.coerceAtLeast(0) + 1) }
        if (dirty.isNotEmpty()) player?.drop()
        key = next
        revise(force = true)
    }

    suspend fun prepare(state: EditorState, context: Context, accept: () -> Boolean) {
        unfinished = false
        waits = false
        lastDrawn = 0
        if (!accept() || phase == Phase.Rendering || fit <= 0f || !state.settings.backgroundPreview) return
        val next = keyOf(state)
        val at = state.frame
        val cell = checkerCell
        val raw = PlatformFeatures.desktop
        val (width, height) = if (raw) cacheFrameSize(next.scene.width, next.scene.height, fit, next.divisor) else heavyFrameSize(next.scene.width, next.scene.height)
        val previous = key
        val why = outdated(previous, next, width, height, cell)
        if (why != null) {
            if (!automatic && previous == next && phase == Phase.Ready) return
            store?.count?.let { if (it > 0 && why.isNotEmpty()) WorkLog.add("prepared frames: all $it dropped, $why changed") }
            clear(forget = false)
            val manager = context.applicationContext.getSystemService(ActivityManager::class.java)
            val budget = if (raw) rawStoreBudget(Runtime.getRuntime().maxMemory(), ActivityManager.MemoryInfo().also { manager?.getMemoryInfo(it) }.totalMem)
                else storeBudget(previewCacheBudget(manager?.memoryClass ?: 128, manager?.isLowRamDevice == true, Tier.compatible), width, height)
            val again = if (raw) null else reopened(context.applicationContext, budget, next, width, height, cell)
            if (key != null) return
            store = again?.store ?: FrameStore(0, budget, raw = raw)
            again?.light?.let { light.or(it) }
            if (again != null && again.store.count > 0) WorkLog.add("prepared frames: ${again.store.count} found again")
            player = FramePlayer(store!!, width, height)
            automatic = true
            preparedCell = cell
        } else {
            follow(next)
            if (!checkered) preparedCell = cell
        }
        key = next
        phase = Phase.Ready
        val mine = generation
        fun current() = generation == mine && accept() && key == next && resourcesOf(next.scene, state.engine.mediaRevision.value) == next.resources
        if (!current() || System.nanoTime() < slowUntilNs) return
        val built = store ?: return
        if (!raw) {
            unfinished = true
            return prepareHeavy(state, next, at, width, height, cell, built, ::current)
        }
        val encoder = if (built.raw) null else try { Encoder(width, height) } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
            return
        }
        try {
            val order = previewOrder(next.scene.lastFrame, at, if (built.raw) 30 else 1)
            var index = 0
            var refused = 0
            while (index < order.size) {
                val frame = order[index]
                currentCoroutineContext().ensureActive()
                if (!current()) return
                if (frame in built) { index++; continue }
                if (!heapRoom(width.toLong() * height * 12)) return
                val started = System.nanoTime()
                val pixels = state.engine.capturePreviewFrame(next.scene, next.scene.frameStart(frame), width, height, next.accurateBlur, ::current)
                if (pixels == null) {
                    if (!built.raw || ++refused >= 20) { refused = 0; index++; continue }
                    delay(50)
                    continue
                }
                refused = 0
                index++
                currentCoroutineContext().ensureActive()
                if (!current()) return
                val stored = withContext(Dispatchers.Default) { if (encoder == null) pixels.also { if (flattenOnChecker(it, width, height, cell)) checkered = true } else encoder.encode(pixels, cell, true) } ?: return
                if (!current()) return
                while (!built.put(frame, stored)) if (!built.evictFarther(at, frame)) { revise(force = true); return }
                revise()
                val elapsed = System.nanoTime() - started
                if (elapsed > 80_000_000L) {
                    slowUntilNs = System.nanoTime() + 10_000_000_000L
                    if (!built.raw) return
                    delay(10_000L)
                    continue
                }
                delay(maxOf(30L, elapsed / 1_000_000))
            }
            revise(force = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
        } catch (e: Exception) {
            Log.w(TAG, "automatic preview preparation failed", e)
            slowUntilNs = System.nanoTime() + 10_000_000_000L
        } finally { encoder?.bitmap?.recycle() }
    }

    private var shelf: FrameShelf? = null
    private var shelfPrint = ""
    /** The scene that the notes beside the kept frames speak of; frames of another one are only written after they are renewed. */
    @Volatile private var remembered: app.absentmotion.model.XmlNode? = null

    private suspend fun reopened(context: Context, memory: Long, next: CacheKey, width: Int, height: Int, cell: Float): FrameShelf.Found? = withContext(Dispatchers.IO) {
        val folder = context.cacheDir
        val files = FrameShelf(folder, next.projectId)
        val room = runCatching { diskBudget(folder.usableSpace + files.size) }.getOrDefault(0L)
        if (room <= memory) return@withContext null
        folder.listFiles { f -> f.name.startsWith(CACHE_PREFIX) && !f.name.startsWith(FrameShelf.PREFIX) }?.forEach { it.delete() }
        val media = (next.scene.shownStretches().keys + next.scene.node.imageUris()).sorted().joinToString("\n") { uri ->
            // The device number of a storage may be another one after the phone was started again.
            "$uri ${app.absentmotion.media.mediaVersion(context, uri)?.split(':')?.takeLast(2)?.joinToString(":")}"
        }
        val print = "${app.absentmotion.BuildConfig.VERSION_NAME} ${next.divisor} ${next.emoji} ${next.accurateBlur} ${next.group} ${next.proxies} ${width}x$height $cell\n$media"
        runCatching { files.open(print, next.scene, room) }.onFailure { Log.w(TAG, "no room for prepared frames on the disk", it) }.getOrNull()?.also {
            shelf = files
            shelfPrint = print
            remembered = if (it.current) next.scene.node else null
        }
    }

    private fun remember(next: CacheKey, quick: java.util.BitSet) {
        val files = shelf ?: return
        if (runCatching { files.note(shelfPrint, next.scene, quick) }.isSuccess) remembered = next.scene.node
    }

    private suspend fun prepareHeavy(state: EditorState, next: CacheKey, at: Int, width: Int, height: Int, cell: Float, built: FrameStore, current: () -> Boolean) {
        if (built.onDisk && remembered !== next.scene.node) (light.clone() as java.util.BitSet).let { quick -> withContext(Dispatchers.IO) { remember(next, quick) } }
        val costly = if (rushing) null else withContext(Dispatchers.Default) { next.scene.costlyFrames() }
        // What earlier rounds made counts from the start, or the percentage would fall back after every touch.
        fun planned() = HeavyFrames(next.scene.lastFrame, at, next.scene.fps, rushing, sparse, smooth != null && smooth == next.projectId).also {
            for (frame in 0..next.scene.lastFrame) if (frame in built) it.done(frame, true) else if (light[frame] || costly?.get(frame) == false) it.done(frame, false)
        }
        var plan = planned()
        fun toDraw(): Int? {
            while (true) {
                val frame = plan.next() ?: return null
                if (frame in built) plan.done(frame, true) else if (light[frame]) plan.done(frame, false) else return frame
            }
        }
        if (toDraw() == null) { prepared = true; unfinished = false; return }
        // The light copies of its videos first: reading the originals takes several times longer, and the preview needs them at once.
        if (!rushing && VideoProxies.urgent) {
            if (!saidCopies) WorkLog.add("preparing waits until the light copies of this project's videos are made")
            saidCopies = true
            waits = true
            return
        }
        saidCopies = false
        prepared = false
        val encoders = try { arrayOf(Encoder(width, height), Encoder(width, height)) } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
            return
        }
        var frames = 0
        var heavyFrames = 0
        var failures = 0
        var full = false
        var drawMs = 0.0
        var stillMs = 0.0
        var quickestMs = Double.MAX_VALUE
        var lightRow = 0
        val started = System.nanoTime()
        try {
            coroutineScope {
                var pending: Pair<Int, Deferred<ByteArray?>>? = null
                suspend fun keep(): Boolean {
                    val (frame, encoding) = pending ?: return true
                    pending = null
                    val stored = encoding.await() ?: return false
                    if (key != next || store !== built) return false
                    while (!built.put(frame, stored)) if (!built.evictFarther(at, frame)) { full = true; return false }
                    revise()
                    return true
                }
                state.engine.backgroundFrames(next.scene, current) { draw ->
                    while (current()) {
                        val frame = toDraw() ?: break
                        if (!heapRoom(width.toLong() * height * 12)) break
                        val began = System.nanoTime()
                        // Not on the interface's thread: a frame would wait there for the screen several times over.
                        val pixels = try { withContext(Dispatchers.Default) { draw(next.scene.frameStart(frame), width, height, next.accurateBlur) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            if (current()) Log.w(TAG, "frame $frame is not ready for the preview", e)
                            null
                        }
                        val ms = (System.nanoTime() - began) / 1e6
                        val drawnMs = state.engine.lastStillMs
                        if (pixels == null) {
                            if (!current()) break
                            failures++
                            // Some phones cannot read the original beside the picture on the screen; its light copy will do as soon as it is made.
                            if (failures >= 5 || VideoProxies.progress.value.isNotEmpty()) break
                            plan.done(frame, true)
                            continue
                        }
                        failures = 0
                        frames++
                        drawMs += ms
                        stillMs += drawnMs
                        val heavy = plan.heavy(drawnMs)
                        if (!keep()) break
                        if (heavy) {
                            // Light copies of the videos wait: until the frames are there, they take the graphics and the video chip away from them.
                            VideoProxies.preparing = true
                            heavyFrames++
                            lightRow = 0
                            val encoder = encoders[heavyFrames and 1]
                            pending = frame to async(Dispatchers.Default) { encoder.encode(pixels, cell) }
                        } else {
                            if (key == next) {
                                light.set(frame)
                                // What lies between two quick frames counts with them, also in the next round.
                                for (k in 2..HEAVY_STRIDE) if (frame >= k && light[frame - k] && (1 until k).none { frame - it in built }) { light.set(frame - k, frame); break }
                            }
                            if (++lightRow >= 20) VideoProxies.preparing = false
                        }
                        plan.done(frame, heavy)
                        quickestMs = minOf(quickestMs, drawnMs)
                        if (frames == 3 && livePace == null && standInsHelp(next.scene.fps, null, quickestMs) != sparse) {
                            if (!keep()) break
                            sparse = !sparse
                            plan = planned()
                        }
                        if (heavyFrames >= 3 || rushing) preparing = plan.progress
                        delay(1)
                    }
                    keep()
                }
            }
            if (!full && failures < 5 && key == next && toDraw() == null) prepared = true
            if (prepared || full) unfinished = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: OutOfMemoryError) {
            slowUntilNs = System.nanoTime() + 30_000_000_000L
        } catch (e: Exception) {
            Log.w(TAG, "background preview failed", e)
            WorkLog.add("preparing failed: ${e.javaClass.simpleName}")
            slowUntilNs = System.nanoTime() + 10_000_000_000L
        } finally {
            VideoProxies.preparing = false
            preparing = null
            encoders.forEach { it.bitmap.recycle() }
            if (built.onDisk && frames > heavyFrames && key == next) (light.clone() as java.util.BitSet).let { quick -> withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { remember(next, quick) } }
            revise(force = true)
            lastDrawn = frames
            val waiting = failures > 0 && VideoProxies.progress.value.isNotEmpty()
            if (waiting && !saidWaiting) WorkLog.add("preparing waits for the light copy of a video")
            saidWaiting = waiting
            if (heavyFrames > 0 || failures > 0 && !waiting) WorkLog.add("preparing: %d frames in %.1f s, %.0f ms each (%.0f to draw) at %dx%d, ready %d%%%s%s%s%s".format(java.util.Locale.ROOT,
                frames, (System.nanoTime() - started) / 1e9, drawMs / frames.coerceAtLeast(1), stillMs / frames.coerceAtLeast(1), width, height, (plan.progress * 100).toInt(),
                if (sparse) ", every third first" else "", if (rushing) ", whole project asked for" else "", if (full) ", storage full" else "", if (failures > 0) ", $failures not drawn" else ""))
            if (frames > 0) Log.i(TAG, "background drawn=%d kept=%d size=%dx%d bytes=%d ms=%d frameAvg=%.1f drawAvg=%.1f progress=%.2f done=%b full=%b".format(
                frames, built.count, width, height, built.bytes, (System.nanoTime() - started) / 1_000_000, drawMs / frames, stillMs / frames, plan.progress, plan.next() == null, full))
        }
    }

    val first: Int get() = store?.first ?: 0
    val last: Int get() = store?.last ?: -1

    fun covers(frame: Int): Boolean = store?.contains(frame) == true

    fun preRender(state: EditorState, resources: Long = state.engine.mediaRevision.value): PreRender = when {
        phase == Phase.Rendering -> PreRender.Rendering
        heavyOnly && rushing -> if (prepared) PreRender.Ready else PreRender.Rendering
        paused -> PreRender.None
        phase == Phase.Ready && !automatic && key == keyOf(state, resources) -> PreRender.Ready
        rendered?.projectId == state.projectId -> PreRender.Outdated
        else -> PreRender.None
    }

    fun keyOf(state: EditorState, resources: Long = state.engine.mediaRevision.value) =
        CacheKey(state.projectId, state.scene, state.settings.previewQuality.divisor, state.settings.emojiCacheKey, resourcesOf(state.scene, resources), state.settings.fullMotionBlur, state.groupPath, state.settings.useProxies)

    fun render(state: EditorState, context: Context, scope: CoroutineScope) {
        if (phase == Phase.Rendering) return
        val app = context.applicationContext
        val scene = state.scene
        val divisor = state.settings.previewQuality.divisor
        val (width, height) = cacheFrameSize(scene.width, scene.height, fit, divisor)
        val manager = app.getSystemService(ActivityManager::class.java)
        val memory = storeBudget(previewCacheBudget(manager?.memoryClass ?: 128, manager?.isLowRamDevice == true, Tier.compatible), width, height)
        val folder = app.cacheDir
        val onDisk = runCatching { diskBudget(folder.usableSpace) }.getOrDefault(0L)
        val budget = maxOf(memory, onDisk)
        val expected = previewRange(scene.lastFrame, state.frame, budget, width, height)
        val range = expected.first..maxOf(scene.lastFrame, 0)
        val next = keyOf(state)
        val cell = checkerCell
        val kept = store?.takeIf { paused && !automatic && phase == Phase.Ready && key == next && storeSize == width to height }
        if (kept != null && (!resumable || kept.last >= scene.lastFrame)) {
            paused = false
            rendered = next
            revise(force = true)
            toast(app, rangeLabel(app, scene.fps))
            return
        }
        if (kept == null) clear() else {
            paused = false
            stopRequested = false
            memoryStopped = false
            player?.close()
            player = null
            progress = (kept.count.toFloat() / (range.last - kept.first + 1).coerceAtLeast(1)).coerceAtMost(0.99f)
        }
        state.playing = false
        val mine = generation
        phase = Phase.Rendering
        job = scope.launch {
            var made: FrameStore? = null
            try {
                val started = System.nanoTime()
                val built = kept ?: withContext(Dispatchers.IO) {
                    folder.listFiles { f -> f.name.startsWith(CACHE_PREFIX) && !f.name.startsWith(FrameShelf.PREFIX) }?.forEach { it.delete() }
                    if (onDisk > memory) runCatching { FrameStore(range.first, budget, java.io.File(folder, CACHE_PREFIX + System.nanoTime() + ".bin")) }.getOrNull() else null
                } ?: FrameStore(range.first, memory)
                made = built
                building = built
                var resources = next.resources
                val outcome = try {
                    withContext(Dispatchers.Default) { renderFrames(state.engine, scene, if (kept == null) range else kept.last + 1..range.last, expected.count(), (range.last - built.first + 1).coerceAtLeast(1), width, height, cell, next.accurateBlur, built) { resources = it } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    Outcome.NoMemory
                } catch (e: Exception) {
                    Log.w(TAG, "preview render failed", e)
                    Outcome.Failed
                }
                if (mine != generation) return@launch
                val ms = (System.nanoTime() - started) / 1e6
                val per = built.count.coerceAtLeast(1)
                Log.i(TAG, "render %s frames=%d of %d size=%dx%d bytes=%d avg=%d budget=%d ms=%.0f perFrame=%.1f still=%.1f encode=%.1f".format(
                    outcome, built.count, range.count(), width, height, built.bytes, built.bytes / per, budget, ms, ms / per, stillNs / 1e6 / per, encodeNs / 1e6 / per))
                finish(app, next.copy(resources = resourcesOf(scene, resources)), built, width, height, outcome, scene.lastFrame, scene.fps)
            } finally {
                if (building === made) building = null
            made?.let { if (store !== it) it.close() }
                if (mine == generation && phase == Phase.Rendering) phase = Phase.Empty
            }
        }
    }

    private class Encoder(private val width: Int, private val height: Int) {
        val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val out = ByteArrayOutputStream(width * height / 4)

        fun encode(pixels: ByteArray, cell: Float, lossless: Boolean = false): ByteArray? {
            if (flattenOnChecker(pixels, width, height, cell)) checkered = true
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            out.reset()
            return if (bitmap.compress(if (lossless) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, QUALITY, out)) out.toByteArray() else null
        }
    }

    @Volatile private var stillNs = 0L
    @Volatile private var encodeNs = 0L

    private suspend fun renderFrames(engine: EngineThread, scene: Scene, range: IntRange, expected: Int, total: Int, width: Int, height: Int, cell: Float, accurateBlur: Boolean, built: FrameStore,
                                     ready: (Long) -> Unit): Outcome =
        engine.exportSession(scene, Smoothing(), scene.fps) {
            ready(engine.mediaRevision.value)
            stillNs = 0L
            encodeNs = 0L
            val encoders = arrayOf(Encoder(width, height), Encoder(width, height))
            try {
                coroutineScope {
                    var pending: Deferred<ByteArray?>? = null
                    suspend fun keep(): Outcome? {
                        val previous = pending ?: return null
                        pending = null
                        val bytes = previous.await() ?: return Outcome.Failed
                        if (!built.add(bytes)) return Outcome.Full
                        val fit = if (built.bytes > 0) (built.budget.toDouble() * built.count / built.bytes).toInt() else expected
                        progress = (built.count.toFloat() / fit.coerceIn(1, total)).coerceAtMost(0.99f)
                        return null
                    }
                    for ((index, frame) in range.withIndex()) {
                        if (stopRequested) return@coroutineScope keep() ?: Outcome.Stopped
                        if (!heapRoom(width.toLong() * height * 12)) return@coroutineScope keep() ?: Outcome.Full
                        val started = System.nanoTime()
                        val pixels = previewStill(scene.frameStart(frame), width, height, accurateBlur)
                        stillNs += System.nanoTime() - started
                        keep()?.let { return@coroutineScope it }
                        if (pixels == null) return@coroutineScope Outcome.Failed
                        val encoder = encoders[index and 1]
                        pending = async(Dispatchers.Default) {
                            val began = System.nanoTime()
                            encoder.encode(pixels, cell).also { encodeNs += System.nanoTime() - began }
                        }
                    }
                    keep() ?: Outcome.Done
                }
            } finally {
                encoders.forEach { it.bitmap.recycle() }
            }
        }

    private fun heapRoom(needed: Long): Boolean {
        val runtime = Runtime.getRuntime()
        return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()) > needed + 24 * MIB
    }

    private fun finish(context: Context, next: CacheKey, built: FrameStore, width: Int, height: Int, outcome: Outcome, lastFrame: Int, fps: Int) {
        if (outcome == Outcome.NoMemory) {
            clear()
            toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        if (built.count == 0) {
            phase = Phase.Empty
            if (outcome == Outcome.Failed) toast(context, context.getString(R.string.preview_cache_failed))
            else if (outcome == Outcome.Full) toast(context, context.getString(R.string.preview_cache_no_memory))
            return
        }
        store = built
        key = next
        paused = outcome == Outcome.Stopped && !memoryStopped
        resumable = paused
        rendered = if (paused) null else next
        storeSize = width to height
        player = FramePlayer(built, width, height)
        phase = Phase.Ready
        progress = 1f
        when {
            outcome == Outcome.Failed -> toast(context, context.getString(R.string.preview_cache_failed))
            (outcome != Outcome.Stopped || memoryStopped) && (built.first > 0 || built.last < lastFrame) ->
                toast(context, context.getString(R.string.preview_cache_partial, timecode(built.first, fps), timecode(built.last + 1, fps)))
        }
    }

    fun rangeLabel(context: Context, fps: Int): String =
        context.getString(R.string.preview_cache_ready_range, timecode(first, fps), timecode(last + 1, fps))

    private fun timecode(frame: Int, fps: Int): String = app.absentmotion.ui.editor.TimelineMath.timecode(frame, fps)

    fun cancel() {
        if (phase == Phase.Rendering) stopRequested = true
    }

    fun pause() {
        if (phase != Phase.Ready || automatic) return
        paused = true
        rendered = null
        revise(force = true)
    }

    fun forget() {
        if (automatic) rendered = null else remove()
    }

    fun remove() {
        clear()
        rendered = null
        rushing = false
    }

    /** Lets go of the frames; what lies on the disk stays there for the next time the project is opened, unless it is to be [forget]ten. */
    fun clear(forget: Boolean = false) {
        generation++
        stopRequested = false
        memoryStopped = false
        job?.cancel()
        job = null
        store?.close(delete = forget)
        store = null
        if (forget) shelf?.delete()
        shelf = null
        remembered = null
        key = null
        paused = false
        resumable = false
        player?.close()
        player = null
        phase = Phase.Empty
        progress = 0f
        automatic = false
        sparse = false
        livePace = null
        light.clear()
        checkered = false
        slowUntilNs = 0L
        revise(force = true)
    }

    fun trim(level: Int) {
        if (level == RUNNING_LOW || level == RUNNING_CRITICAL) {
            if (phase == Phase.Rendering && building?.onDisk != true) {
                memoryStopped = true
                cancel()
                Log.i(TAG, "rendering stopped early at trim level $level")
            }
            // Frames on the disk take no memory: only the few unpacked ones go.
            if (level == RUNNING_CRITICAL && automatic && store?.onDisk == true) player?.drop()
            else if (level == RUNNING_CRITICAL && automatic) {
                generation++
                store?.removeWhere { true }
                player?.drop()
                slowUntilNs = System.nanoTime() + 30_000_000_000L
                revise(force = true)
            }
            return
        }
        if (level < BACKGROUND) {
            if (level >= UI_HIDDEN) player?.drop()
            return
        }
        if (phase == Phase.Empty) return
        if (phase == Phase.Ready && automatic && store?.onDisk == true) { player?.drop(); return }
        remove()
        Log.i(TAG, "cache freed at trim level $level")
    }

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    private const val RUNNING_LOW = 10
    private const val RUNNING_CRITICAL = 15
    private const val UI_HIDDEN = 20
    private const val BACKGROUND = 40
}
