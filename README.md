# Rakib Linux

**Full Linux on Android — no root needed.**

Rakib Linux runs a real Ubuntu / Debian system on an unrooted Android phone:
a bundled `proot` binary executes an official ARM64 rootfs from app-private
storage, with a real terminal, a full XFCE desktop over TigerVNC, one-tap app
installs, `.deb` import, and background downloads that survive leaving the app.

> **Honest limits (read first):** this is `proot` (ptrace path translation),
> not a VM and not real root. Docker, systemd, Snap/Flatpak, GPU acceleration
> and USB hardware do **not** work. The VNC desktop is software-rendered.
> Android 12+ may kill background proot processes (phantom-process limit);
> the app mitigates this with a foreground service + wake lock, but cannot
> fully prevent it. The integration (bundled proot + embedded VNC viewer +
> terminal in one small APK) has **not yet been tested on a physical device**
> — v1.0.0 is a working build, not a device-verified one.

## v1.2.0 — the real proot cause, fixed (2026-11-28)

v1.1 still failed on the user's real phone (Infinix X6836, Android 13).
The Diagnostics screen proved it — this time with the exact cause:

```
Cannot run program ".../files/bin/proot": error=13, Permission denied
```
in `files/bin`, `cache/bin` **and** `code_cache/bin`, even though the file
existed, had the right size (259832 B) and `executable=true`. And
`nativeLibraryDir` was `(empty)`, and the Termux download gave "0/3 files".

**Three separate bugs, all fixed in v1.2:**

1. **App-data exec is banned for targetSdk 29+.** Android 10+ refuses
   `execve()` of binaries in an app's writable data directory when the
   app targets API 29+ — `chmod +x` does not help. v1.0/v1.1 targeted
   SDK 34, so the copy-to-`files/bin` path could never work on this
   phone. **v1.2 targets SDK 28** (Termux does the same, for exactly
   this reason). Honest trade-off: this APK is **sideload-only** and
   could not be published on Google Play (Play requires targetSdk 34).
2. **nativeLibraryDir was empty.** The APK was built with
   `extractNativeLibs=false` (AGP default), so the `.so` files stayed
   inside the APK. v1.2 sets `android:extractNativeLibs="true"` in the
   manifest **and** `packaging.jniLibs.useLegacyPackaging = true`, and CI
   verifies both in the built APK (aapt2 manifest check + `unzip -l`).
   The primary exec path is now **direct exec of the extracted
   `libproot.so` from `/data/app/<pkg>/lib/arm64`** (exec-approved dir,
   correct SELinux context), with **`/system/bin/linker64` as the
   second path** (running the linker directly needs only *read* access
   to the binary). The strategy that passes `proot --version` is
   remembered in prefs.
3. **libtalloc had the wrong file name.** proot's `DT_NEEDED` asks for
   `libtalloc.so.2` (its SONAME, verified with `readelf -d`), but the
   jniLibs file was named `libtalloc.so` — the linker would never find
   it. And AGP does **not** package a jniLibs file named
   `libtalloc.so.2` at all (only `*.so` lands in `lib/arm64-v8a/` —
   proven by the CI `unzip -l` check failing on it in run
   46102266823). So v1.2 stages `libtalloc.so.2` from assets into
   `filesDir/bin` at runtime and puts that dir **first** on
   `LD_LIBRARY_PATH` for the native/linker64 strategies
   (`<binDir>:<nativeLibDir>`), while the proot binary itself still
   executes from the exec-approved native lib dir.
4. **Termux .deb extraction gave 0/3 files.** Inspecting the real
   .debs showed the actual causes: the wanted paths were wrong —
   Termux stores files under the full prefix
   `data/data/com.termux/files/usr/...` (not `usr/...`) — and
   `libtalloc.so.2` is a **symlink** to `libtalloc.so.2.5.0`, so copying
   that entry yields 0 bytes. v1.2 parses the `ar` container by hand
   (`DebExtractor`: 60-byte member headers, slice out `data.tar.xz`,
   decompress that file, walk the tar), uses the correct prefixed paths,
   and resolves symlinks to the target file's bytes. A **unit test
   proves it**: `DebExtractorTest` downloads the three real Termux .debs
   in CI and asserts 3/3 files extract with matching SHA-256 (plus an
   offline synthetic-.deb test). The test runs in CI before the APK builds.

**Install note: uninstall v1.1 completely first (Uninstall, not just
Clear data)** — v1.1 saved a `files/bin` path in prefs that no longer
applies; a fresh install lets v1.2 pick the native-direct strategy.

## v1.1.0 — proot setup fix (2026-11-28)

v1.0 failed on a real phone at the very first step: **"Setup failed — Could
not prepare the proot engine."** The cause: v1.0 only copied proot from
`nativeLibraryDir`, which is empty when the APK is installed with
`extractNativeLibs=false`, and the failure was silent (generic message,
no cause). v1.1 fixes it:

- **Three proot sources, in order:** (1) `assets/proot/arm64/` bundled in
  the APK (most reliable), (2) `nativeLibraryDir`, (3) SHA-256-verified
  download of the official Termux proot/libtalloc/libandroid-shmem .debs.
- **Every copy verified** (size + SHA-256; corrupt copies deleted and
  retried), executable bit set with `File.setExecutable()` **and** `chmod
  700` (result checked), installed into the first directory where it
  actually runs (`filesDir/bin`, `cacheDir/bin`, `codeCacheDir/bin`).
- **Real test-run:** `proot --version` with a timeout, retried with
  `PROOT_NO_SECCOMP=1`; stdout/stderr/exit code are kept.
- **No more generic errors:** the UI shows the exact step, file and
  exception; a **Diagnostics & Repair** screen lists every attempt, the
  native-lib directory, and the test output, with "Fix setup (reinstall
  proot)" and "Copy diagnostics" buttons. Failures are also written to
  the Room diagnostics table.
- **Auto-setup on app open:** opening the app resumes an interrupted
  setup (proot → download with % / speed / ETA → verify/extract → apt
  update → install apps → Home), with a step checklist and Retry.
- **Catalog: 8 → 27 apps** (Blender, Krita, OBS Studio, Thunderbird,
  FileZilla, Python 3, Node.js, Git, Neovim, htop, qBittorrent, Gedit,
  Evince, Eye of GNOME, Calculator, Kdenlive, Darktable, Shotwell,
  Geany, …) with search, category filters, favorites, per-app fallback
  apt packages and estimated sizes. New: distro switcher, storage
  details per distro, download history, recently used apps, quick
  actions on Home.
- **Not device-tested:** the CI build is green, but on-device proot
  execution / rootfs download / VNC still need a real-phone test — the
  Diagnostics screen exists exactly so the next failure can be diagnosed
  instead of guessed.

## Features

- **Home + side drawer** — installed Linux apps with their real icons,
  tap to open; sessions resume from the persisted rootfs (login state and
  files survive app restarts; running processes do not — the desktop is
  re-started on demand).
- **First-run onboarding** — notification permission, distro picker
  (Ubuntu 24.04 / 22.04 LTS, Debian 12), app catalog with icons
  (Firefox, Chromium, GIMP, Inkscape, VLC, Audacity, LibreOffice, VS Code);
  pick and they install automatically with `apt`.
- **`.deb` import** — pick any ARM64 `.deb` via the Storage Access
  Framework; installed with `apt install ./file.deb` (deps resolved),
  `.desktop` files are parsed and the app appears on Home.
- **Terminal** — real terminal UI using the Termux `terminal-view` /
  `terminal-emulator` libraries (GPLv3), PTY attached to proot.
- **GUI desktop** — TigerVNC + XFCE inside Linux (`vncserver :1`,
  resolution from Settings, default 1280×720), shown with a built-in
  minimal RFB viewer (tap = click, drag = move, two-finger tap =
  right-click, on-screen keyboard). VNC is bound to loopback only with
  `-SecurityTypes None`.
- **Background downloads** — rootfs via the system `DownloadManager`
  (survives app exit, built-in notification); extraction / install via
  WorkManager + a `dataSync` foreground service with progress.
- **Settings** — display / resolution / colour depth, auto-restart on boot,
  wake lock, storage info, backup (whole rootfs as `.tar.gz`) and reset.
- **Small APK** — arm64-v8a only, R8 minify + resource shrinking,
  `resConfigs en`, no bundled rootfs, no heavy native libs.

## Architecture

```
Android app (Kotlin + Jetpack Compose)
  ├─ bundled proot 5.1.107 (Termux build, arm64) + libtalloc + libandroid-shmem
  │    (shipped as native libs, copied to filesDir/bin/ at first run)
  ├─ rootfs download on demand:
  │    • Ubuntu 22.04/24.04 — official Ubuntu Base tarball, cdimage.ubuntu.com
  │      (SHA-256 verified against the directory's SHA256SUMS file)
  │    • Debian 12 — official OCI image debian:12 from Docker Hub (arm64),
  │      layers SHA-256 verified, whiteouts honoured
  ├─ proot --rootfs <filesDir/distros/<id>/rootfs> /bin/bash -l
  ├─ GUI: apt install xfce4 + tigervnc → vncserver :1 → RFB viewer (localhost:5901)
  ├─ persistence: Room (distros / installed_apps / sessions) + SharedPreferences
  └─ downloads: DownloadManager + WorkManager + foreground service (dataSync)
```

Rootfs layout (app-private, no storage permission needed):

```
filesDir/
  bin/proot, libtalloc.so.2, libandroid-shmem.so
  distros/ubuntu-24.04/rootfs/   ← the Linux system (survives restarts)
  debs/                          ← imported .deb files
  icons/                         ← resolved .desktop icons for the launcher
```

## Build

```bash
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # signed when KEYSTORE_PATH + KEYSTORE_PASSWORD +
                            # KEY_ALIAS + KEY_PASSWORD are set, else unsigned
```

GitHub Actions (`.github/workflows/android-apk.yml`) builds both APKs on
every push to `main` (JDK 17 Temurin, Gradle cache) and uploads them as
artifacts. Release signing uses the `ANDROID_KEYSTORE` (base64),
`KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` repository secrets.

Requirements: JDK 17, Android SDK (compileSdk 34, minSdk 24, targetSdk 28 — see v1.2.0 note above).

## What works / what is not yet verified

| Area | Status |
|---|---|
| Gradle build in CI (debug + release APK) | ✅ verified by GitHub Actions |
| proot binary runs Ubuntu/Debian userland | ✅ proven by Termux/UserLAnd/Andronix (same engine) |
| Ubuntu Base tarball URLs + SHA-256 flow | ✅ URLs verified live 2026-11-28 |
| Debian OCI pull | ⚠️ implemented, not device-tested |
| Terminal (Termux libs via JitPack) | ⚠️ compiles; not device-tested |
| VNC viewer (own minimal RFB client) | ⚠️ compiles; not device-tested |
| On-device proot exec from app-private storage | ⚠️ **top prototype risk** — needs a real Android 13/14/15 arm64 device |
| Background survival / phantom-process killing | ⚠️ mitigated, not measured |
| Real-device FPS / install sizes | ❌ not measured |

## Licence

GPL-3.0 (the Termux terminal libraries are GPLv3, so the whole app is
GPLv3). See `LICENSE`.
