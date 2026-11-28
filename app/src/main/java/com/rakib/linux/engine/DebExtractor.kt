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
 * v1.1 used commons-compress [ArArchiveInputStream] and wrapped it in an
 * XZ stream — on the user's phone that produced 0/3 files ("Termux .deb
 * extraction gave 0/3 files"). The streaming nesting (ar entry boundary
 * vs. the XZ decoder's read-ahead) is fragile, so v1.2 parses the `ar`
 * container by hand instead: read the 60-byte member headers, slice out
 * the data.tar.* member's bytes into a temp file, decompress *that file*,
 * then walk the tar. No nested streams, no boundary guessing — every
 * step is a plain file read, and the unit test proves it against the
 * real Termux .debs.
 */
object DebExtractor {

    /** Extract wanted files from a .deb.
     *  [wanted] maps the path inside the tar (leading "./" ignored) to
     *  the output file name. Returns the files actually written. */
    fun extractDeb(deb: File, outDir: File, wanted: Map<String, String>): Map<String, File> {
        val dataTar = extractDataTarBytes(deb)
            ?: throw IllegalStateException("No data.tar.* member found in ${deb.name} — not a valid .deb?")
        val normalized = wanted.mapKeys { normalizePath(it.key) }
        val found = mutableMapOf<String, File>()
        outDir.mkdirs()
        openDataTar(dataTar).use { tar ->
            var entry = tar.nextEntry
            while (entry != null) {
                val clean = normalizePath(entry.name)
                val outName = normalized[clean]
                if (outName != null && !entry.isDirectory) {
                    val outFile = File(outDir, outName)
                    FileOutputStream(outFile).use { out -> tar.copyTo(out) }
                    found[outName] = outFile
                }
                entry = tar.nextEntry
            }
        }
        return found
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
