package com.example.realmebuds.ui.main

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import com.example.realmebuds.R
import com.example.realmebuds.bluetooth.ConnectionState
import com.example.realmebuds.protocol.RealmeProtocol

// Nothing-style tokens: pure black, white type, red accent, one gray.
private val NothingBlack = Color(0xFF000000)
private val NothingWhite = Color(0xFFFFFFFF)
private val NothingGray = Color(0xFF8A8A8A)
private val NothingLine = Color(0xFF2A2A2A)
private val NothingRed = Color(0xFFD71921)

private val Doto = FontFamily(Font(R.font.doto))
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
    val lastError by viewModel.lastError.collectAsStateWithLifecycle()

    val isConnected = connectionState is ConnectionState.Connected

    // Bluetooth permissions (required before any device access).
    val requiredPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }
    }
    var permissionsGranted by remember {
        mutableStateOf(
            requiredPermissions.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionsGranted = results.values.all { it }
        if (permissionsGranted) viewModel.refreshDevices()
    }
    LaunchedEffect(Unit) {
        if (!permissionsGranted) permissionLauncher.launch(requiredPermissions)
        else viewModel.refreshDevices()
    }

    Box(modifier = modifier.fillMaxSize().background(NothingBlack)) {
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
                    val onClick = { viewModel.setAncMode(mode) }
                    if (selected) {
                        Button(
                            onClick = onClick,
                            enabled = isConnected,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NothingWhite,
                                contentColor = NothingBlack
                            )
                        ) { Text(mode.displayName.uppercase(), fontSize = CaptionSize) }
                    } else {
                        OutlinedButton(
                            onClick = onClick,
                            enabled = isConnected,
                            border = BorderStroke(1.dp, NothingLine),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = NothingWhite)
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
                Text("GAME MODE", fontSize = CaptionSize, color = NothingGray, modifier = Modifier.weight(1f))
                Switch(
                    checked = isGameModeOn == true,
                    onCheckedChange = { viewModel.setGameMode(it) },
                    enabled = isConnected,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = NothingWhite,
                        checkedTrackColor = NothingRed,
                        uncheckedThumbColor = NothingGray,
                        uncheckedTrackColor = NothingBlack,
                        uncheckedBorderColor = NothingLine
                    )
                )
            }

            Divider()

            // -------------------------------------------------------- connection
            Spacer(Modifier.height(16.dp))
            Caption(if (isConnected) "Paired devices" else "Choose a device")
            Spacer(Modifier.height(4.dp))
            DeviceList(viewModel)

            Button(
                onClick = {
                    if (isConnected) viewModel.toggleConnection()
                    else selectedDevice?.let { viewModel.connectTo(it) }
                },
                enabled = isConnected || selectedDevice != null,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NothingWhite,
                    contentColor = NothingBlack
                )
            ) {
                Text(
                    if (isConnected) "DISCONNECT" else "CONNECT",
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
                        color = NothingRed,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.dismissError() }) {
                        Text("DISMISS", color = NothingGray, fontSize = CaptionSize)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
        }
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
        Text("realme", fontFamily = Doto, fontSize = 28.sp, color = NothingWhite)
        Text(" ● ", fontSize = 12.sp, color = NothingRed)
        Text("buds", fontFamily = Doto, fontSize = 28.sp, color = NothingWhite)
        Spacer(Modifier.weight(1f))
        Text(
            when (val state = connectionState) {
                is ConnectionState.Connected -> state.deviceName
                is ConnectionState.Connecting -> "connecting..."
                else -> "offline"
            },
            fontSize = CaptionSize,
            color = NothingGray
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
            Text("↻", color = if (isConnected) NothingWhite else NothingGray, fontSize = 18.sp)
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
                    color = if (selected) NothingWhite else NothingGray,
                    fontSize = 14.sp
                )
            }
        }
    }
}

@Composable
private fun Caption(text: String) {
    Text(text.uppercase(), fontSize = CaptionSize, color = NothingGray)
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(1.dp).background(NothingLine))
}

@Composable
private fun BatteryBlock(label: String, level: Int?, charging: Boolean) {
    Column {
        Text(
            level?.toString() ?: "--",
            fontFamily = Doto,
            fontSize = 36.sp,
            color = NothingWhite
        )
        Row {
            Text(label.uppercase(), fontSize = CaptionSize, color = NothingGray)
            if (charging) {
                Text(
                    "•",
                    fontSize = CaptionSize,
                    color = NothingRed,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
    }
}
