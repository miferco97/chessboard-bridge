package app.chessboardbridge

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
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import app.chessboardbridge.core.BoardDriver
import app.chessboardbridge.core.Journal
import app.chessboardbridge.core.MoveProtocol
import app.chessboardbridge.core.Radio
import app.chessboardbridge.core.Text
import java.util.UUID

/** A radio that reports to a [BoardDriver]. */
interface DrivenRadio : Radio {
    var driver: BoardDriver

    /** Gets the address of a board that is near, when the last board is not. The user must accept it with [use]. */
    var onOther: (String) -> Unit
        get() = {}
        set(_) = Unit

    fun use(address: String) = Unit
}

/**
 * Android Bluetooth for one Chessnut Move. It only carries bytes and reports the end of each step.
 * [BoardDriver] decides when to connect again. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission") // MainActivity asks for the permissions before it connects.
class AndroidRadio(private val context: Context, private val journal: Journal) : DrivenRadio {
    override lateinit var driver: BoardDriver
    override var onOther: (String) -> Unit = {}

    // Two handlers, so that clearing a time limit never drops a Bluetooth event.
    private val events = Handler(Looper.getMainLooper())
    private val timer = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val settings = context.getSharedPreferences("board", Context.MODE_PRIVATE)

    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var commands: BluetoothGattCharacteristic? = null
    private var mtu = 23
    private var opened = false
    private var scanNext = false
    private var other: String? = null

    private val now get() = SystemClock.elapsedRealtime()

    init {
        val changes = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_ON -> driver.hurry(now)
                    BluetoothAdapter.STATE_TURNING_OFF -> driver.onLost(Text("Bluetooth was turned off", "se ha apagado el Bluetooth"), now)
                }
            }
        }, changes)
    }

    override fun open() {
        opened = false
        val known = settings.getString("address", null)
        when {
            adapter?.isEnabled != true -> lose(OFF)
            known != null && !scanNext -> connect(adapter.getRemoteDevice(known))
            else -> search(adapter)
        }
    }

    override fun use(address: String) {
        settings.edit().putString("address", address).apply()
        driver.hurry(now)
    }

    override fun close() {
        timer.removeCallbacksAndMessages(null)
        stopScan()
        commands = null
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
    }

    override fun write(data: ByteArray, withReply: Boolean): Boolean {
        val gatt = gatt ?: return false
        val target = commands ?: return false
        val quick = target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val safe = target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
        val type = if (safe && (withReply || !quick)) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return gatt.writeCharacteristic(target, data, type) == BluetoothStatusCodes.SUCCESS
        }
        @Suppress("DEPRECATION")
        return target.run {
            writeType = type
            value = data
            gatt.writeCharacteristic(this)
        }
    }

    /** Reports the loss later, because [BoardDriver] is still inside [open]. */
    private fun lose(reason: Text) {
        // After a failed direct connection, search: Android often reaches a board only after it has seen it.
        if (!opened) scanNext = !scanNext
        timer.post { driver.onLost(reason, now) }
    }

    /** [failure] is for the user: the reason when this step takes too long. */
    private fun limit(step: String, seconds: Long, failure: Text = SILENT) {
        journal.add("radio", step)
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed({
            journal.add("radio", "no answer: $step")
            other?.let(onOther)
            lose(failure)
        }, seconds * 1000)
    }

    private fun search(adapter: BluetoothAdapter) {
        val scanner = adapter.bluetoothLeScanner ?: return lose(OFF)
        // Android 11 and older then find nothing and give no error.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !LocationManagerCompat.isLocationEnabled(context.getSystemService(LocationManager::class.java))) {
            return lose(
                Text(
                    "Location is off. Switch it on in the Android settings: Android needs it to find the board",
                    "la ubicación está desactivada. Actívala en los ajustes de Android, que la necesita para encontrar el tablero",
                ),
            )
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: return
                if (scan !== this || !name.startsWith(MoveProtocol.NAME, ignoreCase = true)) return
                // Any device can use this name, so only the user can accept another board.
                val known = settings.getString("address", null)
                if (known != null && known != result.device.address) {
                    if (other == null) {
                        other = result.device.address
                        limit("another board is near, wait for the last one", 5, Text("your board is not here, but another one is", "no aparece tu tablero, pero hay otro cerca"))
                    }
                    return
                }
                other = null
                journal.add("radio", "found $name, signal ${result.rssi} dBm")
                stopScan()
                connect(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                if (scan === this) lose(Text("Android refused the search (code $errorCode)", "Android no permite buscar el tablero (código $errorCode)"))
            }
        }
        scan = callback
        other = null
        limit("search for the board", 20, Text("board not found. Is it switched on?", "no se encuentra el tablero. ¿Está encendido?"))
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun stopScan() {
        scan?.let { if (adapter?.isEnabled == true) adapter.bluetoothLeScanner?.stopScan(it) }
        scan = null
    }

    private fun connect(device: BluetoothDevice) {
        limit("connect", 15)
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, events)
        if (gatt == null) lose(Text("Android refused the connection", "Android no permite la conexión"))
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(source: BluetoothGatt, status: Int, state: Int) {
            if (source !== gatt) return
            if (state != BluetoothGatt.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                return lose(Text("the Bluetooth link ended (code $status)", "se ha perdido la conexión"))
            }
            limit("agree the packet size", 8)
            if (!source.requestMtu(512)) discover(source)
        }

        override fun onMtuChanged(source: BluetoothGatt, size: Int, status: Int) {
            if (source !== gatt || opened) return
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = size
            discover(source)
        }

        override fun onServicesDiscovered(source: BluetoothGatt, status: Int) {
            if (source !== gatt || opened) return
            commands = find(source, MoveProtocol.COMMAND_SERVICE, MoveProtocol.COMMAND_WRITE)
            if (commands == null) return lose(Text("this is not a Chessnut Move", "no es un Chessnut Move"))
            subscribe(source, MoveProtocol.POSITION_SERVICE, MoveProtocol.POSITION_NOTIFY)
        }

        override fun onDescriptorWrite(source: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (source !== gatt || opened) return
            if (status != BluetoothGatt.GATT_SUCCESS) return lose(Text("the board refused notifications (code $status)", "el tablero no responde"))
            if (descriptor.characteristic.uuid == UUID.fromString(MoveProtocol.POSITION_NOTIFY)) {
                return subscribe(source, MoveProtocol.COMMAND_SERVICE, MoveProtocol.COMMAND_NOTIFY)
            }
            timer.removeCallbacksAndMessages(null)
            opened = true
            scanNext = false
            settings.edit().putString("address", source.device.address).apply()
            driver.onOpened("packet size $mtu", now)
        }

        override fun onCharacteristicWrite(source: BluetoothGatt, item: BluetoothGattCharacteristic, status: Int) {
            if (source === gatt) driver.onWritten(status == BluetoothGatt.GATT_SUCCESS, now)
        }

        override fun onCharacteristicChanged(source: BluetoothGatt, item: BluetoothGattCharacteristic, value: ByteArray) {
            if (source === gatt) receive(item.uuid, value)
        }

        @Deprecated("Android 12 and older call this one")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(source: BluetoothGatt, item: BluetoothGattCharacteristic) {
            if (source === gatt) receive(item.uuid, item.value ?: return)
        }
    }

    private fun receive(id: UUID, value: ByteArray) {
        if (id == POSITION) driver.onPositionData(value, now) else driver.onResponseData(value, now)
    }

    private fun discover(source: BluetoothGatt) {
        limit("read the services", 10)
        if (!source.discoverServices()) lose(Text("Android could not read the services", "el tablero no responde"))
    }

    private fun find(source: BluetoothGatt, service: String, item: String) =
        source.getService(UUID.fromString(service))?.getCharacteristic(UUID.fromString(item))

    private fun subscribe(source: BluetoothGatt, service: String, item: String) {
        limit("ask for notifications", 8)
        val target = find(source, service, item)
        val descriptor = target?.getDescriptor(NOTIFICATIONS) ?: return lose(Text("this is not a Chessnut Move (no notifications)", "no es un Chessnut Move"))
        val on = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val started = source.setCharacteristicNotification(target, true) &&
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                source.writeDescriptor(descriptor, on) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                descriptor.run {
                    value = on
                    source.writeDescriptor(this)
                }
            }
        if (!started) lose(Text("Android could not ask for notifications", "el tablero no responde"))
    }

    private companion object {
        val SILENT = Text("the board does not answer", "el tablero no responde")
        val OFF = Text("Bluetooth is off", "el Bluetooth está apagado")
        val POSITION: UUID = UUID.fromString(MoveProtocol.POSITION_NOTIFY)
        val NOTIFICATIONS: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
