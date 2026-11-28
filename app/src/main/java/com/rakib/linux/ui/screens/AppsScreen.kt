package com.rakib.linux.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.rakib.linux.ui.theme.RlGreen

@Composable
fun AppsScreen(viewModel: LinuxViewModel, onOpenTerminal: (String?) -> Unit, onOpenGui: () -> Unit) {
    val apps by viewModel.installedApps.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val distro = viewModel.currentDistro()
    var searchQuery by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf("All") }
    var showFavoritesOnly by remember { mutableStateOf(false) }

    val visibleCatalog = AppCatalog.apps.filter { app ->
        (categoryFilter == "All" || app.category == categoryFilter) &&
            (!showFavoritesOnly || favorites.contains(app.id)) &&
            (searchQuery.isBlank() || app.name.contains(searchQuery, ignoreCase = true) ||
                app.description.contains(searchQuery, ignoreCase = true))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("App catalog (${AppCatalog.apps.size} apps)")
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search apps") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            for (category in listOf("All") + AppCatalog.categories) {
                FilterChip(
                    selected = categoryFilter == category,
                    onClick = { categoryFilter = category },
                    label = { Text(category) }
                )
            }
            FilterChip(
                selected = showFavoritesOnly,
                onClick = { showFavoritesOnly = !showFavoritesOnly },
                label = { Text("★ Favorites") }
            )
        }
        if (distro == null) {
            GlassCard { MutedText("Install Linux first — the catalog needs a Linux system to install into.") }
        } else if (visibleCatalog.isEmpty()) {
            GlassCard { MutedText("No apps match your search / filter.") }
        } else {
            for (catalogApp in visibleCatalog) {
                val installed = apps.any { it.name.equals(catalogApp.name, ignoreCase = true) }
                val isFavorite = favorites.contains(catalogApp.id)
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
                            MutedText(
                                "~${catalogApp.estSizeMb} MB" +
                                    (if (catalogApp.fallbackPackage != null) " · fallback: ${catalogApp.fallbackPackage}" else "") +
                                    (if (catalogApp.terminal) " · terminal app" else ""),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                        IconButton(onClick = { viewModel.toggleFavorite(catalogApp.id) }) {
                            Icon(
                                if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = "Favorite",
                                tint = if (isFavorite) Color(0xFFFBBF24) else Color(0xFF94A3B8)
                            )
                        }
                        if (installed) {
                            Text("Installed", color = RlGreen, fontWeight = FontWeight.Bold)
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
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(onClick = { viewModel.removeApp(appEntity) }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}
