package app.movebridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Looper
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.movebridge.core.Link
import app.movebridge.core.Mode
import app.movebridge.core.MoveProtocol
import app.movebridge.core.Page
import app.movebridge.core.Phase
import app.movebridge.core.Placement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import java.util.UUID

/** Starts the real screen, service and Bluetooth layer in a simulated Android. */
@RunWith(RobolectricTestRunner::class)
class AppTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val start = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
    private val adapter: BluetoothAdapter = app.getSystemService(BluetoothManager::class.java).adapter

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun allow() = shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    @Test fun screenStartsAndAsksForPermission() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals("Open a game on chess.com.", activity.findViewById<TextView>(R.id.status).text.toString())
        activity.findViewById<Button>(R.id.connect).performClick()
        assertTrue(shadowOf(activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertEquals(Link.OFF, app.bridge.driver.link)
    }

    @Test fun connectsThroughEveryStepAndComesBackAfterALoss() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.connect).performClick()
        assertEquals(Link.CONNECTING, app.bridge.driver.link)
        repeat(2) { round ->
            val gatt = serve(round)
            assertEquals("round $round\n${app.log.recentLines()}", Link.WAKING, app.bridge.driver.link)
            report(gatt)
            app.bridge.onPage(Page(Mode.BOT, "$start w KQkq - 0 1", userIsWhite = true), app.now)
            pass(300)
            assertEquals(Link.READY, app.bridge.driver.link)
            assertEquals(Phase.IN_SYNC, app.bridge.screen.status.phase)
            assertEquals("Your move.", activity.findViewById<TextView>(R.id.status).text.toString())
            shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, 8, BluetoothGatt.STATE_DISCONNECTED)
            pass(200)
            assertEquals(Link.WAITING, app.bridge.driver.link)
            pass(1_100)
            assertEquals(Link.CONNECTING, app.bridge.driver.link)
        }
    }

    @Test fun boardPageChangesAndKeepsTheTimes() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun page() = BoardPage(activity.layoutInflater.inflate(R.layout.board, null), app)
        val page = page()
        assertEquals("Move delay: 0.80 s", page.view.findViewById<TextView>(R.id.delayLabel).text.toString())
        assertEquals("Move restore: 2.00 s", page.view.findViewById<TextView>(R.id.restoreLabel).text.toString())
        page.view.findViewById<SeekBar>(R.id.delay).progress = 24
        page.view.findViewById<SeekBar>(R.id.restore).progress = 19
        page.save()
        assertEquals(1_200L to 5_000L, app.bridge.timing.run { moveDelay to moveRestore })
        assertEquals(1_200L, app.getSharedPreferences("settings", Context.MODE_PRIVATE).getLong("moveDelay", 0))
        page().run { view.findViewById<Switch>(R.id.match).isChecked = true; save() }
        assertTrue(app.bridge.matchScreen)
        assertTrue(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("matchScreen", false))
        assertTrue(page().view.findViewById<Switch>(R.id.match).isChecked)
        page().run { useDefaults(); save() }
        assertEquals(800L to 2_000L, app.bridge.timing.run { moveDelay to moveRestore })
        assertEquals(false, app.bridge.matchScreen)
    }

    @Test fun bluetoothOffIsExplained() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        app.connect()
        pass(200)
        assertEquals(Link.WAITING, app.bridge.driver.link)
        assertTrue(app.bridge.screen.linkReason, "Bluetooth is off" in app.bridge.screen.linkReason)
        app.disconnect()
        assertEquals(Link.OFF, app.bridge.driver.link)
    }

    /** Answers the connection steps as a board does. */
    private fun serve(round: Int): BluetoothGatt {
        val gatt = shadowOf(adapter.getRemoteDevice(ADDRESS)).bluetoothGatts.last()
        val callback = shadowOf(gatt).gattCallback
        for ((service, items) in listOf(
            MoveProtocol.POSITION_SERVICE to listOf(MoveProtocol.POSITION_NOTIFY),
            MoveProtocol.COMMAND_SERVICE to listOf(MoveProtocol.COMMAND_WRITE, MoveProtocol.COMMAND_NOTIFY),
        )) {
            shadowOf(gatt).addDiscoverableService(BluetoothGattService(UUID.fromString(service), 0).apply {
                items.map(::characteristic).forEach {
                    addCharacteristic(it)
                    shadowOf(gatt).allowCharacteristicNotification(it)
                }
            })
        }
        assertEquals("one connection per round", round + 1, shadowOf(adapter.getRemoteDevice(ADDRESS)).bluetoothGatts.size)
        shadowOf(gatt).notifyConnection(ADDRESS)
        pass(50)
        if (app.bridge.driver.link == Link.CONNECTING && gatt.services.isEmpty()) callback.onMtuChanged(gatt, 512, BluetoothGatt.GATT_SUCCESS)
        pass(50)
        for (id in listOf(MoveProtocol.POSITION_NOTIFY, MoveProtocol.COMMAND_NOTIFY)) {
            if (app.bridge.driver.link != Link.CONNECTING) break
            val item = gatt.services.flatMap { it.characteristics }.first { it.uuid == UUID.fromString(id) }
            callback.onDescriptorWrite(gatt, item.descriptors[0], BluetoothGatt.GATT_SUCCESS)
            pass(50)
        }
        return gatt
    }

    private fun characteristic(id: String) = BluetoothGattCharacteristic(
        UUID.fromString(id),
        BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
        BluetoothGattCharacteristic.PERMISSION_WRITE,
    ).apply {
        addDescriptor(
            BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"), BluetoothGattDescriptor.PERMISSION_WRITE),
        )
    }

    private fun report(gatt: BluetoothGatt) {
        val item = gatt.services.flatMap { it.characteristics }.first { it.uuid == UUID.fromString(MoveProtocol.POSITION_NOTIFY) }
        val board = MoveProtocol.target(Placement.fromFen(start)!!).copyOfRange(2, 34)
        shadowOf(gatt).gattCallback.onCharacteristicChanged(gatt, item, byteArrayOf(1, 0x24) + board + ByteArray(4))
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
    }
}
