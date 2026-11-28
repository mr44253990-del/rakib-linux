package com.rakib.linux.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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

@Composable
fun OnboardingScreen(viewModel: LinuxViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val setup by viewModel.setup.collectAsState()

    var selectedDistro by remember { mutableStateOf("ubuntu-24.04") }
    val checkedApps = remember { mutableStateListOf("firefox", "vlc") }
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

    val busy = setup.stage == "downloading" || setup.stage == "verifying" ||
        setup.stage == "extracting" || setup.stage == "installing-apps"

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

        // Step 3 — app catalog
        GlassCard {
            SectionTitle("3. Pick apps to install")
            MutedText(
                "These are installed automatically with apt inside Linux after the " +
                    "system downloads. You can add more later from the Apps screen or " +
                    "by importing a .deb file."
            )
            Spacer(modifier = Modifier.height(8.dp))
            for (catalogApp in AppCatalog.apps) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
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
                    }
                    Checkbox(
                        checked = checkedApps.contains(catalogApp.id),
                        onCheckedChange = { checked ->
                            if (checked) checkedApps.add(catalogApp.id)
                            else checkedApps.remove(catalogApp.id)
                        }
                    )
                }
            }
        }

        if (setup.stage == "error") {
            GlassCard {
                Text("Setup failed", color = Color(0xFFF87171), fontWeight = FontWeight.Bold)
                MutedText(setup.message)
            }
        }
        if (busy) {
            GlassCard {
                Text(setup.message.ifBlank { "Working…" }, color = Color.White)
                Spacer(modifier = Modifier.height(12.dp))
                if (setup.progress >= 0f) {
                    LinearProgressIndicator(
                        progress = { setup.progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        Button(
            onClick = { viewModel.startSetup(selectedDistro, checkedApps.toList()) },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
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
