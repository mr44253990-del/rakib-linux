package com.rakib.linux.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.BrandHeader
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.LabeledRow
import com.rakib.linux.ui.components.LinuxAppIcon
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle
import com.rakib.linux.ui.theme.RlGreen

@Composable
fun HomeScreen(
    viewModel: LinuxViewModel,
    onOpenTerminal: (String?) -> Unit,
    onOpenGui: () -> Unit,
    onGoOnboarding: () -> Unit,
    onGoApps: () -> Unit,
    onGoDiagnostics: () -> Unit = {},
    onGoSettings: () -> Unit = {}
) {
    val distros by viewModel.distros.collectAsState()
    val apps by viewModel.installedApps.collectAsState()
    val recent by viewModel.recentApps.collectAsState()
    val setup by viewModel.setup.collectAsState()
    val distro = viewModel.currentDistro()

    // v1.1: opening the app resumes an interrupted setup automatically —
    // proot check -> download -> extract -> install, with progress.
    LaunchedEffect(Unit) {
        viewModel.resumeSetup()
    }

    val setupBusy = setup.stage == "proot" || setup.stage == "downloading" ||
        setup.stage == "verifying" || setup.stage == "extracting" ||
        setup.stage == "installing-apps"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        BrandHeader(
            title = "Rakib Linux",
            subtitle = "Full Linux on Android — no root needed"
        )

        // Quick actions (v1.1)
        GlassCard {
            SectionTitle("Quick actions")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { onOpenTerminal(null) }, modifier = Modifier.weight(1f)) { Text("Terminal") }
                OutlinedButton(onClick = onOpenGui, modifier = Modifier.weight(1f)) { Text("GUI Desktop") }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onGoApps, modifier = Modifier.weight(1f)) { Text("Apps") }
                OutlinedButton(onClick = onGoDiagnostics, modifier = Modifier.weight(1f)) { Text("Diagnostics") }
            }
        }

        // Setup in progress / failed — with step progress and Retry.
        if (setupBusy || setup.stage == "error") {
            GlassCard {
                Text(
                    if (setup.stage == "error") "Setup needs attention" else "Setting up Linux…",
                    color = if (setup.stage == "error") Color(0xFFF87171) else Color.White,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(setup.message.ifBlank { "Working…" }, color = Color.White)
                Spacer(modifier = Modifier.height(12.dp))
                if (setup.progress >= 0f) {
                    LinearProgressIndicator(progress = { setup.progress }, modifier = Modifier.fillMaxWidth())
                } else if (setupBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (setup.stage == "error") {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = { viewModel.retrySetup() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Retry setup")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onGoDiagnostics, modifier = Modifier.fillMaxWidth()) {
                        Text("View diagnostics")
                    }
                }
            }
        }

        when {
            distro == null -> {
                GlassCard {
                    SectionTitle("No Linux installed yet")
                    MutedText("Run the first-time setup to download Ubuntu or Debian and start using Linux on your phone.")
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = onGoOnboarding, modifier = Modifier.fillMaxWidth()) {
                        Text("Set up Linux")
                    }
                }
            }
            distro.state != "READY" && !setupBusy && setup.stage != "error" -> {
                GlassCard {
                    SectionTitle(distro.name)
                    MutedText(distro.statusMessage.ifBlank { "Working…" })
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = { viewModel.retrySetup() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Resume setup")
                    }
                }
            }
            distro.state == "READY" -> {
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = distro.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text("● Ready", color = RlGreen, fontWeight = FontWeight.Bold)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LabeledRow("Version", distro.version)
                    LabeledRow("System", distro.rootfsPath)
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = { onOpenTerminal(null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Open Terminal")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenGui, modifier = Modifier.fillMaxWidth()) {
                        Text("Open GUI Desktop")
                    }
                }

                // Recently used (v1.1)
                if (recent.isNotEmpty()) {
                    SectionTitle("Recently used")
                    GlassCard {
                        for (recentApp in recent) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                            ) {
                                val installed = apps.firstOrNull { it.id == recentApp.id || it.name == recentApp.name }
                                LinuxAppIcon(installed?.iconPath, recentApp.name)
                                Text(
                                    recentApp.name,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 12.dp)
                                )
                                if (installed != null) {
                                    OutlinedButton(onClick = {
                                        if (installed.terminal) onOpenTerminal(installed.exec)
                                        else {
                                            viewModel.launchApp(installed)
                                            onOpenGui()
                                        }
                                    }) { Text("Open") }
                                }
                            }
                        }
                    }
                }

                SectionTitle("Installed apps (${apps.size})")
                if (apps.isEmpty()) {
                    GlassCard {
                        MutedText("No apps yet — install some from the Apps tab.")
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(onClick = onGoApps, modifier = Modifier.fillMaxWidth()) {
                            Text("Browse app catalog")
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(apps) { appEntity ->
                            GlassCard(
                                onClick = {
                                    if (appEntity.terminal) {
                                        onOpenTerminal(appEntity.exec)
                                    } else {
                                        viewModel.launchApp(appEntity)
                                        onOpenGui()
                                    }
                                }
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    LinuxAppIcon(appEntity.iconPath, appEntity.name)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = appEntity.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White,
                                        maxLines = 2
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
