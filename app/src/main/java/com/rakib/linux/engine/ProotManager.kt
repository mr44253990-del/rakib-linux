package com.rakib.linux.engine

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Owns the bundled proot binary and builds the proot command line.
 *
 * Architecture (proven by Termux + proot-distro, UserLAnd, Andronix):
 *   [bundled proot binary] --rootfs <app-private rootfs dir> /bin/bash -l
 * proot uses ptrace to fake chroot/root — no real root, no VM, no Docker,
 * no systemd. The rootfs is a plain directory; it survives app restarts.
 *
 * The binary is shipped as a native library (app/src/main/jniLibs/
 * arm64-v8a/libproot.so, built from the official Termux proot package,
 * v5.1.107) together with its two Bionic dependencies, libtalloc and
 * libandroid-shmem. At first run they are copied to filesDir/bin/ with
 * the versioned soname libtalloc.so.2 (that is what proot's DT_NEEDED
 * asks for) and executed with LD_LIBRARY_PATH pointing there.
 */
class ProotManager(private val context: Context) {

    companion object {
        private const val TAG = "ProotManager"
        const val BIN_DIR_NAME = "bin"
    }

    val binDir: File get() = File(context.filesDir, BIN_DIR_NAME)
    val prootFile: File get() = File(binDir, "proot")

    val distrosDir: File get() = File(context.filesDir, "distros")
    val downloadsDir: File get() = File(context.getExternalFilesDir(null), "downloads")
    val debsDir: File get() = File(context.filesDir, "debs")
    val iconsDir: File get() = File(context.filesDir, "icons")

    fun rootfsDir(distroId: String): File = File(distrosDir, "$distroId/rootfs")
    fun tarballFile(distroId: String): File = File(downloadsDir, "$distroId-rootfs.tar.gz")

    /** Copy the bundled proot + libs out of nativeLibraryDir and chmod 700.
     *  Returns true when the binary is ready to execute. */
    fun ensureProotInstalled(): Boolean {
        return try {
            binDir.mkdirs()
            val nativeLibDir = File(context.applicationInfo.nativeLibraryDir)
            copyLib(File(nativeLibDir, "libproot.so"), File(binDir, "proot"))
            // libtalloc must be visible under its SONAME "libtalloc.so.2".
            copyLib(File(nativeLibDir, "libtalloc.so"), File(binDir, "libtalloc.so.2"))
            copyLib(File(nativeLibDir, "libandroid-shmem.so"), File(binDir, "libandroid-shmem.so"))
            for (f in binDir.listFiles() ?: emptyArray()) {
                Runtime.getRuntime().exec(arrayOf("chmod", "700", f.absolutePath)).waitFor()
            }
            prootFile.exists() && prootFile.canExecute()
        } catch (e: Exception) {
            Log.e(TAG, "ensureProotInstalled failed", e)
            false
        }
    }

    private fun copyLib(src: File, dst: File) {
        if (!src.exists()) {
            Log.w(TAG, "bundled lib missing: ${src.absolutePath}")
            return
        }
        if (dst.exists() && dst.length() == src.length()) return
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output -> input.copyTo(output) }
        }
    }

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
