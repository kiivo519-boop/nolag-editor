package app.absentmotion.editor

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.withSign

/**
 * Chooses the frame of a playback for each refresh of the screen.
 *
 * The app is told of a refresh a few milliseconds early or late, while the clock runs evenly. Taking the frame straight from the
 * clock then shows one frame twice and skips the next one, again and again, when the project runs as fast as the screen. So the
 * picture goes on by the even step of the screen, is drawn softly to the clock, and skips a frame only when it has fallen behind.
 */
internal class PlayheadPacer(private val start: Int) {
    private val steps = DoubleArray(WINDOW)
    private var count = 0
    private var last = 0L
    private var begun = false
    private var even = 0.0
    private var frame = start
    private var other = 0

    /** [passed] is how many frames the clock has gone since the start, [perSecond] how many it goes, [now] when this refresh came. */
    fun next(passed: Double, perSecond: Double, now: Long): Int {
        if (!begun) {
            begun = true
            last = now
            even = passed
            frame = start + floor(even + 0.25).toInt().coerceAtLeast(0)
            return frame
        }
        val took = (now - last) / 1e9
        last = now
        if (took <= 0) return frame
        steps[count++ % WINDOW] = took
        // The screen has got another rate: what was learned of the old one is no use.
        val usually = median()
        other = if (took > usually * 1.25) maxOf(other, 0) + 1 else if (took < usually * 0.8) minOf(other, 0) - 1 else 0
        if (abs(other) >= CHANGED) { count = 0; other = 0; repeat(SETTLED) { steps[count++] = took } }
        val perRefresh = median() * perSecond
        even += if (count >= SETTLED) perRefresh else took * perSecond
        val off = passed - even
        val most = LAG * maxOf(1.0, perRefresh)
        even += if (abs(off) <= most) off * PULL else off - most.withSign(off)
        // At about one frame a refresh, a frame that is nearly due is shown and one that is nearly over is not skipped.
        val slack = if (perRefresh > 0.9 && abs(perRefresh - floor(perRefresh + 0.5)) < 0.1) 0.45 else 0.25
        val usual = frame - start + maxOf(1, ceil(perRefresh - 0.1).toInt())
        var to = floor(even + slack).toInt()
        if (to == usual + 1 && even < usual + 1 + slack) to = usual
        frame = maxOf(frame, start + to)
        return frame
    }

    private fun median(): Double {
        val known = minOf(count, WINDOW)
        return steps.copyOf(known).apply { sort() }[known / 2]
    }

    private companion object {
        const val WINDOW = 31
        const val CHANGED = 4
        const val SETTLED = 6
        const val PULL = 0.2
        const val LAG = 0.6
    }
}
