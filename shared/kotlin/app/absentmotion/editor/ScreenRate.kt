package app.absentmotion.editor

import kotlin.math.abs
import kotlin.math.roundToInt

/** Whether every frame of [perSecond] stays for equally many refreshes on a screen of [rate] Hz. */
internal fun evenOn(rate: Float, perSecond: Double): Boolean {
    if (perSecond <= 0) return true
    val times = rate / perSecond
    return times > 0.99 && abs(times - times.roundToInt()) <= 0.01 * times
}

/**
 * The rate to ask the screen for while [perSecond] frames a second are played, or null when it is fine as it is.
 *
 * 60 frames a second on a screen of 90 Hz stay for one refresh and for two by turns, which is seen as a small, steady stutter
 * though not one frame is missing. Of the [rates] that the screen can do, the fastest one that shows the frames evenly is taken.
 */
internal fun screenRateFor(perSecond: Double, now: Float, rates: List<Float>): Float? =
    if (evenOn(now, perSecond)) null else rates.filter { evenOn(it, perSecond) }.maxOrNull()
