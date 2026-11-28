package com.rakib.linux.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.terminal.SimpleSessionClient
import com.rakib.linux.terminal.SimpleViewClient
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.MutedText
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import kotlinx.coroutines.delay

/**
 * Real terminal UI (Termux terminal-view, GPLv3) attached to a PTY whose
 * child process is the bundled proot binary running /bin/bash -l inside
 * the Linux rootfs. The terminal session survives screen rotations; the
 * Linux filesystem persists across app restarts.
 */
@Composable
fun TerminalScreen(viewModel: LinuxViewModel, exec: String?) {
    val context = LocalContext.current
    val app = context.applicationContext as RakibLinuxApp
    var sessionEnded by remember { mutableStateOf(false) }
    var sessionError by remember { mutableStateOf<String?>(null) }

    val session = remember {
        try {
            val proot = app.prootManager
            val distroId = app.prefs.selectedDistroId
            val rootfs = proot.rootfsDir(distroId)
            val args = proot.buildArgs(rootfs, listOf("/bin/bash", "-l"))
            // v1.2: the executable is /system/bin/linker64 in linker64
            // mode — buildArgs() already starts argv with it, and the
            // TerminalSession shell path must match argv[0].
            TerminalSession(
                proot.launchArgv0(),
                "/root",
                args,
                proot.prootEnv(),
                500,
                SimpleSessionClient(
                    onSessionFinished = { sessionEnded = true }
                )
            ).also { it.mSessionName = "Rakib Linux" }
        } catch (e: Exception) {
            sessionError = e.message
            null
        }
    }

    // If we were opened to run a terminal app, type its command once the
    // shell is up.
    LaunchedEffect(session, exec) {
        if (session != null && !exec.isNullOrBlank()) {
            delay(1800)
            val bytes = (exec + "\n").toByteArray(Charsets.UTF_8)
            session.write(bytes, 0, bytes.size)
        }
    }

    DisposableEffect(session) {
        onDispose { session?.finishIfRunning() }
    }

    Column(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (sessionError != null) {
            MutedText("Could not start the terminal: $sessionError", modifier = Modifier.padding(16.dp))
            return@Column
        }
        if (sessionEnded) {
            MutedText(
                "Session ended. Press New session to start a fresh shell.",
                modifier = Modifier.padding(16.dp)
            )
        }
        Box(modifier = Modifier.weight(1f)) {
            AndroidView(
                factory = { ctx ->
                    TerminalView(ctx, null).apply {
                        setTerminalViewClient(SimpleViewClient())
                        session?.let { attachSession(it) }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
        Button(
            onClick = {
                // Recreate: easiest reliable path is to leave and re-enter
                // the screen (the parent navigates back and forth).
                session?.finishIfRunning()
                sessionEnded = true
            },
            modifier = Modifier.fillMaxWidth().padding(8.dp)
        ) {
            Text("End session")
        }
    }
}
