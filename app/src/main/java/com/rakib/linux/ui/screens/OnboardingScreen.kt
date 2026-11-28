package com.rakib.linux.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import androidx.core.content.ContextCompat
import com.rakib.linux.engine.AppCatalog
import com.rakib.linux.engine.DistroCatalog
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.AppRowIcon
import com.rakib.linux.ui.components.BrandHeader
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle
import com.rakib.linux.ui.theme.RlGlass
import com.rakib.linux.ui.theme.RlGreen

private val SETUP_STEPS = listOf(
    1 to "Prepare proot engine",
    2 to "Download Linux system",
    3 to "Verify & extract",
    4 to "Update packages",
    5 to "Install your apps",
    6 to "Ready"
)

private fun stepIndexFor(stage: String, step: Int): Int = when (stage) {
    "proot" -> 1
    "downloading" -> 2
    "verifying", "extracting" -> 3
    "installing-apps" -> 5
    "ready" -> 6
    else -> step
}

@Composable
fun OnboardingScreen(viewModel: LinuxViewModel, onDone: () -> Unit, onOpenDiagnostics: () -> Unit = {}) {
    val context = LocalContext.current
    val setup by viewModel.setup.collectAsState()

    var selectedDistro by remember { mutableStateOf("ubuntu-24.04") }
    val checkedApps = remember { mutableStateListOf("firefox", "vlc") }
    var searchQuery by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf("All") }
    var permissionGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else true
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> permissionGranted = granted }

    LaunchedEffect(setup.stage) {
        if (setup.stage == "ready" || setup.stage == "installing-apps") onDone()
    }

    val busy = setup.stage == "proot" || setup.stage == "downloading" || setup.stage == "verifying" ||
        setup.stage == "extracting" || setup.stage == "installing-apps"
    val currentStep = stepIndexFor(setup.stage, setup.step)

    val visibleApps = AppCatalog.apps.filter { app ->
        (categoryFilter == "All" || app.category == categoryFilter) &&
            (searchQuery.isBlank() || app.name.contains(searchQuery, ignoreCase = true) ||
                app.description.contains(searchQuery, ignoreCase = true))
    }
    val selectedCount = checkedApps.size
    val selectedSizeMb = AppCatalog.apps.filter { checkedApps.contains(it.id) }.sumOf { it.estSizeMb }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        BrandHeader(
            title = "Welcome to Rakib Linux",
            subtitle = "Run a real Ubuntu / Debian desktop on your phone — no root, no Termux needed."
        )

        // Step 1 — permissions
        GlassCard {
            SectionTitle("1. Permissions")
            MutedText(
                "Rakib Linux needs notification permission so background downloads keep " +
                    "showing progress even after you leave the app. Downloads run through " +
                    "the system DownloadManager and a foreground service."
            )
            Spacer(modifier = Modifier.height(12.dp))
            if (permissionGranted) {
                Text("✓ Notifications allowed", color = Color(0xFF34D399), fontWeight = FontWeight.Bold)
            } else {
                OutlinedButton(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Allow notifications") }
            }
        }

        // Step 2 — distro
        GlassCard {
            SectionTitle("2. Choose your Linux")
            for (def in DistroCatalog.distros) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = selectedDistro == def.id,
                            onClick = { selectedDistro = def.id },
                            role = Role.RadioButton
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selectedDistro == def.id,
                        onClick = { selectedDistro = def.id }
                    )
                    Column(modifier = Modifier.padding(start = 8.dp)) {
                        Text(def.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                        MutedText(def.description)
                        MutedText(def.sizeNote, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }

        // Step 3 — app catalog (search + category filter + counter)
        GlassCard {
            SectionTitle("3. Pick apps to install (${AppCatalog.apps.size} apps)")
            MutedText(
                "These are installed automatically with apt inside Linux after the " +
                    "system downloads. You can add more later from the Apps screen or " +
                    "by importing a .deb file."
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search apps") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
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
            }
            Spacer(modifier = Modifier.height(8.dp))
            // Selection summary — counter + estimated download size.
            Text(
                "$selectedCount selected · ~${selectedSizeMb} MB estimated (plus the system image)",
                color = RlGreen,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (visibleApps.isEmpty()) {
                MutedText("No apps match \"$searchQuery\".")
            }
            for (catalogApp in visibleApps) {
                val checked = checkedApps.contains(catalogApp.id)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable {
                            if (checked) checkedApps.remove(catalogApp.id)
                            else checkedApps.add(catalogApp.id)
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppRowIcon(catalogApp.iconKey, catalogApp.accentColor)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(catalogApp.name, color = Color.White, fontWeight = FontWeight.SemiBold)
                        MutedText("${catalogApp.category} · ${catalogApp.description}")
                        MutedText("~${catalogApp.estSizeMb} MB", modifier = Modifier.padding(top = 2.dp))
                    }
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { isChecked ->
                            if (isChecked) checkedApps.add(catalogApp.id)
                            else checkedApps.remove(catalogApp.id)
                        },
                        modifier = Modifier.size(48.dp)
                    )
                }
            }
        }

        // Detailed error card (v1.1) — never a generic one-liner.
        if (setup.stage == "error") {
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Error, contentDescription = null, tint = Color(0xFFF87171))
                    Text(
                        "Setup failed",
                        color = Color(0xFFF87171),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(setup.message, color = Color.White)
                if (setup.detail.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            setup.detail,
                            color = Color(0xFFCBD5E1),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = { viewModel.retrySetup() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Retry setup") }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        viewModel.copyDiagnosticsToClipboard()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Copy diagnostics") }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Open Diagnostics") }
            }
        }

        // Progress card with step checklist + skeleton while working.
        if (busy) {
            GlassCard {
                Text(setup.message.ifBlank { "Working…" }, color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(12.dp))
                if (setup.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { setup.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(modifier = Modifier.height(12.dp))
                for ((stepNo, stepLabel) in SETUP_STEPS) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                        if (stepNo < currentStep) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = RlGreen, modifier = Modifier.size(20.dp))
                        } else if (stepNo == currentStep) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .padding(4.dp)
                                    .background(Color(0xFF475569), CircleShape)
                            )
                        }
                        Text(
                            stepLabel,
                            color = if (stepNo <= currentStep) Color.White else Color(0xFF94A3B8),
                            modifier = Modifier.padding(start = 10.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                MutedText("You can leave the app — the download keeps going in the background with a notification.")
            }
        }

        Button(
            onClick = { viewModel.startSetup(selectedDistro, checkedApps.toList()) },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(if (busy) "Setting up…" else "Download & Install Linux")
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "The system image (~26–40 MB) downloads first, then desktop apps " +
                "install inside Linux. You can leave the app — the download continues " +
                "in the background with a notification.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8)
        )
    }
}
