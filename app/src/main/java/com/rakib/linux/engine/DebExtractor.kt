package com.rakib.linux.engine

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Extracts files from Debian .deb packages.
 *
 * A .deb is an `ar` archive with (usually) three members:
 *   debian-binary, control.tar.xz, data.tar.xz
 *
 * The v1.1 code used commons-compress ArArchiveInputStream with a nested
 * XZ stream and produced 0/3 files on the user's phone. Inspecting the
 * real .debs (2026-11-28) showed the actual causes were NOT the stream
 * nesting but the wanted paths: Termux .debs store files under the full
 * prefix `data/data/com.termux/files/usr/...` (not `usr/...`), and
 * `libtalloc.so.2` is a symlink to `libtalloc.so.2.5.0`. v1.2 still
 * parses the `ar` container by hand (60-byte member headers, slice out
 * the data.tar.* member's bytes, decompress, walk the tar — no nested
 * streams, no boundary guessing) AND uses the correct prefixed paths
 * with symlink resolution. The unit test proves it against the real
 * Termux .debs.
 */
object DebExtractor {

    /** Extract wanted files from a .deb.
     *  [wanted] maps the path inside the tar (leading "./" ignored) to
     *  the output file name. Returns the files actually written.
     *
     *  Two Termux facts the v1.1 paths got wrong (found by inspecting
     *  the real .debs, 2026-11-28):
     *  1. Paths carry the full Termux prefix, e.g.
     *     `data/data/com.termux/files/usr/bin/proot` — NOT `usr/bin/proot`.
     *  2. `libtalloc.so.2` is a SYMLINK to `libtalloc.so.2.5.0`, so
     *     copying the entry itself yields 0 bytes. Symlinks are resolved
     *     to the target file's content. */
    fun extractDeb(deb: File, outDir: File, wanted: Map<String, String>): Map<String, File> {
        val dataTar = extractDataTarBytes(deb)
            ?: throw IllegalStateException("No data.tar.* member found in ${deb.name} — not a valid .deb?")
        val normalized = wanted.mapKeys { normalizePath(it.key) }
        outDir.mkdirs()

        // Read the (small) data tar fully: regular files by path, plus
        // symlink targets. .deb data tars are < 1 MB, so buffering is fine.
        val files = mutableMapOf<String, ByteArray>()
        val links = mutableMapOf<String, String>()
        openDataTar(dataTar).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val clean = normalizePath(entry.name)
                if (!entry.isDirectory) {
                    if (entry.isSymbolicLink) {
                        links[clean] = entry.linkName
                    } else {
                        val bytes = tar.readBytes()
                        files[clean] = bytes
                    }
                }
                entry = tar.nextEntry
            }
        }

        val found = mutableMapOf<String, File>()
        for ((wantedPath, outName) in normalized) {
            val bytes = resolveBytes(wantedPath, files, links)
                ?: continue
            val outFile = File(outDir, outName)
            FileOutputStream(outFile).use { it.write(bytes) }
            found[outName] = outFile
        }
        return found
    }

    /** Resolve a tar path to bytes, following symlinks (relative links
     *  resolve against the entry's directory). Returns null if missing. */
    private fun resolveBytes(
        path: String,
        files: Map<String, ByteArray>,
        links: Map<String, String>,
        seen: Set<String> = emptySet()
    ): ByteArray? {
        if (path in seen) return null // symlink loop — refuse
        files[path]?.let { return it }
        val link = links[path] ?: return null
        val target = if (link.startsWith("/")) {
            normalizePath(link)
        } else {
            val dir = path.substringBeforeLast("/", "")
            normalizePath(if (dir.isEmpty()) link else "$dir/$link")
        }
        return resolveBytes(target, files, links, seen + path)
    }

    /** Return the raw bytes of the data.tar.* member, or null. Exposed
     *  for tests. */
    fun extractDataTarBytes(deb: File): ByteArray? {
        val bytes = deb.readBytes()
        if (bytes.size < 8 || String(bytes, 0, 8, Charsets.US_ASCII) != "!<arch>\n") {
            throw IllegalStateException("${deb.name} is not an ar archive (bad magic)")
        }
        var offset = 8
        while (offset + 60 <= bytes.size) {
            val header = bytes.copyOfRange(offset, offset + 60)
            // ar header layout: name[16] date[12] uid[6] gid[6] mode[8]
            // size[10] magic[2] ("`\n").
            val magic = String(header, 58, 2, Charsets.US_ASCII)
            if (magic != "`\n") throw IllegalStateException("Bad ar member header at offset $offset in ${deb.name}")
            val rawName = String(header, 0, 16, Charsets.US_ASCII).trim()
            val name = rawName.trimEnd('/').trim()
            val size = String(header, 48, 10, Charsets.US_ASCII).trim().toLongOrNull()
                ?: throw IllegalStateException("Bad ar member size at offset $offset in ${deb.name}")
            val dataStart = offset + 60
            val dataEnd = (dataStart + size).coerceAtMost(bytes.size.toLong()).toInt()
            if (name.startsWith("data.tar")) {
                return bytes.copyOfRange(dataStart, dataEnd)
            }
            // Members are padded to an even offset.
            offset = (dataEnd + if (size % 2L == 1L) 1 else 0).toInt()
        }
        return null
    }

    /** Open a data.tar.* byte array as a tar stream, by suffix. */
    private fun openDataTar(dataTar: ByteArray): TarArchiveInputStream {
        // The suffix is not in the byte array, so sniff the magic:
        // XZ = FD 37 7A 58 5A 00, gzip = 1F 8B, otherwise plain tar.
        val input: InputStream = ByteArrayInputStream(dataTar)
        return when {
            dataTar.size >= 6 && dataTar[0] == 0xFD.toByte() && dataTar[1] == 0x37.toByte() &&
                dataTar[2] == 0x7A.toByte() && dataTar[3] == 0x58.toByte() &&
                dataTar[4] == 0x5A.toByte() && dataTar[5] == 0x00.toByte() ->
                TarArchiveInputStream(XZCompressorInputStream(input))
            dataTar.size >= 2 && dataTar[0] == 0x1F.toByte() && dataTar[1] == 0x8B.toByte() ->
                TarArchiveInputStream(GzipCompressorInputStream(input))
            else -> TarArchiveInputStream(input)
        }
    }

    private fun normalizePath(path: String): String {
        var p = path.trim()
        while (p.startsWith("./")) p = p.removePrefix("./")
        while (p.startsWith("/")) p = p.removePrefix("/")
        return p
    }

    /** Build a minimal synthetic .deb in memory (for unit tests): an ar
     *  archive holding debian-binary + data.tar.xz with the given files. */
    fun buildSyntheticDeb(files: Map<String, ByteArray>): ByteArray {
        val tarOut = ByteArrayOutputStream()
        org.apache.commons.compress.compressors.xz.XZCompressorOutputStream(tarOut).use { xz ->
            org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(xz).use { tar ->
                tar.setLongFileMode(org.apache.commons.compress.archivers.tar.TarArchiveOutputStream.LONGFILE_GNU)
                for ((path, content) in files) {
                    val entry = org.apache.commons.compress.archivers.tar.TarArchiveEntry("./$path")
                    entry.size = content.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(content)
                    tar.closeArchiveEntry()
                }
            }
        }
        val dataTar = tarOut.toByteArray()
        val ar = ByteArrayOutputStream()
        ar.write("!<arch>\n".toByteArray(Charsets.US_ASCII))
        writeArMember(ar, "debian-binary", "2.0\n".toByteArray(Charsets.US_ASCII))
        writeArMember(ar, "data.tar.xz", dataTar)
        return ar.toByteArray()
    }

    private fun writeArMember(out: ByteArrayOutputStream, name: String, data: ByteArray) {
        // 60-byte header: name[16] date[12] uid[6] gid[6] mode[8]
        // size[10] "`\n".
        val header = String.format(
            "%-16s%-12s%-6s%-6s%-8s%-10s`\n",
            "$name/", "0", "0", "0", "100644", data.size.toString()
        ).toByteArray(Charsets.US_ASCII)
        require(header.size == 60) { "ar header must be 60 bytes, got ${header.size}" }
        out.write(header)
        out.write(data)
        if (data.size % 2 == 1) out.write(0x0A) // pad to even offset
    }
}
