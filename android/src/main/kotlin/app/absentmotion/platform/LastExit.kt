package app.absentmotion.platform

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.absentmotion.library.WorkLog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Writes into the work log how the app ended the time before, which it cannot write itself while it is being closed. */
internal object LastExit {
    private const val SEEN = "lastExitSeen"

    fun log(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val prefs = context.getSharedPreferences("worklog", Context.MODE_PRIVATE)
            val seen = prefs.getLong(SEEN, 0L)
            val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 10)
                .filter { it.processName == context.packageName && it.timestamp > seen }.sortedBy { it.timestamp }
            val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
            for (exit in exits.takeLast(3)) {
                WorkLog.add("closed at ${clock.format(Instant.ofEpochMilli(exit.timestamp).atZone(ZoneId.systemDefault()))}: ${name(exit.reason)}, " +
                    "${if (exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) "on screen" else "in the background"}, memory ${maxOf(exit.pss, exit.rss) / 1024} MB")
            }
            exits.lastOrNull()?.let { prefs.edit().putLong(SEEN, it.timestamp).apply() }
        }
    }

    private fun name(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the system needed memory"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "a crash"
        ApplicationExitInfo.REASON_ANR -> "it did not respond"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "closed by the user"
        ApplicationExitInfo.REASON_EXIT_SELF -> "it closed itself"
        ApplicationExitInfo.REASON_SIGNALED -> "stopped by a signal, often for memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "it used too much of the phone"
        else -> "reason $reason"
    }
}
