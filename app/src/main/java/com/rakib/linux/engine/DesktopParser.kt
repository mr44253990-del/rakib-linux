package com.rakib.linux.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.rakib.linux.data.InstalledAppEntity
import java.io.File

/**
 * Parses freedesktop.org .desktop files inside the guest rootfs and turns
 * them into launcher entries for the Android home screen.
 *
 * Rules (Desktop Entry Specification v1.5):
 * - only Type=Application is launchable; honour NoDisplay/Hidden/TryExec
 * - Exec field codes %f %F %u %U %i %c %k %% are stripped/replaced
 * - Icon: absolute path, or a theme name resolved under
 *   /usr/share/icons/<theme>/<size>/apps/ (fallback: hicolor)
 */
object DesktopParser {
    private const val TAG = "DesktopParser"

    private val SCAN_DIRS = listOf(
        "usr/share/applications",
        "usr/local/share/applications",
        "root/.local/share/applications"
    )

    /** Field codes to remove from Exec (no file/URL argument in v1). */
    private val FIELD_CODE = Regex("%[fFuUick]")
    private val DEPRECATED_CODE = Regex("%[dDnNvVm]")

    data class ParsedDesktop(
        val id: String,
        val name: String,
        val exec: String,
        val iconName: String?,
        val categories: String,
        val terminal: Boolean,
        val desktopFilePath: String
    )

    fun parseDesktopFile(file: File, rootfs: File): ParsedDesktop? {
        return try {
            var inEntry = false
            var type: String? = null
            var name: String? = null
            var exec: String? = null
            var icon: String? = null
            var categories = ""
            var terminal = false
            var noDisplay = false
            var hidden = false
            var tryExec: String? = null
            file.bufferedReader().forEachLine { raw ->
                val line = raw.trim()
                if (line.startsWith("[")) {
                    inEntry = line == "[Desktop Entry]"
                    return@forEachLine
                }
                if (!inEntry || line.isEmpty() || line.startsWith("#")) return@forEachLine
                val eq = line.indexOf('=')
                if (eq < 0) return@forEachLine
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim()
                when (key) {
                    "Type" -> type = value
                    "Name" -> if (name == null) name = value
                    "Exec" -> if (exec == null) exec = value
                    "Icon" -> if (icon == null) icon = value
                    "Categories" -> categories = value
                    "Terminal" -> terminal = value.equals("true", ignoreCase = true)
                    "NoDisplay" -> noDisplay = value.equals("true", ignoreCase = true)
                    "Hidden" -> hidden = value.equals("true", ignoreCase = true)
                    "TryExec" -> tryExec = value
                }
            }
            if (type != "Application") return null
            if (noDisplay || hidden) return null
            if (name.isNullOrBlank() || exec.isNullOrBlank()) return null
            if (tryExec != null) {
                val bin = File(rootfs, tryExec.removePrefix("/"))
                val inPath = listOf("usr/bin", "usr/local/bin", "bin").any { File(rootfs, "$it/$tryExec").exists() }
                if (!bin.exists() && !inPath) return null
            }
            val cleanExec = cleanExec(exec, icon, name, file.absolutePath)
            if (cleanExec.isBlank()) return null
            ParsedDesktop(
                id = file.nameWithoutExtension,
                name = name,
                exec = cleanExec,
                iconName = icon,
                categories = categories,
                terminal = terminal,
                desktopFilePath = file.absolutePath
            )
        } catch (e: Exception) {
            Log.w(TAG, "parse failed: ${file.absolutePath}", e)
            null
        }
    }

    /** Strip freedesktop field codes from Exec. */
    fun cleanExec(exec: String, icon: String?, name: String, desktopPath: String): String {
        var out = exec
        out = out.replace("%i", if (icon != null) "--icon $icon" else "")
        out = out.replace("%c", name)
        out = out.replace("%k", desktopPath)
        out = out.replace("%%", "%")
        out = FIELD_CODE.replace(out, "")
        out = DEPRECATED_CODE.replace(out, "")
        // Collapse whitespace; drop surrounding quotes that some entries add.
        return out.trim().replace(Regex("\\s+"), " ")
    }

    /** Scan the rootfs for .desktop files and resolve icons into [iconsDir].
     *  Returns Room entities ready to upsert. */
    fun scanRootfs(rootfs: File, distroId: String, iconsDir: File): List<InstalledAppEntity> {
        val out = mutableListOf<InstalledAppEntity>()
        iconsDir.mkdirs()
        for (rel in SCAN_DIRS) {
            val dir = File(rootfs, rel)
            if (!dir.isDirectory) continue
            dir.listFiles { f -> f.isFile && f.name.endsWith(".desktop") }?.forEach { file ->
                val parsed = parseDesktopFile(file, rootfs) ?: return@forEach
                val iconPath = resolveIcon(parsed.iconName, rootfs, iconsDir, parsed.id)
                out += InstalledAppEntity(
                    id = "${distroId}:${parsed.id}",
                    name = parsed.name,
                    exec = parsed.exec,
                    iconPath = iconPath,
                    packageName = null,
                    desktopFilePath = parsed.desktopFilePath,
                    distro = distroId,
                    categories = parsed.categories,
                    terminal = parsed.terminal,
                    installedAt = System.currentTimeMillis()
                )
            }
        }
        return out
    }

    /** Resolve a .desktop Icon value to a PNG file under [iconsDir] that the
     *  Android UI can load. Returns null when no icon is found (caller
     *  falls back to a generic icon). */
    fun resolveIcon(iconName: String?, rootfs: File, iconsDir: File, appId: String): String? {
        if (iconName.isNullOrBlank()) return null
        // Absolute path inside the guest.
        if (iconName.startsWith("/")) {
            val src = File(rootfs, iconName.removePrefix("/"))
            return copyIconFile(src, iconsDir, appId)
        }
        // Theme lookup: <theme>/<size>/apps/<name>.png|svg, hicolor fallback.
        val themes = listOf("hicolor", "Adwaita", "gnome", "Humanity", "Yaru")
        val sizes = listOf("512x512", "256x256", "128x128", "64x64", "48x48", "32x32", "scalable")
        for (theme in themes) {
            for (size in sizes) {
                for (ext in listOf("png", "svg")) {
                    val src = File(rootfs, "usr/share/icons/$theme/$size/apps/$iconName.$ext")
                    if (src.exists() && ext == "png") {
                        return copyIconFile(src, iconsDir, appId)
                    }
                }
                // pixmaps fallback
                val pix = File(rootfs, "usr/share/pixmaps/$iconName.png")
                if (pix.exists()) return copyIconFile(pix, iconsDir, appId)
            }
        }
        // /usr/share/pixmaps/<name>.png directly.
        val pix = File(rootfs, "usr/share/pixmaps/$iconName.png")
        if (pix.exists()) return copyIconFile(pix, iconsDir, appId)
        return null
    }

    private fun copyIconFile(src: File, iconsDir: File, appId: String): String? {
        return try {
            if (!src.exists()) return null
            // Downscale huge icons to keep the launcher light.
            val bitmap = BitmapFactory.decodeFile(src.absolutePath) ?: return null
            val scaled = if (bitmap.width > 128 || bitmap.height > 128) {
                Bitmap.createScaledBitmap(bitmap, 128, 128, true)
            } else bitmap
            val out = File(iconsDir, "$appId.png")
            out.outputStream().use { scaled.compress(Bitmap.CompressFormat.PNG, 90, it) }
            if (scaled != bitmap) bitmap.recycle()
            out.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "icon copy failed: ${src.absolutePath}", e)
            null
        }
    }
}
