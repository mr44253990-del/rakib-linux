package com.rakib.linux.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle

/**
 * Import a .deb file with the Storage Access Framework (no broad storage
 * permission needed): pick the file, it is copied to app-private storage
 * and installed inside Linux with apt (dependencies resolved
 * automatically), then the new app appears on Home.
 */
@Composable
fun DebImportScreen(viewModel: LinuxViewModel) {
    val log by viewModel.importLog.collectAsState()
    var pickedUri by remember { mutableStateOf<Uri?>(null) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> pickedUri = uri }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("Import a .deb package")
        GlassCard {
            MutedText(
                "Pick an ARM64 .deb file. It is installed inside Linux with apt " +
                    "(dependencies resolved automatically), then appears on your Home screen.\n\n" +
                    "Only install .deb files from the official project site or a vendor " +
                    "you trust — a .deb runs maintainer scripts as root during install.\n\n" +
                    "Note: the package must match the guest architecture (arm64, not amd64) " +
                    "and the guest release (Ubuntu 22.04 vs 24.04 libraries differ)."
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = { picker.launch("*/*") },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Choose .deb file") }
            if (pickedUri != null) {
                Spacer(modifier = Modifier.height(12.dp))
                MutedText("Selected: ${pickedUri?.lastPathSegment}")
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.importDeb(pickedUri!!) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Install inside Linux") }
            }
        }
        if (log.isNotBlank()) {
            GlassCard {
                Text(log, color = Color.White)
            }
        }
    }
}
