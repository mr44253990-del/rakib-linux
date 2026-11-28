package com.rakib.linux.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.rakib.linux.R
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.engine.AppCatalog
import com.rakib.linux.engine.DesktopParser
import com.rakib.linux.engine.GuiPackages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground service (dataSync) for long-running Linux work that must
 * keep showing progress after the user leaves the app:
 * - apt installs (catalog apps, GUI stack, .deb imports)
 * - starting / stopping the TigerVNC desktop
 * - launching a GUI app inside Linux
 *
 * Android 15 caps dataSync foreground services at 6h / 24h; every job
 * here takes minutes, so that budget is never approached. The service
 * stops itself when the queue is empty.
 */
class LinuxService : Service() {

    companion object {
        const val TAG = "LinuxService"
        const val CHANNEL_ID = "rakib_linux_service"
        const val NOTIFICATION_ID = 1001

        const val ACTION_INSTALL_APPS = "com.rakib.linux.INSTALL_APPS"
        const val ACTION_IMPORT_DEB = "com.rakib.linux.IMPORT_DEB"
        const val ACTION_START_GUI = "com.rakib.linux.START_GUI"
        const val ACTION_STOP_GUI = "com.rakib.linux.STOP_GUI"
        const val ACTION_LAUNCH_APP = "com.rakib.linux.LAUNCH_APP"

        const val EXTRA_DISTRO_ID = "distro_id"
        const val EXTRA_APP_IDS = "app_ids" // ArrayList<String> of catalog ids
        const val EXTRA_DEB_PATH = "deb_path"
        const val EXTRA_EXEC = "exec"
        const val EXTRA_TERMINAL = "terminal"

        fun installAppsIntent(context: Context, distroId: String, appIds: List<String>): Intent =
            Intent(context, LinuxService::class.java).apply {
                action = ACTION_INSTALL_APPS
                putExtra(EXTRA_DISTRO_ID, distroId)
                putStringArrayListExtra(EXTRA_APP_IDS, ArrayList(appIds))
            }

        fun importDebIntent(context: Context, distroId: String, debPath: String): Intent =
            Intent(context, LinuxService::class.java).apply {
                action = ACTION_IMPORT_DEB
                putExtra(EXTRA_DISTRO_ID, distroId)
                putExtra(EXTRA_DEB_PATH, debPath)
            }

        fun startGuiIntent(context: Context, distroId: String): Intent =
            Intent(context, LinuxService::class.java).apply {
                action = ACTION_START_GUI
                putExtra(EXTRA_DISTRO_ID, distroId)
            }

        fun stopGuiIntent(context: Context, distroId: String): Intent =
            Intent(context, LinuxService::class.java).apply {
                action = ACTION_STOP_GUI
                putExtra(EXTRA_DISTRO_ID, distroId)
            }

        fun launchAppIntent(context: Context, distroId: String, exec: String, terminal: Boolean): Intent =
            Intent(context, LinuxService::class.java).apply {
                action = ACTION_LAUNCH_APP
                putExtra(EXTRA_DISTRO_ID, distroId)
                putExtra(EXTRA_EXEC, exec)
                putExtra(EXTRA_TERMINAL, terminal)
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = applicationContext as RakibLinuxApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        val distroId = intent.getStringExtra(EXTRA_DISTRO_ID)
            ?: app.prefs.selectedDistroId
        when (action) {
            ACTION_INSTALL_APPS -> {
                val ids = intent.getStringArrayListExtra(EXTRA_APP_IDS).orEmpty()
                scope.launch { installApps(distroId, ids, startId) }
            }
            ACTION_IMPORT_DEB -> {
                val path = intent.getStringExtra(EXTRA_DEB_PATH) ?: return START_NOT_STICKY
                scope.launch { importDeb(distroId, path, startId) }
            }
            ACTION_START_GUI -> scope.launch { startGui(distroId, startId) }
            ACTION_STOP_GUI -> scope.launch { stopGui(distroId, startId) }
            ACTION_LAUNCH_APP -> {
                val exec = intent.getStringExtra(EXTRA_EXEC) ?: return START_NOT_STICKY
                val terminal = intent.getBooleanExtra(EXTRA_TERMINAL, false)
                scope.launch { launchApp(distroId, exec, terminal, startId) }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun installApps(distroId: String, appIds: List<String>, startId: Int) {
        startForegroundWith("Installing apps…", "Preparing package lists")
        try {
            val proot = app.prootManager
            val catalogApps = appIds.mapNotNull { AppCatalog.byId(it) }
            if (catalogApps.isEmpty()) {
                stopSelf(startId)
                return
            }
            // v1.1: every app is installed with its fallback package, so
            // one unavailable package name never fails the whole batch.
            // VS Code needs Microsoft's repo on Ubuntu; handle it specially.
            val script = buildString {
                append("export DEBIAN_FRONTEND=noninteractive\n")
                append("apt-get update\n")
                for (catalogApp in catalogApps) {
                    val pkg = catalogApp.packageName
                    val fallback = catalogApp.fallbackPackage
                    if (pkg == "code") {
                        append(
                            """
                            if ! apt-get install -y code 2>/dev/null; then
                              apt-get install -y wget gpg apt-transport-https || true
                              wget -qO- https://packages.microsoft.com/keys/microsoft.asc | gpg --dearmor > /usr/share/keyrings/microsoft.gpg || true
                              echo "deb [arch=arm64 signed-by=/usr/share/keyrings/microsoft.gpg] https://packages.microsoft.com/repos/code stable main" > /etc/apt/sources.list.d/vscode.list || true
                              apt-get update || true
                              apt-get install -y code || echo "FAILED: code"
                            fi
                            """.trimIndent()
                        )
                    } else if (fallback != null) {
                        append("apt-get install -y $pkg || apt-get install -y $fallback || echo \"FAILED: $pkg\"\n")
                    } else {
                        append("apt-get install -y $pkg || echo \"FAILED: $pkg\"\n")
                    }
                }
            }
            updateNotification("Installing apps…", catalogApps.joinToString(", ") { it.name })
            val result = proot.runShellInProot(distroId, script)
            Log.i(TAG, "apt install exit=${result.exitCode}")
            rescan(distroId)
            updateNotification("Apps installed", "Done — check the Home screen")
        } catch (e: Exception) {
            Log.e(TAG, "installApps failed", e)
            updateNotification("Install failed", (e.message ?: "error").take(120))
        } finally {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private suspend fun importDeb(distroId: String, debPath: String, startId: Int) {
        startForegroundWith("Installing .deb…", File(debPath).name)
        try {
            val proot = app.prootManager
            val debFile = File(debPath)
            val guestPath = "/tmp/${debFile.name}"
            // Bind the .deb into the guest at /tmp so dpkg/apt can see it.
            val script = """
                set -e
                export DEBIAN_FRONTEND=noninteractive
                apt-get update
                apt-get install -y "$guestPath" || (dpkg -i "$guestPath"; apt-get install -f -y)
            """.trimIndent()
            val result = proot.runShellInProot(
                distroId, script,
                extraBinds = listOf(debFile.absolutePath to guestPath)
            )
            Log.i(TAG, "deb install exit=${result.exitCode} out=${result.stdout.take(500)}")
            rescan(distroId)
            updateNotification(
                if (result.exitCode == 0) ".deb installed" else ".deb install finished with warnings",
                debFile.name
            )
        } catch (e: Exception) {
            Log.e(TAG, "importDeb failed", e)
            updateNotification("Import failed", (e.message ?: "error").take(120))
        } finally {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private suspend fun startGui(distroId: String, startId: Int) {
        startForegroundWith("Starting Linux desktop…", "TigerVNC + XFCE")
        try {
            val proot = app.prootManager
            // Make sure the GUI stack exists (idempotent apt install).
            updateNotification("Starting Linux desktop…", "Checking desktop packages")
            app.vncManager.installGuiStack(distroId)
            updateNotification("Starting Linux desktop…", "Starting VNC server :1")
            val result = app.vncManager.start(
                distroId,
                app.prefs.resolution,
                app.prefs.colorDepth
            )
            if (result.exitCode == 0 || result.stdout.contains("desktop is")) {
                updateNotification("Linux desktop running", "Open the GUI tab to use it")
                app.db.sessionDao().upsert(
                    com.rakib.linux.data.SessionEntity(
                        distroId = distroId,
                        geometry = app.prefs.resolution,
                        lastStartedAt = System.currentTimeMillis(),
                        guiEnabled = true
                    )
                )
            } else {
                updateNotification("Desktop failed to start", result.stderr.take(120))
            }
        } catch (e: Exception) {
            Log.e(TAG, "startGui failed", e)
            updateNotification("Desktop failed to start", (e.message ?: "error").take(120))
        } finally {
            // Keep the service alive briefly so the notification is seen,
            // then stop — the VNC server itself keeps running under proot.
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
    }

    private suspend fun stopGui(distroId: String, startId: Int) {
        try {
            app.vncManager.stop(distroId)
        } catch (e: Exception) {
            Log.e(TAG, "stopGui failed", e)
        } finally {
            stopSelf(startId)
        }
    }

    /** Launch a GUI app inside Linux on the VNC display (:1). The app is
     *  detached (nohup + &) so it outlives this service call. */
    private suspend fun launchApp(distroId: String, exec: String, terminal: Boolean, startId: Int) {
        try {
            val proot = app.prootManager
            if (terminal) {
                // Terminal apps are opened in the Terminal tab instead;
                // this path is only used for GUI apps.
                return
            }
            val safeExec = exec.replace("\"", "\\\"")
            proot.runShellInProot(
                distroId,
                "export DISPLAY=:1; nohup $safeExec >/tmp/rakib-app.log 2>&1 & echo started"
            )
        } catch (e: Exception) {
            Log.e(TAG, "launchApp failed", e)
        } finally {
            stopSelf(startId)
        }
    }

    private suspend fun rescan(distroId: String) {
        try {
            val proot = app.prootManager
            val apps = DesktopParser.scanRootfs(proot.rootfsDir(distroId), distroId, proot.iconsDir)
            if (apps.isNotEmpty()) app.db.installedAppDao().upsertAll(apps)
        } catch (e: Exception) {
            Log.e(TAG, "rescan failed", e)
        }
    }

    private fun startForegroundWith(title: String, text: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(false)
            .build()
        nm.notify(NOTIFICATION_ID, notification)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Rakib Linux", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }
}
