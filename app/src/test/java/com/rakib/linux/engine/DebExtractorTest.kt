package com.rakib.linux.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Unit tests for [DebExtractor] (v1.2).
 *
 * The network test downloads the three real Termux .debs and asserts
 * 3/3 files extract — this is the exact step that gave "0/3 files" on
 * the user's phone in v1.1, so if this test fails in CI the build must
 * fail too. The synthetic test covers the ar parser with no network.
 */
class DebExtractorTest {

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var n = input.read(buf)
            while (n != -1) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun downloadVerified(url: String, dst: File, expectedSha: String): File {
        if (dst.exists() && sha256(dst).equals(expectedSha, ignoreCase = true)) return dst
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "RakibLinux/1.2-test")
        }
        check(conn.responseCode == HttpURLConnection.HTTP_OK) {
            "Download failed: $url -> HTTP ${conn.responseCode}"
        }
        conn.inputStream.use { input -> dst.outputStream().use { output -> input.copyTo(output) } }
        check(sha256(dst).equals(expectedSha, ignoreCase = true)) {
            "SHA-256 mismatch downloading $url"
        }
        return dst
    }

    @Test
    fun syntheticDebExtracts() {
        val debBytes = DebExtractor.buildSyntheticDeb(
            mapOf(
                "usr/bin/proot" to "fake-proot-binary".toByteArray(Charsets.UTF_8),
                "usr/lib/libtalloc.so.2" to "fake-talloc".toByteArray(Charsets.UTF_8),
                "usr/share/doc/readme.txt" to "ignored".toByteArray(Charsets.UTF_8)
            )
        )
        val tmp = createTempDir("deb-test")
        val deb = File(tmp, "test.deb").apply { writeBytes(debBytes) }
        val outDir = File(tmp, "out").apply { mkdirs() }

        // data.tar.* member must be found and be valid XZ.
        val dataTar = DebExtractor.extractDataTarBytes(deb)
        assertTrue("data.tar.* member missing", dataTar != null && dataTar!!.isNotEmpty())

        val found = DebExtractor.extractDeb(
            deb, outDir,
            mapOf("usr/bin/proot" to "proot", "usr/lib/libtalloc.so.2" to "libtalloc.so.2")
        )
        assertEquals("expected 2 wanted files", 2, found.size)
        assertEquals("fake-proot-binary", File(outDir, "proot").readText())
        assertEquals("fake-talloc", File(outDir, "libtalloc.so.2").readText())
        // The unwatched readme must NOT have been extracted.
        assertTrue("unwanted file leaked", !File(outDir, "readme.txt").exists())
    }

    @Test(timeout = 180_000)
    fun realTermuxDebsExtractThreeOfThree() {
        val tmp = createTempDir("deb-real-test")
        val prootDeb = downloadVerified(
            ProotManager.DEB_PROOT_URL, File(tmp, "proot.deb"), ProotManager.DEB_PROOT_SHA
        )
        val tallocDeb = downloadVerified(
            ProotManager.DEB_TALLOC_URL, File(tmp, "libtalloc.deb"), ProotManager.DEB_TALLOC_SHA
        )
        val shmemDeb = downloadVerified(
            ProotManager.DEB_SHMEM_URL, File(tmp, "libandroid-shmem.deb"), ProotManager.DEB_SHMEM_SHA
        )
        val stage = File(tmp, "stage").apply { mkdirs() }
        // Termux .debs carry the full prefix in the tar — plain
        // usr/bin/... paths give 0/3 (the v1.1 bug, found 2026-11-28).
        val prefix = "data/data/com.termux/files/"
        val out = mutableMapOf<String, File>()
        out.putAll(DebExtractor.extractDeb(prootDeb, stage, mapOf("${prefix}usr/bin/proot" to "proot")))
        out.putAll(DebExtractor.extractDeb(tallocDeb, stage, mapOf("${prefix}usr/lib/libtalloc.so.2" to "libtalloc.so.2")))
        out.putAll(DebExtractor.extractDeb(shmemDeb, stage, mapOf("${prefix}usr/lib/libandroid-shmem.so" to "libandroid-shmem.so")))

        assertEquals("Termux .deb extraction must give 3/3 files (was ${out.size}/3)", 3, out.size)
        val proot = out.getValue("proot")
        assertTrue("proot must be non-empty", proot.length() > 100_000)
        // ELF magic: 0x7F 'E' 'L' 'F'
        val magic = proot.inputStream().use { it.readNBytes(4) }
        assertEquals(0x7F.toByte(), magic[0])
        assertEquals('E'.code.toByte(), magic[1])
        assertEquals('L'.code.toByte(), magic[2])
        assertEquals('F'.code.toByte(), magic[3])
        assertEquals("bundled proot SHA must match", ProotManager.SHA_PROOT, sha256(proot))
        assertEquals("bundled libtalloc SHA must match", ProotManager.SHA_TALLOC, sha256(out.getValue("libtalloc.so.2")))
        assertEquals("bundled libandroid-shmem SHA must match", ProotManager.SHA_SHMEM, sha256(out.getValue("libandroid-shmem.so")))
    }
}
