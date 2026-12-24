package app.absentmotion.library

import app.absentmotion.platform.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The newest [limit] characters of a text made of lines, starting with a whole line. */
internal fun newestLines(text: String, limit: Int): String =
    if (text.length <= limit) text else text.takeLast(limit).substringAfter('\n', "")

/**
 * What the app did and how fast: playing, preparing the preview, copies of videos, actions and errors.
 * It stays on the device and holds no names or paths of media. A line costs next to nothing; a thread of its own writes the file.
 */
object WorkLog {
    private const val LIMIT = 96 * 1024
    private val clock = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
    private val zone = ZoneId.systemDefault()
    private val fresh = StringBuilder()
    private val pending = AtomicBoolean(false)
    @Volatile private var file: File? = null
    private var worker: ScheduledExecutorService? = null

    internal fun file(context: Context): File = File(context.filesDir, "worklog.txt")

    fun install(context: Context, about: String) {
        if (file != null) return
        file = file(context.applicationContext)
        worker = runCatching { Executors.newSingleThreadScheduledExecutor { Thread(it, "am-worklog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }.getOrNull()
        add("--- started: ${about.replace('\n', ' ')}")
    }

    fun add(text: String) {
        synchronized(fresh) {
            if (fresh.length > LIMIT) return
            fresh.append(clock.format(Instant.now().atZone(zone))).append("  ").append(redactPaths(text)).append('\n')
        }
        val pool = worker ?: return
        if (pending.compareAndSet(false, true)) runCatching { pool.schedule({ pending.set(false); flush() }, 2, TimeUnit.SECONDS) }.onFailure { pending.set(false) }
    }

    @Synchronized fun flush() {
        val target = file ?: return
        val lines = synchronized(fresh) { fresh.toString().also { fresh.setLength(0) } }
        if (lines.isEmpty()) return
        runCatching {
            if (target.length() + lines.length > 2L * LIMIT) target.writeText(newestLines(target.readText() + lines, LIMIT)) else target.appendText(lines)
        }
    }

    @Synchronized fun clear() {
        synchronized(fresh) { fresh.setLength(0) }
        file?.delete()
    }
}
