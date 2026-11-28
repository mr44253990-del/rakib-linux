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
 *  Installed with apt inside Linux after the rootfs is ready.
 *
 *  Every entry carries a real apt package name for Ubuntu 24.04 /
 *  Debian 12 (arm64). [fallbackPackage] is tried when the first package
 *  is unavailable on the chosen distro, so a wrong name never fails the
 *  whole install. [estSizeMb] is a rough download+install estimate used
 *  for the "selected apps ~X MB" counter in onboarding. CLI-only tools
 *  set [terminal] so they open in the Terminal tab instead of the GUI.
 */
data class CatalogApp(
    val id: String,
    val name: String,
    val packageName: String, // apt package (Ubuntu/Debian)
    val fallbackPackage: String? = null,
    val category: String,
    val description: String,
    /** Material icon name used by the UI layer (no binary icon assets). */
    val iconKey: String,
    val accentColor: Long,
    val estSizeMb: Int = 20,
    val terminal: Boolean = false
)

object AppCatalog {
    val apps: List<CatalogApp> = listOf(
        // --- Browsers ---
        CatalogApp("firefox", "Firefox", "firefox", null, "Browser",
            "Full desktop web browser", "web", 0xFFFF7139, 90),
        CatalogApp("chromium", "Chromium", "chromium-browser", "chromium", "Browser",
            "Open-source Chromium browser", "public", 0xFF4285F4, 110),
        CatalogApp("thunderbird", "Thunderbird", "thunderbird", null, "Browser",
            "Email, calendar & contacts", "mail", 0xFF0A84FF, 70),
        // --- Graphics ---
        CatalogApp("gimp", "GIMP", "gimp", null, "Graphics",
            "Image editor — Photoshop-class, free", "brush", 0xFF8B5CF6, 120),
        CatalogApp("inkscape", "Inkscape", "inkscape", null, "Graphics",
            "Vector graphics editor (SVG)", "draw", 0xFF06B6D4, 80),
        CatalogApp("krita", "Krita", "krita", null, "Graphics",
            "Digital painting & illustration", "brush", 0xFFFF6B9D, 110),
        CatalogApp("blender", "Blender", "blender", null, "Graphics",
            "3D modelling, animation & rendering", "cube", 0xFFEA7600, 180),
        CatalogApp("darktable", "Darktable", "darktable", null, "Graphics",
            "RAW photo editor & darkroom", "photo", 0xFF64748B, 70),
        CatalogApp("shotwell", "Shotwell", "shotwell", null, "Graphics",
            "Photo manager & organiser", "photos", 0xFF38BDF8, 15),
        CatalogApp("eog", "Eye of GNOME", "eog", null, "Graphics",
            "Fast image viewer", "image", 0xFF22D3EE, 8),
        // --- Audio & Video ---
        CatalogApp("vlc", "VLC", "vlc", null, "Audio & Video",
            "Plays almost any video/audio file", "movie", 0xFFF97316, 40),
        CatalogApp("audacity", "Audacity", "audacity", null, "Audio & Video",
            "Audio recorder & editor", "audio", 0xFF22C55E, 50),
        CatalogApp("obs", "OBS Studio", "obs-studio", null, "Audio & Video",
            "Screen recording & live streaming", "video", 0xFF4752C4, 90),
        CatalogApp("kdenlive", "Kdenlive", "kdenlive", null, "Audio & Video",
            "Video editor — multi-track, effects", "videoedit", 0xFF0EA5E9, 120),
        // --- Office & Documents ---
        CatalogApp("libreoffice", "LibreOffice", "libreoffice", null, "Office",
            "Writer, Calc, Impress — full office suite", "doc", 0xFF3B82F6, 250),
        CatalogApp("evince", "Evince", "evince", null, "Office",
            "PDF & document viewer", "pdf", 0xFFEF4444, 12),
        CatalogApp("gedit", "Gedit", "gedit", null, "Office",
            "Simple text editor", "text", 0xFF94A3B8, 10),
        // --- Internet ---
        CatalogApp("filezilla", "FileZilla", "filezilla", null, "Internet",
            "FTP / SFTP file transfer", "ftp", 0xFFDC2626, 20),
        CatalogApp("qbittorrent", "qBittorrent", "qbittorrent", null, "Internet",
            "Torrent downloader", "torrent", 0xFF3B82F6, 30),
        // --- Development ---
        CatalogApp("vscode", "VS Code", "code", null, "Development",
            "Code editor (adds Microsoft repo on Ubuntu if needed; installer falls back gracefully)",
            "code", 0xFF007ACC, 90),
        CatalogApp("python3", "Python 3", "python3", null, "Development",
            "Python interpreter & pip", "code", 0xFF3776AB, 30, terminal = true),
        CatalogApp("nodejs", "Node.js", "nodejs", null, "Development",
            "JavaScript runtime & npm", "code", 0xFF339933, 35, terminal = true),
        CatalogApp("git", "Git", "git", null, "Development",
            "Version control", "code", 0xFFF05033, 15, terminal = true),
        CatalogApp("neovim", "Neovim", "neovim", "vim", "Development",
            "Modern terminal text editor", "terminal", 0xFF57A143, 12, terminal = true),
        CatalogApp("geany", "Geany", "geany", null, "Development",
            "Lightweight code editor (GUI)", "code", 0xFFF59E0B, 15),
        // --- Utilities & System ---
        CatalogApp("htop", "htop", "htop", null, "Utilities",
            "Interactive process viewer", "terminal", 0xFF10B981, 2, terminal = true),
        CatalogApp("gnome-calculator", "Calculator", "gnome-calculator", null, "Utilities",
            "Desktop calculator", "calc", 0xFF8B5CF6, 8)
    )

    val categories: List<String>
        get() = apps.map { it.category }.distinct()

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
