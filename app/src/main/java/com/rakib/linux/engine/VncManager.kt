package com.rakib.linux.engine

import android.util.Log

/**
 * Controls the TigerVNC server running inside proot.
 *
 * Install (once, via apt): xfce4 xfce4-terminal dbus-x11
 * tigervnc-standalone-server tigervnc-tools
 *
 * Start:  vncserver :1 -geometry 1280x720 -depth 24 -localhost yes
 *         -SecurityTypes None
 *   — bound to loopback only, no password (local lock-screen only; the
 *     viewer is the app itself on localhost:5901).
 * Stop:   vncserver -kill :1
 *
 * Geometry is fixed at server start — changing resolution means
 * killing :1 and restarting with a new -geometry.
 */
class VncManager(private val proot: ProotManager) {
    companion object {
        private const val TAG = "VncManager"
        const val DISPLAY = ":1"
        const val PORT = 5901
    }

    /** Write ~/.config/tigervnc/xstartup (TigerVNC >= 1.12) and the legacy
     *  ~/.vnc/xstartup, then start the server. Returns the command output. */
    suspend fun start(distroId: String, geometry: String, depth: Int = 24): ProotManager.CommandResult {
        val (w, h) = geometry.split("x").let {
            (it.getOrNull(0)?.toIntOrNull() ?: 1280) to (it.getOrNull(1)?.toIntOrNull() ?: 720)
        }
        val script = """
            set -e
            mkdir -p /root/.config/tigervnc /root/.vnc
            printf '#!/bin/sh\nexec dbus-run-session -- startxfce4\n' > /root/.config/tigervnc/xstartup
            printf '#!/bin/sh\nunset SESSION_MANAGER\nunset DBUS_SESSION_BUS_ADDRESS\nexec startxfce4\n' > /root/.vnc/xstartup
            chmod +x /root/.config/tigervnc/xstartup /root/.vnc/xstartup
            (vncserver -kill :1 >/dev/null 2>&1 || true)
            (tigervncserver -kill :1 >/dev/null 2>&1 || true)
            if command -v vncserver >/dev/null 2>&1; then
              vncserver :1 -geometry ${w}x${h} -depth $depth -localhost yes -SecurityTypes None
            else
              tigervncserver :1 -geometry ${w}x${h} -depth $depth -localhost yes -SecurityTypes None
            fi
        """.trimIndent()
        val result = proot.runShellInProot(distroId, script)
        Log.i(TAG, "vnc start: exit=${result.exitCode} out=${result.stdout} err=${result.stderr}")
        return result
    }

    suspend fun stop(distroId: String): ProotManager.CommandResult {
        return proot.runShellInProot(
            distroId,
            "(vncserver -kill :1 || tigervncserver -kill :1 || true); echo stopped"
        )
    }

    suspend fun isRunning(distroId: String): Boolean {
        val r = proot.runShellInProot(distroId, "vncserver -list 2>/dev/null || tigervncserver -list 2>/dev/null || echo none")
        return r.stdout.contains(":1")
    }

    /** Install the GUI stack (XFCE + TigerVNC) with apt. Long-running;
     *  call from the foreground service, not the UI thread. */
    suspend fun installGuiStack(distroId: String): ProotManager.CommandResult {
        val pkgs = GuiPackages.packages.joinToString(" ")
        val script = """
            set -e
            export DEBIAN_FRONTEND=noninteractive
            apt-get update
            apt-get install -y $pkgs
        """.trimIndent()
        return proot.runShellInProot(distroId, script)
    }
}
