package com.example.realmebuds.ui.main

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import com.example.realmebuds.bluetooth.ConnectionState
import com.example.realmebuds.protocol.RealmeProtocol
import com.example.realmebuds.theme.Doto

private val CaptionSize = 10.sp

/** ANC buttons in display order; top-level so recomposition never rebuilds it. */
private val AncModes = listOf(
    RealmeProtocol.AncMode.NOISE_CANCELLING,
    RealmeProtocol.AncMode.TRANSPARENCY,
    RealmeProtocol.AncMode.NORMAL
)

/**
 * Minimal controller: connect, game mode, ANC / transparency / normal, battery.
 */
@Composable
fun MainScreen(
    onItemClick: ((NavKey) -> Unit)? = null,
    modifier: Modifier = Modifier,
    viewModel: MainScreenViewModel = viewModel()
) {
    val context = LocalContext.current

    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val selectedDevice by viewModel.selectedDevice.collectAsStateWithLifecycle()
    val activeAncMode by viewModel.activeAncMode.collectAsStateWithLifecycle()
    val isGameModeOn by viewModel.isGameModeOn.collectAsStateWithLifecycle()
    val isCommandInFlight by viewModel.isCommandInFlight.collectAsStateWithLifecycle()
    val lastError by viewModel.lastError.collectAsStateWithLifecycle()
    val showProtocolMonitor by viewModel.showProtocolMonitor.collectAsStateWithLifecycle()

    val isConnected = connectionState is ConnectionState.Connected
    val isConnecting = connectionState is ConnectionState.Connecting

    // Bluetooth (required before any device access) plus POST_NOTIFICATIONS
    // for the low-battery notification on Android 13+.
    val requiredPermissions = remember { requiredRuntimePermissions() }
    var permissionsGranted by remember { mutableStateOf(hasBluetoothPermissions(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Only Bluetooth gates the UI; a denied notification permission just
        // disables the low-battery notification.
        permissionsGranted = hasBluetoothPermissions(context)
    }
    LaunchedEffect(Unit) {
        val missing = requiredPermissions.filterNot {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }
    LaunchedEffect(permissionsGranted) {
        // First composition with permission, or back from the settings screen.
        if (permissionsGranted) viewModel.refreshDevices()
    }
    // The user can revoke a permission in system settings while the app is
    // backgrounded, so never trust the state from the last composition.
    LifecycleResumeEffect(Unit) {
        permissionsGranted = hasBluetoothPermissions(context)
        onPauseOrDispose {}
    }

    Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            // ------------------------------------------------------------ header
            Header(viewModel)

            Divider()

            // ----------------------------------------------------------- battery
            BatteryRow(viewModel)

            Divider()

            // --------------------------------------------------- noise control
            Spacer(Modifier.height(16.dp))
            Caption("Noise control")
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AncModes.forEach { mode ->
                    val selected = activeAncMode == mode
                    val enabled = isConnected && !isCommandInFlight
                    val onClick = { viewModel.setAncMode(mode) }
                    if (selected) {
                        Button(
                            onClick = onClick,
                            enabled = enabled,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) { Text(mode.displayName.uppercase(), fontSize = CaptionSize) }
                    } else {
                        OutlinedButton(
                            onClick = onClick,
                            enabled = enabled,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground)
                        ) { Text(mode.displayName.uppercase(), fontSize = CaptionSize) }
                    }
                }
            }

            Divider()

            // --------------------------------------------------------- game mode
            Row(
                modifier = Modifier.padding(top = 16.dp).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("GAME MODE", fontSize = CaptionSize, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.weight(1f))
                Switch(
                    checked = isGameModeOn == true,
                    onCheckedChange = { viewModel.setGameMode(it) },
                    enabled = isConnected && !isCommandInFlight,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onBackground,
                        checkedTrackColor = MaterialTheme.colorScheme.secondary,
                        uncheckedThumbColor = MaterialTheme.colorScheme.surfaceVariant,
                        uncheckedTrackColor = MaterialTheme.colorScheme.background,
                        uncheckedBorderColor = MaterialTheme.colorScheme.outline
                    )
                )
            }

            Divider()

            // -------------------------------------------------------- connection
            Spacer(Modifier.height(16.dp))
            if (permissionsGranted) {
                Caption(if (isConnected) "Paired devices" else "Choose a device")
                Spacer(Modifier.height(4.dp))
                DeviceList(viewModel)
            } else {
                Caption("Bluetooth permission")
                Spacer(Modifier.height(4.dp))
                PermissionRationale(
                    onOpenSettings = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            )
                        )
                    }
                )
            }

            if (isConnecting) {
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.onBackground,
                        strokeWidth = 2.dp
                    )
                    Text("CONNECTING", fontSize = CaptionSize, color = MaterialTheme.colorScheme.surfaceVariant)
                }
            }

            Button(
                onClick = {
                    when {
                        isConnected || isConnecting -> viewModel.toggleConnection()
                        else -> selectedDevice?.let { viewModel.connectTo(it) }
                    }
                },
                enabled = permissionsGranted && (isConnected || isConnecting || selectedDevice != null),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(
                    when {
                        isConnecting -> "CANCEL"
                        isConnected -> "DISCONNECT"
                        else -> "CONNECT"
                    },
                    fontSize = CaptionSize,
                    textAlign = TextAlign.Center
                )
            }

            // ------------------------------------------------------------- error
            lastError?.let { message ->
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.dismissError() }) {
                        Text("DISMISS", color = MaterialTheme.colorScheme.surfaceVariant, fontSize = CaptionSize)
                    }
                }
            }

            // ----------------------------------------------------------- monitor
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { viewModel.openProtocolMonitor() }) {
                Text("MONITOR", color = MaterialTheme.colorScheme.surfaceVariant, fontSize = CaptionSize)
            }
        }
    }

    if (showProtocolMonitor) {
        ProtocolMonitorDialog(viewModel)
    }
}

/**
 * Title row plus the connected device's name. Collects [MainScreenViewModel.connectionState]
 * itself so a connection change repaints only this row.
 */
@Composable
private fun Header(viewModel: MainScreenViewModel) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("realme", fontFamily = Doto, fontSize = 28.sp, color = MaterialTheme.colorScheme.onBackground)
        Text(" ● ", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
        Text("buds", fontFamily = Doto, fontSize = 28.sp, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.weight(1f))
        Text(
            when (val state = connectionState) {
                is ConnectionState.Connected -> state.deviceName
                is ConnectionState.Connecting -> "connecting..."
                else -> "offline"
            },
            fontSize = CaptionSize,
            color = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

/**
 * Battery levels for both earbuds and the case, plus the refresh button.
 * Every battery flow is collected here, so a battery tick recomposes this row
 * only - never the whole screen.
 */
@Composable
private fun BatteryRow(viewModel: MainScreenViewModel) {
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val batteryLeft by viewModel.batteryLeft.collectAsStateWithLifecycle()
    val batteryRight by viewModel.batteryRight.collectAsStateWithLifecycle()
    val batteryCase by viewModel.batteryCase.collectAsStateWithLifecycle()
    val chargingLeft by viewModel.batteryChargingLeft.collectAsStateWithLifecycle()
    val chargingRight by viewModel.batteryChargingRight.collectAsStateWithLifecycle()
    val chargingCase by viewModel.batteryChargingCase.collectAsStateWithLifecycle()

    val isConnected = connectionState is ConnectionState.Connected

    Row(
        modifier = Modifier.padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        BatteryBlock("left", batteryLeft, chargingLeft)
        BatteryBlock("right", batteryRight, chargingRight)
        BatteryBlock("case", batteryCase, chargingCase)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { viewModel.refreshBattery() }, enabled = isConnected) {
            Text(
                "↻",
                color = if (isConnected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceVariant,
                fontSize = 18.sp
            )
        }
    }
}

/**
 * Paired-device rows. Each row is keyed by address so Compose keeps its
 * identity when the list changes order or gains a device.
 */
@Composable
private fun DeviceList(viewModel: MainScreenViewModel) {
    val pairedDevices by viewModel.pairedDevices.collectAsStateWithLifecycle()
    val selectedDevice by viewModel.selectedDevice.collectAsStateWithLifecycle()

    pairedDevices.forEach { device ->
        key(device.address) {
            val selected = device == selectedDevice
            TextButton(onClick = { viewModel.selectDevice(device) }) {
                Text(
                    (if (selected) "● " else "○ ") + device.name,
                    color = if (selected) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceVariant,
                    fontSize = 14.sp
                )
            }
        }
    }
}

/**
 * Shown when the Bluetooth permission is missing: why the app needs it and
 * the system-settings path (the only way back after "don't ask again").
 */
@Composable
private fun PermissionRationale(onOpenSettings: () -> Unit) {
    Text(
        "Bluetooth access is needed to find and control your buds. " +
            "Grant it in the app settings and come back.",
        color = MaterialTheme.colorScheme.surfaceVariant,
        fontSize = 12.sp
    )
    Spacer(Modifier.height(8.dp))
    OutlinedButton(
        onClick = onOpenSettings,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onBackground)
    ) {
        Text("OPEN SETTINGS", fontSize = CaptionSize)
    }
}

/**
 * Protocol traffic. Collects [MainScreenViewModel.logEntries] itself so a new
 * log line recomposes the dialog list, not the whole screen.
 */
@Composable
private fun ProtocolMonitorDialog(viewModel: MainScreenViewModel) {
    val logEntries by viewModel.logEntries.collectAsStateWithLifecycle()
    // The controller keeps the last 200 entries; cap here again so the dialog
    // stays bounded even if that buffer is ever raised.
    val entries = remember(logEntries) { logEntries.takeLast(200) }

    AlertDialog(
        onDismissRequest = { viewModel.closeProtocolMonitor() },
        containerColor = MaterialTheme.colorScheme.background,
        titleContentColor = MaterialTheme.colorScheme.onBackground,
        textContentColor = MaterialTheme.colorScheme.onBackground,
        title = {
            Text("PROTOCOL MONITOR", fontFamily = Doto, fontSize = 18.sp, color = MaterialTheme.colorScheme.onBackground)
        },
        text = {
            if (entries.isEmpty()) {
                Text("No traffic yet.", color = MaterialTheme.colorScheme.surfaceVariant, fontSize = 12.sp)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(entries) { entry ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                entry.timestamp,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.surfaceVariant
                            )
                            Text(
                                entry.level,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = logLevelColor(entry.level, MaterialTheme.colorScheme),
                                modifier = Modifier.width(56.dp)
                            )
                            Text(
                                entry.message,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = logLevelColor(entry.level, MaterialTheme.colorScheme),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { viewModel.clearLogs() }) {
                Text("CLEAR", color = MaterialTheme.colorScheme.secondary, fontSize = CaptionSize)
            }
        },
        dismissButton = {
            TextButton(onClick = { viewModel.closeProtocolMonitor() }) {
                Text("CLOSE", color = MaterialTheme.colorScheme.surfaceVariant, fontSize = CaptionSize)
            }
        }
    )
}

/** Mirrors the Windows activity log: TX muted, RX bright, errors red. */
private fun logLevelColor(level: String, colors: ColorScheme): Color = when (level) {
    "TX" -> colors.surfaceVariant
    "RX", "SUCCESS" -> colors.onBackground
    "ERROR" -> colors.secondary
    else -> colors.surfaceVariant
}

/**
 * Runtime permissions to request up front: the Bluetooth set this Android
 * version needs, plus POST_NOTIFICATIONS on Android 13+ for the low-battery
 * notification.
 */
private fun requiredRuntimePermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        requiredBluetoothPermissions() + Manifest.permission.POST_NOTIFICATIONS
    } else {
        requiredBluetoothPermissions()
    }

/**
 * Runtime Bluetooth permissions this Android version needs: the split
 * CONNECT/SCAN pair from Android 12, the legacy pair plus location before it.
 */
private fun requiredBluetoothPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    } else {
        arrayOf(
            Manifest.permission.BLUETOOTH,
            Manifest.permission.BLUETOOTH_ADMIN,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
    }

/** True when every Bluetooth permission this Android version needs is granted. */
private fun hasBluetoothPermissions(context: Context): Boolean =
    requiredBluetoothPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

@Composable
private fun Caption(text: String) {
    Text(text.uppercase(), fontSize = CaptionSize, color = MaterialTheme.colorScheme.surfaceVariant)
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(1.dp).background(MaterialTheme.colorScheme.outline))
}

@Composable
private fun BatteryBlock(label: String, level: Int?, charging: Boolean) {
    Column {
        Text(
            level?.toString() ?: "--",
            fontFamily = Doto,
            fontSize = 36.sp,
            color = MaterialTheme.colorScheme.onBackground
        )
        Row {
            Text(label.uppercase(), fontSize = CaptionSize, color = MaterialTheme.colorScheme.surfaceVariant)
            if (charging) {
                Text(
                    "•",
                    fontSize = CaptionSize,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}
