package app.absentmotion.editor

/** Where the time of a playback goes, for its line in the work log. Every source counts for itself; a few numbers a frame. */
internal object PlayTrace {
    class Part {
        private var count = 0
        private var sum = 0.0
        private var most = 0.0
        @Synchronized fun add(ms: Double) { count++; sum += ms; if (ms > most) most = ms }
        @Synchronized fun keep(): Triple<Int, Double, Double> = Triple(count, sum, most)
        @Synchronized fun back(kept: Triple<Int, Double, Double>) { count = kept.first; sum = kept.second; most = kept.third }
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

    /** How long the sound took to come, against what the picture was timed by. */
    @Volatile var sound: String? = null

    private var pictures = 0
    private var latePictures = 0
    private var firstPictureMs = -1L
    private var firstReadMs = -1.0
    private var lastPictureNs = 0L
    private var stillMs = 0L
    private var beganNs = 0L
    private val sources = java.util.TreeMap<String, Int>()

    /** Play was pressed: the videos are timed from here, not from the first step of the playhead. */
    @Synchronized fun pressed(videos: Boolean = true) {
        beganNs = if (videos) System.nanoTime() else 0L
        lastPictureNs = beganNs
        pictures = 0; latePictures = 0; firstPictureMs = -1; firstReadMs = -1.0; stillMs = 0; sources.clear()
        videos.take()
    }

    /** How long the decoder took for a picture while playing, without the drawing. */
    @Synchronized fun read(ms: Double) {
        if (beganNs == 0L) return
        if (firstReadMs < 0) firstReadMs = ms
        videos.add(ms)
    }

    /** A new picture of a video reached the preview while playing: [late] when it was only on the way to the one that is due. */
    @Synchronized fun picture(late: Boolean, source: String) {
        if (beganNs == 0L) return
        val now = System.nanoTime()
        if (firstPictureMs < 0) firstPictureMs = (now - beganNs) / 1_000_000 else stillMs = maxOf(stillMs, (now - lastPictureNs) / 1_000_000)
        lastPictureNs = now
        pictures++
        if (late) latePictures++
        sources[source] = (sources[source] ?: 0) + 1
    }

    @Synchronized private fun pictures(): String? {
        if (beganNs == 0L) return null
        val seconds = (System.nanoTime() - beganNs) / 1e9
        val text = if (pictures == 0) "no new video picture" else "video pictures $pictures, %.0f a second, first after %d ms and read in %.0f ms, longest wait %d ms, %d late, from %s".format(java.util.Locale.ROOT,
            pictures / seconds.coerceAtLeast(0.001), firstPictureMs, firstReadMs, stillMs, latePictures, sources.entries.joinToString(", ") { "${it.key} x${it.value}" })
        beganNs = 0L
        return text
    }

    private val holds = IntArray(4)
    private var held = 0
    private var heldFrame = -1
    private var longest = 0

    /** Called at every refresh with the frame that is due: tells for how many refreshes frames stay. */
    @Synchronized fun refreshed(frame: Int) {
        if (frame == heldFrame) { held++; return }
        if (heldFrame >= 0) { holds[held.coerceIn(1, 4) - 1]++; longest = maxOf(longest, held) }
        heldFrame = frame
        held = 1
    }

    @Synchronized private fun stays(): String? {
        val text = if (longest == 0) null else "frames stay for ${holds.indices.filter { holds[it] > 0 }.joinToString(", ") { "${it + 1}${if (it == 3) "+" else ""} x${holds[it]}" }} refreshes, longest $longest"
        holds.fill(0); held = 0; heldFrame = -1; longest = 0
        return text
    }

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

    fun begin(fps: Int) { val reads = videos.keep(); take(); videos.back(reads); synchronized(this) { this.fps = fps } }

    fun take(): String {
        val parts = listOfNotNull(
            refresh.take()?.let { "refresh $it" }, turn.take()?.let { "turn $it" }, videos.take()?.let { "videos $it" },
            seen.takeIf { it > 0 }?.let { "seen $it" }, "late $late, again $again".takeIf { late + again > 0 }, runCatching { decoding?.invoke() }.getOrNull(), if (fps > 0) pictures() else null, stays(), sound, places(),
        )
        late = 0; again = 0; seen = 0; sound = null
        return if (parts.isEmpty()) "" else " (${parts.joinToString("; ")})"
    }
}
