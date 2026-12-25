package app.absentmotion.engine

import android.content.Context
import app.absentmotion.model.Scene
import app.absentmotion.model.layerTracks
import app.absentmotion.pc.engine.DesktopNative
import java.io.File

/** What the graphics card needs to draw the effects takes long to build, so it is kept from one start of the app to the next. */
internal object GpuPrograms {
    private const val PREFIX = "gpu-programs-"
    private var opened = false

    @Synchronized fun open(context: Context) {
        if (opened) return
        opened = true
        runCatching {
            val file = File(context.cacheDir, "$PREFIX${app.absentmotion.BuildConfig.VERSION_NAME}.bin")
            file.parentFile.listFiles { f -> f.name.startsWith(PREFIX) && f.name != file.name }?.forEach { it.delete() }
            // The last start did not get past the graphics card: these files are the first suspect.
            if (File(android.content.Desk.dataDir, "gpu-starting").isFile) file.delete()
            DesktopNative.openPrograms(file.absolutePath)
        }
    }

    /** How many programs came from the file, were found again and had to be built. */
    fun counts(): String = runCatching { DesktopNative.programCounts() }.getOrNull()?.takeIf { it.size >= 4 }
        ?.let { (loaded, found, made, bytes) -> "programs: $loaded kept from before, $found found, $made built, ${bytes / 1024} KB" } ?: "programs: unknown"
}

internal const val WARM_MOMENTS = 24

/** Moments that together show every layer of [scene], the ones that play next first. */
internal fun warmMoments(scene: Scene, now: Int): List<Int> {
    val end = scene.lastFrameMs()
    val all = sortedSetOf((now + 50).coerceIn(0, end))
    for (track in scene.layerTracks()) {
        val from = track.startMs.coerceIn(0, end)
        val to = (track.endMs - 1).coerceIn(from, end)
        if (track.endMs <= 0 || track.startMs > end) continue
        all += from + (to - from) / 4
        all += from + (to - from) * 3 / 4
    }
    val apart = ArrayList<Int>()
    for (at in all) if (apart.isEmpty() || at - apart.last() >= 40) apart += at
    val few = if (apart.size <= WARM_MOMENTS) apart else List(WARM_MOMENTS) { apart[it * (apart.size - 1) / (WARM_MOMENTS - 1)] }
    return few.filter { it >= now } + few.filter { it < now }
}

private fun Scene.lastFrameMs(): Int = frameStart(lastFrame)
