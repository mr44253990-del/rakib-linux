package com.rakib.linux.engine

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest

/**
 * Extracts a rootfs tarball (Ubuntu Base .tar.gz, or one OCI layer at a
 * time) into a directory. Preserves symlinks and executable bits, skips
 * device nodes / FIFOs (they cannot be created without root), and honours
 * OCI whiteouts (.wh.<name> deletes a file, .wh..wh..opq clears a dir).
 */
object RootfsExtractor {
    private const val TAG = "RootfsExtractor"

    data class Progress(val filesDone: Long, val bytesDone: Long, val totalBytes: Long)

    /** Extract a .tar.gz (Ubuntu Base) into [dest]. Calls [onProgress]
     *  roughly every 256 files. Returns the number of entries applied. */
    suspend fun extractTarGz(
        tarball: File,
        dest: File,
        onProgress: ((Progress) -> Unit)? = null
    ): Long = withContext(Dispatchers.IO) {
        dest.mkdirs()
        var files = 0L
        var bytes = 0L
        val total = tarball.length()
        FileInputStream(tarball).use { fis ->
            BufferedInputStream(fis).use { bis ->
                GzipCompressorInputStream(bis).use { gz ->
                    TarArchiveInputStream(gz).use { tar ->
                        var entry: TarArchiveEntry? = tar.nextTarEntry
                        while (entry != null && isActive) {
                            applyEntry(tar, entry, dest)
                            files++
                            bytes += entry.size
                            if (files % 256L == 0L) onProgress?.invoke(Progress(files, bytes, total))
                            entry = tar.nextTarEntry
                        }
                    }
                }
            }
        }
        onProgress?.invoke(Progress(files, bytes, total))
        files
    }

    /** Extract one OCI layer stream (already decompressed tar) into [dest]. */
    suspend fun extractTarStream(
        tar: TarArchiveInputStream,
        dest: File,
        onProgress: ((Long) -> Unit)? = null
    ): Long = withContext(Dispatchers.IO) {
        dest.mkdirs()
        var files = 0L
        var entry: TarArchiveEntry? = tar.nextTarEntry
        while (entry != null && isActive) {
            applyEntry(tar, entry, dest)
            files++
            if (files % 256L == 0L) onProgress?.invoke(files)
            entry = tar.nextTarEntry
        }
        files
    }

    private fun applyEntry(tar: TarArchiveInputStream, entry: TarArchiveEntry, dest: File) {
        val name = entry.name
        // OCI whiteouts.
        val baseName = name.substringAfterLast('/')
        val parentRel = name.substringBeforeLast('/', "")
        if (baseName == ".wh..wh..opq") {
            val dir = if (parentRel.isEmpty()) dest else File(dest, parentRel)
            dir.listFiles()?.forEach { deleteRecursively(it) }
            return
        }
        if (baseName.startsWith(".wh.")) {
            val target = File(if (parentRel.isEmpty()) dest else File(dest, parentRel), baseName.removePrefix(".wh."))
            deleteRecursively(target)
            return
        }
        val out = File(dest, name)
        // Safety: never escape the destination (tar slip).
        val canonicalDest = dest.canonicalPath
        if (!out.canonicalPath.startsWith(canonicalDest)) {
            Log.w(TAG, "skipping entry escaping dest: $name")
            return
        }
        when {
            entry.isDirectory -> out.mkdirs()
            entry.isSymbolicLink -> {
                out.parentFile?.mkdirs()
                try {
                    Files.deleteIfExists(out.toPath())
                    Files.createSymbolicLink(out.toPath(), Paths.get(entry.linkName))
                } catch (e: Exception) {
                    Log.w(TAG, "symlink failed: $name -> ${entry.linkName}", e)
                }
            }
            entry.isLink -> {
                // Hard link: materialise as a copy (proot --link2symlink
                // emulates hard links at runtime anyway).
                val target = File(dest, entry.linkName)
                if (target.exists()) {
                    out.parentFile?.mkdirs()
                    FileInputStream(target).use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output) }
                    }
                }
            }
            entry.isFile -> {
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { output -> tar.copyTo(output) }
                val mode = entry.mode
                if (mode and 0b001_001_001 != 0) {
                    out.setExecutable(true, false)
                }
                if (mode and 0b100_100_100 != 0) {
                    out.setReadable(true, false)
                }
                if (mode and 0b010_010_010 != 0) {
                    out.setWritable(true, false)
                }
            }
            else -> {
                // Block/char devices, FIFOs, sockets: cannot be created
                // without root — skip (proot works without them).
                Log.d(TAG, "skipping special file: $name (${entry.javaClass.simpleName})")
            }
        }
    }

    private fun deleteRecursively(f: File) {
        if (f.isDirectory && !Files.isSymbolicLink(f.toPath())) {
            f.listFiles()?.forEach { deleteRecursively(it) }
        }
        f.delete()
    }

    /** SHA-256 of a file, lowercase hex. */
    suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(1024 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } > 0) digest.update(buf, 0, n)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}
