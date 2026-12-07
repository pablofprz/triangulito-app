package com.pablofp.triangulito

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.UUID

/**
 * The link to the robot: scan, connect, and a line of text each way.
 *
 * The protocol is deliberately the same plain text the WiFi panel used ("play", "servo 0 90"),
 * carried over the Nordic UART Service instead of a WebSocket. Keeping the wording identical
 * means the firmware's command handler did not have to be rewritten, and a generic BLE
 * terminal app can still drive the robot by hand when something needs to be isolated.
 *
 * This is a singleton rather than something bound through a Binder because the UI and the
 * foreground service live in the same process. The service exists to keep that process alive,
 * not to own the connection.
 */
object Robot {

    private const val TAG = "Triangulito"

    const val DEVICE_NAME = "Triangulito"
    private val SVC_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    private val RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    private val TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    private const val SCAN_TIMEOUT_MS = 12_000L

    data class State(
        val link: String = "sin conectar",
        val connected: Boolean = false,
        val scanning: Boolean = false,
        val mode: Int = 0,
        val playing: Boolean = false,
        val bpm: Float = 110f,
        val live: List<Float> = listOf(90f, 90f, 90f),
        val start: List<Float> = listOf(60f, 60f, 58f),
        val end: List<Float> = listOf(120f, 120f, 122f),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())

    private var app: Context? = null
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null

    // BLE allows exactly one outstanding write per connection. Everything therefore queues,
    // and the completion callback is what drains it. Without this the stack silently drops
    // writes under a dragged slider and the robot appears to ignore half of them.
    private val queue = ArrayDeque<String>()
    private var writing = false
    private var writingSince = 0L

    // If a write is issued and its completion callback never arrives - a connection hiccup is
    // enough - `writing` stays true and NOTHING is ever sent again on this link. That failure
    // is silent and permanent, and from the outside it looks exactly like the robot ignoring
    // you from some random moment on. After this long, the queue moves on.
    private const val WRITE_STALL_MS = 2000L

    fun init(context: Context) {
        if (app == null) app = context.applicationContext
    }

    private fun adapter(): BluetoothAdapter? {
        val mgr = app?.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }

    fun bluetoothOff(): Boolean = adapter()?.isEnabled != true

    // ------------------------------------------------------------------ scanning

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            stopScan()
            _state.value = _state.value.copy(link = "conectando…")
            connectTo(dev)
        }

        override fun onScanFailed(errorCode: Int) {
            _state.value = _state.value.copy(scanning = false, link = "el escaneo falló ($errorCode)")
        }
    }

    @SuppressLint("MissingPermission")
    fun connect() {
        val ad = adapter()
        if (ad == null) {
            _state.value = _state.value.copy(link = "este teléfono no tiene Bluetooth")
            return
        }
        if (!ad.isEnabled) {
            _state.value = _state.value.copy(link = "prendé el Bluetooth")
            return
        }
        if (_state.value.connected || _state.value.scanning) return

        val scanner = ad.bluetoothLeScanner
        if (scanner == null) {
            _state.value = _state.value.copy(link = "no se pudo abrir el escáner")
            return
        }

        // Filter on the service UUID, which the firmware puts in its advertisement. Filtering
        // by name alone is unreliable: the name often travels only in the scan response.
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SVC_UUID)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        _state.value = _state.value.copy(scanning = true, link = "buscando a Triangulito…")
        scanner.startScan(listOf(filter), settings, scanCallback)

        main.postDelayed({
            if (_state.value.scanning) {
                stopScan()
                _state.value = _state.value.copy(
                    link = "no apareció. ¿Está encendido y cerca?"
                )
            }
        }, SCAN_TIMEOUT_MS)
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (!_state.value.scanning) return
        _state.value = _state.value.copy(scanning = false)
        runCatching { adapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    private fun connectTo(dev: BluetoothDevice) {
        val ctx = app ?: return
        gatt = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        synchronized(queue) { queue.clear(); writing = false }
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        rxChar = null
        _state.value = _state.value.copy(connected = false, link = "sin conectar", playing = false)
    }

    // ------------------------------------------------------------------ gatt

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                // Ask for a bigger packet first. The state line the robot sends back is about
                // 90 characters and the default MTU only carries 20, so without this the
                // notifications arrive truncated and the parse fails for no visible reason.
                g.requestMtu(185)
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                synchronized(queue) { queue.clear(); writing = false }
                rxChar = null
                runCatching { g.close() }
                gatt = null
                _state.value = _state.value.copy(
                    connected = false,
                    playing = false,
                    link = if (status == BluetoothGatt.GATT_SUCCESS) "sin conectar"
                           else "se cortó la conexión ($status)"
                )
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Log.i(TAG, "mtu=$mtu status=$status")
            g.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(SVC_UUID)
            if (svc == null) {
                _state.value = _state.value.copy(link = "no es Triangulito (falta el servicio)")
                return
            }
            rxChar = svc.getCharacteristic(RX_UUID)
            val tx = svc.getCharacteristic(TX_UUID)
            if (rxChar == null || tx == null) {
                _state.value = _state.value.copy(link = "el servicio está incompleto")
                return
            }

            g.setCharacteristicNotification(tx, true)
            val cccd = tx.getDescriptor(CCCD_UUID)
            if (cccd != null) {
                val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, on)
                } else {
                    @Suppress("DEPRECATION") run { cccd.value = on; g.writeDescriptor(cccd) }
                }
            }

            _state.value = _state.value.copy(connected = true, link = "conectado")
            send("get")
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int
        ) {
            synchronized(queue) { writing = false }
            drain()
        }

        // API 33 and up delivers the bytes as an argument; older versions leave them on the
        // characteristic. Both overloads exist so neither path goes silently unhandled.
        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray
        ) {
            onLine(String(value))
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { onLine(String(it)) }
        }
    }

    // ------------------------------------------------------------------ sending

    /** Queue one line for the robot. Safe to call from any thread. */
    fun send(line: String) {
        synchronized(queue) {
            // Starting and stopping must not wait behind telemetry. "takes ages to stop" is
            // what a queue of stale mic reports in front of a "stop" looks like from outside,
            // so these jump the line and throw the stale reports away on the way past.
            val urgent = line == "stop" || line == "play" || line == "listen"
            if (urgent) {
                // Clearing the telemetry backlog is what makes these prompt. Jumping to the
                // FRONT was a mistake: two urgent commands then came out in reverse order, so
                // a "stop" queued before a "listen" was delivered after it and the robot sat
                // still while the music was playing. Order between commands is meaning.
                queue.removeAll { it.startsWith("mic ") }
                queue.addLast(line)
            } else {
                // Under a dragged slider the queue can grow faster than BLE drains it.
                // Position updates and telemetry are worth nothing once stale, so the newest
                // wins. Commands that mean something ("save") are never dropped.
                if (queue.size >= 12) {
                    val stale =
                        queue.firstOrNull { it.startsWith("servo ") || it.startsWith("mic ") }
                    if (stale != null) queue.remove(stale) else queue.pollFirst()
                }
                queue.addLast(line)
            }
        }
        drain()
    }

    /**
     * Start or stop the free-running dance, showing the change immediately.
     *
     * The button used to be driven only by state notifications coming back from the robot, so
     * while those were not arriving it never stopped saying "Play". Deciding locally and
     * letting the next notification correct it means the control always answers the finger.
     */
    fun setPlaying(on: Boolean) {
        _state.value = _state.value.copy(playing = on, mode = if (on) 1 else 0)
        send(if (on) "play" else "stop")
    }

    @SuppressLint("MissingPermission")
    private fun drain() {
        val g = gatt ?: return
        val c = rxChar ?: return
        val next: String
        synchronized(queue) {
            val now = System.currentTimeMillis()
            if (writing && now - writingSince < WRITE_STALL_MS) return
            next = queue.pollFirst() ?: return
            writing = true
            writingSince = now
        }
        val data = (next + "\n").toByteArray()
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(
                c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run {
                c.value = data
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                g.writeCharacteristic(c)
            }
        }
        if (!ok) {
            // The write never left, so no completion callback is coming to unblock the queue.
            synchronized(queue) { writing = false }
        }
    }

    // ------------------------------------------------------------------ receiving

    private fun onLine(raw: String) {
        for (line in raw.split('\n')) {
            val p = line.trim().split(' ')
            if (p.size < 14 || p[0] != "state") continue
            fun f(i: Int) = p[i].toFloatOrNull() ?: 0f
            _state.value = _state.value.copy(
                mode = p[1].toIntOrNull() ?: 0,
                playing = p[2] == "1",
                bpm = f(3),
                live = listOf(f(4), f(5), f(6)),
                start = listOf(f(7), f(9), f(11)),
                end = listOf(f(8), f(10), f(12)),
            )
        }
    }
}
