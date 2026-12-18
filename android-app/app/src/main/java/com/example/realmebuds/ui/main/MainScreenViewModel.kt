package com.example.realmebuds.ui.main

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.realmebuds.bluetooth.BluetoothController
import com.example.realmebuds.bluetooth.BluetoothDeviceItem
import com.example.realmebuds.bluetooth.ConnectionState
import com.example.realmebuds.bluetooth.LogEntry
import com.example.realmebuds.bluetooth.ReconnectPolicy
import com.example.realmebuds.protocol.RealmeProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A command the user just sent whose confirming state update has not arrived
 * yet. Carrying the expected state lets the collector clear the in-flight flag
 * only on the real confirmation instead of on any state change.
 */
private sealed interface PendingCommand {
    data class Anc(val mode: RealmeProtocol.AncMode) : PendingCommand
    data class Game(val enabled: Boolean) : PendingCommand
}

class MainScreenViewModel(application: Application) : AndroidViewModel(application) {

    val bluetoothController = BluetoothController(application.applicationContext)

    /** Survives restarts: the last device the user connected to. */
    private val prefs = application.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val connectionState: StateFlow<ConnectionState> = bluetoothController.connectionState
    val activeAncMode: StateFlow<RealmeProtocol.AncMode?> = bluetoothController.activeAncMode
    val isGameModeOn: StateFlow<Boolean?> = bluetoothController.isGameModeOn
    val logEntries: StateFlow<List<LogEntry>> = bluetoothController.logEntries

    private val _pairedDevices = MutableStateFlow<List<BluetoothDeviceItem>>(emptyList())
    val pairedDevices: StateFlow<List<BluetoothDeviceItem>> = _pairedDevices.asStateFlow()

    private val _selectedDevice = MutableStateFlow<BluetoothDeviceItem?>(null)
    val selectedDevice: StateFlow<BluetoothDeviceItem?> = _selectedDevice.asStateFlow()

    // Live battery levels from BluetoothController
    val batteryLeft: StateFlow<Int?> = bluetoothController.batteryLeft
    val batteryRight: StateFlow<Int?> = bluetoothController.batteryRight
    val batteryCase: StateFlow<Int?> = bluetoothController.batteryCase
    val batteryChargingLeft: StateFlow<Boolean> = bluetoothController.batteryChargingLeft
    val batteryChargingRight: StateFlow<Boolean> = bluetoothController.batteryChargingRight
    val batteryChargingCase: StateFlow<Boolean> = bluetoothController.batteryChargingCase

    // ------------------------------------------------------------------
    // UI-only state (derived from the Bluetooth layer, never replaces it)
    // ------------------------------------------------------------------

    /**
     * The most recent connection error. Stays visible after the controller falls
     * back to [ConnectionState.Disconnected] so failures are not silently lost;
     * cleared as soon as a new attempt starts or a connection succeeds.
     */
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** True while [refreshDevices] is querying the bonded-device list. */
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    /**
     * The command (ANC / game mode) currently awaiting confirmation, or null.
     * Matched against the controller's state flows so the in-flight flag
     * clears when the earbuds actually report the requested state.
     */
    private val _pendingCommand = MutableStateFlow<PendingCommand?>(null)

    /**
     * True while a command (ANC / game mode) is waiting for the earbuds to
     * confirm. Cleared when the corresponding state confirms, or on timeout.
     */
    private val _isCommandInFlight = MutableStateFlow(false)
    val isCommandInFlight: StateFlow<Boolean> = _isCommandInFlight.asStateFlow()

    private var commandTimeoutJob: Job? = null

    /** The bounded auto-reconnect loop, if one is running. */
    private var reconnectJob: Job? = null

    // Dialog sheets visibility
    private val _showDeviceDialog = MutableStateFlow(false)
    val showDeviceDialog: StateFlow<Boolean> = _showDeviceDialog.asStateFlow()

    private val _showHelpDialog = MutableStateFlow(false)
    val showHelpDialog: StateFlow<Boolean> = _showHelpDialog.asStateFlow()

    private val _showProtocolMonitor = MutableStateFlow(false)
    val showProtocolMonitor: StateFlow<Boolean> = _showProtocolMonitor.asStateFlow()

    init {
        refreshDevices()

        // Remembered device: retry it in the background, bounded by
        // ReconnectPolicy, as long as it is still bonded.
        val lastAddress = prefs.getString(KEY_LAST_ADDRESS, null)
        if (lastAddress != null) {
            viewModelScope.launch {
                val bonded = withContext(Dispatchers.IO) {
                    bluetoothController.getPairedDevices().any { it.address == lastAddress }
                }
                if (bonded) startAutoReconnect(lastAddress)
            }
        }

        viewModelScope.launch {
            connectionState.collect { state ->
                when (state) {
                    is ConnectionState.Error -> _lastError.value = state.message
                    // Starting (or having) a connection resets any previous failure.
                    is ConnectionState.Connecting -> _lastError.value = null
                    is ConnectionState.Connected -> _lastError.value = null
                    // Keep the last error visible after the drop to Disconnected.
                    ConnectionState.Disconnected -> Unit
                }
            }
        }

        viewModelScope.launch {
            combine(activeAncMode, isGameModeOn) { anc, game -> anc to game }.collect { (anc, game) ->
                // Clear the in-flight flag only when the pending command's
                // expected state arrives; the timeout below is just a fallback.
                when (val pending = _pendingCommand.value) {
                    is PendingCommand.Anc -> if (anc == pending.mode) clearPendingCommand()
                    is PendingCommand.Game -> if (game == pending.enabled) clearPendingCommand()
                    null -> Unit
                }
            }
        }
    }

    fun refreshDevices() {
        viewModelScope.launch {
            _isScanning.value = true
            val devices = try {
                withContext(Dispatchers.IO) {
                    bluetoothController.getPairedDevices()
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                emptyList()
            } finally {
                _isScanning.value = false
            }
            _pairedDevices.value = devices
            if (_selectedDevice.value == null && devices.isNotEmpty()) {
                _selectedDevice.value = devices.first()
            }
        }
    }

    fun selectDevice(device: BluetoothDeviceItem) {
        _selectedDevice.value = device
    }

    fun toggleConnection() {
        // A manual connect/disconnect wins over the auto-retry loop.
        reconnectJob?.cancel()
        val current = connectionState.value
        if (current is ConnectionState.Connected || current is ConnectionState.Connecting) {
            bluetoothController.disconnect()
        } else {
            val target = selectedDevice.value
            if (target != null) {
                rememberDevice(target.address)
                bluetoothController.connect(target.address)
            } else {
                _showDeviceDialog.value = true
            }
        }
    }

    fun connectTo(device: BluetoothDeviceItem) {
        reconnectJob?.cancel()
        _selectedDevice.value = device
        rememberDevice(device.address)
        bluetoothController.connect(device.address)
        _showDeviceDialog.value = false
    }

    /**
     * Retries [address] with backoff until it connects or the 60 s budget is
     * spent (see [ReconnectPolicy]). Cancelled by any manual connect or
     * disconnect.
     */
    fun startAutoReconnect(address: String) {
        reconnectJob?.cancel()
        val current = connectionState.value
        // A manual attempt started in the meantime wins over the remembered device.
        if (current is ConnectionState.Connected || current is ConnectionState.Connecting) return
        reconnectJob = viewModelScope.launch {
            var lastDelay = 0L
            val start = SystemClock.elapsedRealtime()
            while (true) {
                val job = bluetoothController.connect(address)
                job.join()
                if (connectionState.value is ConnectionState.Connected) return@launch
                val d = ReconnectPolicy.nextRetryDelay(SystemClock.elapsedRealtime() - start, lastDelay) ?: return@launch
                lastDelay = d
                delay(d)
            }
        }
    }

    /** Remembers the target so the next launch can reconnect to it. */
    private fun rememberDevice(address: String) {
        prefs.edit().putString(KEY_LAST_ADDRESS, address).apply()
    }

    /** Re-reads the battery levels of the connected earbuds / case. */
    fun refreshBattery() {
        bluetoothController.queryBattery()
    }

    /** Manually hides the current error banner. */
    fun dismissError() {
        _lastError.value = null
    }

    fun setAncMode(mode: RealmeProtocol.AncMode) {
        // Mark before sending: the confirmation can arrive before this
        // function returns on a fast link.
        if (activeAncMode.value != mode) markCommandInFlight(PendingCommand.Anc(mode))
        bluetoothController.setAncMode(mode)
    }

    fun setGameMode(enabled: Boolean) {
        if (isGameModeOn.value != enabled) markCommandInFlight(PendingCommand.Game(enabled))
        bluetoothController.setGameMode(enabled)
    }

    fun openDeviceDialog() { _showDeviceDialog.value = true }
    fun closeDeviceDialog() { _showDeviceDialog.value = false }

    fun openHelpDialog() { _showHelpDialog.value = true }
    fun closeHelpDialog() { _showHelpDialog.value = false }

    fun openProtocolMonitor() { _showProtocolMonitor.value = true }
    fun closeProtocolMonitor() { _showProtocolMonitor.value = false }

    fun clearLogs() {
        bluetoothController.clearLogs()
    }

    private fun markCommandInFlight(command: PendingCommand) {
        setPendingCommand(command)
        commandTimeoutJob?.cancel()
        commandTimeoutJob = viewModelScope.launch {
            delay(COMMAND_TIMEOUT_MS)
            // Fallback only: the earbuds never confirmed this command.
            if (_pendingCommand.value == command) setPendingCommand(null)
        }
    }

    private fun clearPendingCommand() {
        commandTimeoutJob?.cancel()
        commandTimeoutJob = null
        setPendingCommand(null)
    }

    private fun setPendingCommand(command: PendingCommand?) {
        _pendingCommand.value = command
        _isCommandInFlight.value = command != null
    }

    override fun onCleared() {
        super.onCleared()
        // Terminal teardown: closes the socket and cancels the controller's
        // whole coroutine scope, so nothing outlives the ViewModel.
        bluetoothController.shutdown()
    }

    private companion object {
        /** Fallback clear for a command the earbuds never confirm. */
        const val COMMAND_TIMEOUT_MS = 2_500L

        /** SharedPreferences key holding the last connected device address. */
        const val KEY_LAST_ADDRESS = "last_address"
    }
}
