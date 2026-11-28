package com.rakib.linux.engine

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Owns the bundled proot binary and builds the proot command line.
 *
 * Architecture (proven by Termux + proot-distro, UserLAnd, Andronix):
 *   [bundled proot binary] --rootfs <app-private rootfs dir> /bin/bash -l
 * proot uses ptrace to fake chroot/root — no real root, no VM, no Docker,
 * no systemd. The rootfs is a plain directory; it survives app restarts.
 *
 * v1.1 fix — why v1.0 failed on a real phone ("Could not prepare the
 * proot engine"): v1.0 only looked in nativeLibraryDir. When the APK is
 * installed with extractNativeLibs=false (or the installer does not
 * extract .so files as files), nativeLibraryDir has no libproot.so to
 * copy, copyLib() silently returned, and the UI showed a generic error
 * with no cause. v1.1 tries three sources in order, verifies every copy,
 * test-runs the binary, and reports exactly what failed:
 *   1. assets/proot/arm64/ (AssetManager — always present in the APK)
 *   2. nativeLibraryDir (libproot.so / libtalloc.so / libandroid-shmem.so)
 *   3. Termux .deb download (packages.termux.dev, SHA-256 verified)
 * The binary is installed into the first directory where it actually
 * executes (filesDir/bin, then cacheDir/bin, then codeCacheDir/bin).
 */
class ProotManager(private val context: Context) {

    companion object {
        private const val TAG = "ProotManager"
        const val BIN_DIR_NAME = "bin"

        // SHA-256 of the bundled binaries (Termux proot 5.1.107.102,
        // libtalloc 2.5.0, libandroid-shmem 0.7). Assets are verified
        // against these; the Termux .debs are verified against the
        // Packages index below.
        const val SHA_PROOT = "3621937c1c5a98d0d39ca599af573a6bc15128690606d535e8b05da00cec4f41"
        const val SHA_TALLOC = "742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309"
        const val SHA_SHMEM = "84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731"

        const val TERMUX_BASE = "https://packages.termux.dev/apt/termux-main/"
        const val DEB_PROOT_URL = TERMUX_BASE + "pool/main/p/proot/proot_5.1.107.102_aarch64.deb"
        const val DEB_PROOT_SHA = "10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030"
        const val DEB_TALLOC_URL = TERMUX_BASE + "pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb"
        const val DEB_TALLOC_SHA = "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7"
        const val DEB_SHMEM_URL = TERMUX_BASE + "pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb"
        const val DEB_SHMEM_SHA = "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"

        const val TEST_TIMEOUT_MS = 15_000L
    }

    /** One attempt, for the Diagnostics screen. */
    data class ProotAttempt(val source: String, val ok: Boolean, val detail: String)

    /** Result of running `proot --version`. */
    data class ProotTest(
        val exitCode: Int,
        val output: String,
        val usedNoSeccomp: Boolean,
        val error: String?
    )

    /** Full result of a proot install attempt — never just true/false. */
    data class ProotInstallResult(
        val success: Boolean,
        val binDirUsed: String?,
        val prootPath: String?,
        val versionOutput: String?,
        val attempts: List<ProotAttempt>,
        val error: String?
    )

    @Volatile
    var lastResult: ProotInstallResult? = null
        private set

    /** The bin dir that passed the test-run, or filesDir/bin by default. */
    val binDir: File
        get() {
            val saved = context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)
                .getString("proot_bin_dir", null)
            if (saved != null) {
                val f = File(saved)
                if (f.exists()) return f
            }
            return File(context.filesDir, BIN_DIR_NAME)
        }

    val prootFile: File get() = File(binDir, "proot")

    val distrosDir: File get() = File(context.filesDir, "distros")
    val downloadsDir: File get() = File(context.getExternalFilesDir(null), "downloads")
    val debsDir: File get() = File(context.filesDir, "debs")
    val iconsDir: File get() = File(context.filesDir, "icons")

    fun rootfsDir(distroId: String): File = File(distrosDir, "$distroId/rootfs")
    fun tarballFile(distroId: String): File = File(downloadsDir, "$distroId-rootfs.tar.gz")

    private fun candidateDirs(): List<File> = listOf(
        File(context.filesDir, BIN_DIR_NAME),
        File(context.cacheDir, BIN_DIR_NAME),
        File(context.codeCacheDir, BIN_DIR_NAME)
    )

    // ------------------------------------------------------------------
    // Install (v1.1)
    // ------------------------------------------------------------------

    /** Backwards-compatible boolean wrapper. Prefer [ensureProotInstalledDetailed]. */
    fun ensureProotInstalled(): Boolean = ensureProotInstalledDetailed().success

    /** Install proot from the first working source into the first
     *  directory where it actually executes. Blocking: call off the
     *  main thread (it downloads and runs processes). */
    fun ensureProotInstalledDetailed(): ProotInstallResult {
        val attempts = mutableListOf<ProotAttempt>()

        // Fast path: a bin dir that already passed the test-run.
        val savedDir = binDir
        val savedProot = File(savedDir, "proot")
        if (savedProot.exists() && savedProot.canExecute()) {
            val test = testProot(savedDir)
            if (test.exitCode == 0) {
                val ok = ProotInstallResult(
                    true, savedDir.absolutePath, savedProot.absolutePath,
                    test.output, listOf(ProotAttempt("cached", true, "Previously verified ${savedDir.absolutePath} — proot --version exit=0")),
                    null
                )
                lastResult = ok
                return ok
            }
            attempts += ProotAttempt("cached", false, "Saved bin dir failed re-test: ${test.error ?: test.output}")
        }

        val sources = listOf("assets", "native-libs", "termux-download")
        for (source in sources) {
            val staged = try {
                stageSource(source)
            } catch (e: Exception) {
                Log.w(TAG, "proot source $source failed", e)
                attempts += ProotAttempt(source, false, "Staging failed: ${e.message}")
                null
            } ?: continue
            for (dir in candidateDirs()) {
                val detail = StringBuilder("$source -> ${dir.absolutePath}: ")
                try {
                    dir.mkdirs()
                    for ((name, stagedFile) in staged) {
                        copyVerified(stagedFile, File(dir, name), expectedShaFor(name))
                        detail.append("$name ${stagedFile.length()}B; ")
                    }
                    val chmodOk = makeExecutable(dir)
                    detail.append(if (chmodOk) "chmod 700 ok; " else "chmod 700 FAILED; ")
                    val test = testProot(dir)
                    if (test.exitCode == 0) {
                        detail.append("proot --version exit=0: ${test.output.trim().take(120)}")
                        attempts += ProotAttempt(source, true, detail.toString())
                        saveBinDir(dir)
                        val ok = ProotInstallResult(
                            true, dir.absolutePath, File(dir, "proot").absolutePath,
                            test.output, attempts.toList(), null
                        )
                        lastResult = ok
                        return ok
                    }
                    detail.append("test-run FAILED exit=${test.exitCode} out=${test.output.take(200)} err=${test.error ?: ""}")
                    attempts += ProotAttempt(source, false, detail.toString())
                } catch (e: Exception) {
                    detail.append("EXCEPTION: ${e.message}")
                    attempts += ProotAttempt(source, false, detail.toString())
                    Log.w(TAG, "proot install $source -> $dir failed", e)
                }
            }
        }

        val error = buildString {
            append("proot could not be prepared on this device. ")
            append("Tried: ${attempts.joinToString(" | ") { "${it.source}: ${it.detail.take(160)}" }}")
        }
        saveLastError(error)
        val failed = ProotInstallResult(false, null, null, null, attempts.toList(), error)
        lastResult = failed
        return failed
    }

    /** Copy one staged file into a bin dir, verifying size and (for
     *  assets) SHA-256. A corrupt/partial copy is deleted and retried
     *  once instead of being trusted because the length matched. */
    private fun copyVerified(src: File, dst: File, expectedSha: String?) {
        if (dst.exists()) {
            val ok = dst.length() == src.length() &&
                (expectedSha == null || sha256(dst).equals(expectedSha, ignoreCase = true))
            if (ok) return
            dst.delete()
        }
        val tmp = File(dst.parentFile, dst.name + ".tmp")
        FileInputStream(src).use { input ->
            FileOutputStream(tmp).use { output -> input.copyTo(output) }
        }
        if (tmp.length() != src.length()) {
            tmp.delete()
            throw IllegalStateException("Copy of ${dst.name} truncated (${tmp.length()} of ${src.length()} bytes)")
        }
        if (expectedSha != null && !sha256(tmp).equals(expectedSha, ignoreCase = true)) {
            tmp.delete()
            throw IllegalStateException("SHA-256 mismatch for ${dst.name} — file is corrupt")
        }
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
    }

    private fun expectedShaFor(name: String): String? = when (name) {
        "proot" -> SHA_PROOT
        "libtalloc.so.2" -> SHA_TALLOC
        "libandroid-shmem.so" -> SHA_SHMEM
        else -> null
    }

    /** Stage one source's three files into cacheDir/proot-stage/.
     *  Returns map of bin file name -> staged file. */
    private fun stageSource(source: String): Map<String, File> {
        val stage = File(context.cacheDir, "proot-stage").apply { mkdirs() }
        return when (source) {
            "assets" -> {
                val proot = stageAsset("proot/arm64/proot", File(stage, "proot"))
                val talloc = stageAsset("proot/arm64/libtalloc.so.2", File(stage, "libtalloc.so.2"))
                val shmem = stageAsset("proot/arm64/libandroid-shmem.so", File(stage, "libandroid-shmem.so"))
                mapOf("proot" to proot, "libtalloc.so.2" to talloc, "libandroid-shmem.so" to shmem)
            }
            "native-libs" -> {
                val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
                val proot = stageFile(File(nativeLibDir, "libproot.so"), File(stage, "proot"))
                val talloc = stageFile(File(nativeLibDir, "libtalloc.so"), File(stage, "libtalloc.so.2"))
                val shmem = stageFile(File(nativeLibDir, "libandroid-shmem.so"), File(stage, "libandroid-shmem.so"))
                mapOf("proot" to proot, "libtalloc.so.2" to talloc, "libandroid-shmem.so" to shmem)
            }
            "termux-download" -> {
                val dl = File(context.cacheDir, "proot-dl").apply { mkdirs() }
                val prootDeb = downloadVerified(DEB_PROOT_URL, File(dl, "proot.deb"), DEB_PROOT_SHA)
                val tallocDeb = downloadVerified(DEB_TALLOC_URL, File(dl, "libtalloc.deb"), DEB_TALLOC_SHA)
                val shmemDeb = downloadVerified(DEB_SHMEM_URL, File(dl, "libandroid-shmem.deb"), DEB_SHMEM_SHA)
                val out = mutableMapOf<String, File>()
                out.putAll(extractDeb(prootDeb, stage, mapOf("usr/bin/proot" to "proot")))
                out.putAll(extractDeb(tallocDeb, stage, mapOf("usr/lib/libtalloc.so.2" to "libtalloc.so.2")))
                out.putAll(extractDeb(shmemDeb, stage, mapOf("usr/lib/libandroid-shmem.so" to "libandroid-shmem.so")))
                if (out.size != 3) throw IllegalStateException("Termux .deb extraction gave ${out.size}/3 files")
                out
            }
            else -> throw IllegalArgumentException("Unknown proot source: $source")
        }
    }

    private fun stageAsset(assetPath: String, dst: File): File {
        try {
            context.assets.open(assetPath).use { input ->
                FileOutputStream(dst).use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            throw IllegalStateException("Asset missing: $assetPath (${e.message})")
        }
        if (!dst.exists() || dst.length() == 0L) {
            throw IllegalStateException("Asset empty: $assetPath")
        }
        val expected = expectedShaFor(dst.name)
        if (expected != null && !sha256(dst).equals(expected, ignoreCase = true)) {
            throw IllegalStateException("Asset SHA-256 mismatch: $assetPath")
        }
        return dst
    }

    private fun stageFile(src: File, dst: File): File {
        if (!src.exists()) throw IllegalStateException("Native lib missing: ${src.absolutePath}")
        if (src.length() == 0L) throw IllegalStateException("Native lib empty: ${src.absolutePath}")
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output -> input.copyTo(output) }
        }
        return dst
    }

    /** Download a file with SHA-256 verification (Termux .deb fallback). */
    private fun downloadVerified(url: String, dst: File, expectedSha: String): File {
        if (dst.exists() && sha256(dst).equals(expectedSha, ignoreCase = true)) return dst
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "RakibLinux/1.1")
        }
        if (conn.responseCode != HttpURLConnection.HTTP_OK) {
            throw IllegalStateException("Download failed: $url -> HTTP ${conn.responseCode}")
        }
        conn.inputStream.use { input ->
            FileOutputStream(dst).use { output -> input.copyTo(output) }
        }
        if (!sha256(dst).equals(expectedSha, ignoreCase = true)) {
            dst.delete()
            throw IllegalStateException("SHA-256 mismatch downloading $url — refusing corrupt file")
        }
        return dst
    }

    /** Extract wanted files from a .deb (ar archive holding data.tar.xz).
     *  [wanted] maps the path inside the tar (without leading ./) to the
     *  output file name. */
    private fun extractDeb(deb: File, outDir: File, wanted: Map<String, String>): Map<String, File> {
        val found = mutableMapOf<String, File>()
        ArArchiveInputStream(BufferedInputStream(FileInputStream(deb))).use { ar ->
            var entry = ar.nextEntry
            while (entry != null) {
                if (entry.name.startsWith("data.tar")) {
                    val tarIn: InputStream = if (entry.name.endsWith(".xz")) {
                        XZCompressorInputStream(ar)
                    } else {
                        ar
                    }
                    TarArchiveInputStream(tarIn).use { tar ->
                        var tarEntry = tar.nextEntry
                        while (tarEntry != null) {
                            val clean = tarEntry.name.removePrefix("./")
                            val outName = wanted[clean]
                            if (outName != null && !tarEntry.isDirectory) {
                                val outFile = File(outDir, outName)
                                FileOutputStream(outFile).use { out -> tar.copyTo(out) }
                                found[outName] = outFile
                            }
                            tarEntry = tar.nextEntry
                        }
                    }
                    break
                }
                entry = ar.nextEntry
            }
        }
        return found
    }

    /** chmod 700 + File.setExecutable on every file in a bin dir.
     *  Returns true when the proot binary reports executable afterwards. */
    private fun makeExecutable(dir: File): Boolean {
        var ok = true
        for (f in dir.listFiles() ?: emptyArray()) {
            try {
                f.setExecutable(true, false)
            } catch (_: Exception) { ok = false }
            try {
                val p = ProcessBuilder("chmod", "700", f.absolutePath).start()
                val finished = p.waitFor(10, TimeUnit.SECONDS)
                if (!finished || p.exitValue() != 0) ok = false
            } catch (_: Exception) { ok = false }
        }
        return ok && File(dir, "proot").canExecute()
    }

    /** Run `proot --version` with a timeout, capturing merged output.
     *  Retries with PROOT_NO_SECCOMP=1 when the first run fails. */
    fun testProot(dir: File): ProotTest {
        val proot = File(dir, "proot")
        if (!proot.exists()) {
            return ProotTest(-1, "", "proot binary not found in ${dir.absolutePath}", false, "missing file")
        }
        val first = runVersion(dir, withNoSeccomp = false)
        if (first.exitCode == 0 && first.output.contains("proot", ignoreCase = true)) return first
        val second = runVersion(dir, withNoSeccomp = true)
        return second
    }

    private fun runVersion(dir: File, withNoSeccomp: Boolean): ProotTest {
        return try {
            val pb = ProcessBuilder(File(dir, "proot").absolutePath, "--version")
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["LD_LIBRARY_PATH"] = dir.absolutePath
            if (withNoSeccomp) env["PROOT_NO_SECCOMP"] = "1"
            val process = pb.start()
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { output.append(it).append('\n') }
                    }
                } catch (_: Exception) { }
            }
            reader.start()
            val finished = process.waitFor(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                reader.join(2000)
                return ProotTest(-1, output.toString(), withNoSeccomp, "timed out after ${TEST_TIMEOUT_MS / 1000}s")
            }
            reader.join(2000)
            val code = process.exitValue()
            ProotTest(code, output.toString().trim().take(1000), withNoSeccomp, if (code == 0) null else "exit=$code")
        } catch (e: Exception) {
            ProotTest(-1, "", withNoSeccomp, "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun saveBinDir(dir: File) {
        try {
            context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)
                .edit().putString("proot_bin_dir", dir.absolutePath).apply()
            context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)
                .edit().putLong("proot_last_check_at", System.currentTimeMillis()).apply()
        } catch (_: Exception) { }
    }

    private fun saveLastError(error: String) {
        try {
            context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)
                .edit().putString("proot_last_error", error.take(2000)).apply()
        } catch (_: Exception) { }
    }

    /** Human-readable diagnostics for the Diagnostics screen. No
     *  network, no process execution — just the on-device facts. */
    fun collectDiagnostics(): String {
        val sb = StringBuilder()
        sb.appendLine("Rakib Linux diagnostics — ${java.util.Date()}")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("Free space (filesDir): ${context.filesDir.freeSpace / 1024 / 1024} MB")
        sb.appendLine("Chosen bin dir: ${binDir.absolutePath}")
        sb.appendLine()
        sb.appendLine("nativeLibraryDir: ${context.applicationInfo.nativeLibraryDir}")
        listDir(File(context.applicationInfo.nativeLibraryDir), sb)
        sb.appendLine()
        sb.appendLine("assets/proot/arm64:")
        try {
            val names = context.assets.list("proot/arm64") ?: emptyArray()
            if (names.isEmpty()) sb.appendLine("  (no files — assets missing!)") else names.forEach { sb.appendLine("  $it") }
        } catch (e: Exception) {
            sb.appendLine("  (cannot list assets: ${e.message})")
        }
        sb.appendLine()
        for (dir in candidateDirs()) {
            sb.appendLine("bin candidate: ${dir.absolutePath}")
            listDir(dir, sb)
        }
        sb.appendLine()
        lastResult?.let { r ->
            sb.appendLine("Last proot check: success=${r.success}")
            r.attempts.forEach { sb.appendLine("  [${it.source}] ok=${it.ok} — ${it.detail.take(300)}") }
            r.versionOutput?.let { sb.appendLine("  proot --version: $it") }
            r.error?.let { sb.appendLine("  error: $it") }
        } ?: sb.appendLine("Last proot check: (none yet)")
        return sb.toString()
    }

    private fun listDir(dir: File, sb: StringBuilder) {
        val files = dir.listFiles()
        if (files == null) {
            sb.appendLine("  (not a directory / cannot list)")
            return
        }
        if (files.isEmpty()) {
            sb.appendLine("  (empty)")
            return
        }
        for (f in files.sortedBy { it.name }) {
            sb.appendLine("  ${f.name}  ${f.length()} B  executable=${f.canExecute()}")
        }
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            var n = input.read(buf)
            while (n != -1) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------
    // Running commands (unchanged from v1.0)
    // ------------------------------------------------------------------

    /** Environment for every proot child process. */
    fun prootEnv(extra: Map<String, String> = emptyMap()): Array<String> {
        val env = mutableMapOf(
            "LD_LIBRARY_PATH" to binDir.absolutePath,
            // Documented workaround when the kernel's seccomp filter blocks
            // the ptrace calls proot needs.
            "PROOT_NO_SECCOMP" to "1",
            "HOME" to "/root",
            "TERM" to "xterm-256color",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG" to "C.UTF-8"
        )
        env.putAll(extra)
        return env.map { (k, v) -> "$k=$v" }.toTypedArray()
    }

    /**
     * Build the proot argument vector (argv[0] is the proot path itself),
     * mirroring `proot-distro login`:
     *   proot --kill-on-exit --link2symlink --sysvipc
     *         --kernel-release=<host> -0 -r <rootfs> -w /root
     *         -b /dev -b /proc -b /sys -b /sdcard -b /storage
     *         <guest command...>
     */
    fun buildArgs(rootfs: File, guestCommand: List<String>, extraBinds: List<Pair<String, String>> = emptyList()): Array<String> {
        val kernelRelease = try {
            Build.VERSION.RELEASE ?: "5.15.0"
        } catch (_: Exception) { "5.15.0" }
        val args = mutableListOf(
            prootFile.absolutePath,
            "--kill-on-exit",
            "--link2symlink",
            "--sysvipc",
            "--kernel-release=$kernelRelease",
            "-0",
            "-r", rootfs.absolutePath,
            "-w", "/root",
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys"
        )
        // Share Android storage with Linux (read/write from both sides).
        val sdcard = File("/sdcard")
        if (sdcard.exists()) args += listOf("-b", "/sdcard")
        val storage = File("/storage")
        if (storage.exists()) args += listOf("-b", "/storage")
        for ((host, guest) in extraBinds) args += listOf("-b", "$host:$guest")
        args += guestCommand
        return args.toTypedArray()
    }

    data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

    /** Run one command inside proot and capture its output. */
    suspend fun runInProot(
        distroId: String,
        guestCommand: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
        extraBinds: List<Pair<String, String>> = emptyList(),
        timeoutMs: Long = 0L
    ): CommandResult = withContext(Dispatchers.IO) {
        val rootfs = rootfsDir(distroId)
        val pb = ProcessBuilder(*buildArgs(rootfs, guestCommand, extraBinds))
        pb.environment().apply {
            clear()
            prootEnv(extraEnv).forEach { kv ->
                val i = kv.indexOf('=')
                put(kv.substring(0, i), kv.substring(i + 1))
            }
        }
        pb.redirectErrorStream(false)
        val process = pb.start()
        // Drain stdout and stderr CONCURRENTLY — reading them one after
        // the other deadlocks once a pipe buffer (64K) fills up, which
        // apt output easily does.
        val stdoutDeferred = async(Dispatchers.IO) { process.inputStream.bufferedReader().readText() }
        val stderrDeferred = async(Dispatchers.IO) { process.errorStream.bufferedReader().readText() }
        val code = if (timeoutMs > 0) {
            val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) { process.destroyForcibly(); -1 } else process.exitValue()
        } else {
            process.waitFor()
        }
        val stdout = runCatching { stdoutDeferred.await() }.getOrDefault("")
        val stderr = runCatching { stderrDeferred.await() }.getOrDefault("")
        CommandResult(code, stdout, stderr)
    }

    /** Run a shell script (multi-line) inside proot via /bin/sh -c. */
    suspend fun runShellInProot(
        distroId: String,
        script: String,
        extraEnv: Map<String, String> = emptyMap(),
        extraBinds: List<Pair<String, String>> = emptyList()
    ): CommandResult = runInProot(distroId, listOf("/bin/sh", "-c", script), extraEnv, extraBinds)

    /** Prepare a freshly extracted rootfs: resolv.conf, hosts, and a
     *  minimal /etc/fstab-free environment proot expects. */
    fun prepareFreshRootfs(rootfs: File) {
        try {
            File(rootfs, "etc/resolv.conf").apply {
                parentFile?.mkdirs()
                writeText("nameserver 8.8.8.8\nnameserver 8.8.4.4\n")
            }
            File(rootfs, "etc/hosts").apply {
                parentFile?.mkdirs()
                writeText("127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n")
            }
            File(rootfs, "root").mkdirs()
            File(rootfs, "tmp").mkdirs()
        } catch (e: Exception) {
            Log.e(TAG, "prepareFreshRootfs failed", e)
        }
    }

    fun rootfsExists(distroId: String): Boolean {
        val rootfs = rootfsDir(distroId)
        return File(rootfs, "bin/sh").exists() || File(rootfs, "usr/bin").exists()
    }
}
