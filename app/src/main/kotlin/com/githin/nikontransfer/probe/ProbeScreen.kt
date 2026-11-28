package com.githin.nikontransfer.probe

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.githin.nikontransfer.BuildConfig
import com.githin.nikontransfer.connectivity.WifiSecurity
import com.githin.nikontransfer.diagnostics.LogSharing

private val OkGreen = Color(0xFF66BB6A)
private val FailRed = Color(0xFFEF5350)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProbeScreen(vm: ProbeViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val s = state.settings

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Run either way: if a permission was denied, the log will show what failed.
        vm.run()
    }
    fun startProbe() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        permissionLauncher.launch(perms)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Shutterlink · Camera probe") }) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Tests the connection to your camera step by step. On the Z8: Network menu → Connect to smart device → " +
                    "Wi-Fi connection, then enter the SSID and password it shows.",
                style = MaterialTheme.typography.bodyMedium,
            )

            // ---- Settings
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = s.mode == ProbeMode.JOIN_CAMERA_WIFI,
                    onClick = { vm.updateSettings { it.copy(mode = ProbeMode.JOIN_CAMERA_WIFI) } },
                    label = { Text("Join camera Wi-Fi") },
                    enabled = !state.running,
                )
                FilterChip(
                    selected = s.mode == ProbeMode.USE_CURRENT_WIFI,
                    onClick = { vm.updateSettings { it.copy(mode = ProbeMode.USE_CURRENT_WIFI) } },
                    label = { Text("Already connected") },
                    enabled = !state.running,
                )
            }

            if (s.mode == ProbeMode.JOIN_CAMERA_WIFI) {
                OutlinedTextField(
                    value = s.ssid,
                    onValueChange = { v -> vm.updateSettings { it.copy(ssid = v) } },
                    label = { Text("Camera Wi-Fi name (SSID)") },
                    singleLine = true,
                    enabled = !state.running,
                    modifier = Modifier.fillMaxWidth(),
                )
                var showPassword by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = s.password,
                    onValueChange = { v -> vm.updateSettings { it.copy(password = v) } },
                    label = { Text("Password") },
                    singleLine = true,
                    enabled = !state.running && s.security != WifiSecurity.OPEN,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Hide" else "Show") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Security", style = MaterialTheme.typography.labelLarge)
                    WifiSecurity.entries.forEach { sec ->
                        FilterChip(
                            selected = s.security == sec,
                            onClick = { vm.updateSettings { it.copy(security = sec) } },
                            label = { Text(sec.name) },
                            enabled = !state.running,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = s.cameraIp,
                onValueChange = { v -> vm.updateSettings { it.copy(cameraIp = v.trim()) } },
                label = { Text("Camera IP (leave blank to detect)") },
                placeholder = { Text("auto, usually 192.168.1.1") },
                singleLine = true,
                enabled = !state.running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Handshake timeout", style = MaterialTheme.typography.labelLarge)
                listOf(30, 60, 120).forEach { sec ->
                    FilterChip(
                        selected = s.initTimeoutSeconds == sec,
                        onClick = { vm.updateSettings { it.copy(initTimeoutSeconds = sec) } },
                        label = { Text("${sec}s") },
                        enabled = !state.running,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.running) {
                    OutlinedButton(onClick = vm::cancel, modifier = Modifier.weight(1f)) { Text("Cancel") }
                } else {
                    Button(onClick = ::startProbe, modifier = Modifier.weight(1f)) { Text("Run probe") }
                }
            }

            // ---- Steps
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.steps.forEach { StepRow(it) }
                }
            }

            state.outcome?.let { outcome ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (state.succeeded == true) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(outcome, fontWeight = FontWeight.SemiBold)
                        state.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text("Please share the log either way.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // ---- Log
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { LogSharing.share(context, vm.logHeader(), vm.logger.exportText()) },
                    enabled = state.logLineCount > 0,
                ) { Text("Share log") }
                OutlinedButton(
                    onClick = { LogSharing.copy(context, vm.logHeader(), vm.logger.exportText()) },
                    enabled = state.logLineCount > 0,
                ) { Text("Copy") }
                TextButton(onClick = vm::clearLog, enabled = !state.running && state.logLineCount > 0) { Text("Clear") }
            }

            state.deviceInfo?.let { info ->
                Text("Camera info", style = MaterialTheme.typography.titleMedium)
                MonoBlock(info)
            }

            if (state.logLineCount > 0) {
                Text("Protocol log (${state.logLineCount} lines, latest shown)", style = MaterialTheme.typography.titleMedium)
                MonoBlock(state.logTail)
            }

            Text(
                "Shutterlink ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StepRow(step: StepState) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.width(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when (step.status) {
                StepStatus.RUNNING -> CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                StepStatus.OK -> Text("✓", color = OkGreen, fontWeight = FontWeight.Bold)
                StepStatus.FAILED -> Text("✗", color = FailRed, fontWeight = FontWeight.Bold)
                StepStatus.SKIPPED -> Text("–", color = MaterialTheme.colorScheme.onSurfaceVariant)
                StepStatus.PENDING -> Text("○", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                step.step.label,
                color = if (step.status == StepStatus.PENDING || step.status == StepStatus.SKIPPED) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            step.detail?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (step.status == StepStatus.FAILED) FailRed else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MonoBlock(text: String) {
    Card(Modifier.fillMaxWidth()) {
        SelectionContainer {
            Text(
                text,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                modifier = Modifier
                    .padding(8.dp)
                    .horizontalScroll(rememberScrollState()),
            )
        }
    }
}
