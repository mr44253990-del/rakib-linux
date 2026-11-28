package com.rakib.linux.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.data.DiagnosticsEntity
import com.rakib.linux.data.DistroEntity
import com.rakib.linux.data.DownloadHistoryEntity
import com.rakib.linux.data.InstalledAppEntity
import com.rakib.linux.data.RecentAppEntity
import com.rakib.linux.engine.AppCatalog
import com.rakib.linux.engine.DesktopParser
import com.rakib.linux.engine.DistroCatalog
import com.rakib.linux.engine.DistroDef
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

/** Setup pipeline steps shown as a progress checklist in the UI:
 *  0 idle, 1 proot, 2 download, 3 verify/extract, 4 apt update,
 *  5 install apps, 6 ready. */
data class SetupUiState(
    val stage: String = "idle", // idle | proot | downloading | verifying | extracting | installing-apps | ready | error
    val message: String = "",
    val progress: Float = -1f, // -1 = indeterminate
    val step: Int = 0,
    /** Full multi-line error detail (never a generic one-liner). */
    val detail: String = ""
)

class LinuxViewModel(application: Application) : AndroidViewModel(application) {

    private val app get() = getApplication<RakibLinuxApp>()
    private val db get() = app.db
    private val proot get() = app.prootManager

    val distros: StateFlow<List<DistroEntity>> =
        db.distroDao().getAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val installedApps: StateFlow<List<InstalledAppEntity>> =
        db.installedAppDao().getAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloadHistory: StateFlow<List<DownloadHistoryEntity>> =
        db.downloadHistoryDao().getAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentApps: StateFlow<List<RecentAppEntity>> =
        db.recentAppDao().getRecent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _setup = MutableStateFlow(SetupUiState())
    val setup: StateFlow<SetupUiState> = _setup.asStateFlow()

    private val _diagnostics = MutableStateFlow("")
    val diagnostics: StateFlow<String> = _diagnostics.asStateFlow()

    private val _favorites = MutableStateFlow(app.prefs.favoriteAppIds)
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    private val _importLog = MutableStateFlow("")
    val importLog: StateFlow<String> = _importLog.asStateFlow()

    private val _storageInfo = MutableStateFlow("—")
    val storageInfo: StateFlow<String> = _storageInfo.asStateFlow()

    private val _storageDetails = MutableStateFlow("—")
    val storageDetails: StateFlow<String> = _storageDetails.asStateFlow()

    init {
        refreshStorageInfo()
        viewModelScope.launch(Dispatchers.IO) {
            _diagnostics.value = db.diagnosticsDao().getLatest()?.text ?: proot.collectDiagnostics()
        }
    }

    // ------------------------------------------------------------------
    // First-time setup (v1.1: detailed proot, auto-resume, step tracking)
    // ------------------------------------------------------------------

    /** Start the whole pipeline: proot -> download rootfs -> verify ->
     *  extract -> apt update -> install chosen catalog apps. Runs in the
     *  background; progress is reported through [setup] and the system
     *  notification. */
    fun startSetup(distroId: String, catalogAppIds: List<String>) {
        val def = DistroCatalog.byId(distroId) ?: return
        app.prefs.selectedDistroId = distroId
        app.prefs.pendingAppIds = catalogAppIds.joinToString(",")
        viewModelScope.launch {
            try {
                // Step 1 — proot, with the full multi-source install and
                // a real test-run. This is the step that failed in v1.0.
                _setup.value = SetupUiState("proot", "Preparing the proot engine…", -1f, 1)
                val prootResult = withContext(Dispatchers.IO) { proot.ensureProotInstalledDetailed() }
                if (!prootResult.success) {
                    val detail = prootResult.error ?: "proot could not be prepared"
                    logDiagnostics("proot", detail)
                    _setup.value = SetupUiState(
                        "error",
                        "Setup failed at step 1 (proot engine). This phone blocks running binaries from app storage — " +
                            "the app tried the native-library path, the system linker, a copied binary and a Termux download. " +
                            "See Diagnostics for the exact failure, then tap Retry.",
                        -1f, 1, detail
                    )
                    return@launch
                }
                _setup.value = SetupUiState("proot", "proot ready: ${prootResult.versionOutput?.take(60) ?: ""}", 1f, 1)
                when (def.kind) {
                    DistroDef.Kind.TARBALL -> downloadTarballThenSetup(def, catalogAppIds)
                    DistroDef.Kind.OCI -> {
                        _setup.value = SetupUiState("downloading", "Pulling ${def.name} from Docker Hub…", -1f, 2)
                        enqueueSetupWorker(distroId)
                        waitForReadyThenInstallApps(distroId, catalogAppIds)
                    }
                }
            } catch (e: Exception) {
                Log.e("LinuxViewModel", "startSetup failed", e)
                val detail = "Setup failed: ${e.message}\n${proot.collectDiagnostics()}"
                logDiagnostics("setup", detail)
                _setup.value = SetupUiState("error", e.message ?: "Setup failed", -1f, 0, detail)
            }
        }
    }

    /** Retry the last setup with the saved distro + app selection. */
    fun retrySetup() {
        val distroId = app.prefs.selectedDistroId
        val appIds = app.prefs.pendingAppIds.split(",").filter { it.isNotBlank() }
        startSetup(distroId, appIds)
    }

    /** Resume an interrupted setup automatically when the app opens:
     *  if a distro exists but is not READY, re-run the pipeline from
     *  the step it stopped at (proot check -> download -> extract). */
    fun resumeSetup() {
        viewModelScope.launch {
            val current = _setup.value
            if (current.stage != "idle" && current.stage != "error") return@launch
            val row = db.distroDao().getById(app.prefs.selectedDistroId) ?: return@launch
            if (row.state == "READY") return@launch
            if (row.state == "ERROR" || row.state == "DOWNLOADING" || row.state == "VERIFYING" || row.state == "EXTRACTING") {
                retrySetup()
            }
        }
    }

    /** Delete every bin dir and reinstall proot from scratch. */
    fun reinstallProot(onDone: (Boolean, String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                for (dir in listOf(File(app.filesDir, "bin"), File(app.cacheDir, "bin"), File(app.codeCacheDir, "bin"))) {
                    dir.listFiles()?.forEach { it.delete() }
                    dir.delete()
                }
                // v1.2: also forget the saved exec strategy/path, so the
                // next check tries native-direct first again instead of
                // re-testing a stale cached bin dir.
                app.prefs.clearProotConfig()
                proot.clearSavedConfig()
                val result = proot.ensureProotInstalledDetailed()
                _diagnostics.value = proot.collectDiagnostics()
                withContext(Dispatchers.Main) {
                    onDone(result.success, if (result.success) "proot ready: ${result.versionOutput ?: ""}" else (result.error ?: "failed"))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { onDone(false, e.message ?: "failed") }
            }
        }
    }

    /** Run a fresh proot check + collect diagnostics for the screen. */
    fun runDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = proot.ensureProotInstalledDetailed()
            val report = buildString {
                appendLine("proot check: success=${result.success}")
                result.attempts.forEach { appendLine("[${it.source}] ok=${it.ok} — ${it.detail}") }
                result.versionOutput?.let { appendLine("proot --version: $it") }
                result.error?.let { appendLine("error: $it") }
                appendLine()
                append(proot.collectDiagnostics())
            }
            _diagnostics.value = report
            logDiagnostics("proot", report)
        }
    }

    fun copyDiagnosticsToClipboard() {
        try {
            val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Rakib Linux diagnostics", _diagnostics.value))
        } catch (_: Exception) { }
    }

    private suspend fun logDiagnostics(kind: String, text: String) {
        try {
            db.diagnosticsDao().insert(DiagnosticsEntity(kind = kind, text = text.take(8000)))
            _diagnostics.value = text
        } catch (_: Exception) { }
    }

    private suspend fun logHistory(kind: String, label: String, detail: String, state: String, bytes: Long = 0L) {
        try {
            db.downloadHistoryDao().insert(
                DownloadHistoryEntity(kind = kind, label = label, detail = detail, state = state, bytes = bytes)
            )
        } catch (_: Exception) { }
    }

    private suspend fun downloadTarballThenSetup(
        def: DistroDef,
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
            logHistory("rootfs", def.name, "Download started: ${def.tarballUrl}", "STARTED")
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
            _setup.value = SetupUiState("downloading", "Downloading ${def.name}… (continues in background)", -1f, 2)
            // Poll the system DownloadManager until it finishes. The
            // download itself survives the app being closed; the poll
            // simply resumes when the app reopens (see resumeSetup).
            var lastBytes = 0L
            var lastAt = System.currentTimeMillis()
            var lastSpeed = ""
            while (true) {
                delay(1500)
                val state = DownloadHelper.query(app, downloadId) ?: break
                when (state.status) {
                    android.app.DownloadManager.STATUS_SUCCESSFUL -> break
                    android.app.DownloadManager.STATUS_FAILED -> {
                        val msg = "Download failed — check your connection and retry. " +
                            "Downloaded ${formatBytes(state.bytesDownloaded)} before it failed."
                        logHistory("rootfs", def.name, msg, "FAILED", state.bytesDownloaded)
                        db.distroDao().upsert(
                            DistroEntity(def.id, def.name, def.version, proot.rootfsDir(def.id).absolutePath, "ERROR", statusMessage = msg)
                        )
                        _setup.value = SetupUiState("error", msg, -1f, 2, msg)
                        return
                    }
                    android.app.DownloadManager.STATUS_RUNNING,
                    android.app.DownloadManager.STATUS_PENDING,
                    android.app.DownloadManager.STATUS_PAUSED -> {
                        val now = System.currentTimeMillis()
                        if (now - lastAt >= 3000 && state.bytesDownloaded > lastBytes) {
                            val speed = (state.bytesDownloaded - lastBytes) * 1000 / (now - lastAt)
                            val eta = if (speed > 0 && state.bytesTotal > 0) {
                                val remain = (state.bytesTotal - state.bytesDownloaded) / speed
                                " · ETA ${remain / 60}m ${remain % 60}s"
                            } else ""
                            lastSpeed = " · ${formatBytes(speed)}/s$eta"
                            lastBytes = state.bytesDownloaded
                            lastAt = now
                        }
                        if (state.status == android.app.DownloadManager.STATUS_PAUSED) lastSpeed = " · paused — will resume"
                        val p = if (state.bytesTotal > 0) state.bytesDownloaded.toFloat() / state.bytesTotal else -1f
                        _setup.value = SetupUiState(
                            "downloading",
                            "Downloading ${def.name}… ${formatBytes(state.bytesDownloaded)} / ${formatBytes(state.bytesTotal)}$lastSpeed",
                            p, 2
                        )
                    }
                }
            }
            logHistory("rootfs", def.name, "Download complete (${formatBytes(tarball.length())})", "DONE", tarball.length())
        }
        _setup.value = SetupUiState("verifying", "Verifying SHA-256…", -1f, 3)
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
        _setup.value = SetupUiState("extracting", "Extracting Linux system… (this takes a while)", -1f, 3)
        var waited = 0
        while (waited < 30 * 60) { // up to 30 minutes
            delay(2000)
            waited += 2
            val row = db.distroDao().getById(distroId)
            when (row?.state) {
                "READY" -> {
                    app.prefs.onboardingCompleted = true
                    _setup.value = SetupUiState("ready", "${row.name} is ready", 1f, 6)
                    refreshStorageInfo()
                    if (catalogAppIds.isNotEmpty()) {
                        _setup.value = SetupUiState("installing-apps", "Installing your apps…", -1f, 5)
                        installCatalogApps(distroId, catalogAppIds)
                    }
                    return
                }
                "ERROR" -> {
                    val detail = row.statusMessage.ifBlank { "Setup failed" }
                    _setup.value = SetupUiState("error", detail, -1f, 3, detail)
                    return
                }
                "EXTRACTING" -> _setup.value = SetupUiState("extracting", row.statusMessage.ifBlank { "Extracting…" }, -1f, 3)
                "VERIFYING" -> _setup.value = SetupUiState("verifying", "Verifying download…", -1f, 3)
                "DOWNLOADING" -> _setup.value = SetupUiState("downloading", row.statusMessage.ifBlank { "Downloading…" }, -1f, 2)
            }
        }
        val msg = "Setup timed out after 30 minutes — please retry."
        _setup.value = SetupUiState("error", msg, -1f, 3, msg)
    }

    // ------------------------------------------------------------------
    // Distro switching
    // ------------------------------------------------------------------

    /** Switch to another distro: if it is READY, just select it; otherwise
     *  start its setup with the saved app selection. */
    fun switchDistro(distroId: String) {
        viewModelScope.launch {
            val row = db.distroDao().getById(distroId)
            if (row?.state == "READY") {
                app.prefs.selectedDistroId = distroId
                refreshStorageInfo()
            } else {
                val appIds = app.prefs.pendingAppIds.split(",").filter { it.isNotBlank() }
                startSetup(distroId, appIds)
            }
        }
    }

    // ------------------------------------------------------------------
    // Apps
    // ------------------------------------------------------------------

    fun installCatalogApps(distroId: String, appIds: List<String>) {
        if (appIds.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            logHistory("app", appIds.joinToString(", "), "Installing via apt in $distroId", "STARTED")
        }
        androidx.core.content.ContextCompat.startForegroundService(app, LinuxService.installAppsIntent(app, distroId, appIds))
    }

    fun toggleFavorite(appId: String) {
        val current = app.prefs.favoriteAppIds.toMutableSet()
        if (current.contains(appId)) current.remove(appId) else current.add(appId)
        app.prefs.favoriteAppIds = current
        _favorites.value = current
    }

    fun markAppUsed(appId: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                db.recentAppDao().upsert(RecentAppEntity(id = appId, name = name))
            } catch (_: Exception) { }
        }
    }

    fun launchApp(appEntity: InstalledAppEntity) {
        markAppUsed(appEntity.id, appEntity.name)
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
                logHistory("deb", fileName, "Imported (${formatBytes(dest.length())})", "STARTED", dest.length())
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
                val details = StringBuilder()
                for (def in DistroCatalog.distros) {
                    val dir = proot.rootfsDir(def.id)
                    val s = if (dir.exists()) formatBytes(dirSize(dir)) else "not installed"
                    val dl = proot.tarballFile(def.id)
                    val dlNote = if (dl.exists()) " · download ${formatBytes(dl.length())}" else ""
                    details.appendLine("${def.name}: $s$dlNote")
                }
                details.appendLine("Free space: ${formatBytes(free)}")
                details.appendLine("Downloads folder: ${formatBytes(dirSize(proot.downloadsDir))}")
                _storageDetails.value = details.toString().trim()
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
                logHistory("backup", outFile.name, "Rootfs backup (${formatBytes(outFile.length())})", "DONE", outFile.length())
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
