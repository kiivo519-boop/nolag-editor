package app.absentmotion.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import app.absentmotion.library.openableUri
import app.absentmotion.model.LayerTrack
import app.absentmotion.model.Scene
import app.absentmotion.model.layerTracks
import app.absentmotion.model.videoTimeUs
import app.absentmotion.platform.intOr
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** A finished part of a light copy: it shows [startUs] until [endUs] of the video. */
internal class LightPart(val index: Int, val startUs: Long, val endUs: Long, val file: File) {
    val uri: String get() = Uri.fromFile(file).toString()
    operator fun contains(timeUs: Long) = (timeUs >= startUs || index == 0) && timeUs < endUs
}

/** What the open project shows of a video. [nearUs] is where the playhead stands in it, or less than zero. */
internal class Wish(val shown: List<LongRange>) {
    @Volatile var nearUs = -1L
}

/**
 * The light copy of a long video is made in parts, each a file of its own. The part under the playhead comes first and is used at once,
 * so the original is played for seconds instead of minutes, and what is made stays when the project is closed halfway.
 */
internal object CopyParts {
    const val PART_US = 10_000_000L
    const val FEWEST = 3
    const val EXTENSION = "piece"

    /** Where the parts begin: at key frames, where a part needs no frame before it, unless those lie very far apart. */
    fun starts(stamps: LongArray, syncs: LongArray): LongArray {
        if (stamps.isEmpty()) return LongArray(0)
        val out = ArrayList<Long>()
        out += 0L
        val last = stamps.last()
        var next = 0
        while (last - out.last() > PART_US * 3 / 2) {
            val from = out.last() + PART_US
            while (next < syncs.size && syncs[next] < from) next++
            val key = syncs.getOrNull(next)?.takeIf { it <= from + PART_US }
            val at = key ?: stamps[stamps.binarySearch(from).let { if (it >= 0) it else -it - 1 }.coerceAtMost(stamps.lastIndex)]
            if (at <= out.last() || last - at < PART_US / 4) break
            out += at
        }
        return out.toLongArray()
    }

    /** The parts still to be made that the project shows. */
    fun shown(starts: LongArray, missing: List<Int>, wish: Wish?): List<Int> = if (wish == null) emptyList() else missing.filter { part ->
        val from = starts[part]
        val until = starts.getOrElse(part + 1) { Long.MAX_VALUE }
        wish.shown.any { it.first < until && it.last >= from }
    }

    /** What to make next: from the playhead on, then what lies before it, and what the project doesn't show last. */
    fun next(starts: LongArray, missing: List<Int>, wish: Wish?): Int? {
        val among = shown(starts, missing, wish).ifEmpty { missing }
        val at = wish?.nearUs?.takeIf { it >= 0 }?.let { near -> starts.indexOfLast { it <= near }.coerceAtLeast(0) } ?: 0
        return among.filter { it >= at }.minOrNull() ?: among.maxOrNull()
    }

    fun file(folder: File, key: String, index: Int, startUs: Long, endUs: Long): File = File(folder, "$key-$index-$startUs-$endUs.$EXTENSION")

    fun read(folder: File, key: String): List<LightPart> = folder.listFiles { f -> f.extension == EXTENSION && f.name.startsWith("$key-") }.orEmpty().mapNotNull { file ->
        val (index, from, until) = file.nameWithoutExtension.removePrefix("$key-").split('-').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 3 } ?: return@mapNotNull null
        LightPart(index.toInt(), from, until, file)
    }.sortedBy { it.index }

    fun keyOf(file: File): String = file.name.substringBefore('-')

    fun sameFrames(source: LongArray, startUs: Long, endUs: Long, part: LongArray): Boolean {
        val from = source.binarySearch(startUs).let { if (it >= 0) it else -it - 1 }
        val until = if (endUs == Long.MAX_VALUE) source.size else source.binarySearch(endUs).let { if (it >= 0) it else -it - 1 }
        return part.size == until - from && part.indices.all { abs(source[from + it] - startUs - part[it]) <= 1_000 }
    }

    /** Puts the parts into one file without coding them again. False when they cannot stand in one track; they are then used as they are. */
    fun join(context: Context, parts: List<LightPart>, out: File, cancelled: () -> Boolean): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 28) return false
        var muxer: MediaMuxer? = null
        var track = -1
        var first: MediaFormat? = null
        var buffer = ByteBuffer.allocateDirect(1 shl 20)
        val info = MediaCodec.BufferInfo()
        try {
            for (part in parts) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(context, Uri.parse(openableUri(part.uri)), null)
                    val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }.withIndex().first { it.value.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    extractor.selectTrack(format.index)
                    val known = first
                    if (known == null) {
                        first = format.value
                        val opened = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        muxer = opened
                        val turn = format.value.intOr(MediaFormat.KEY_ROTATION, 0)
                        if (turn != 0) opened.setOrientationHint(turn)
                        track = opened.addTrack(format.value)
                        opened.start()
                    } else if (listOf("csd-0", "csd-1").any { bytes(known, it) != bytes(format.value, it) }) return false
                    while (true) {
                        if (cancelled()) return false
                        val size = extractor.sampleSize
                        if (size < 0) break
                        if (size > buffer.capacity()) buffer = ByteBuffer.allocateDirect((size * 5 / 4).toInt())
                        val read = extractor.readSampleData(buffer, 0)
                        if (read < 0) break
                        val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                        info.set(0, read, part.startUs + extractor.sampleTime, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer?.writeSampleData(track, buffer, info)
                        extractor.advance()
                    }
                } finally { extractor.release() }
            }
            muxer?.stop()
            return muxer != null
        } finally { runCatching { muxer?.release() } }
    }

    private fun bytes(format: MediaFormat, key: String): List<Byte>? = if (format.containsKey(key)) format.getByteBuffer(key)?.duplicate()?.let { b -> b.rewind(); List(b.remaining()) { b.get() } } else null
}

/** The stretches of each video that the project shows, from the start and end of its layers and a few moments between, as speed may turn back. */
internal fun Scene.shownStretches(): Map<String, List<LongRange>> {
    val out = HashMap<String, MutableList<LongRange>>()
    for (track: LayerTrack in layerTracks()) {
        val layer = track.layer
        val fill = layer.mediaFill?.takeIf { it.video && !isMissing(it.uri) } ?: continue
        val span = (layer.endTime - layer.startTime).coerceAtLeast(0)
        val times = (0..8).map { layer.videoTimeUs(layer.startTime + (span.toLong() * it / 8).toInt(), track.scene) }
        out.getOrPut(fill.uri) { ArrayList() } += times.min()..times.max()
    }
    return out
}
