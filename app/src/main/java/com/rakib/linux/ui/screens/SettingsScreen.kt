package com.rakib.linux.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rakib.linux.RakibLinuxApp
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle

private val RESOLUTIONS = listOf("1280x720", "1920x1080", "1024x768", "800x480")

@Composable
fun SettingsScreen(viewModel: LinuxViewModel, onOpenDiagnostics: () -> Unit = {}) {
    val context = LocalContext.current
    val app = context.applicationContext as RakibLinuxApp
    val prefs = app.prefs
    val storageInfo by viewModel.storageInfo.collectAsState()
    val storageDetails by viewModel.storageDetails.collectAsState()
    val downloadHistory by viewModel.downloadHistory.collectAsState()
    val distros by viewModel.distros.collectAsState()

    var guiEnabled by remember { mutableStateOf(prefs.guiEnabled) }
    var resolution by remember { mutableStateOf(prefs.resolution) }
    var colorDepth by remember { mutableStateOf(prefs.colorDepth) }
    var autoStart by remember { mutableStateOf(prefs.autoStartOnBoot) }
    var wakeLock by remember { mutableStateOf(prefs.wakeLockWhileRunning) }
    var backupMessage by remember { mutableStateOf("") }
    var showResetDialog by remember { mutableStateOf(false) }
    var resetDone by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("Display & GUI")
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Enable GUI desktop (VNC + XFCE)", color = Color.White, fontWeight = FontWeight.SemiBold)
                    MutedText("When on, a TigerVNC server runs inside Linux and you can use the full XFCE desktop from the GUI tab.")
                }
                Switch(
                    checked = guiEnabled,
                    onCheckedChange = {
                        guiEnabled = it
                        prefs.guiEnabled = it
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text("Desktop resolution", color = Color.White, fontWeight = FontWeight.SemiBold)
            MutedText("Applied when the desktop is (re)started — VNC geometry is fixed at server start.")
            for (res in RESOLUTIONS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = resolution == res,
                            onClick = {
                                resolution = res
                                prefs.resolution = res
                            },
                            role = Role.RadioButton
                        )
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = resolution == res,
                        onClick = {
                            resolution = res
                            prefs.resolution = res
                        }
                    )
                    Text(res, color = Color.White, modifier = Modifier.padding(start = 8.dp))
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text("Colour depth", color = Color.White, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (depth in listOf(16, 24)) {
                    Row(
                        modifier = Modifier
                            .selectable(
                                selected = colorDepth == depth,
                                onClick = {
                                    colorDepth = depth
                                    prefs.colorDepth = depth
                                },
                                role = Role.RadioButton
                            )
                            .padding(end = 16.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = colorDepth == depth,
                            onClick = {
                                colorDepth = depth
                                prefs.colorDepth = depth
                            }
                        )
                        Text("$depth-bit", color = Color.White, modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
        }

        SectionTitle("Behaviour")
        GlassCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Restart desktop after reboot", color = Color.White, fontWeight = FontWeight.SemiBold)
                    MutedText("Best effort — Android may still throttle background starts.")
                }
                Switch(
                    checked = autoStart,
                    onCheckedChange = {
                        autoStart = it
                        prefs.autoStartOnBoot = it
                    }
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Keep CPU awake while Linux runs", color = Color.White, fontWeight = FontWeight.SemiBold)
                    MutedText("Reduces the chance Android kills proot sessions (uses more battery).")
                }
                Switch(
                    checked = wakeLock,
                    onCheckedChange = {
                        wakeLock = it
                        prefs.wakeLockWhileRunning = it
                    }
                )
            }
        }

        // Distro switcher (v1.1) — switch between installed distros, or
        // start the setup for one that is not installed yet.
        SectionTitle("Linux distro")
        GlassCard {
            if (distros.isEmpty()) {
                MutedText("No Linux installed yet — run setup from Home.")
            }
            for (def in com.rakib.linux.engine.DistroCatalog.distros) {
                val row = distros.firstOrNull { it.id == def.id }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(def.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                        MutedText(row?.let { "Status: ${it.state}" } ?: "Not installed")
                    }
                    if (row?.state == "READY") {
                        if (prefs.selectedDistroId == def.id) {
                            Text("Active", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                        } else {
                            OutlinedButton(onClick = { viewModel.switchDistro(def.id) }) { Text("Switch") }
                        }
                    } else if (row != null) {
                        Text(row.state, color = Color(0xFFFBBF24), fontWeight = FontWeight.Bold)
                    } else {
                        OutlinedButton(onClick = { viewModel.switchDistro(def.id) }) { Text("Install") }
                    }
                }
            }
        }

        SectionTitle("Diagnostics")
        GlassCard {
            MutedText(
                "When setup fails, Diagnostics shows the exact step, file " +
                    "and error — and can reinstall proot from scratch."
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(onClick = onOpenDiagnostics, modifier = Modifier.fillMaxWidth()) {
                Text("Open Diagnostics & Repair")
            }
        }

        SectionTitle("Storage")
        GlassCard {
            MutedText(storageInfo)
            Spacer(modifier = Modifier.height(8.dp))
            MutedText(storageDetails)
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(onClick = { viewModel.refreshStorageInfo() }) { Text("Refresh") }
        }

        SectionTitle("Download history")
        GlassCard {
            if (downloadHistory.isEmpty()) {
                MutedText("No downloads yet.")
            } else {
                for (entry in downloadHistory.take(10)) {
                    Column(modifier = Modifier.padding(vertical = 6.dp)) {
                        Text(entry.label, color = Color.White, fontWeight = FontWeight.SemiBold)
                        MutedText("${entry.kind} · ${entry.state} · ${entry.detail.take(120)}")
                    }
                }
            }
        }

        SectionTitle("Backup & reset")
        GlassCard {
            MutedText(
                "Back up the whole Linux system (rootfs folder) or reset it to start over. " +
                    "Reset deletes every installed app and file inside Linux."
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = { viewModel.backupRootfs { msg -> backupMessage = msg } },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Back up Linux now") }
            if (backupMessage.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                MutedText(backupMessage)
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { showResetDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Reset Linux (delete everything)") }
            if (resetDone) {
                Spacer(modifier = Modifier.height(8.dp))
                MutedText("Linux was reset. Run setup again from Home.")
            }
        }

        SectionTitle("About")
        GlassCard {
            MutedText(
                "Rakib Linux 1.1.0 — proot + Ubuntu/Debian + TigerVNC + XFCE.\n" +
                    "v1.1 fixes the v1.0 \"Could not prepare the proot engine\" failure: " +
                    "proot now installs from bundled assets, native libs, or a " +
                    "SHA-256-verified Termux download, with a real test-run and a " +
                    "Diagnostics screen. 27 apps in the catalog.\n" +
                    "No root, no Termux, no Docker, no systemd, no GPU — see the README " +
                    "for the honest limits of running Linux under proot on Android.\n" +
                    "Terminal UI: Termux libraries (GPLv3)."
            )
        }
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            title = { Text("Reset Linux?") },
            text = {
                Text(
                    "This deletes the whole Linux system, all installed apps and all " +
                        "files inside Linux. This cannot be undone (unless you made a backup)."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showResetDialog = false
                    viewModel.resetDistro(prefs.selectedDistroId) { resetDone = true }
                }) { Text("Delete everything") }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) { Text("Cancel") }
            }
        )
    }
}
