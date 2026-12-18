package com.example.realmebuds.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import com.example.realmebuds.protocol.RealmeProtocol
import com.example.realmebuds.protocol.RealmeProtocol.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Longest single wait on the stream reader's queue; bounds how late an
 * end-of-stream is noticed. The wait itself is blocking, not a poll.
 */
private const val WAIT_SLICE_MS = 100L

data class BluetoothDeviceItem(
    val name: String,
    val address: String
)

data class LogEntry(
    val timestamp: String,
    val level: String,
    val message: String
)

sealed class ConnectionState {
    object Disconnected : ConnectionState()
    data class Connecting(val deviceName: String) : ConnectionState()
    data class Connected(val deviceName: String, val address: String) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

class BluetoothController(private val context: Context) {

    companion object {
        // Standard Bluetooth Serial Port Profile (SPP) UUID
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /** Upper bound for the blocking RFCOMM connect attempt. */
        const val CONNECT_TIMEOUT_MS = 8_000L

        /** How long to wait for the first response byte. */
        const val RESPONSE_TIMEOUT_MS = 1_200L

        /** Return once the stream has been quiet for this long. */
        const val RESPONSE_IDLE_MS = 120L

        /** Low-battery notification threshold (percent). */
        const val LOW_BATTERY_PCT = 20

        /** A device re-arms the notification once it recovers to this. */
        const val LOW_BATTERY_REARM_PCT = 25

        /** Battery poll interval while connected. */
        const val BATTERY_POLL_INTERVAL_MS = 8_000L

        /** Startup drain: stop after this much silence... */
        const val DRAIN_IDLE_MS = 100L

        /** ...or after this much time in total, whichever comes first. */
        const val DRAIN_TOTAL_MS = 500L
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter

    /**
     * Owns every coroutine this controller starts. A [SupervisorJob] keeps one
     * failed transaction (or command) from cancelling the others, and
     * [shutdown] cancels the whole scope when the ViewModel goes away.
     */
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * Serialises every write+read pair on the single shared RFCOMM socket.
     * `setGameMode()`, `setAncMode()`, `queryBattery()` and the 8 s battery
     * poll all run on independent coroutines; without this lock two of them
     * could interleave their bytes and steal each other's responses.
     * Every full transaction (packet build -> write -> read) runs under it.
     */
    private val ioMutex = Mutex()

    /**
     * The live RFCOMM socket. Volatile because [disconnect] and [shutdown]
     * close it from another thread to unblock a wedged read or write.
     */
    @Volatile
    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var inputStream: InputStream? = null

    /**
     * Blocking reader for [inputStream] (see [StreamReader]). Replaced on
     * every connect and cleared by [disconnectInternal]; volatile because
     * [disconnect] and the reader thread itself look at it outside [ioMutex].
     */
    @Volatile
    private var streamReader: StreamReader? = null

    /**
     * Monotonic 0..255 transfer id. The *current* value goes into the packet,
     * then it advances with `(x + 1) and 0xFF` after **every write attempt**,
     * success or not — for commands and battery queries alike, matching the
     * Windows controller (`t200x_core.py`). Only mutated under [ioMutex].
     */
    private var transferId: Int = 0

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _activeAncMode = MutableStateFlow<RealmeProtocol.AncMode?>(null)
    val activeAncMode: StateFlow<RealmeProtocol.AncMode?> = _activeAncMode.asStateFlow()

    private val _isGameModeOn = MutableStateFlow<Boolean?>(null)
    val isGameModeOn: StateFlow<Boolean?> = _isGameModeOn.asStateFlow()

    private val _batteryLeft = MutableStateFlow<Int?>(null)
    val batteryLeft: StateFlow<Int?> = _batteryLeft.asStateFlow()

    private val _batteryRight = MutableStateFlow<Int?>(null)
    val batteryRight: StateFlow<Int?> = _batteryRight.asStateFlow()

    private val _batteryCase = MutableStateFlow<Int?>(null)
    val batteryCase: StateFlow<Int?> = _batteryCase.asStateFlow()

    private val _batteryChargingLeft = MutableStateFlow(false)
    val batteryChargingLeft: StateFlow<Boolean> = _batteryChargingLeft.asStateFlow()

    private val _batteryChargingRight = MutableStateFlow(false)
    val batteryChargingRight: StateFlow<Boolean> = _batteryChargingRight.asStateFlow()

    private val _batteryChargingCase = MutableStateFlow(false)
    val batteryChargingCase: StateFlow<Boolean> = _batteryChargingCase.asStateFlow()

    /**
     * Last good per-device battery state. Partial frames merge into it, so a
     * frame reporting only the case never blanks the earbuds. Guarded by
     * [ioMutex] like every other transaction-side field.
     */
    private var batteryState = RealmeProtocol.BatteryState(null, null, null, false, false, false)

    /**
     * Per-device latch for the low-battery notification: disarmed when a
     * device drops below [LOW_BATTERY_PCT], re-armed after it recovers to
     * [LOW_BATTERY_REARM_PCT]. Guarded by [ioMutex] like [batteryState].
     */
    private val lowBatteryArmed = mutableMapOf("left" to true, "right" to true, "case" to true)

    private val notificationHelper = NotificationHelper(context)

    private var batteryPollJob: Job? = null

    /**
     * Number of user commands (ANC / game mode) queued or running. The
     * battery poll backs off while it is non-zero, so a command never has
     * to queue behind a poll on the shared socket.
     */
    private val pendingUserCommands = AtomicInteger(0)

    private val _logEntries = MutableStateFlow<List<LogEntry>>(emptyList())
    val logEntries: StateFlow<List<LogEntry>> = _logEntries.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    /** Result of a bounded RFCOMM connect attempt. */
    private sealed interface ConnectOutcome {
        object Success : ConnectOutcome
        object TimedOut : ConnectOutcome
        data class Failed(val reason: String) : ConnectOutcome
    }

    fun log(level: String, message: String) {
        // The list update is atomic via update(); only the shared
        // SimpleDateFormat still needs a lock (it is not thread-safe and
        // log() runs on the reader thread as well as on transaction threads).
        val timestamp = synchronized(timeFormat) { timeFormat.format(Date()) }
        val entry = LogEntry(
            timestamp = timestamp,
            level = level,
            message = message
        )
        _logEntries.update { (it + entry).takeLast(200) }
    }

    fun clearLogs() {
        _logEntries.value = emptyList()
    }

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDeviceItem> {
        val adapter = bluetoothAdapter ?: return emptyList()
        return try {
            adapter.bondedDevices?.map { device ->
                BluetoothDeviceItem(
                    // A per-device name lookup failure must not blank the list.
                    name = deviceNameOrUnknown(device),
                    address = device.address
                )
            }?.sortedWith(compareByDescending<BluetoothDeviceItem> {
                val n = it.name.lowercase()
                n.contains("realme") || n.contains("buds") || n.contains("t200") || n.contains("t300") || n.contains("t100")
            }.thenBy { it.name }) ?: emptyList()
        } catch (e: SecurityException) {
            log("ERROR", "Bluetooth permission not granted: ${e.message}")
            emptyList()
        }
    }

    /** One device's display name; a SecurityException here keeps the others. */
    private fun deviceNameOrUnknown(device: BluetoothDevice): String =
        try {
            device.name ?: "Unknown Device"
        } catch (e: SecurityException) {
            "Unknown Device"
        }

    /**
     * Starts a connect attempt and returns its [Job] so callers can await the
     * outcome (auto-reconnect joins it before retrying).
     */
    @SuppressLint("MissingPermission")
    fun connect(address: String): Job = scope.launch {
        val adapter = bluetoothAdapter
        if (adapter == null) {
            _connectionState.value = ConnectionState.Error("Bluetooth is disabled or not available")
            log("ERROR", "Bluetooth is disabled or not available")
            return@launch
        }
        // isEnabled itself needs BLUETOOTH_CONNECT on Android 12+, and the
        // permission can be revoked while the app is in the background.
        val adapterEnabled = try {
            adapter.isEnabled
        } catch (e: SecurityException) {
            log("ERROR", "Bluetooth permission not granted: ${e.message}")
            false
        }
        if (!adapterEnabled) {
            _connectionState.value = ConnectionState.Error("Bluetooth is disabled or not available")
            log("ERROR", "Bluetooth is disabled or not available")
            return@launch
        }

        // Tear down any previous session without racing in-flight transactions.
        ioMutex.withLock { disconnectInternal(silent = true) }

        val device: BluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (e: Exception) {
            _connectionState.value = ConnectionState.Error("Invalid device address: $address")
            log("ERROR", "Invalid device address: $address")
            return@launch
        }

        val deviceName = try { device.name ?: address } catch (e: SecurityException) { address }
        _connectionState.value = ConnectionState.Connecting(deviceName)
        log("INFO", "Connecting to $deviceName ($address)...")

        try {
            // Try standard SPP RFCOMM socket first, insecure RFCOMM as fallback.
            val newSocket: BluetoothSocket = try {
                device.createRfcommSocketToServiceRecord(SPP_UUID)
            } catch (e: Exception) {
                try {
                    device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                } catch (e2: Exception) {
                    failConnect(deviceName, "could not create an RFCOMM socket")
                    return@launch
                }
            }

            // Published under the lock like every other socket access, and
            // before connecting so a concurrent disconnect() can close it.
            ioMutex.withLock { socket = newSocket }

            when (val outcome = connectWithTimeout(newSocket)) {
                ConnectOutcome.Success -> Unit
                ConnectOutcome.TimedOut -> {
                    failConnect(
                        deviceName,
                        "connection timed out after ${CONNECT_TIMEOUT_MS / 1000} seconds — " +
                            "make sure the earbuds are in range and not connected elsewhere"
                    )
                    return@launch
                }
                is ConnectOutcome.Failed -> {
                    failConnect(deviceName, outcome.reason)
                    return@launch
                }
            }

            // The user may have disconnected (or started another connect)
            // while the socket was negotiating — bail out and release it.
            // Publication of the streams + startup drain happens under the
            // same mutex as every write+read, so a command issued the
            // instant we go Connected can never race the drain.
            val ready = ioMutex.withLock {
                if (socket !== newSocket || _connectionState.value !is ConnectionState.Connecting) {
                    closeQuietly(newSocket)
                    false
                } else {
                    val stream = newSocket.inputStream
                    outputStream = newSocket.outputStream
                    inputStream = stream
                    // The only reader of the stream: blocking reads run on
                    // its thread so transactions can bound their waits
                    // without polling available().
                    streamReader = StreamReader(stream, ::onStreamEnded).also { it.start() }

                    _connectionState.value = ConnectionState.Connected(deviceName, address)
                    log("INFO", "Connected to $deviceName successfully!")

                    // Drain initial startup bytes
                    drainStartupTraffic()
                    true
                }
            }
            if (!ready) return@launch

            if (_connectionState.value is ConnectionState.Connected) {
                startBatteryPolling()
            }

        } catch (e: Exception) {
            failConnect(deviceName, e.message ?: "unexpected ${e.javaClass.simpleName}")
        }
    }

    /**
     * Runs the blocking [BluetoothSocket.connect] on a worker thread and gives
     * up after [CONNECT_TIMEOUT_MS]. On timeout the socket is closed so the
     * blocked native connect() call is unblocked and cannot leak.
     */
    private suspend fun connectWithTimeout(sock: BluetoothSocket): ConnectOutcome {
        val attempt: Deferred<ConnectOutcome> = scope.async(Dispatchers.IO) {
            try {
                sock.connect()
                ConnectOutcome.Success
            } catch (e: Exception) {
                ConnectOutcome.Failed(e.message ?: "connection was refused")
            }
        }

        val outcome = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { attempt.await() }
            ?: ConnectOutcome.TimedOut

        if (outcome != ConnectOutcome.Success) {
            // Cancelling alone does not interrupt a blocked native connect();
            // closing the socket does.
            attempt.cancel()
            closeQuietly(sock)
        }
        return outcome
    }

    /**
     * Resets state to Disconnected and surfaces a human-readable [reason].
     * If the user already disconnected on purpose, that takes precedence and
     * no error banner is shown.
     */
    private suspend fun failConnect(deviceName: String, reason: String) {
        val userDisconnected = _connectionState.value is ConnectionState.Disconnected
        ioMutex.withLock { disconnectInternal(silent = true) }
        if (userDisconnected) return
        val message = "Could not connect to $deviceName: $reason"
        _connectionState.value = ConnectionState.Error(message)
        log("ERROR", message)
    }

    fun disconnect() {
        // Mark the reader's end as expected, then close first: this unblocks
        // a wedged read or write, so the teardown below is never stuck
        // waiting on ioMutex. disconnectInternal() closes again harmlessly
        // and resets all state.
        streamReader?.stop()
        closeQuietly(socket)
        scope.launch {
            ioMutex.withLock { disconnectInternal(silent = false) }
        }
    }

    /**
     * Terminal teardown for the whole controller: stops the battery poll,
     * closes the socket and cancels [scope], so no coroutine outlives the
     * ViewModel. Called from `MainScreenViewModel.onCleared()`.
     */
    fun shutdown() {
        batteryPollJob?.cancel()
        // Closing the socket unblocks any wedged write/read; the scope cancel
        // then stops the coroutines that were waiting on it.
        closeQuietly(socket)
        scope.cancel()
    }

    private fun disconnectInternal(silent: Boolean = false) {
        batteryPollJob?.cancel()
        batteryPollJob = null

        streamReader?.stop()
        streamReader = null

        try {
            outputStream?.close()
            inputStream?.close()
            socket?.close()
        } catch (ignored: Exception) {}

        socket = null
        outputStream = null
        inputStream = null

        _connectionState.value = ConnectionState.Disconnected
        _activeAncMode.value = null
        _isGameModeOn.value = null
        _batteryLeft.value = null
        _batteryRight.value = null
        _batteryCase.value = null
        _batteryChargingLeft.value = false
        _batteryChargingRight.value = false
        _batteryChargingCase.value = false
        batteryState = RealmeProtocol.BatteryState(null, null, null, false, false, false)

        if (!silent) {
            log("INFO", "Disconnected from device")
        }
    }

    private fun closeQuietly(sock: BluetoothSocket?) {
        try {
            sock?.close()
        } catch (ignored: Exception) {}
    }

    /**
     * Drains unsolicited startup bytes after connecting: discards data until
     * the stream has been quiet for [DRAIN_IDLE_MS] or [DRAIN_TOTAL_MS]
     * elapsed. Runs while holding ioMutex, like every other read.
     */
    private fun drainStartupTraffic() {
        streamReader?.drain(DRAIN_IDLE_MS, DRAIN_TOTAL_MS)
    }

    /**
     * Reads a response without blocking for the whole timeout:
     * * wait up to [timeoutMs] for the first byte,
     * * then return once [idleMs] pass with no new data.
     *
     * The blocking read itself runs on [StreamReader]; this only waits for
     * its chunks, so there is no `available()` polling. The deadline
     * guarantees it can never block forever.
     *
     * @return the bytes read, or an empty array when not connected or the
     * stream has ended.
     */
    private fun readResponse(
        timeoutMs: Long = RESPONSE_TIMEOUT_MS,
        idleMs: Long = RESPONSE_IDLE_MS
    ): ByteArray = streamReader?.readResponse(timeoutMs, idleMs) ?: ByteArray(0)

    /**
     * Handles a [StreamReader] ending on its own (link lost or peer closed):
     * tears the session down if that reader is still the live one, since a
     * reconnect may already have replaced it.
     */
    private fun onStreamEnded(reader: StreamReader, error: IOException?) {
        if (error != null) {
            log("ERROR", "Read error: ${error.message ?: "I/O error"}")
        } else {
            log("WARN", "Connection closed by the device")
        }
        scope.launch {
            ioMutex.withLock {
                if (streamReader === reader) {
                    disconnectInternal(silent = false)
                }
            }
        }
    }

    /**
     * The only reader of the RFCOMM stream.
     *
     * The public [BluetoothSocket] API exposes no read timeout, so a
     * blocking `read()` on a transaction thread could wait forever while
     * holding [ioMutex]. This daemon thread performs the blocking reads
     * instead and hands every chunk to transactions through [chunks];
     * [readResponse] and [drain] keep their timeout/idle semantics by
     * waiting on that queue instead of polling `available()`.
     */
    private class StreamReader(
        private val stream: InputStream,
        private val onEnded: (StreamReader, IOException?) -> Unit
    ) {
        private val chunks = LinkedBlockingQueue<ByteArray>()

        @Volatile
        private var ended = false

        @Volatile
        private var stopping = false

        private val thread = Thread {
            val buffer = ByteArray(1024)
            var error: IOException? = null
            try {
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read > 0) chunks.offer(buffer.copyOf(read))
                }
            } catch (e: IOException) {
                error = e
            } finally {
                ended = true
                if (!stopping) onEnded(this, error)
            }
        }

        fun start() {
            thread.isDaemon = true
            thread.name = "realmebuds-stream-reader"
            thread.start()
        }

        /** Marks the end as expected (disconnect); no link-loss report. */
        fun stop() {
            stopping = true
            thread.interrupt()
        }

        /**
         * Waits up to [timeoutMs] for the first byte, then returns once
         * [idleMs] pass with no new data (or the stream ends).
         */
        fun readResponse(timeoutMs: Long, idleMs: Long): ByteArray {
            val out = ByteArrayOutputStream()
            val start = SystemClock.elapsedRealtime()
            var lastByteAt = start
            var receivedAny = false
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (now - start >= timeoutMs) break
                if (receivedAny && now - lastByteAt >= idleMs) break
                if (ended && chunks.isEmpty()) break
                val waitMs = if (receivedAny) {
                    minOf(timeoutMs - (now - start), idleMs - (now - lastByteAt))
                } else {
                    timeoutMs - (now - start)
                }
                val chunk = chunks.poll(waitMs.coerceIn(1, WAIT_SLICE_MS), TimeUnit.MILLISECONDS)
                    ?: continue
                out.write(chunk)
                receivedAny = true
                lastByteAt = SystemClock.elapsedRealtime()
            }
            return out.toByteArray()
        }

        /** Discards data until [idleMs] quiet or [totalMs] elapsed. */
        fun drain(idleMs: Long, totalMs: Long) {
            val start = SystemClock.elapsedRealtime()
            var lastByteAt = start
            while (true) {
                val now = SystemClock.elapsedRealtime()
                if (now - start >= totalMs || now - lastByteAt >= idleMs || ended) break
                val waitMs = minOf(totalMs - (now - start), idleMs - (now - lastByteAt))
                if (chunks.poll(waitMs.coerceIn(1, WAIT_SLICE_MS), TimeUnit.MILLISECONDS) != null) {
                    lastByteAt = SystemClock.elapsedRealtime()
                }
            }
        }
    }

    fun setGameMode(enabled: Boolean) {
        // Counted before launching so the poll backs off immediately, even
        // before this coroutine gets scheduled.
        pendingUserCommands.incrementAndGet()
        scope.launch {
            try {
                val desc = "Game Mode ${if (enabled) "ON" else "OFF"}"
                val resp = executeTransaction(desc, RealmeProtocol.CMD_SWITCH) { id ->
                    RealmeProtocol.makeGameModePacket(enabled, id)
                }
                if (resp != null) {
                    _isGameModeOn.value = enabled
                    log("SUCCESS", "$desc confirmed by earbuds!")
                }
            } finally {
                pendingUserCommands.decrementAndGet()
            }
        }
    }

    fun setAncMode(mode: RealmeProtocol.AncMode) {
        pendingUserCommands.incrementAndGet()
        scope.launch {
            try {
                val desc = "ANC: ${mode.displayName}"
                val resp = executeTransaction(desc, RealmeProtocol.CMD_NOISE) { id ->
                    RealmeProtocol.makeAncPacket(mode.value, id)
                }
                if (resp != null) {
                    _activeAncMode.value = mode
                    log("SUCCESS", "${mode.displayName} confirmed by earbuds!")
                }
            } finally {
                pendingUserCommands.decrementAndGet()
            }
        }
    }

    fun queryBattery() {
        scope.launch {
            queryBatteryInternal()
        }
    }

    private fun startBatteryPolling() {
        batteryPollJob?.cancel()
        batteryPollJob = scope.launch {
            delay(500)
            while (_connectionState.value is ConnectionState.Connected) {
                // Yield to user commands: they must never queue behind a
                // poll on the shared socket.
                if (pendingUserCommands.get() > 0) {
                    delay(250)
                    continue
                }
                // Fixed cadence: the query time counts towards the interval.
                val t0 = SystemClock.elapsedRealtime()
                queryBatteryInternal()
                val elapsed = SystemClock.elapsedRealtime() - t0
                delay((BATTERY_POLL_INTERVAL_MS - elapsed).coerceAtLeast(0))
            }
        }
    }

    private suspend fun queryBatteryInternal() {
        executeTransaction("Battery Query", RealmeProtocol.CMD_BATTERY) { id ->
            RealmeProtocol.makeBatteryQueryPacket(id)
        }
    }

    /**
     * Runs one full transaction — build the packet with the current transfer
     * id, write it, read until the matching ack — atomically behind
     * [ioMutex], so a battery poll can never overlap a user command on the
     * shared socket.
     *
     * @param command the TL command being sent; its response is expected as
     *   `command | 0x8000` echoed with the transfer id used in the request.
     * @return the matched response payload, or `null` when not connected / no
     *   matching answer.
     */
    private suspend fun executeTransaction(
        description: String,
        command: Int,
        buildPacket: (transferId: Int) -> ByteArray
    ): ByteArray? {
        if (_connectionState.value !is ConnectionState.Connected) {
            log("ERROR", "Cannot send [$description]: Not connected")
            return null
        }
        return ioMutex.withLock {
            // Re-check: the connection may have dropped while we waited.
            if (_connectionState.value !is ConnectionState.Connected) {
                log("ERROR", "Cannot send [$description]: Not connected")
                return@withLock null
            }
            val id = transferId
            val packet = buildPacket(id)
            log("TX", "[$description] ${packet.toHexString()}")
            sendPacketInternal(packet, expectedCommand = command or 0x8000, expectedId = id)
        }
    }

    /**
     * Writes [packet] and reads until a frame answering [expectedCommand] with
     * [expectedId] arrives (or the response timeout expires). Must be called
     * while holding [ioMutex]; guards against a null/closed stream and against
     * writing after a disconnect.
     *
     * Stale acks and battery notifications never confirm the request, and
     * every non-empty read is still offered to the battery parser so an
     * asynchronous battery frame is not lost while waiting for the ack.
     *
     * @return the matching payload, or `null` on timeout / I/O error.
     */
    private fun sendPacketInternal(packet: ByteArray, expectedCommand: Int, expectedId: Int): ByteArray? {
        if (_connectionState.value !is ConnectionState.Connected) return null
        val out = outputStream ?: return null
        if (streamReader == null) return null

        return try {
            try {
                out.write(packet)
                out.flush()
            } finally {
                // transfer_id rule (kept in sync with t200x_core.py): the id
                // used in the packet is advanced after every write attempt,
                // whether or not the write (or the response) succeeded.
                transferId = (transferId + 1) and 0xFF
            }

            val match = readMatchingResponse(expectedCommand, expectedId)
            if (match == null) {
                log("WARN", "No response matching the request within timeout.")
            }
            match
        } catch (e: IOException) {
            log("ERROR", "Bluetooth I/O error: ${e.message ?: "connection lost"}")
            disconnectInternal()
            null
        }
    }

    /**
     * Reads until [RealmeProtocol.findResponse] finds a frame answering
     * [expectedCommand] with [expectedId], or [RESPONSE_TIMEOUT_MS] expires.
     *
     * Each non-empty chunk is logged and offered to the battery parser before
     * matching, so a battery notification arriving next to the ack still
     * updates the battery flows.
     */
    private fun readMatchingResponse(expectedCommand: Int, expectedId: Int): ByteArray? {
        val data = ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + RESPONSE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val chunk = readResponse(timeoutMs = deadline - System.currentTimeMillis())
            if (chunk.isEmpty()) break
            data.write(chunk)
            log("RX", chunk.toHexString())
            handleBatteryData(chunk)
            RealmeProtocol.findResponse(data.toByteArray(), expectedCommand, expectedId)?.let { return it }
        }
        return null
    }

    /**
     * Merges a parsed battery report into [batteryState] and publishes the
     * level and charging flows. A partial frame only touches the devices it
     * reports; the others keep their last good values and flags.
     */
    private fun handleBatteryData(data: ByteArray) {
        val update = RealmeProtocol.parseBatteryResponse(data) ?: return
        batteryState = batteryState.mergedWith(update)
        _batteryLeft.value = batteryState.left
        _batteryRight.value = batteryState.right
        _batteryCase.value = batteryState.case
        _batteryChargingLeft.value = batteryState.chargingLeft
        _batteryChargingRight.value = batteryState.chargingRight
        _batteryChargingCase.value = batteryState.chargingCase
        val caseStr = if ((batteryState.case ?: 0) > 0) "${batteryState.case}%" else "--"
        log("BATTERY", "🎧 L: ${batteryState.left ?: "--"}% | 🎧 R: ${batteryState.right ?: "--"}% | 🔋 Case: $caseStr")
        checkLowBattery()
    }

    /**
     * One notification per device on crossing below [LOW_BATTERY_PCT]%;
     * re-armed only after recovering to [LOW_BATTERY_REARM_PCT]%. Mirrors the
     * Windows app's `_check_low_battery`.
     */
    private fun checkLowBattery() {
        checkLowBattery("left", "Left earbud", batteryState.left)
        checkLowBattery("right", "Right earbud", batteryState.right)
        checkLowBattery("case", "Case", batteryState.case)
    }

    private fun checkLowBattery(key: String, name: String, pct: Int?) {
        if (pct == null) return
        if (pct < LOW_BATTERY_PCT && lowBatteryArmed[key] == true) {
            lowBatteryArmed[key] = false
            notificationHelper.showLowBattery(name, pct)
        } else if (pct >= LOW_BATTERY_REARM_PCT) {
            lowBatteryArmed[key] = true
        }
    }
}
