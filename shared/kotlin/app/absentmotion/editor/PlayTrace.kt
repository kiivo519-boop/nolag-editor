package app.absentmotion.editor

/** Where the time of a playback goes, for its line in the work log. Every source counts for itself; a few numbers a frame. */
internal object PlayTrace {
    class Part {
        private var count = 0
        private var sum = 0.0
        private var most = 0.0
        @Synchronized fun add(ms: Double) { count++; sum += ms; if (ms > most) most = ms }
        @Synchronized fun take(): String? = (if (count == 0) null else "%.1f/%.0f ms".format(java.util.Locale.ROOT, sum / count, most)).also { count = 0; sum = 0.0; most = 0.0 }
    }

    /** From one refresh of the screen to the next. */
    val refresh = Part()
    /** A whole turn of the drawing thread, with the wait for the videos. */
    val turn = Part()
    /** Bringing the videos to the moment, also a part of [turn]. */
    val videos = Part()
    @Volatile var late = 0
    @Volatile var again = 0
    /** Pictures that reached the window. */
    @Volatile var seen = 0
    /** What the platform knows of its video decoding, or null. */
    @Volatile var decoding: (() -> String?)? = null

    private val skips = ArrayList<String>()
    private var skipped = 0

    /** From one drawn moment to the next; frames in between that were never drawn are told with their place in the project. */
    @Synchronized fun step(fromMs: Int, toMs: Int, fps: Int) {
        val frames = Math.round((toMs - fromMs) * fps / 1000.0).toInt() - 1
        if (fromMs < 0 || frames <= 0 || frames > fps * 10) return
        skipped++
        if (skips.size < 12) skips += "%.2f s x%d".format(java.util.Locale.ROOT, toMs / 1000.0, frames)
    }

    @Synchronized private fun skips(): String? =
        (if (skips.isEmpty()) null else "skipped at ${skips.joinToString(", ")}${if (skipped > skips.size) " and ${skipped - skips.size} more" else ""}").also { skips.clear(); skipped = 0 }

    fun begin() { take() }

    fun take(): String {
        val parts = listOfNotNull(
            refresh.take()?.let { "refresh $it" }, turn.take()?.let { "turn $it" }, videos.take()?.let { "videos $it" },
            seen.takeIf { it > 0 }?.let { "seen $it" }, "late $late, again $again".takeIf { late + again > 0 }, runCatching { decoding?.invoke() }.getOrNull(), skips(),
        )
        late = 0; again = 0; seen = 0
        return if (parts.isEmpty()) "" else " (${parts.joinToString("; ")})"
    }
}
