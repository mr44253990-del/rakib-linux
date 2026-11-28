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

    // --- v1.1: proot setup state (so a failed setup can be resumed and
    // diagnosed instead of silently starting over) ---

    /** Bin dir that passed the proot test-run (filesDir/bin, cacheDir/bin
     *  or codeCacheDir/bin). Null = not yet proven working. */
    var prootBinDir: String?
        get() = prefs.getString("proot_bin_dir", null)
        set(v) = prefs.edit { putString("proot_bin_dir", v) }

    // --- v1.2: the exec strategy that passed `proot --version` ---
    // mode = "native" | "linker64" | "copy"; path = proot binary;
    // libDir = dir for LD_LIBRARY_PATH. All three must be set together.
    var prootExecMode: String?
        get() = prefs.getString("proot_exec_mode", null)
        set(v) = prefs.edit { putString("proot_exec_mode", v) }

    var prootExecPath: String?
        get() = prefs.getString("proot_exec_path", null)
        set(v) = prefs.edit { putString("proot_exec_path", v) }

    var prootLibDir: String?
        get() = prefs.getString("proot_lib_dir", null)
        set(v) = prefs.edit { putString("proot_lib_dir", v) }

    /** Forget every saved proot location (used by "Fix setup"). */
    fun clearProotConfig() {
        prefs.edit {
            remove("proot_exec_mode")
            remove("proot_exec_path")
            remove("proot_lib_dir")
            remove("proot_bin_dir")
        }
    }

    /** Last detailed proot failure, for the Diagnostics screen. */
    var lastProotError: String
        get() = prefs.getString("proot_last_error", "") ?: ""
        set(v) = prefs.edit { putString("proot_last_error", v) }

    var lastProotCheckAt: Long
        get() = prefs.getLong("proot_last_check_at", 0L)
        set(v) = prefs.edit { putLong("proot_last_check_at", v) }

    /** Catalog apps the user picked, as a comma-separated list — kept so
     *  a failed/interrupted setup resumes with the same selection. */
    var pendingAppIds: String
        get() = prefs.getString("pending_app_ids", "") ?: ""
        set(v) = prefs.edit { putString("pending_app_ids", v) }

    /** Favourite catalog apps (by catalog id). */
    var favoriteAppIds: Set<String>
        get() = prefs.getStringSet("favorite_app_ids", emptySet()) ?: emptySet()
        set(v) = prefs.edit { putStringSet("favorite_app_ids", v) }
}
