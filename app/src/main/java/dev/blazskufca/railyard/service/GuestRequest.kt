package dev.blazskufca.railyard.service

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import dev.blazskufca.railyard.MainActivity
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.KernelInfo

private const val CHANNEL_ID = "railyard_requests"

/**
 * Does what a program in Linux wants: opens a link, or shows a text in a notification. Android lets
 * no app open another one from the background, so then a notification has the link, to tap.
 *
 * A kernel has at most two notifications, one of each kind. While one is there, the next takes its
 * place without a sound.
 */
fun Context.answerRequest(kernel: KernelInfo, isLink: Boolean, text: String) {
    val intent = if (isLink) {
        Intent(Intent.ACTION_VIEW, text.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    } else {
        Intent(this, MainActivity::class.java)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (isLink && isAppInFront()) return startActivity(intent)

    val notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_terminal)
        .setContentTitle(if (isLink) "${kernel.name} wants to open a link" else kernel.name)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .build()
    getSystemService<NotificationManager>()?.run {
        createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Links and messages from Linux", NotificationManager.IMPORTANCE_DEFAULT),
        )
        notify(kernel.id, if (isLink) 1 else 0, notification)
    }
}

private fun isAppInFront(): Boolean {
    val process = ActivityManager.RunningAppProcessInfo()
    ActivityManager.getMyMemoryState(process)
    return process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
}
