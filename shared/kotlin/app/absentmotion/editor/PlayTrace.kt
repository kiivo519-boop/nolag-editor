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
    private val stretches = ArrayList<IntRange>()
    private var last = -1
    private var fps = 0

    /** A frame was drawn, now or [prepared] before. Frames in between that never were are told with their place in the project. */
    @Synchronized fun step(frame: Int, prepared: Boolean) {
        if (fps <= 0 || !prepared && PreviewCache.hidden.active) return
        val missed = frame - last - 1
        if (last >= 0 && missed in 1..fps * 10) {
            skipped++
            if (skips.size < 12) skips += "%.2f s x%d".format(java.util.Locale.ROOT, (last + 1.0) / fps, missed)
        }
        if (prepared) {
            val now = stretches.lastOrNull()
            if (now != null && frame in now.last..now.last + 3) stretches[stretches.lastIndex] = now.first..frame else if (stretches.size < 12) stretches += frame..frame
        }
        last = frame
    }

    fun step(timeMs: Int) = step(Math.round(timeMs * fps / 1000.0).toInt(), false)

    @Synchronized private fun places(): String? {
        fun at(frame: Int) = "%.2f".format(java.util.Locale.ROOT, frame / fps.coerceAtLeast(1).toDouble())
        val text = listOfNotNull(
            if (skips.isEmpty()) null else "skipped at ${skips.joinToString(", ")}${if (skipped > skips.size) " and ${skipped - skips.size} more" else ""}",
            if (stretches.isEmpty()) null else "prepared at ${stretches.joinToString(", ") { "${at(it.first)}-${at(it.last)}" }} s",
        ).joinToString("; ").ifEmpty { null }
        skips.clear(); stretches.clear(); skipped = 0; last = -1; fps = 0
        return text
    }

    fun begin(fps: Int) { take(); synchronized(this) { this.fps = fps } }

    fun take(): String {
        val parts = listOfNotNull(
            refresh.take()?.let { "refresh $it" }, turn.take()?.let { "turn $it" }, videos.take()?.let { "videos $it" },
            seen.takeIf { it > 0 }?.let { "seen $it" }, "late $late, again $again".takeIf { late + again > 0 }, runCatching { decoding?.invoke() }.getOrNull(), places(),
        )
        late = 0; again = 0; seen = 0
        return if (parts.isEmpty()) "" else " (${parts.joinToString("; ")})"
    }
}
