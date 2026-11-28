package com.rakib.linux.engine

import android.content.Context
import android.os.Build
import android.util.Log
import com.rakib.linux.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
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
 * v1.2 fix — the real cause of the on-device failure (Infinix X6836,
 * Android 13, Diagnostics 2026-11-28):
 *   "Cannot run program .../files/bin/proot: error=13, Permission denied"
 *   in files/bin, cache/bin AND code_cache/bin, even though the file
 *   existed, was the right size (259832 B) and executable=true.
 * Two separate bugs combined:
 *   1. Android 10+ blocks execve() of binaries in an app's *writable*
 *      app-data directory for apps targeting API 29+ (the W^X rule).
 *      Rakib Linux targeted SDK 34, so the copy-to-files/bin path could
 *      never work on this phone — chmod +x does not help. Termux stays
 *      on targetSdk 28 for exactly this reason, so v1.2 targets SDK 28
 *      too (sideload only — Play Store would require 34).
 *   2. nativeLibraryDir was EMPTY in the Diagnostics: the APK was built
 *      with extractNativeLibs=false (AGP default for minSdk 23+), so the
 *      .so files stayed inside the APK and were never extracted as files.
 *      v1.0's only proot source was therefore broken too.
 *   3. Even with extraction, proot's DT_NEEDED asks for "libtalloc.so.2"
 *      (SONAME of libtalloc), but the jniLibs file was named
 *      libtalloc.so — the linker would never find it. Worse, AGP does
 *      NOT package a jniLibs file named libtalloc.so.2 at all (only
 *      *.so files land in lib/arm64-v8a/ — proven by the CI unzip -l
 *      check in run 46102266823). So v1.2 stages libtalloc.so.2 from
 *      assets into filesDir/bin at runtime and puts that dir FIRST on
 *      LD_LIBRARY_PATH for the native/linker64 strategies
 *      ("<binDir>:<nativeLibDir>") — the linker then finds the SONAME
 *      file there, while the proot binary itself still executes from
 *      the exec-approved native lib dir.
 *
 * v1.2 tries, in order (the first that passes `proot --version` wins and
 * is remembered in prefs for next launch):
 *   (a) native-direct: nativeLibraryDir/libproot.so executed directly.
 *       /data/app/<pkg>/lib/arm64 is an exec-approved directory and the
 *       file keeps the right SELinux context — this is the primary path.
 *   (b) linker64: /system/bin/linker64 <native libproot.so> --version.
 *       Running the dynamic linker directly needs only *read* access to
 *       the binary, so it works even where execve on the file is denied.
 *   (c) copy: assets (or native libs) copied to files/bin, cache/bin or
 *       code_cache/bin and executed there. Works on this phone now that
 *       targetSdk is 28.
 *   (d) termux-download: Termux .debs downloaded (SHA-256 verified) and
 *       extracted with the fixed manual ar parser in [DebExtractor],
 *       then installed like (c).
 */
class ProotManager(private val context: Context) {

    companion object {
        private const val TAG = "ProotManager"
        const val BIN_DIR_NAME = "bin"
        const val LINKER64 = "/system/bin/linker64"

        // Exec strategies, in try order.
        const val MODE_NATIVE = "native"
        const val MODE_LINKER64 = "linker64"
        const val MODE_COPY = "copy"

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
        val error: String?,
        /** Exec strategy that worked: native | linker64 | copy, or null. */
        val strategy: String? = null
    )

    /** How proot is launched on this device. */
    data class ProotConfig(val mode: String, val binaryPath: String, val libDir: String)

    @Volatile
    var lastResult: ProotInstallResult? = null
        private set

    private val prefs
        get() = context.getSharedPreferences("rakib_linux_prefs", Context.MODE_PRIVATE)

    /** The config that passed `proot --version`, in memory (loaded from
     *  prefs at construction). Null = not proven working yet. */
    @Volatile
    private var activeConfig: ProotConfig? = loadSavedConfig()

    /**
     * Stage the SONAME libs (libtalloc.so.2, libandroid-shmem.so) from
     * assets into filesDir/bin so the dynamic linker can find them.
     * AGP does not package a jniLibs file named libtalloc.so.2 (only
     * *.so), so the native/linker64 strategies would otherwise fail
     * with "library not found" even though the binary executes.
     * Returns the dir, or null when the assets are missing. Libs only
     * need read permission — no exec bit, no noexec problem.
     */
    private fun prepareLibStageDir(): File? {
        return try {
            val dir = File(context.filesDir, BIN_DIR_NAME).apply { mkdirs() }
            val stage = File(context.cacheDir, "proot-stage").apply { mkdirs() }
            val talloc = stageAsset("proot/arm64/libtalloc.so.2", File(stage, "libtalloc.so.2"))
            val shmem = stageAsset("proot/arm64/libandroid-shmem.so", File(stage, "libandroid-shmem.so"))
            copyVerified(talloc, File(dir, "libtalloc.so.2"), SHA_TALLOC)
            copyVerified(shmem, File(dir, "libandroid-shmem.so"), SHA_SHMEM)
            dir
        } catch (e: Exception) {
            Log.w(TAG, "prepareLibStageDir failed", e)
            null
        }
    }

    /** filesDir/bin, but only when it actually holds libtalloc.so.2. */
    private fun libStageDirIfReady(): File? {
        val dir = File(context.filesDir, BIN_DIR_NAME)
        val talloc = File(dir, "libtalloc.so.2")
        return if (talloc.exists() && talloc.length() > 0) dir else null
    }

    /** LD_LIBRARY_PATH for a config. Native/linker64 put the staged
     *  SONAME lib dir FIRST, then the native lib dir:
     *  "<binDir>:<nativeLibDir>". Copy mode uses its bin dir alone. */
    fun ldLibraryPath(config: ProotConfig): String {
        return when (config.mode) {
            MODE_NATIVE, MODE_LINKER64 -> {
                val stage = libStageDirIfReady()
                if (stage != null) "${stage.absolutePath}:${config.libDir}" else config.libDir
            }
            else -> config.libDir
        }
    }

    private fun loadSavedConfig(): ProotConfig? {
        val mode = prefs.getString("proot_exec_mode", null) ?: return null
        val path = prefs.getString("proot_exec_path", null) ?: return null
        val libDir = prefs.getString("proot_lib_dir", null) ?: return null
        if (!File(path).exists()) return null
        return ProotConfig(mode, path, libDir)
    }

    private fun saveConfig(config: ProotConfig) {
        activeConfig = config
        try {
            prefs.edit()
                .putString("proot_exec_mode", config.mode)
                .putString("proot_exec_path", config.binaryPath)
                .putString("proot_lib_dir", config.libDir)
                .putString("proot_bin_dir", config.libDir)
                .putLong("proot_last_check_at", System.currentTimeMillis())
                .apply()
        } catch (_: Exception) { }
    }

    /** Forget the saved exec config (used by "Fix setup"). */
    fun clearSavedConfig() {
        activeConfig = null
        try {
            prefs.edit()
                .remove("proot_exec_mode")
                .remove("proot_exec_path")
                .remove("proot_lib_dir")
                .remove("proot_bin_dir")
                .apply()
        } catch (_: Exception) { }
    }

    /** Strategy that currently works on this device, if proven. */
    fun activeStrategy(): String? = activeConfig?.mode

    /** The bin/lib dir holding the working proot + libs (native lib dir
     *  for native/linker64, files/bin etc. for copy mode). */
    val binDir: File
        get() = File(activeConfig?.libDir ?: File(context.filesDir, BIN_DIR_NAME).absolutePath)

    /** The proot binary itself (not the launcher — see [launchArgv0]). */
    val prootFile: File get() = File(activeConfig?.binaryPath ?: File(binDir, "proot").absolutePath)

    /** argv[0] for spawning proot: /system/bin/linker64 in linker64 mode,
     *  the proot binary itself in every other mode. */
    fun launchArgv0(): String =
        if (activeConfig?.mode == MODE_LINKER64) LINKER64 else prootFile.absolutePath

    /** Prefix placed before the proot binary path in every argv. */
    private fun launchPrefix(config: ProotConfig): List<String> =
        if (config.mode == MODE_LINKER64) listOf(LINKER64) else emptyList()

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
    // Install (v1.2)
    // ------------------------------------------------------------------

    /** Backwards-compatible boolean wrapper. Prefer [ensureProotInstalledDetailed]. */
    fun ensureProotInstalled(): Boolean = ensureProotInstalledDetailed().success

    /** Prove proot runs on this device, trying native-direct, linker64,
     *  copied binary, then the Termux download — in that order. Blocking:
     *  call off the main thread (it downloads and runs processes). */
    fun ensureProotInstalledDetailed(): ProotInstallResult {
        val attempts = mutableListOf<ProotAttempt>()

        // Fast path: the strategy that already passed the test-run.
        loadSavedConfig()?.let { cfg ->
            val test = testConfig(cfg)
            if (test.exitCode == 0) {
                activeConfig = cfg
                val ok = ProotInstallResult(
                    true, cfg.libDir, cfg.binaryPath, test.output,
                    listOf(ProotAttempt("saved-${cfg.mode}", true, "Previously verified ${cfg.binaryPath} — proot --version exit=0: ${test.output.trim().take(120)}")),
                    null, cfg.mode
                )
                lastResult = ok
                return ok
            }
            attempts += ProotAttempt("saved-${cfg.mode}", false, "Saved ${cfg.mode} config failed re-test: ${test.error ?: test.output}")
            clearSavedConfig()
        }

        // Stage the SONAME libs first: without libtalloc.so.2 on
        // LD_LIBRARY_PATH the native/linker64 test-runs fail with
        // "library not found" even when the binary itself executes.
        val stagedLibDir = prepareLibStageDir()
        if (stagedLibDir == null) {
            attempts += ProotAttempt(
                "lib-stage", false,
                "Could not stage libtalloc.so.2 from assets into ${File(context.filesDir, BIN_DIR_NAME).absolutePath} — " +
                    "native/linker64 runs will likely fail to load the library. Copy/Termux paths may still work."
            )
        }

        val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
        val nativeProot = File(nativeLibDir, "libproot.so")
        val nativeTalloc2 = File(nativeLibDir, "libtalloc.so.2")

        // (a) Native direct — exec the extracted .so straight from
        // /data/app/<pkg>/lib/arm64 (exec-approved, correct SELinux
        // context). Needs libtalloc.so.2 under its SONAME in the same dir.
        if (nativeProot.exists()) {
            if (!nativeTalloc2.exists()) {
                // Expected: AGP does not package libtalloc.so.2 from
                // jniLibs. The staged filesDir/bin copy (LD_LIBRARY_PATH
                // first entry) covers it — this is informational only.
                attempts += ProotAttempt(
                    "native-direct-note", true,
                    "libtalloc.so.2 is NOT in ${nativeLibDir.absolutePath} (AGP drops non-.so jniLibs files) — " +
                        "using staged copy from filesDir/bin on LD_LIBRARY_PATH: staged=${libStageDirIfReady() != null}."
                )
            }
            val cfg = ProotConfig(MODE_NATIVE, nativeProot.absolutePath, nativeLibDir.absolutePath)
            val test = testConfig(cfg)
            if (test.exitCode == 0) {
                saveConfig(cfg)
                val ok = ProotInstallResult(
                    true, cfg.libDir, cfg.binaryPath, test.output, attempts +
                        ProotAttempt("native-direct", true, "proot --version exit=0: ${test.output.trim().take(120)}"),
                    null, MODE_NATIVE
                )
                lastResult = ok
                return ok
            }
            attempts += ProotAttempt("native-direct", false, "Direct exec failed: ${test.error ?: "exit=${test.exitCode}"} out=${test.output.take(200)}")
        } else {
            attempts += ProotAttempt(
                "native-direct", false,
                "Native lib missing: ${nativeProot.absolutePath} — the installer did not extract .so files " +
                    "(extractNativeLibs is off in this build, or the installer skipped extraction)."
            )
        }

        // (b) linker64 — run the dynamic linker directly on the native
        // lib. Needs only *read* access to the binary, so it works even
        // where execve on the file itself is denied.
        val linker = File(LINKER64)
        if (nativeProot.exists() && linker.exists()) {
            val cfg = ProotConfig(MODE_LINKER64, nativeProot.absolutePath, nativeLibDir.absolutePath)
            val test = testConfig(cfg)
            if (test.exitCode == 0) {
                saveConfig(cfg)
                val ok = ProotInstallResult(
                    true, cfg.libDir, cfg.binaryPath, test.output, attempts +
                        ProotAttempt("linker64", true, "linker64 proot --version exit=0: ${test.output.trim().take(120)}"),
                    null, MODE_LINKER64
                )
                lastResult = ok
                return ok
            }
            attempts += ProotAttempt("linker64", false, "linker64 run failed: ${test.error ?: "exit=${test.exitCode}"} out=${test.output.take(200)}")
        } else if (!linker.exists()) {
            attempts += ProotAttempt("linker64", false, "No system linker at $LINKER64 on this device.")
        }

        // (c) Copy — assets, then native libs, staged into files/bin,
        // cache/bin, code_cache/bin. Works now that the app targets SDK
        // 28 (Android 10+ only blocks app-data exec for targetSdk 29+).
        for (source in listOf("assets", "native-libs")) {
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
                    val cfg = ProotConfig(MODE_COPY, File(dir, "proot").absolutePath, dir.absolutePath)
                    val test = testConfig(cfg)
                    if (test.exitCode == 0) {
                        detail.append("proot --version exit=0: ${test.output.trim().take(120)}")
                        attempts += ProotAttempt(source, true, detail.toString())
                        saveConfig(cfg)
                        val ok = ProotInstallResult(
                            true, dir.absolutePath, File(dir, "proot").absolutePath,
                            test.output, attempts.toList(), null, MODE_COPY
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

        // (d) Termux download fallback (fixed .deb extraction).
        try {
            val staged = stageSource("termux-download")
            for (dir in candidateDirs()) {
                try {
                    dir.mkdirs()
                    for ((name, stagedFile) in staged) {
                        copyVerified(stagedFile, File(dir, name), null)
                    }
                    makeExecutable(dir)
                    val cfg = ProotConfig(MODE_COPY, File(dir, "proot").absolutePath, dir.absolutePath)
                    val test = testConfig(cfg)
                    if (test.exitCode == 0) {
                        attempts += ProotAttempt("termux-download", true, "Downloaded .debs extracted and proot --version exit=0 in ${dir.absolutePath}")
                        saveConfig(cfg)
                        val ok = ProotInstallResult(
                            true, dir.absolutePath, File(dir, "proot").absolutePath,
                            test.output, attempts.toList(), null, MODE_COPY
                        )
                        lastResult = ok
                        return ok
                    }
                    attempts += ProotAttempt("termux-download", false, "Copied to ${dir.absolutePath} but test-run FAILED exit=${test.exitCode} err=${test.error ?: ""}")
                } catch (e: Exception) {
                    attempts += ProotAttempt("termux-download", false, "Install to ${dir.absolutePath} failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            attempts += ProotAttempt("termux-download", false, "Staging failed: ${e.message}")
        }

        val error = buildString {
            append("proot could not be prepared on this device. ")
            append("On this phone Android blocks running binaries from app storage (error=13, Permission denied) — ")
            append("the app tried the extracted native library first, then the system linker, then a copied binary, ")
            append("then a Termux download. See Diagnostics for each attempt, then tap Retry. ")
            append("Tried: ${attempts.joinToString(" | ") { "${it.source}: ${it.detail.take(160)}" }}")
        }
        saveLastError(error)
        val failed = ProotInstallResult(false, null, null, null, attempts.toList(), error, null)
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
                // The native dir may hold libtalloc.so (wrong name for the
                // linker) — stage it under its SONAME libtalloc.so.2.
                val tallocSrc = File(nativeLibDir, "libtalloc.so.2").takeIf { it.exists() }
                    ?: File(nativeLibDir, "libtalloc.so")
                val talloc = stageFile(tallocSrc, File(stage, "libtalloc.so.2"))
                val shmem = stageFile(File(nativeLibDir, "libandroid-shmem.so"), File(stage, "libandroid-shmem.so"))
                mapOf("proot" to proot, "libtalloc.so.2" to talloc, "libandroid-shmem.so" to shmem)
            }
            "termux-download" -> {
                val dl = File(context.cacheDir, "proot-dl").apply { mkdirs() }
                val prootDeb = downloadVerified(DEB_PROOT_URL, File(dl, "proot.deb"), DEB_PROOT_SHA)
                val tallocDeb = downloadVerified(DEB_TALLOC_URL, File(dl, "libtalloc.deb"), DEB_TALLOC_SHA)
                val shmemDeb = downloadVerified(DEB_SHMEM_URL, File(dl, "libandroid-shmem.deb"), DEB_SHMEM_SHA)
                // NOTE: Termux .debs carry the full Termux prefix in the
                // tar (data/data/com.termux/files/usr/...) — the plain
                // usr/bin/... paths gave 0/3 files in v1.1/v1.2-test.
                // libtalloc.so.2 is a symlink to libtalloc.so.2.5.0;
                // DebExtractor resolves it to the real file's bytes.
                val termuxPrefix = "data/data/com.termux/files/"
                val out = mutableMapOf<String, File>()
                out.putAll(DebExtractor.extractDeb(prootDeb, stage, mapOf("${termuxPrefix}usr/bin/proot" to "proot")))
                out.putAll(DebExtractor.extractDeb(tallocDeb, stage, mapOf("${termuxPrefix}usr/lib/libtalloc.so.2" to "libtalloc.so.2")))
                out.putAll(DebExtractor.extractDeb(shmemDeb, stage, mapOf("${termuxPrefix}usr/lib/libandroid-shmem.so" to "libandroid-shmem.so")))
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
            setRequestProperty("User-Agent", "RakibLinux/1.2")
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

    /** Run `proot --version` for a given launch config, capturing merged
     *  output. Retries with PROOT_NO_SECCOMP=1 when the first run fails.
     *  Success is exit code 0 — the binary executed. */
    fun testConfig(config: ProotConfig): ProotTest {
        val first = runVersion(config, withNoSeccomp = false)
        if (first.exitCode == 0) return first
        return runVersion(config, withNoSeccomp = true)
    }

    /** Backwards-compatible: test the copied binary in [dir]. */
    fun testProot(dir: File): ProotTest =
        testConfig(ProotConfig(MODE_COPY, File(dir, "proot").absolutePath, dir.absolutePath))

    private fun runVersion(config: ProotConfig, withNoSeccomp: Boolean): ProotTest {
        return try {
            val argv = launchPrefix(config) + config.binaryPath + "--version"
            val pb = ProcessBuilder(argv)
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["LD_LIBRARY_PATH"] = ldLibraryPath(config)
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

    private fun saveLastError(error: String) {
        try {
            prefs.edit().putString("proot_last_error", error.take(2000)).apply()
        } catch (_: Exception) { }
    }

    /** Human-readable diagnostics for the Diagnostics screen. No
     *  network, no process execution — just the on-device facts. */
    fun collectDiagnostics(): String {
        val sb = StringBuilder()
        sb.appendLine("Rakib Linux diagnostics — ${java.util.Date()}")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        sb.appendLine("targetSdkVersion: ${context.applicationInfo.targetSdkVersion} (28 = app-data exec allowed, like Termux; 29+ blocks it)")
        sb.appendLine("extractNativeLibs (build): ${BuildConfig.EXTRACT_NATIVE_LIBS}")
        sb.appendLine("Free space (filesDir): ${context.filesDir.freeSpace / 1024 / 1024} MB")
        sb.appendLine("Active proot: mode=${activeConfig?.mode ?: "(none proven yet)"} path=${activeConfig?.binaryPath ?: "-"} libDir=${activeConfig?.libDir ?: "-"} launchArgv0=${if (activeConfig == null) "-" else launchArgv0()}")
        sb.appendLine("System linker: $LINKER64 exists=${File(LINKER64).exists()}")
        sb.appendLine("Chosen bin dir: ${binDir.absolutePath}")
        sb.appendLine()
        sb.appendLine("nativeLibraryDir: ${context.applicationInfo.nativeLibraryDir}")
        listDir(File(context.applicationInfo.nativeLibraryDir), sb)
        sb.appendLine("  libtalloc.so.2 present: ${File(context.applicationInfo.nativeLibraryDir, "libtalloc.so.2").exists()} (AGP does not package this name from jniLibs — see staged lib dir below)")
        val staged = File(context.filesDir, BIN_DIR_NAME)
        sb.appendLine("staged lib dir: ${staged.absolutePath}")
        listDir(staged, sb)
        sb.appendLine("  libtalloc.so.2 staged: ${File(staged, "libtalloc.so.2").exists()} (LD_LIBRARY_PATH first entry for native/linker64)")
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
            sb.appendLine("Last proot check: success=${r.success} strategy=${r.strategy ?: "-"}")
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
    // Running commands
    // ------------------------------------------------------------------

    /** Resolve the config to use for actually running proot. Prefers the
     *  proven config; otherwise best-effort (native lib if present, else
     *  the copied binary). */
    private fun configForRun(): ProotConfig {
        activeConfig?.let { return it }
        val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
        val nativeProot = File(nativeLibDir, "libproot.so")
        if (nativeProot.exists()) return ProotConfig(MODE_NATIVE, nativeProot.absolutePath, nativeLibDir.absolutePath)
        val dir = binDir
        return ProotConfig(MODE_COPY, File(dir, "proot").absolutePath, dir.absolutePath)
    }

    /** Environment for every proot child process. */
    fun prootEnv(extra: Map<String, String> = emptyMap()): Array<String> {
        val cfg = configForRun()
        val env = mutableMapOf(
            "LD_LIBRARY_PATH" to ldLibraryPath(cfg),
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
     * Build the proot argument vector (argv[0] is the launch executable —
     * /system/bin/linker64 in linker64 mode, the proot binary otherwise),
     * mirroring `proot-distro login`:
     *   proot --kill-on-exit --link2symlink --sysvipc
     *         --kernel-release=<host> -0 -r <rootfs> -w /root
     *         -b /dev -b /proc -b /sys -b /sdcard -b /storage
     *         <guest command...>
     */
    fun buildArgs(rootfs: File, guestCommand: List<String>, extraBinds: List<Pair<String, String>> = emptyList()): Array<String> {
        val cfg = configForRun()
        val kernelRelease = try {
            Build.VERSION.RELEASE ?: "5.15.0"
        } catch (_: Exception) { "5.15.0" }
        val args = mutableListOf<String>()
        args += launchPrefix(cfg)
        args += cfg.binaryPath
        args += listOf(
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
