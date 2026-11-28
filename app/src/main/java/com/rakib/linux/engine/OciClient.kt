package com.rakib.linux.engine

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Minimal OCI (Docker Registry v2) client — just enough to pull the
 * official `debian:12` arm64 image from Docker Hub and apply its layers
 * onto a rootfs directory.
 *
 * Flow: manifest-list (or single manifest) -> arm64 manifest -> layer
 * blobs (tar or tar+gzip, SHA-256 verified per layer) -> apply in order
 * with whiteout handling (see RootfsExtractor).
 *
 * Debian publishes no ubuntu-base-style direct tarball, so this is the
 * official route (docker.debian.net / hub.docker.com/_/debian).
 * Anonymous pulls are rate-limited by Docker Hub; on a 429 the caller
 * should surface "try again later".
 */
object OciClient {
    private const val TAG = "OciClient"
    private const val REGISTRY = "https://registry-1.docker.io"
    private const val AUTH_URL = "https://auth.docker.io/token"

    data class Layer(val digest: String, val size: Long, val mediaType: String)

    private fun httpGet(url: String, token: String?, accept: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("Accept", accept)
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        conn.instanceFollowRedirects = true
        return conn
    }

    private fun fetchToken(image: String): String {
        val scope = "repository:library/$image:pull"
        val url = "$AUTH_URL?service=registry.docker.io&scope=$scope"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 30_000
        conn.readTimeout = 30_000
        val code = conn.responseCode
        if (code != 200) throw IllegalStateException("Docker Hub auth failed: HTTP $code")
        val body = conn.inputStream.bufferedReader().readText()
        return JSONObject(body).getString("token")
    }

    private fun readAll(conn: HttpURLConnection): String {
        val code = conn.responseCode
        if (code == 401) throw IllegalStateException("Docker Hub auth required (HTTP 401)")
        if (code == 429) throw IllegalStateException("Docker Hub rate limit (HTTP 429) — try again later")
        if (code !in 200..299) throw IllegalStateException("Registry HTTP $code")
        return conn.inputStream.bufferedReader().readText()
    }

    /** Resolve the arm64 manifest digest for [image]:[tag]. */
    suspend fun resolveArm64Manifest(image: String, tag: String): String = withContext(Dispatchers.IO) {
        val token = fetchToken(image)
        val acceptList =
            "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json"
        val conn = httpGet("$REGISTRY/v2/library/$image/manifests/$tag", token, acceptList)
        val contentType = conn.getHeaderField("Content-Type") ?: ""
        val body = readAll(conn)
        if (contentType.contains("manifest.list") || contentType.contains("index")) {
            val index = JSONObject(body)
            val manifests = index.getJSONArray("manifests")
            for (i in 0 until manifests.length()) {
                val m = manifests.getJSONObject(i)
                val platform = m.optJSONObject("platform")
                if (platform != null &&
                    platform.optString("architecture") == "arm64" &&
                    (platform.optString("os") == "linux")
                ) {
                    return@withContext m.getString("digest")
                }
            }
            throw IllegalStateException("No arm64 manifest found for $image:$tag")
        }
        // Single-arch manifest: the tag itself resolves.
        conn.getHeaderField("Docker-Content-Digest") ?: tag
    }

    /** Fetch the layer list of a manifest digest. */
    suspend fun fetchLayers(image: String, manifestDigest: String): List<Layer> = withContext(Dispatchers.IO) {
        val token = fetchToken(image)
        val accept = "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"
        val conn = httpGet("$REGISTRY/v2/library/$image/manifests/$manifestDigest", token, accept)
        val body = readAll(conn)
        val manifest = JSONObject(body)
        val layers = manifest.getJSONArray("layers")
        val out = mutableListOf<Layer>()
        for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i)
            out += Layer(
                digest = l.getString("digest"),
                size = l.getLong("size"),
                mediaType = l.getString("mediaType")
            )
        }
        out
    }

    /** Download one layer blob to [dest], verifying its SHA-256 digest. */
    suspend fun downloadLayer(
        image: String,
        layer: Layer,
        dest: File,
        onProgress: ((Long, Long) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        val token = fetchToken(image)
        val conn = httpGet("$REGISTRY/v2/library/$image/blobs/${layer.digest}", token, "application/octet-stream")
        val code = conn.responseCode
        if (code == 429) throw IllegalStateException("Docker Hub rate limit (HTTP 429) — try again later")
        if (code !in 200..299) throw IllegalStateException("Layer download HTTP $code")
        val expected = layer.digest.removePrefix("sha256:")
        val digest = MessageDigest.getInstance("SHA-256")
        dest.parentFile?.mkdirs()
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output ->
                val buf = ByteArray(1024 * 256)
                var n: Int
                var done = 0L
                while (input.read(buf).also { n = it } > 0) {
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                    done += n
                    onProgress?.invoke(done, layer.size)
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            dest.delete()
            throw IllegalStateException("Layer SHA-256 mismatch for ${layer.digest}")
        }
    }

    /** Apply a downloaded layer file (tar or tar+gzip) onto [rootfs]. */
    suspend fun applyLayer(layerFile: File, mediaType: String, rootfs: File, onProgress: ((Long) -> Unit)? = null) {
        withContext(Dispatchers.IO) {
            FileInputStream(layerFile).use { fis ->
                BufferedInputStream(fis).use { bis ->
                    val tarInput: InputStream = if (mediaType.contains("gzip")) {
                        GzipCompressorInputStream(bis)
                    } else {
                        bis
                    }
                    TarArchiveInputStream(tarInput).use { tar ->
                        RootfsExtractor.extractTarStream(tar, rootfs, onProgress)
                    }
                }
            }
        }
    }
}
