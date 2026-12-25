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

    fun begin() { take() }

    fun take(): String {
        val parts = listOfNotNull(
            refresh.take()?.let { "refresh $it" }, turn.take()?.let { "turn $it" }, videos.take()?.let { "videos $it" },
            seen.takeIf { it > 0 }?.let { "seen $it" }, "late $late, again $again".takeIf { late + again > 0 }, runCatching { decoding?.invoke() }.getOrNull(),
        )
        late = 0; again = 0; seen = 0
        return if (parts.isEmpty()) "" else " (${parts.joinToString("; ")})"
    }
}
