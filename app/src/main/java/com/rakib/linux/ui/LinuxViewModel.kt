package com.rakib.linux.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.data.DistroEntity
import com.rakib.linux.data.InstalledAppEntity
import com.rakib.linux.engine.AppCatalog
import com.rakib.linux.engine.DesktopParser
import com.rakib.linux.engine.DistroCatalog
import com.rakib.linux.engine.DownloadHelper
import com.rakib.linux.engine.RootfsExtractor
import com.rakib.linux.service.LinuxService
import com.rakib.linux.workers.SetupWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SetupUiState(
    val stage: String = "idle", // idle | downloading | verifying | extracting | installing-apps | ready | error
    val message: String = "",
    val progress: Float = -1f // -1 = indeterminate
)

class LinuxViewModel(application: Application) : AndroidViewModel(application) {

    private val app get() = getApplication<RakibLinuxApp>()
    private val db get() = app.db
    private val proot get() = app.prootManager

    val distros: StateFlow<List<DistroEntity>> =
        db.distroDao().getAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val installedApps: StateFlow<List<InstalledAppEntity>> =
        db.installedAppDao().getAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _setup = MutableStateFlow(SetupUiState())
    val setup: StateFlow<SetupUiState> = _setup.asStateFlow()

    private val _importLog = MutableStateFlow("")
    val importLog: StateFlow<String> = _importLog.asStateFlow()

    private val _storageInfo = MutableStateFlow("—")
    val storageInfo: StateFlow<String> = _storageInfo.asStateFlow()

    init {
        refreshStorageInfo()
    }

    // ------------------------------------------------------------------
    // First-time setup
    // ------------------------------------------------------------------

    /** Start the whole pipeline: download rootfs -> verify -> extract ->
     *  apt update -> install chosen catalog apps. Runs in the background;
     *  progress is reported through [setup] and the system notification. */
    fun startSetup(distroId: String, catalogAppIds: List<String>) {
        val def = DistroCatalog.byId(distroId) ?: return
        app.prefs.selectedDistroId = distroId
        app.prefs.onboardingCompleted = true
        viewModelScope.launch {
            try {
                if (!proot.ensureProotInstalled()) {
                    _setup.value = SetupUiState("error", "Could not prepare the proot engine. Please retry.")
                    return@launch
                }
                when (def.kind) {
                    DistroCatalog.DistroDef.Kind.TARBALL -> downloadTarballThenSetup(def, catalogAppIds)
                    DistroCatalog.DistroDef.Kind.OCI -> {
                        _setup.value = SetupUiState("downloading", "Pulling ${def.name} from Docker Hub…")
                        enqueueSetupWorker(distroId)
                        waitForReadyThenInstallApps(distroId, catalogAppIds)
                    }
                }
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "startSetup failed", e)
                _setup.value = SetupUiState("error", e.message ?: "Setup failed")
            }
        }
    }

    private suspend fun downloadTarballThenSetup(
        def: DistroCatalog.DistroDef,
        catalogAppIds: List<String>
    ) {
        val tarball = proot.tarballFile(def.id)
        tarball.parentFile?.mkdirs()
        // Reuse a complete previous download.
        val alreadyDone = tarball.exists() && tarball.length() > 10_000_000
        val downloadId = if (alreadyDone) {
            -1L
        } else {
            if (tarball.exists()) tarball.delete()
            DownloadHelper.enqueue(
                app, def.tarballUrl!!,
                "Rakib Linux — ${def.name}",
                "Downloading Linux system image",
                tarball
            )
        }
        db.distroDao().upsert(
            DistroEntity(def.id, def.name, def.version, proot.rootfsDir(def.id).absolutePath, "DOWNLOADING", downloadId, "Downloading…")
        )
        if (downloadId != -1L) {
            _setup.value = SetupUiState("downloading", "Downloading ${def.name}… (continues in background)")
            // Poll the system DownloadManager until it finishes.
            while (true) {
                delay(1500)
                val state = DownloadHelper.query(app, downloadId) ?: break
                when (state.status) {
                    android.app.DownloadManager.STATUS_SUCCESSFUL -> break
                    android.app.DownloadManager.STATUS_FAILED -> {
                        val msg = "Download failed — check your connection and retry."
                        db.distroDao().upsert(
                            DistroEntity(def.id, def.name, def.version, proot.rootfsDir(def.id).absolutePath, "ERROR", statusMessage = msg)
                        )
                        _setup.value = SetupUiState("error", msg)
                        return
                    }
                    android.app.DownloadManager.STATUS_RUNNING,
                    android.app.DownloadManager.STATUS_PENDING,
                    android.app.DownloadManager.STATUS_PAUSED -> {
                        val p = if (state.bytesTotal > 0) state.bytesDownloaded.toFloat() / state.bytesTotal else -1f
                        _setup.value = SetupUiState(
                            "downloading",
                            "Downloading ${def.name}… ${formatBytes(state.bytesDownloaded)} / ${formatBytes(state.bytesTotal)}",
                            p
                        )
                    }
                }
            }
        }
        _setup.value = SetupUiState("verifying", "Verifying SHA-256…")
        enqueueSetupWorker(def.id)
        waitForReadyThenInstallApps(def.id, catalogAppIds)
    }

    private fun enqueueSetupWorker(distroId: String) {
        val request = OneTimeWorkRequestBuilder<SetupWorker>()
            .setInputData(workDataOf(SetupWorker.KEY_DISTRO_ID to distroId))
            .build()
        WorkManager.getInstance(app).enqueue(request)
    }

    /** Wait until the distro row becomes READY (or ERROR), then install
     *  the catalog apps the user picked. */
    private suspend fun waitForReadyThenInstallApps(distroId: String, catalogAppIds: List<String>) {
        _setup.value = SetupUiState("extracting", "Extracting Linux system… (this takes a while)")
        var waited = 0
        while (waited < 30 * 60) { // up to 30 minutes
            delay(2000)
            waited += 2
            val row = db.distroDao().getById(distroId)
            when (row?.state) {
                "READY" -> {
                    _setup.value = SetupUiState("ready", "${row.name} is ready")
                    refreshStorageInfo()
                    if (catalogAppIds.isNotEmpty()) {
                        _setup.value = SetupUiState("installing-apps", "Installing your apps…")
                        installCatalogApps(distroId, catalogAppIds)
                    }
                    return
                }
                "ERROR" -> {
                    _setup.value = SetupUiState("error", row.statusMessage.ifBlank { "Setup failed" })
                    return
                }
                "EXTRACTING" -> _setup.value = SetupUiState("extracting", row.statusMessage.ifBlank { "Extracting…" })
                "VERIFYING" -> _setup.value = SetupUiState("verifying", "Verifying download…")
                "DOWNLOADING" -> _setup.value = SetupUiState("downloading", row.statusMessage.ifBlank { "Downloading…" })
            }
        }
        _setup.value = SetupUiState("error", "Setup timed out — please retry.")
    }

    // ------------------------------------------------------------------
    // Apps
    // ------------------------------------------------------------------

    fun installCatalogApps(distroId: String, appIds: List<String>) {
        if (appIds.isEmpty()) return
        androidx.core.content.ContextCompat.startForegroundService(app, LinuxService.installAppsIntent(app, distroId, appIds))
    }

    fun launchApp(appEntity: InstalledAppEntity) {
        val distroId = appEntity.distro
        if (appEntity.terminal) {
            // Terminal apps open in the Terminal tab (handled by navigation).
            return
        }
        // Make sure the desktop is running first; the service no-ops the
        // start if VNC is already up.
        if (this.app.prefs.guiEnabled) {
            androidx.core.content.ContextCompat.startForegroundService(this.app, LinuxService.startGuiIntent(this.app, distroId))
        }
        androidx.core.content.ContextCompat.startForegroundService(
            this.app,
            LinuxService.launchAppIntent(this.app, distroId, appEntity.exec, terminal = false)
        )
    }

    fun removeApp(appEntity: InstalledAppEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pkg = appEntity.packageName
                if (pkg != null) {
                    proot.runShellInProot(
                        appEntity.distro,
                        "export DEBIAN_FRONTEND=noninteractive; apt-get remove -y $pkg; apt-get autoremove -y"
                    )
                }
                db.installedAppDao().deleteById(appEntity.id)
                rescanApps(appEntity.distro)
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "removeApp failed", e)
            }
        }
    }

    fun rescanApps(distroId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val apps = DesktopParser.scanRootfs(proot.rootfsDir(distroId), distroId, proot.iconsDir)
                if (apps.isNotEmpty()) db.installedAppDao().upsertAll(apps)
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "rescan failed", e)
            }
        }
    }

    // ------------------------------------------------------------------
    // .deb import (SAF)
    // ------------------------------------------------------------------

    fun importDeb(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val distroId = app.prefs.selectedDistroId
                val fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "package.deb"
                val dest = File(proot.debsDir.apply { mkdirs() }, fileName)
                app.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
                _importLog.value = "Copied ${dest.name} (${formatBytes(dest.length())}) — installing inside Linux…\n"
                androidx.core.content.ContextCompat.startForegroundService(app, LinuxService.importDebIntent(app, distroId, dest.absolutePath))
                _importLog.value += "Install started — watch the notification for progress.\n"
                delay(5000)
                rescanApps(distroId)
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "importDeb failed", e)
                _importLog.value += "Import failed: ${e.message}\n"
            }
        }
    }

    // ------------------------------------------------------------------
    // GUI desktop
    // ------------------------------------------------------------------

    fun startGui(distroId: String) {
        androidx.core.content.ContextCompat.startForegroundService(app, LinuxService.startGuiIntent(app, distroId))
    }

    fun stopGui(distroId: String) {
        androidx.core.content.ContextCompat.startForegroundService(app, LinuxService.stopGuiIntent(app, distroId))
    }

    // ------------------------------------------------------------------
    // Storage / backup / reset
    // ------------------------------------------------------------------

    fun refreshStorageInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val rootfs = proot.rootfsDir(app.prefs.selectedDistroId)
                val size = dirSize(rootfs)
                val free = app.filesDir.freeSpace
                _storageInfo.value = "Linux uses ${formatBytes(size)} · ${formatBytes(free)} free on device"
            } catch (_: Exception) {
                _storageInfo.value = "—"
            }
        }
    }

    /** Back up the whole rootfs as a .tar.gz in app-private external storage. */
    fun backupRootfs(onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val distroId = app.prefs.selectedDistroId
                val rootfs = proot.rootfsDir(distroId)
                if (!rootfs.exists()) {
                    onDone("Nothing to back up — no Linux installed yet.")
                    return@launch
                }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                val outDir = File(app.getExternalFilesDir(null), "backups").apply { mkdirs() }
                val outFile = File(outDir, "rakib-linux-$distroId-$stamp.tar.gz")
                GzipCompressorOutputStream(BufferedOutputStream(FileOutputStream(outFile))).use { gz ->
                    TarArchiveOutputStream(gz).use { tar ->
                        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
                        addDirToTar(tar, rootfs, "")
                    }
                }
                app.prefs.lastBackupPath = outFile.absolutePath
                app.prefs.lastBackupAt = System.currentTimeMillis()
                onDone("Backup saved: ${outFile.name} (${formatBytes(outFile.length())})")
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "backup failed", e)
                onDone("Backup failed: ${e.message}")
            }
        }
    }

    private fun addDirToTar(tar: TarArchiveOutputStream, dir: File, prefix: String) {
        dir.listFiles()?.forEach { file ->
            val name = if (prefix.isEmpty()) file.name else "$prefix/${file.name}"
            if (file.isDirectory) {
                val entry = TarArchiveEntry(file, name)
                tar.putArchiveEntry(entry)
                tar.closeArchiveEntry()
                addDirToTar(tar, file, name)
            } else if (file.isFile) {
                val entry = TarArchiveEntry(file, name)
                tar.putArchiveEntry(entry)
                FileInputStream(file).use { it.copyTo(tar) }
                tar.closeArchiveEntry()
            }
        }
    }

    /** Delete the distro completely (rootfs + DB rows). Irreversible. */
    fun resetDistro(distroId: String, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val rootfs = proot.rootfsDir(distroId)
                deleteRecursively(rootfs)
                proot.tarballFile(distroId).delete()
                db.installedAppDao().deleteByDistro(distroId)
                db.distroDao().deleteById(distroId)
                _setup.value = SetupUiState("idle", "")
                refreshStorageInfo()
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "reset failed", e)
            } finally {
                withContext(Dispatchers.Main) { onDone() }
            }
        }
    }

    private fun deleteRecursively(f: File) {
        if (f.isDirectory) f.listFiles()?.forEach { deleteRecursively(it) }
        f.delete()
    }

    private fun dirSize(dir: File): Long {
        var size = 0L
        dir.listFiles()?.forEach { f ->
            size += if (f.isDirectory) dirSize(f) else f.length()
        }
        return size
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        if (mb < 1024) return "%.1f MB".format(mb)
        return "%.2f GB".format(mb / 1024.0)
    }

    /** Convenience: is any distro READY? */
    fun currentDistro(): DistroEntity? =
        distros.value.firstOrNull { it.id == app.prefs.selectedDistroId }
            ?: distros.value.firstOrNull { it.state == "READY" }
}
