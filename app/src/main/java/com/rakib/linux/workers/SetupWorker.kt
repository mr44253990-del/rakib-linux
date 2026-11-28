package com.rakib.linux.workers

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rakib.linux.R
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.data.DistroEntity
import com.rakib.linux.engine.DistroCatalog
import com.rakib.linux.engine.DistroDef
import com.rakib.linux.engine.OciClient
import com.rakib.linux.engine.RootfsExtractor
import java.io.File
import java.net.URL

/**
 * Verifies + extracts a downloaded rootfs (Ubuntu tarball) or pulls the
 * Debian OCI image, then marks the distro READY and scans .desktop files.
 * Runs with setForeground() so the user sees "Extracting Ubuntu…" even
 * if they leave the app. Retried by WorkManager on transient failure.
 */
class SetupWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_DISTRO_ID = "distro_id"
        const val KEY_ERROR = "error"
        const val NOTIFICATION_ID = 2001
        const val CHANNEL_ID = "rakib_linux_setup"
    }

    private val app get() = applicationContext as RakibLinuxApp

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createChannel()
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Rakib Linux — setting up")
            .setContentText("Preparing Linux…")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    override suspend fun doWork(): Result {
        // Run as a foreground worker so the user sees progress even if
        // they leave the app (overriding getForegroundInfo alone is not
        // enough — setForeground must be called).
        setForeground(getForegroundInfo())
        val distroId = inputData.getString(KEY_DISTRO_ID) ?: return Result.failure()
        val def = DistroCatalog.byId(distroId) ?: return Result.failure(
            workDataOf(KEY_ERROR to "Unknown distro: $distroId")
        )
        val db = app.db
        val proot = app.prootManager
        val rootfs = proot.rootfsDir(distroId)
        try {
            setProgress(workDataOf("stage" to "starting"))
            // v1.1: proot MUST be proven working before touching the
            // rootfs — a proot failure here used to surface later as a
            // confusing generic error. Fail fast with the full detail.
            val prootResult = proot.ensureProotInstalledDetailed()
            if (!prootResult.success) {
                val detail = prootResult.error ?: "proot could not be prepared"
                db.diagnosticsDao().insert(
                    com.rakib.linux.data.DiagnosticsEntity(kind = "proot", text = detail)
                )
                throw IllegalStateException(detail)
            }
            db.distroDao().upsert(
                DistroEntity(
                    id = def.id, name = def.name, version = def.version,
                    rootfsPath = rootfs.absolutePath, state = "VERIFYING",
                    statusMessage = "Verifying download…"
                )
            )
            when (def.kind) {
                DistroDef.Kind.TARBALL -> {
                    val tarball = proot.tarballFile(distroId)
                    if (!tarball.exists()) throw IllegalStateException("Rootfs download not found — please retry the download.")
                    verifyTarball(def, tarball)
                    db.distroDao().upsert(
                        DistroEntity(def.id, def.name, def.version, rootfs.absolutePath, "EXTRACTING", statusMessage = "Extracting Ubuntu…")
                    )
                    RootfsExtractor.extractTarGz(tarball, rootfs)
                }
                DistroDef.Kind.OCI -> {
                    db.distroDao().upsert(
                        DistroEntity(def.id, def.name, def.version, rootfs.absolutePath, "DOWNLOADING", statusMessage = "Pulling Debian image from Docker Hub…")
                    )
                    val image = def.ociImage!!.substringBefore(":")
                    val tag = def.ociImage.substringAfter(":")
                    val manifestDigest = OciClient.resolveArm64Manifest(image, tag)
                    val layers = OciClient.fetchLayers(image, manifestDigest)
                    val cacheDir = File(applicationContext.cacheDir, "oci/$distroId").apply { mkdirs() }
                    for ((index, layer) in layers.withIndex()) {
                        val layerFile = File(cacheDir, layer.digest.removePrefix("sha256:") + ".layer")
                        if (!layerFile.exists() || layerFile.length() != layer.size) {
                            OciClient.downloadLayer(image, layer, layerFile)
                        }
                        db.distroDao().upsert(
                            DistroEntity(def.id, def.name, def.version, rootfs.absolutePath, "EXTRACTING", statusMessage = "Applying layer ${index + 1}/${layers.size}…")
                        )
                        OciClient.applyLayer(layerFile, layer.mediaType, rootfs)
                        layerFile.delete()
                    }
                }
            }
            proot.prepareFreshRootfs(rootfs)
            // First boot inside Linux: refresh package lists so later
            // apt installs work immediately.
            proot.runShellInProot(distroId, "apt-get update || true")
            db.distroDao().upsert(
                DistroEntity(
                    id = def.id, name = def.name, version = def.version,
                    rootfsPath = rootfs.absolutePath, state = "READY",
                    statusMessage = "Ready", installedAt = System.currentTimeMillis()
                )
            )
            // Discover any pre-installed GUI apps (usually none on a base
            // image, but the scan is cheap and keeps Home honest).
            val apps = com.rakib.linux.engine.DesktopParser.scanRootfs(rootfs, distroId, proot.iconsDir)
            if (apps.isNotEmpty()) db.installedAppDao().upsertAll(apps)
            return Result.success()
        } catch (e: Exception) {
            Log.e("SetupWorker", "setup failed for $distroId", e)
            try {
                db.diagnosticsDao().insert(
                    com.rakib.linux.data.DiagnosticsEntity(
                        kind = "setup",
                        text = "Setup failed for $distroId: ${e.message}\n${proot.collectDiagnostics()}"
                    )
                )
            } catch (_: Exception) { }
            db.distroDao().upsert(
                DistroEntity(
                    id = def.id, name = def.name, version = def.version,
                    rootfsPath = rootfs.absolutePath, state = "ERROR",
                    statusMessage = (e.message ?: "Setup failed").take(300)
                )
            )
            return Result.failure(workDataOf(KEY_ERROR to (e.message ?: "Setup failed")))
        }
    }

    /** Verify the tarball against the directory's SHA256SUMS file
     *  (downloaded fresh — never a hard-coded hash from a blog). */
    private suspend fun verifyTarball(def: DistroDef, tarball: File) {
        val sumsUrl = def.sha256SumsUrl ?: return
        val fileName = def.tarballUrl!!.substringAfterLast("/")
        val sumsText = (URL(sumsUrl).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 30_000
        }.inputStream.bufferedReader().readText()
        val expected = sumsText.lineSequence()
            .map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { parts -> parts.size >= 2 && parts[1].removePrefix("*") == fileName }
            ?.get(0)
            ?: throw IllegalStateException("SHA256SUMS has no entry for $fileName — refusing to install an unverified image.")
        val actual = RootfsExtractor.sha256(tarball)
        if (!actual.equals(expected, ignoreCase = true)) {
            throw IllegalStateException("SHA-256 mismatch for $fileName — download may be corrupt. Please retry.")
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Linux setup", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }
}
