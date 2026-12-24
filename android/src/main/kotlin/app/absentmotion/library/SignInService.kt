package app.absentmotion.library

import android.app.Activity
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.absentmotion.MainActivity
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.i18n.inAppLanguage
import app.absentmotion.library.cloud.CloudHost
import app.absentmotion.library.cloud.CloudSync

/**
 * Keeps the app running while the browser shows Google's sign-in page: a phone with little memory closes what is
 * behind it, and then nobody is there when the browser comes back. If the app is closed all the same, the system
 * starts this service again and the sign-in goes on where it was.
 */
internal class SignInService : Service() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        if (intent == null) {
            CrashLogs.install(applicationContext)
            AppText.install(applicationContext)
        }
        try {
            NotificationManagerCompat.from(this).createNotificationChannel(NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(getString(R.string.cloud_title)).build())
            val notification = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.cloud_sign_in))
                .setContentText(getString(R.string.cloud_signing_in))
                .setOngoing(true).setSilent(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, front(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(NOTICE, notification)
        } catch (e: Exception) {
            // Started again by the system the service may not be shown; while it lives, the browser is answered all the same.
            WorkLog.add("cloud: the sign-in is not held in front, ${e.javaClass.simpleName}")
        }
        if (intent == null) {
            WorkLog.add("cloud: the system started the sign-in again")
            install(applicationContext)
            CloudSync.resume(applicationContext)
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = end()

    private fun end() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    private class Host(private val app: Context) : CloudHost {
        override fun open(context: Context, address: String): Boolean {
            val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity } ?: return false
            // Asked for with an empty session, the browser shows the page over the app and not among its own tabs, so
            // that coming back closes it. A browser without such pages takes this for an ordinary link.
            val page = Intent(Intent.ACTION_VIEW, Uri.parse(address)).putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            return runCatching { activity.startActivity(page) }.onFailure { WorkLog.add("cloud: no browser took the page, ${it.javaClass.simpleName}") }.isSuccess
        }

        override fun waiting(on: Boolean) {
            val service = Intent(app, SignInService::class.java)
            if (!on) app.stopService(service)
            else if (!running) runCatching { app.startService(service) }.onFailure { WorkLog.add("cloud: the sign-in is not held, ${it.javaClass.simpleName}") }
        }

        override fun back() {
            runCatching { app.startActivity(front(app)) }
        }
    }

    companion object {
        private const val CHANNEL = "sign_in"
        private const val NOTICE = 4107
        @Volatile private var running = false

        fun install(context: Context) {
            if (CloudSync.host == null) CloudSync.host = Host(context.applicationContext)
        }

        private fun front(context: Context) = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
