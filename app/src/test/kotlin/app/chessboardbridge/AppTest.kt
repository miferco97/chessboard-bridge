package app.chessboardbridge

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Looper
import android.view.View
import android.webkit.WebResourceRequest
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowPopupMenu
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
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

    /** Seen on the tablet: Android handed over the link that it was just ending, and the app waited 30 s. */
    @Test fun oldLinkWithoutServicesIsTriedAgainSoon() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.action).performClick()
        val gatt = shadowOf(adapter.getRemoteDevice(ADDRESS)).bluetoothGatts.last()
        shadowOf(gatt).notifyConnection(ADDRESS)
        shadowOf(gatt).gattCallback.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
        assertEquals(Link.WAITING, app.bridge.driver.link)
        assertTrue("old link" in app.log.recentLines().toString())
        pass(300)
        assertEquals("nothing to do for the user", View.GONE, activity.findViewById<View>(R.id.action).visibility)
        pass(1_900)
        report(serve(1))
        pass(300)
        assertEquals(Link.READY, app.bridge.driver.link)
    }

    /** The app was open for a while without a board, and the user comes back to it. */
    @Test fun openingTheAppLooksForTheBoardAtOnce() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        app.connect()
        controller.pause().stop()
        pass(400_000)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        assertEquals("a long pause", Link.WAITING, app.bridge.driver.link)
        controller.start().resume()
        pass(300)
        assertEquals(Link.CONNECTING, app.bridge.driver.link)
        app.disconnect()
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
        assertEquals("on until the user switches it off", true, app.bridge.playPeople && page().view.findViewById<Switch>(R.id.people).isChecked)
        page().run { view.findViewById<Switch>(R.id.people).isChecked = false; save() }
        assertEquals(false, app.bridge.playPeople || page().view.findViewById<Switch>(R.id.people).isChecked)
        assertEquals(false, app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("playPeople", true))
        assertEquals("off until the user wants it", false, app.bridge.nextPuzzle)
        page().run { view.findViewById<Switch>(R.id.puzzle).isChecked = true; save() }
        assertTrue(app.bridge.nextPuzzle && page().view.findViewById<Switch>(R.id.puzzle).isChecked)
        assertTrue(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("nextPuzzle", false))
        assertTrue("on until the user switches it off", app.bridge.unblock && page().view.findViewById<Switch>(R.id.unblock).isChecked)
        page().run { view.findViewById<Switch>(R.id.unblock).isChecked = false; save() }
        assertFalse(app.bridge.unblock || page().view.findViewById<Switch>(R.id.unblock).isChecked)
        assertFalse(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("unblock", true))
        assertTrue("on until the user switches them off", app.bridge.alertLights && page().view.findViewById<Switch>(R.id.lights).isChecked)
        page().run { view.findViewById<Switch>(R.id.lights).isChecked = false; save() }
        assertFalse(app.bridge.alertLights || page().view.findViewById<Switch>(R.id.lights).isChecked)
        assertFalse(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("alertLights", true))
        assertTrue("on until the user switches them off", app.bridge.placeHints && app.alertSounds)
        page().run {
            assertTrue(view.findViewById<Switch>(R.id.hints).isChecked && view.findViewById<Switch>(R.id.sounds).isChecked)
            view.findViewById<Switch>(R.id.hints).isChecked = false
            view.findViewById<Switch>(R.id.sounds).isChecked = false
            save()
        }
        assertFalse(app.bridge.placeHints || app.alertSounds)
        assertFalse(app.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("placeHints", true))
        page().run { assertFalse(view.findViewById<Switch>(R.id.hints).isChecked || view.findViewById<Switch>(R.id.sounds).isChecked) }
        page().view.findViewById<Button>(R.id.defaults).performClick()
        assertEquals(800L to 2_000L, app.bridge.timing.run { moveDelay to moveRestore })
        assertEquals(false, app.bridge.matchScreen)
        assertEquals(true, app.bridge.playPeople)
        assertEquals(false, app.bridge.nextPuzzle)
        assertTrue(app.bridge.unblock && app.bridge.alertLights && app.bridge.placeHints && app.alertSounds)
    }

    /** The app shows no address, so a copy of the chess.com login on another site would look real. */
    @Test fun otherSitesOpenInTheBrowser() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val web = activity.findViewById<FrameLayout>(R.id.page).getChildAt(0) as WebView
        /** The address that the browser gets, "here" when the page stays in the app, or null. */
        fun follow(address: String, mainFrame: Boolean = true): String? {
            val request = object : WebResourceRequest {
                override fun getUrl() = Uri.parse(address)
                override fun isForMainFrame() = mainFrame
                override fun isRedirect() = false
                override fun hasGesture() = true
                override fun getMethod() = "GET"
                override fun getRequestHeaders() = emptyMap<String, String>()
            }
            val stopped = web.webViewClient.shouldOverrideUrlLoading(web, request)
            return shadowOf(activity).nextStartedActivity?.dataString ?: "here".takeUnless { stopped }
        }
        for (address in listOf("https://www.chess.com/login", "https://chess.com/", "https://support.chess.com/en", "https://WWW.Chess.com/play")) {
            assertEquals("here", follow(address))
        }
        for (address in listOf("https://example.org/login", "https://notchess.com/", "https://chess.com.example.org/", "https://www.chess.com@example.org/", "http://example.org/")) {
            assertEquals(address, follow(address))
        }
        assertEquals("a part of the page, such as a video", "here", follow("https://example.org/video", mainFrame = false))
        assertEquals("no other app starts", null, follow("intent://example.org/#Intent;scheme=market;end"))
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

    @Test fun riskIsAcceptedOnceAtTheFirstStart() {
        /** The notice after a start, or null. The simulated WebView can bring another dialog. */
        fun notice(): android.app.Dialog? {
            ShadowDialog.reset()
            Robolectric.buildActivity(MainActivity::class.java).setup()
            return ShadowDialog.getShownDialogs().firstOrNull { it.findViewById<View>(R.id.ownRisk) != null }
        }
        notice()!!.dismiss()
        notice()!!.findViewById<View>(R.id.accept).performClick()
        pass(100)
        assertEquals(null, notice())
    }

    @Test fun gamesAgainstPeopleAreExplainedUntilTheUserAccepts() {
        fun notices() = ShadowDialog.getShownDialogs().filter { it.isShowing && it.findViewById<View>(R.id.peopleTitle) != null }
        fun open(mode: Mode) { app.bridge.onPage(Page(mode, "$start w KQkq - 0 1"), app.now); pass(100) }
        fun start() = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowDialog.reset()
        val activity = start()
        open(Mode.PEOPLE)
        assertEquals("one window at a time", 0, notices().size)
        ShadowDialog.getShownDialogs().first { it.findViewById<View>(R.id.ownRisk) != null }.findViewById<View>(R.id.accept).performClick()
        open(Mode.BOT)
        assertEquals(0, notices().size)
        app.bridge.playPeople = false
        open(Mode.PEOPLE)
        assertEquals("the board does not play there", 0, notices().size)
        app.bridge.playPeople = true
        open(Mode.BOT)
        open(Mode.PEOPLE)
        activity.onConfigurationChanged(activity.resources.configuration)
        open(Mode.UNKNOWN)
        open(Mode.PEOPLE)
        assertEquals("only one, also after turning the screen", 1, notices().size)
        notices().single().findViewById<View>(R.id.accept).performClick()
        repeat(2) { open(Mode.BOT); open(Mode.PEOPLE) }
        assertEquals("not again after the user accepted", 0, notices().size)
        start()
        open(Mode.BOT)
        open(Mode.PEOPLE)
        assertEquals("and not after a new start", 0, notices().size)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land") fun markIsOnTheFreeLineAndNotOnAProblem() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val mark = activity.findViewById<View>(R.id.mark)
        assertTrue("a tablet has space for the name", mark.alpha > 0 && activity.findViewById<View>(R.id.markName).isShown)
        activity.findViewById<Button>(R.id.action).performClick()
        pass(300)
        assertEquals("Bluetooth is off", activity.findViewById<TextView>(R.id.status).text.toString())
        assertEquals(0f, mark.alpha)
    }

    /** Needs the real width of the letters. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test @Config(qualifiers = "w384dp-h800dp-port") fun markGivesWayToATextOnAPhone() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertEquals("Open a game on chess.com.", activity.findViewById<TextView>(R.id.status).text.toString())
        assertEquals(0f, activity.findViewById<View>(R.id.mark).alpha)
        activity.findViewById<TextView>(R.id.status).text = "Hi"
        pass(100)
        assertTrue(activity.findViewById<View>(R.id.mark).alpha > 0)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.markName).visibility)
    }

    /** Needs the real width of the letters. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test @Config(qualifiers = "w384dp-h800dp-port") fun weakPiecesShowOnlyInWholeWords() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val details = activity.findViewById<TextView>(R.id.details)
        details.visibility = View.VISIBLE
        details.text = "3 pieces have a low battery"
        activity.findViewById<View>(R.id.action).visibility = View.GONE
        for ((status, seen) in listOf("Hi" to 1f, "Waiting for your game to start" to 0f, "Your move" to 1f)) {
            activity.findViewById<TextView>(R.id.status).text = status
            pass(100)
            assertEquals(status, seen, details.alpha)
        }
    }

    @Test @Config(qualifiers = "w384dp-h800dp-port") fun largestLettersPutTheButtonBelowTheText() {
        fun parent() = (Robolectric.buildActivity(MainActivity::class.java).setup().get().findViewById<View>(R.id.action).parent as View).id
        assertEquals(R.id.line, parent())
        RuntimeEnvironment.setFontScale(2f)
        assertEquals(R.id.texts, parent())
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
        app.bridge.screen.status.full.en.let { assertTrue(it, "Location is off" in it) }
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

    @Test fun reportIsSavedWhereTheUserWants() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        app.log.add("test", "a line of yesterday")
        fun save(place: Uri, result: Int): String? {
            ShadowDialog.reset()
            activity.findViewById<View>(R.id.menu).performClick()
            val menu = ShadowPopupMenu.getLatestPopupMenu().menu
            val entry = (0 until menu.size()).map(menu::getItem).single { it.title == activity.getString(R.string.report) }
            menu.performIdentifierAction(entry.itemId, 0)
            (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            pass(100)
            ShadowDialog.reset()
            val asked = shadowOf(activity).nextStartedActivityForResult.intent
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, asked.action)
            assertTrue(asked.getStringExtra(Intent.EXTRA_TITLE)!!.matches(Regex("chessboard-bridge-[0-9-]{15}.txt")))
            shadowOf(activity).receiveResult(asked, result, Intent().setData(place))
            Thread.sleep(300)
            pass(100)
            return (ShadowDialog.getLatestDialog() as AlertDialog?)?.findViewById<TextView>(android.R.id.message)?.text?.toString()
        }
        val place = Uri.parse("content://downloads/report")
        val written = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(place, written)
        assertEquals("the user went back", null, save(place, Activity.RESULT_CANCELED))
        assertEquals("", written.toString())
        assertEquals("The report is saved.", save(place, Activity.RESULT_OK))
        assertTrue(written.toString().startsWith("Chessboard Bridge ") && "a line of yesterday" in written.toString())
        val full = Uri.parse("content://downloads/full")
        shadowOf(app.contentResolver).registerOutputStreamSupplier(full) { throw IOException("full") }
        assertEquals(activity.getString(R.string.no_report), save(full, Activity.RESULT_OK))
    }

    @Test fun problemIsShownInLargeLettersAndClosesWithATouch() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun view(id: Int) = activity.findViewById<View>(id)
        view(R.id.action).performClick()
        val gatt = serve(0)
        report(gatt)
        for (closer in listOf(R.id.notice, R.id.noticeText, R.id.noticeClose)) {
            app.bridge.onPage(Page(Mode.BOT, "$start w KQkq - 0 1", userIsWhite = true), app.now)
            pass(1_000)
            assertEquals(View.GONE, view(R.id.notice).visibility)
            report(gatt, start.replace("PPPPPPPP", "PPPP1PPP"))
            // The page reports again and again.
            repeat(3) { app.bridge.onPage(Page(Mode.BOT, "$start w KQkq - 0 1", userIsWhite = true), app.now); pass(4_000) }
            assertEquals(View.VISIBLE, view(R.id.notice).visibility)
            assertEquals("A piece is missing", activity.findViewById<TextView>(R.id.noticeHeadline).text.toString())
            assertEquals("A piece is missing", activity.findViewById<TextView>(R.id.status).text.toString())
            assertEquals(listOf(View.VISIBLE, View.GONE), listOf(R.id.noticeAction, R.id.action).map { view(it).visibility })
            view(closer).performClick()
            assertEquals("then the line offers the button", listOf(View.GONE, View.VISIBLE), listOf(R.id.notice, R.id.action).map { view(it).visibility })
            view(R.id.bar).performClick()
            assertEquals("a touch on the line opens it again", View.VISIBLE, view(R.id.notice).visibility)
            report(gatt)
            pass(1_000)
        }
        app.disconnect()
    }

    @Test fun boltShowsOnlyWhileTheBoardCharges() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.getSharedPreferences("board", Context.MODE_PRIVATE).edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.action).performClick()
        report(serve(0))
        pass(300)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.battery).visibility)
        assertEquals("the board does not know it yet", "…", activity.findViewById<TextView>(R.id.batteryText).text.toString())
        for (charging in listOf(true, false)) {
            app.bridge.driver.onResponseData(byteArrayOf(0x41, 2, 0x0C, if (charging) 1 else 0, 32), app.now)
            pass(300)
            assertEquals("32%", activity.findViewById<TextView>(R.id.batteryText).text.toString().filterNot(Char::isWhitespace))
            assertEquals(charging, activity.findViewById<View>(R.id.batteryIcon).foreground != null)
        }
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
        pass(1_500)
        assertEquals("Bluetooth is off", activity.findViewById<TextView>(R.id.noticeHeadline).text.toString())
        assertEquals("nothing to press here", View.GONE, activity.findViewById<View>(R.id.noticeAction).visibility)
        app.disconnect()
        assertEquals(Link.OFF, app.bridge.driver.link)
    }

    /** Any device can use the name of the board. */
    @Test fun anotherBoardIsUsedOnlyWhenTheUserAgrees() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        val stored = app.getSharedPreferences("board", Context.MODE_PRIVATE)
        stored.edit().putString("address", ADDRESS).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.findViewById<Button>(R.id.action).performClick()
        val before = ShadowDialog.getLatestDialog()
        fun connections(address: String) = shadowOf(adapter.getRemoteDevice(address)).bluetoothGatts.size
        fun failDirect(address: String) {
            val gatt = shadowOf(adapter.getRemoteDevice(address)).bluetoothGatts.last()
            shadowOf(gatt).gattCallback.onConnectionStateChange(gatt, 133, BluetoothGatt.STATE_DISCONNECTED)
            pass(2_500)
        }
        failDirect(ADDRESS)
        find(OTHER)
        find(ADDRESS)
        assertEquals("the last board wins without a question", listOf(0, 2), listOf(OTHER, ADDRESS).map(::connections))
        failDirect(ADDRESS)
        // The next try is a direct one again.
        pass(3_000)
        failDirect(ADDRESS)
        pass(10_000)
        assertSame("no question yet", before, ShadowDialog.getLatestDialog())
        find(OTHER)
        pass(5_500)
        assertEquals("no connection without a yes", 0, connections(OTHER))
        val dialog = ShadowDialog.getLatestDialog() as android.app.AlertDialog
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        pass(500)
        assertEquals(1, connections(OTHER))
        assertEquals(OTHER, stored.getString("address", null))
        app.disconnect()
    }

    @Test fun firstBoardNeedsNoQuestion() {
        allow()
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        app.connect()
        pass(100)
        find(OTHER)
        assertEquals(1, shadowOf(adapter.getRemoteDevice(OTHER)).bluetoothGatts.size)
        app.disconnect()
    }

    /** The search finds a device with the name of the board. */
    private fun find(address: String) {
        val name = MoveProtocol.NAME.toByteArray()
        val record: ScanRecord = ReflectionHelpers.callStaticMethod(
            ScanRecord::class.java, "parseFromBytes",
            ClassParameter.from(ByteArray::class.java, byteArrayOf((name.size + 1).toByte(), 9) + name),
        )
        val result = ScanResult(adapter.getRemoteDevice(address), 0, 1, 0, 0, 0, -50, 0, record, 0)
        shadowOf(adapter.bluetoothLeScanner).scanCallbacks.toList().also { assertTrue("the app searches", it.isNotEmpty()) }
            .forEach { it.onScanResult(1, result) }
        pass(50)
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

    private fun report(gatt: BluetoothGatt, pieces: String = start) {
        val item = gatt.services.flatMap { it.characteristics }.first { it.uuid == UUID.fromString(MoveProtocol.POSITION_NOTIFY) }
        val board = MoveProtocol.target(Placement.fromFen(pieces)!!).copyOfRange(2, 34)
        shadowOf(gatt).gattCallback.onCharacteristicChanged(gatt, item, byteArrayOf(1, 0x24) + board + ByteArray(4))
    }

    private companion object {
        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
        const val OTHER = "11:22:33:44:55:66"
    }
}
