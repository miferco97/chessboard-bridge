package app.chessboardbridge

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Looper
import android.view.View
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.chessboardbridge.core.Link
import app.chessboardbridge.core.Mode
import app.chessboardbridge.core.MoveProtocol
import app.chessboardbridge.core.Page
import app.chessboardbridge.core.Phase
import app.chessboardbridge.core.Placement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File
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
        activity.findViewById<Button>(R.id.action).performClick()
        assertTrue(shadowOf(activity).lastRequestedPermission.requestedPermissions.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertEquals(Link.OFF, app.bridge.driver.link)
    }

    @Test fun connectsThroughEveryStepAndComesBackAfterALoss() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.action).performClick()
        assertEquals(Link.CONNECTING, app.bridge.driver.link)
        repeat(2) { round ->
            val gatt = serve(round)
            assertEquals("round $round\n${app.log.recentLines()}", Link.WAKING, app.bridge.driver.link)
            report(gatt)
            app.bridge.onPage(Page(Mode.BOT, "$start w KQkq - 0 1", userIsWhite = true), app.now)
            pass(300)
            assertEquals(Link.READY, app.bridge.driver.link)
            assertEquals(Phase.IN_SYNC, app.bridge.screen.status.phase)
            assertEquals("Your move", activity.findViewById<TextView>(R.id.status).text.toString())
            shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, 8, BluetoothGatt.STATE_DISCONNECTED)
            pass(200)
            assertEquals(Link.WAITING, app.bridge.driver.link)
            pass(1_100)
            assertEquals(Link.CONNECTING, app.bridge.driver.link)
        }
    }

    @Test fun boardPageChangesAndKeepsTheTimes() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun page() = BoardPage(app.language.wrap(activity), app) {}
        val page = page()
        assertEquals("0.80 s", page.view.findViewById<TextView>(R.id.delayValue).text.toString())
        assertEquals("2.00 s", page.view.findViewById<TextView>(R.id.restoreValue).text.toString())
        page.view.findViewById<SeekBar>(R.id.delay).progress = 24
        page.view.findViewById<SeekBar>(R.id.restore).progress = 19
        page.save()
        assertEquals(1_200L to 5_000L, app.bridge.timing.run { moveDelay to moveRestore })
        assertEquals(1_200L, app.getSharedPreferences("settings", Context.MODE_PRIVATE).getLong("moveDelay", 0))
        page().run { view.findViewById<Switch>(R.id.match).isChecked = true; save() }
        assertTrue(app.bridge.matchScreen)
        assertTrue(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("matchScreen", false))
        assertTrue(page().view.findViewById<Switch>(R.id.match).isChecked)
        assertEquals("off until the user wants it", false, app.bridge.playPeople)
        page().run { view.findViewById<Switch>(R.id.people).isChecked = true; save() }
        assertTrue(app.bridge.playPeople && page().view.findViewById<Switch>(R.id.people).isChecked)
        assertTrue(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("playPeople", false))
        page().view.findViewById<Button>(R.id.defaults).performClick()
        assertEquals(800L to 2_000L, app.bridge.timing.run { moveDelay to moveRestore })
        assertEquals(false, app.bridge.matchScreen)
        assertEquals(false, app.bridge.playPeople)
    }

    /** Changes the language in the settings, as a user does. The chess.com page must stay the same object. */
    @Test fun spanishChangesEveryTextAndKeepsThePage() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val web = activity.findViewById<FrameLayout>(R.id.page).getChildAt(0)
        fun text(id: Int) = activity.findViewById<TextView>(id).text.toString()
        assertEquals("Connect", text(R.id.action))
        activity.findViewById<View>(R.id.bar).performClick()
        ShadowDialog.getLatestDialog().findViewById<RadioButton>(R.id.spanish).performClick()
        pass(100)
        assertEquals("Conectar", text(R.id.action))
        assertEquals("Abre una partida en chess.com.", text(R.id.status))
        assertSame(web, activity.findViewById<FrameLayout>(R.id.page).getChildAt(0))
        assertEquals("https://www.chess.com/es/play/computer", (web as WebView).url)
        val dialog = ShadowDialog.getLatestDialog()
        assertTrue("the settings stay open", dialog.isShowing)
        assertEquals("0,80 s", dialog.findViewById<TextView>(R.id.delayValue).text.toString())
        dialog.findViewById<RadioButton>(R.id.english).performClick()
        pass(100)
        assertEquals("Connect", text(R.id.action))
        // The page that was opened again is still the live one: it follows the state and the next change.
        val again = ShadowDialog.getLatestDialog()
        app.bridge.onPage(Page(Mode.UNKNOWN, null), app.now)
        pass(200)
        assertEquals("The board does not work with this page.", again.findViewById<TextView>(R.id.status).text.toString())
        again.findViewById<RadioButton>(R.id.spanish).performClick()
        pass(100)
        assertEquals("0,80 s", ShadowDialog.getLatestDialog().findViewById<TextView>(R.id.delayValue).text.toString())
        ShadowDialog.getLatestDialog().dismiss()
    }

    @Test @Config(qualifiers = "es") fun spanishDeviceStartsInSpanish() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals("Conectar", activity.findViewById<TextView>(R.id.action).text.toString())
    }

    @Test fun turningTheScreenKeepsThePage() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val web = activity.findViewById<FrameLayout>(R.id.page).getChildAt(0)
        RuntimeEnvironment.setQualifiers("w1280dp-h752dp-land")
        activity.onConfigurationChanged(RuntimeEnvironment.getApplication().resources.configuration)
        assertSame(web, activity.findViewById<FrameLayout>(R.id.page).getChildAt(0))
    }

    @Test fun addressesFollowTheLanguage() = app.language.run {
        choice = "es"
        assertEquals("https://www.chess.com/es/puzzles", address("puzzles"))
        assertEquals("https://www.chess.com/es/play/computer?a=1", translate("https://www.chess.com/play/computer?a=1"))
        assertEquals("https://www.chess.com/es/play", translate("https://www.chess.com/es/play"))
        assertEquals("https://www.chess.com/es/", translate("https://www.chess.com/es"))
        assertEquals("https://www.chess.com/es/", translate("https://www.chess.com"))
        assertEquals("https://www.chess.com/es/essay", translate("https://www.chess.com/essay"))
        choice = "en"
        assertEquals("https://www.chess.com/play", translate("https://www.chess.com/es/play"))
        assertEquals("https://www.chess.com/?a=1", translate("https://www.chess.com/es?a=1"))
    }

    /** A second touch before the settings are drawn. The lower page would bring the old settings back. */
    @Test fun doubleTapOpensTheSettingsOnce() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowDialog.reset()
        repeat(2) { activity.findViewById<View>(R.id.bar).performClick() }
        assertEquals(1, ShadowDialog.getShownDialogs().size)
        ShadowDialog.getLatestDialog().dismiss()
        pass(100)
        activity.findViewById<View>(R.id.bar).performClick()
        assertEquals(2, ShadowDialog.getShownDialogs().size)
        ShadowDialog.getLatestDialog().dismiss()
    }

    @Test fun refusedPermissionIsExplained() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowDialog.reset()
        activity.onRequestPermissionsResult(1, arrayOf(Manifest.permission.BLUETOOTH_SCAN), intArrayOf(PackageManager.PERMISSION_DENIED))
        assertTrue("the button must not do nothing", ShadowDialog.getShownDialogs().isNotEmpty())
    }

    /** Android 11 and older find no Bluetooth device while Location is off, and give no error. */
    @Test @Config(sdk = [30]) fun locationOffIsExplained() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(false)
        app.connect()
        pass(200)
        assertTrue(app.bridge.screen.linkReason.toString(), "Location" in app.bridge.screen.linkReason.toString())
        app.disconnect()
    }

    /** A tablet with a full storage must still play. */
    @Test fun logThatCannotBeWrittenDoesNotStopTheApp() {
        val blocked = File(app.cacheDir, "blocked").apply { writeText("a file where a folder should be") }
        val errors = mutableListOf<Throwable>()
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> errors += error }
        val log = DiagnosisLog(blocked)
        Thread.setDefaultUncaughtExceptionHandler { _, error -> errors += error }
        log.add("test", "line")
        Thread.sleep(300)
        Thread.setDefaultUncaughtExceptionHandler(before)
        assertEquals(emptyList<Throwable>(), errors)
    }

    @Test fun screenStaysOnWithTheSettingsOpen() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.action).performClick()
        report(serve(0))
        pass(300)
        activity.findViewById<View>(R.id.bar).performClick()
        assertTrue(ShadowDialog.getLatestDialog().findViewById<View>(R.id.columns).rootView.keepsScreenOn())
        ShadowDialog.getLatestDialog().dismiss()
    }

    private fun View.keepsScreenOn(): Boolean =
        keepScreenOn || this is android.view.ViewGroup && (0 until childCount).any { getChildAt(it).keepsScreenOn() }

    @Test fun bluetoothOffIsExplained() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        app.connect()
        pass(200)
        val shown = activity.findViewById<TextView>(R.id.status).text.toString()
        assertTrue("also without a game on the page: $shown", "Bluetooth is off" in shown)
        assertEquals(Link.WAITING, app.bridge.driver.link)
        val reason = app.bridge.screen.linkReason.toString()
        assertTrue(reason, "Bluetooth is off" in reason)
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
