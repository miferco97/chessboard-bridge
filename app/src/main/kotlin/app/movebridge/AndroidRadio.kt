package app.movebridge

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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.movebridge.core.BoardDriver
import app.movebridge.core.Journal
import app.movebridge.core.MoveProtocol
import app.movebridge.core.Radio
import java.util.UUID

/**
 * Android Bluetooth for one Chessnut Move. It only carries bytes and reports the end of each step.
 * [BoardDriver] decides when to connect again. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission") // MainActivity asks for the permissions before it connects.
class AndroidRadio(private val context: Context, private val journal: Journal) : Radio {
    lateinit var driver: BoardDriver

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

    private val now get() = SystemClock.elapsedRealtime()

    init {
        val changes = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_ON -> driver.hurry(now)
                    BluetoothAdapter.STATE_TURNING_OFF -> driver.onLost("Bluetooth was turned off", now)
                }
            }
        }, changes)
    }

    override fun open() {
        opened = false
        val known = settings.getString("address", null)
        when {
            adapter?.isEnabled != true -> lose("Bluetooth is off")
            known != null && !scanNext -> connect(adapter.getRemoteDevice(known))
            else -> search(adapter)
        }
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
    private fun lose(reason: String) {
        // After a failed direct connection, look for the board again: it may have a new address.
        if (!opened) scanNext = !scanNext
        timer.post { driver.onLost(reason, now) }
    }

    private fun limit(step: String, seconds: Long) {
        journal.add("radio", step)
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed({ lose("no answer: $step") }, seconds * 1000)
    }

    private fun search(adapter: BluetoothAdapter) {
        val scanner = adapter.bluetoothLeScanner ?: return lose("Bluetooth is off")
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: return
                if (scan !== this || !name.startsWith(MoveProtocol.NAME, ignoreCase = true)) return
                journal.add("radio", "found $name, signal ${result.rssi} dBm")
                stopScan()
                connect(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                if (scan === this) lose("Android refused the search (code $errorCode)")
            }
        }
        scan = callback
        limit("search for the board", 20)
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
    }

    private fun stopScan() {
        scan?.let { if (adapter?.isEnabled == true) adapter.bluetoothLeScanner?.stopScan(it) }
        scan = null
    }

    private fun connect(device: BluetoothDevice) {
        limit("connect", 15)
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, events)
        if (gatt == null) lose("Android refused the connection")
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(source: BluetoothGatt, status: Int, state: Int) {
            if (source !== gatt) return
            if (state != BluetoothGatt.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                return lose("the Bluetooth link ended (code $status)")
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
            if (commands == null) return lose("this board has no Chessnut Move service")
            subscribe(source, MoveProtocol.POSITION_SERVICE, MoveProtocol.POSITION_NOTIFY)
        }

        override fun onDescriptorWrite(source: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (source !== gatt || opened) return
            if (status != BluetoothGatt.GATT_SUCCESS) return lose("the board refused notifications (code $status)")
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
        if (!source.discoverServices()) lose("Android could not read the services")
    }

    private fun find(source: BluetoothGatt, service: String, item: String) =
        source.getService(UUID.fromString(service))?.getCharacteristic(UUID.fromString(item))

    private fun subscribe(source: BluetoothGatt, service: String, item: String) {
        limit("ask for notifications", 8)
        val target = find(source, service, item)
        val descriptor = target?.getDescriptor(NOTIFICATIONS) ?: return lose("this board has no Chessnut Move notifications")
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
        if (!started) lose("Android could not ask for notifications")
    }

    private companion object {
        val POSITION: UUID = UUID.fromString(MoveProtocol.POSITION_NOTIFY)
        val NOTIFICATIONS: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
