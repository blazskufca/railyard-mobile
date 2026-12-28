package dev.blazskufca.railyard.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.core.content.getSystemService

/** The kernels that ran when Android ended the app, and why it did, if it tells. */
data class Interruption(val kernelIds: Set<String>, val reason: String?)

/** Why Android ended an earlier process of the app. It keeps that since Android 11. */
fun Context.exitReason(processId: Int): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    val exit = getSystemService<ActivityManager>()
        ?.getHistoricalProcessExitReasons(packageName, processId, 1)?.firstOrNull() ?: return null
    return when (exit.reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone was low on memory"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "it crashed"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_PACKAGE_UPDATED ->
            "it was force-stopped or updated"
        else -> exit.description?.ifEmpty { null }
    }
}
