package dev.blazskufca.railyard.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import dev.blazskufca.railyard.MainActivity
import dev.blazskufca.railyard.R
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while there is [Work], and the phone awake if that needs it, with a
 * notification that says so. If Android ends the process the kernels are gone, so it is not to restart.
 */
class KernelService : Service() {
    private val scope = MainScope()
    private var lastStartId = 0
    private var work = RailyardEngine.work.value

    private val wakeLock by lazy {
        checkNotNull(getSystemService<PowerManager>())
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Railyard:KernelService")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService<NotificationManager>()?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Running Linux kernels", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps active Railyard Linux virtual machines running in the background."
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val isFirst = lastStartId == 0
        lastStartId = startId
        if (intent?.action == ACTION_STOP_ALL) {
            RailyardEngine.stopAll()
        } else {
            showNotification() // which Android demands after every start
        }
        if (isFirst) scope.launch { RailyardEngine.work.collect(::onWork) }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    private fun onWork(work: Work) {
        this.work = work
        keepAwake(work.needsCpu)
        if (work.isAny) {
            showNotification()
        } else {
            stopSelf(lastStartId) // unlike stopSelf(), this spares a start that is on its way
        }
    }

    // The work takes as long as it takes. onDestroy has the last word.
    @SuppressLint("Wakelock", "WakelockTimeout")
    private fun keepAwake(awake: Boolean) {
        if (awake) wakeLock.acquire() else wakeLock.release()
    }

    private fun showNotification() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
    }

    private fun notification(): Notification {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val running = when (work.kernels) {
            0 -> null
            1 -> "1 Linux kernel is running"
            else -> "${work.kernels} Linux kernels are running"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_terminal)
            .setContentTitle("Railyard")
            .setContentText((work.tasks + listOfNotNull(running)).joinToString("  ·  "))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .apply {
                if (running != null) {
                    val stopAll = Intent(this@KernelService, KernelService::class.java).setAction(ACTION_STOP_ALL)
                    val action =
                        PendingIntent.getService(this@KernelService, 1, stopAll, PendingIntent.FLAG_IMMUTABLE)
                    addAction(0, "Stop all", action)
                }
            }
            .build()
    }

    companion object {
        private const val TAG = "KernelService"
        private const val CHANNEL_ID = "railyard_kernels"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_STOP_ALL = "dev.blazskufca.railyard.STOP_ALL"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, KernelService::class.java))
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException, from the background on Android 12+.
                Log.w(TAG, "Android refused the service for now", e)
            }
        }
    }
}
