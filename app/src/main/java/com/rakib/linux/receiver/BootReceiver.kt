package com.rakib.linux.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.service.LinuxService

/**
 * Best-effort auto-restart of the GUI desktop after a reboot, only when
 * the user enabled it in Settings. Android may still throttle background
 * starts — this is a convenience, not a guarantee (see README limits).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext as RakibLinuxApp
        if (!app.prefs.onboardingCompleted) return
        if (!app.prefs.autoStartOnBoot || !app.prefs.guiEnabled) return
        val serviceIntent = LinuxService.startGuiIntent(context, app.prefs.selectedDistroId)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (_: Exception) {
            // Background-start restrictions — user can start it manually.
        }
    }
}
