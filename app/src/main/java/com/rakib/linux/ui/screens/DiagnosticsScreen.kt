package com.rakib.linux.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rakib.linux.ui.LinuxViewModel
import com.rakib.linux.ui.components.GlassCard
import com.rakib.linux.ui.components.MutedText
import com.rakib.linux.ui.components.SectionTitle

/** Diagnostics & Repair (v1.1): shows exactly where setup got stuck —
 *  which proot source worked or failed, the native library listing,
 *  the proot --version test output — plus Fix actions. No generic
 *  "something went wrong" anywhere. */
@Composable
fun DiagnosticsScreen(viewModel: LinuxViewModel) {
    val diagnostics by viewModel.diagnostics.collectAsState()
    var fixing by remember { mutableStateOf(false) }
    var fixMessage by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("Diagnostics & Repair")
        MutedText(
            "If setup fails, this screen shows the exact step, file and " +
                "error — copy it and send it to support, or tap Fix setup " +
                "to reinstall proot from scratch."
        )

        GlassCard {
            Text("What was checked", color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            MutedText(
                "• exec strategies, in order: native lib direct → /system/bin/linker64 → copied binary → Termux download\n" +
                    "• every copy verified by size / SHA-256; libtalloc must be named libtalloc.so.2 (proot's DT_NEEDED)\n" +
                    "• proot --version test-run (with and without PROOT_NO_SECCOMP); the working strategy is remembered\n" +
                    "• this build targets SDK 28 on purpose — Android 10+ blocks app-data exec for targetSdk 29+ (error=13)"
            )
        }

        GlassCard {
            Text("Report", color = Color.White, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp, max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    diagnostics.ifBlank { "No diagnostics yet — tap \"Run diagnostics\"." },
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Button(
            onClick = {
                fixing = true
                fixMessage = ""
                viewModel.reinstallProot { ok, msg ->
                    fixing = false
                    fixMessage = if (ok) "Fixed: $msg" else "Still failing: $msg — see the report above."
                    viewModel.runDiagnostics()
                }
            },
            enabled = !fixing,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (fixing) "Fixing…" else "Fix setup (reinstall proot)") }

        OutlinedButton(
            onClick = { viewModel.runDiagnostics() },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Run diagnostics again") }

        OutlinedButton(
            onClick = {
                viewModel.copyDiagnosticsToClipboard()
                copied = true
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (copied) "Copied ✓" else "Copy diagnostics") }

        if (fixMessage.isNotBlank()) {
            GlassCard {
                Text(
                    fixMessage,
                    color = if (fixMessage.startsWith("Fixed")) Color(0xFF34D399) else Color(0xFFF87171)
                )
            }
        }
    }
}
