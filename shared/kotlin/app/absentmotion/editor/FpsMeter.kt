package app.absentmotion.editor

import kotlin.math.roundToInt

/** Counts the frames the preview really showed while playing, against the frames that went by on the timeline. */
internal class FpsMeter(private val projectFps: Int, frame: Int, shown: Long, ns: Long) {
    class Reading(val fps: Int, val projectFps: Int, val dropped: Int)
    private class Sample(val shown: Int, val ns: Long)

    private val samples = ArrayDeque<Sample>().apply { addLast(Sample(0, ns)) }
    private var frame = frame
    private var counter = shown
    private var passed = 0
    private var seen = 0

    /** [shown] only grows while one source of frames is used; when it falls, the source was changed and counting goes on from there. */
    fun read(frame: Int, shown: Long, ns: Long): Reading {
        val step = (frame - this.frame).coerceAtLeast(0)
        val fresh = (shown - counter).coerceIn(0L, step + 1L).toInt()
        this.frame = frame
        counter = shown
        passed += step
        seen += fresh
        samples.addLast(Sample(seen, ns))
        while (samples.size > 2 && ns - samples[1].ns >= WINDOW_NS) samples.removeFirst()
        val first = samples.first()
        val seconds = (ns - first.ns) / 1e9
        val fps = if (seconds <= 0) 0 else ((seen - first.shown) / seconds).roundToInt().coerceAtMost(projectFps)
        return Reading(fps, projectFps, (passed - seen).coerceAtLeast(0))
    }

    private companion object { const val WINDOW_NS = 1_000_000_000L }
}
