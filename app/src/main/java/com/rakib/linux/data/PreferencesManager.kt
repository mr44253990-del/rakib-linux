package com.rakib.linux.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** Simple SharedPreferences wrapper for user-facing settings.
 *  Linux secrets (VNC password) are NOT stored here in v1 — the local VNC
 *  server runs with `-SecurityTypes None` bound to loopback only. */
class PreferencesManager(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean("onboarding_completed", false)
        set(v) = prefs.edit { putBoolean("onboarding_completed", v) }

    var selectedDistroId: String
        get() = prefs.getString("selected_distro_id", "ubuntu-24.04") ?: "ubuntu-24.04"
        set(v) = prefs.edit { putString("selected_distro_id", v) }

    var guiEnabled: Boolean
        get() = prefs.getBoolean("gui_enabled", false)
        set(v) = prefs.edit { putBoolean("gui_enabled", v) }

    /** Desktop geometry for TigerVNC, e.g. "1280x720". */
    var resolution: String
        get() = prefs.getString("resolution", "1280x720") ?: "1280x720"
        set(v) = prefs.edit { putString("resolution", v) }

    /** Colour depth for the VNC server (16 or 24). */
    var colorDepth: Int
        get() = prefs.getInt("color_depth", 24)
        set(v) = prefs.edit { putInt("color_depth", v) }

    /** Auto-restart the last session after a reboot (best effort — Android
     *  may still throttle it; see README limits). */
    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean("auto_start_on_boot", false)
        set(v) = prefs.edit { putBoolean("auto_start_on_boot", v) }

    /** Keep the Linux processes alive with a wake lock while a session runs. */
    var wakeLockWhileRunning: Boolean
        get() = prefs.getBoolean("wake_lock", true)
        set(v) = prefs.edit { putBoolean("wake_lock", v) }

    var lastBackupPath: String?
        get() = prefs.getString("last_backup_path", null)
        set(v) = prefs.edit { putString("last_backup_path", v) }

    var lastBackupAt: Long
        get() = prefs.getLong("last_backup_at", 0L)
        set(v) = prefs.edit { putLong("last_backup_at", v) }
}
