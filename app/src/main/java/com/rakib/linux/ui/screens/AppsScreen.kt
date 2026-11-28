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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import com.rakib.linux.engine.AppCatalog
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.AppRowIcon
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.LinuxAppIcon
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle

@Composable
fun AppsScreen(viewModel: LinuxViewModel, onOpenTerminal: (String?) -> Unit, onOpenGui: () -> Unit) {
    val apps by viewModel.installedApps.collectAsState()
    val distro = viewModel.currentDistro()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("App catalog")
        if (distro == null) {
            GlassCard { MutedText("Install Linux first — the catalog needs a Linux system to install into.") }
        } else {
            for (catalogApp in AppCatalog.apps) {
                val installed = apps.any { it.name.equals(catalogApp.name, ignoreCase = true) }
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppRowIcon(catalogApp.iconKey, catalogApp.accentColor)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp)
                        ) {
                            Text(catalogApp.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                            MutedText("${catalogApp.category} · ${catalogApp.description}")
                        }
                        if (installed) {
                            Text("Installed", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
                        } else {
                            Button(onClick = {
                                viewModel.installCatalogApps(distro.id, listOf(catalogApp.id))
                            }) { Text("Install") }
                        }
                    }
                }
            }
        }

        SectionTitle("Installed in Linux (${apps.size})")
        if (apps.isEmpty()) {
            GlassCard { MutedText("Nothing installed yet.") }
        } else {
            for (appEntity in apps) {
                GlassCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LinuxAppIcon(appEntity.iconPath, appEntity.name)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 12.dp)
                        ) {
                            Text(appEntity.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                            MutedText(appEntity.exec)
                        }
                        OutlinedButton(onClick = {
                            if (appEntity.terminal) onOpenTerminal(appEntity.exec)
                            else {
                                viewModel.launchApp(appEntity)
                                onOpenGui()
                            }
                        }) { Text("Open") }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(onClick = { viewModel.removeApp(appEntity) }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }
    }
}
