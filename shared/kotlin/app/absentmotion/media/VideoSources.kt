package app.absentmotion.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.LruCache
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.library.openableUri

internal object VideoSources {
    private class Index(val timestamps: LongArray, val syncs: LongArray) { val syncGapUs = longestSyncGap(syncs, timestamps.last(), timestamps.first()) }

    private val indices = object : LruCache<String, Index>(INDEX_BYTES) {
        override fun sizeOf(key: String, value: Index) = (value.timestamps.size + value.syncs.size) * 8 + 64
    }

    fun timestamps(context: Context, uri: String): LongArray = index(context, uri).timestamps

    fun syncGapUs(context: Context, uri: String): Long = index(context, uri).syncGapUs

    /** The times of the key frames, where reading can begin. */
    fun syncs(context: Context, uri: String): LongArray = index(context, uri).syncs

    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun index(context: Context, uri: String): Index = synchronized(locks.getOrPut(uri) { Any() }) {
        val key = uri + "\n" + mediaVersion(context, uri)
        indices.get(key)?.let { return it }
        val extractor = openDemuxer(context, Uri.parse(openableUri(uri)), "video/")
        try {
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            extractor.selectTrack(track)
            val samples = Stamps()
            val syncs = Stamps()
            while (extractor.hasSample) {
                val time = extractor.sampleTime
                if (time >= 0) {
                    if (samples.count >= MAX_SAMPLES) throw IllegalStateException(AppText.get(R.string.media_error_too_many_frames))
                    samples.add(time)
                    if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) syncs.add(time)
                }
                if (!extractor.advance()) break
            }
            val stamps = samples.sortedDistinct()
            check(stamps.isNotEmpty())
            return Index(stamps, syncs.sortedDistinct()).also { indices.put(key, it) }
        } finally { extractor.release() }
    }

    private const val INDEX_BYTES = 16 shl 20
    private const val MAX_SAMPLES = 1_000_000
}

internal class Stamps {
    private var values = LongArray(256)
    private var size = 0

    val count: Int get() = size

    fun add(value: Long) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    fun sortedDistinct(): LongArray {
        val sorted = values.copyOf(size).apply { sort() }
        var kept = 0
        for (value in sorted) if (kept == 0 || sorted[kept - 1] != value) sorted[kept++] = value
        return if (kept == sorted.size) sorted else sorted.copyOf(kept)
    }
}

internal fun longestSyncGap(sorted: LongArray, lastUs: Long, firstUs: Long): Long {
    if (sorted.isEmpty()) return Long.MAX_VALUE
    var longest = maxOf(lastUs - sorted.last(), sorted.first() - firstUs)
    for (i in 1 until sorted.size) longest = maxOf(longest, sorted[i] - sorted[i - 1])
    return longest
}

internal fun estimatedFps(stamps: LongArray): Float? =
    if (stamps.size < 2 || stamps.last() <= stamps.first()) null else (stamps.size - 1) * 1_000_000f / (stamps.last() - stamps.first())

internal fun LongArray.frameNumber(pts: Long): String = binarySearch(pts).let { if (it >= 0) it else -it - 1 }.toString()

internal fun LongArray.ptsAt(timeUs: Long): Long {
    val found = binarySearch(timeUs)
    return this[if (found >= 0) found else (-found - 2).coerceAtLeast(0)]
}

/** How a video is made, in one line: its rate, the longest way between key frames and the places where its own frames are uneven. */
internal fun describeFrames(stamps: LongArray, syncGapUs: Long): String {
    val gaps = LongArray((stamps.size - 1).coerceAtLeast(0)) { stamps[it + 1] - stamps[it] }
    val usual = gaps.sortedArray().let { if (it.isEmpty()) 0L else it[it.size / 2] }
    val uneven = gaps.indices.filter { usual > 0 && gaps[it] > usual * 3 / 2 }
    fun seconds(us: Long) = "%.1f".format(java.util.Locale.ROOT, us / 1e6)
    return "%.2f frames a second, key frames up to %s s apart".format(java.util.Locale.ROOT, estimatedFps(stamps) ?: 0f, seconds(syncGapUs.coerceAtMost(3_600_000_000L))) +
        if (uneven.isEmpty()) ", frames even" else ", frames held longer in ${uneven.size} places, up to ${uneven.maxOf { gaps[it] } / 1000} ms: at ${uneven.take(12).joinToString(" ") { seconds(stamps[it]) }}${if (uneven.size > 12) " and on" else ""} s"
}
