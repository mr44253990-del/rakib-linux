package com.rakib.linux.engine

/** Distro definitions. Ubuntu uses the official Ubuntu Base tarballs from
 *  cdimage.ubuntu.com (verified live 2026-11-28). Debian has no equivalent
 *  direct tarball, so it is pulled as an OCI image from Docker Hub
 *  (debian:12, arm64) — see OciClient. SHA-256 is verified against the
 *  directory's SHA256SUMS file at download time, never hard-coded. */
data class DistroDef(
    val id: String,
    val name: String,
    val version: String,
    val kind: Kind,
    /** Direct tarball URL (Ubuntu only). */
    val tarballUrl: String? = null,
    val sha256SumsUrl: String? = null,
    /** OCI image reference (Debian only). */
    val ociImage: String? = null,
    val description: String,
    val sizeNote: String
) {
    enum class Kind { TARBALL, OCI }
}

object DistroCatalog {
    val distros: List<DistroDef> = listOf(
        DistroDef(
            id = "ubuntu-24.04",
            name = "Ubuntu 24.04 LTS",
            version = "24.04.5",
            kind = DistroDef.Kind.TARBALL,
            tarballUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            sha256SumsUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS",
            description = "Latest Ubuntu LTS — best app compatibility, recommended.",
            sizeNote = "~29 MB download, ~110 MB installed"
        ),
        DistroDef(
            id = "ubuntu-22.04",
            name = "Ubuntu 22.04 LTS",
            version = "22.04.5",
            kind = DistroDef.Kind.TARBALL,
            tarballUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/ubuntu-base-22.04.5-base-arm64.tar.gz",
            sha256SumsUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/22.04/release/SHA256SUMS",
            description = "Older LTS — fallback for older phones / wider .deb compatibility.",
            sizeNote = "~26 MB download, ~100 MB installed"
        ),
        DistroDef(
            id = "debian-12",
            name = "Debian 12 (Bookworm)",
            version = "12",
            kind = DistroDef.Kind.OCI,
            ociImage = "debian:12",
            description = "Stable Debian, pulled as an official OCI image from Docker Hub (arm64).",
            sizeNote = "~40 MB download, ~120 MB installed"
        )
    )

    fun byId(id: String): DistroDef? = distros.firstOrNull { it.id == id }
}

/** One-tap app catalog shown during onboarding and on the Apps screen.
 *  Installed with apt inside Linux after the rootfs is ready. */
data class CatalogApp(
    val id: String,
    val name: String,
    val packageName: String, // apt package (Ubuntu/Debian)
    val category: String,
    val description: String,
    /** Material icon name used by the UI layer (no binary icon assets). */
    val iconKey: String,
    val accentColor: Long
)

object AppCatalog {
    val apps: List<CatalogApp> = listOf(
        CatalogApp("firefox", "Firefox", "firefox", "Browser",
            "Full desktop web browser", "web", 0xFFFF7139),
        CatalogApp("chromium", "Chromium", "chromium-browser", "Browser",
            "Open-source Chromium browser", "public", 0xFF4285F4),
        CatalogApp("gimp", "GIMP", "gimp", "Graphics",
            "Image editor — Photoshop-class, free", "brush", 0xFF8B5CF6),
        CatalogApp("inkscape", "Inkscape", "inkscape", "Graphics",
            "Vector graphics editor (SVG)", "draw", 0xFF06B6D4),
        CatalogApp("vlc", "VLC", "vlc", "Audio & Video",
            "Plays almost any video/audio file", "movie", 0xFFF97316),
        CatalogApp("audacity", "Audacity", "audacity", "Audio & Video",
            "Audio recorder & editor", "audio", 0xFF22C55E),
        CatalogApp("libreoffice", "LibreOffice", "libreoffice", "Office",
            "Writer, Calc, Impress — full office suite", "doc", 0xFF3B82F6),
        CatalogApp("vscode", "VS Code", "code", "Development",
            "Code editor (needs Microsoft repo on Ubuntu; apt package on Debian may differ — installer falls back gracefully)",
            "code", 0xFF007ACC)
    )

    fun byId(id: String): CatalogApp? = apps.firstOrNull { it.id == id }
}

/** Desktop environment packages installed when the GUI is enabled. */
object GuiPackages {
    // Minimal but complete XFCE + TigerVNC. xfce4-goodies is intentionally
    // left out of v1 to keep the download smaller.
    val packages: List<String> = listOf(
        "xfce4", "xfce4-terminal", "dbus-x11",
        "tigervnc-standalone-server", "tigervnc-tools"
    )
}
