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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
    onGoApps: () -> Unit
) {
    val distros by viewModel.distros.collectAsState()
    val apps by viewModel.installedApps.collectAsState()
    val setup by viewModel.setup.collectAsState()
    val distro = viewModel.currentDistro()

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
            distro.state != "READY" -> {
                GlassCard {
                    SectionTitle(distro.name)
                    MutedText(distro.statusMessage.ifBlank { "Working…" })
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (setup.stage == "error") {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(setup.message, color = Color(0xFFF87171))
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(onClick = onGoOnboarding, modifier = Modifier.fillMaxWidth()) {
                            Text("Retry setup")
                        }
                    }
                }
            }
            else -> {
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
