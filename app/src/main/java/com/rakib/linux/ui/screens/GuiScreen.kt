package com.rakib.linux.ui.screens

import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle
import com.rakib.linux.vnc.RfbClient
import com.rakib.linux.vnc.VncView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GUI desktop tab: starts TigerVNC + XFCE inside proot (via the
 * foreground service) and shows it with the built-in minimal RFB viewer.
 * Tap = left click, drag = move with button held, two-finger tap =
 * right click. The Keyboard button opens the soft keyboard; typed text
 * is sent to the desktop as key events.
 */
@Composable
fun GuiScreen(viewModel: LinuxViewModel) {
    val context = LocalContext.current
    val distro = viewModel.currentDistro()
    var phase by remember { mutableStateOf("idle") } // idle | starting | connecting | connected | error
    var error by remember { mutableStateOf("") }
    var keyboardVisible by remember { mutableStateOf(false) }
    var kbText by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    val client = remember { RfbClient("127.0.0.1", 5901) }
    val frameVersion by client.frameVersion.collectAsState()
    var vncView by remember { mutableStateOf<VncView?>(null) }

    LaunchedEffect(frameVersion) {
        vncView?.refresh()
    }
    DisposableEffect(Unit) {
        onDispose { client.disconnect() }
    }

    suspend fun connect() {
        phase = "connecting"
        try {
            withContext(Dispatchers.IO) { client.connect() }
            phase = "connected"
        } catch (e: Exception) {
            error = e.message ?: "Could not connect to the desktop"
            phase = "error"
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color.Black).padding(12.dp)
    ) {
        if (phase != "connected") {
            GlassCard {
                SectionTitle("Linux Desktop")
                if (distro == null) {
                    MutedText("Install Linux first (Home → Set up Linux).")
                } else {
                    MutedText(
                        "Starts TigerVNC (:1) with the XFCE desktop inside Linux, " +
                            "then shows it here. Resolution comes from Settings → Display."
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    when (phase) {
                        "starting" -> {
                            Text("Starting desktop… check the notification.", color = Color.White)
                        }
                        "connecting" -> {
                            Text("Connecting to localhost:5901…", color = Color.White)
                        }
                        "error" -> {
                            Text("Error: $error", color = Color(0xFFF87171))
                            Spacer(modifier = Modifier.height(8.dp))
                            Button(onClick = {
                                viewModel.startGui(distro.id)
                                phase = "starting"
                            }, modifier = Modifier.fillMaxWidth()) { Text("Try again") }
                        }
                        else -> {
                            Button(
                                onClick = {
                                    viewModel.startGui(distro.id)
                                    phase = "starting"
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Start Desktop") }
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = {
                                    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                                        delay(1500)
                                        connect()
                                    }
                                    phase = "connecting"
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Connect (desktop already running)") }
                        }
                    }
                    if (phase == "starting") {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                                    delay(4000)
                                    connect()
                                }
                                phase = "connecting"
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Connect now") }
                    }
                }
            }
        } else {
            // Toolbar
            Row(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = {
                    keyboardVisible = !keyboardVisible
                    if (keyboardVisible) {
                        focusRequester.requestFocus()
                        keyboardController?.show()
                    } else {
                        keyboardController?.hide()
                    }
                }) { Text("Keyboard") }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = {
                    client.disconnect()
                    if (distro != null) viewModel.stopGui(distro.id)
                    phase = "idle"
                }) { Text("Stop Desktop") }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Box(modifier = Modifier.weight(1f)) {
                AndroidView(
                    factory = { ctx ->
                        VncView(ctx).apply {
                            this.client = client
                            vncView = this
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (keyboardVisible) {
                BasicTextField(
                    value = kbText,
                    onValueChange = { new ->
                        if (new.length > kbText.length) {
                            val added = new.substring(kbText.length)
                            for (ch in added) client.sendChar(ch)
                            kbText = ""
                        } else if (new.length < kbText.length) {
                            client.sendBackspace()
                            kbText = new
                        } else {
                            kbText = new
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .focusRequester(focusRequester)
                        .background(Color(0xFF1B2444))
                        .padding(12.dp)
                )
                // Hidden input method hook: tapping the field shows the IME.
                val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
                LaunchedEffect(keyboardVisible) {
                    if (keyboardVisible) imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
                }
            }
        }
    }
}
