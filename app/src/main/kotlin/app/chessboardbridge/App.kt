package app.chessboardbridge

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.WebView
import app.chessboardbridge.core.Alerts
import app.chessboardbridge.core.Bridge
import app.chessboardbridge.core.Link
import app.chessboardbridge.core.Screen
import app.chessboardbridge.core.Timing
import java.io.File

/** Holds everything that must outlive the screen: the board link, the game logic and the log. */
class App : Application() {
    lateinit var log: DiagnosisLog
        private set
    lateinit var bridge: Bridge
        private set
    lateinit var page: PageLink
        private set

    val language by lazy { Language(this) }
    private val alerts = Alerts()
    private val sounds by lazy { Sounds(this) }

    var onScreen: ((Screen) -> Unit)? = null

    /** Asks the user about a board with this address. Set while the user sees the app. */
    var onOtherBoard: ((String) -> Unit)? = null
    private val askedBoards = mutableSetOf<String>()
    private lateinit var radio: DrivenRadio

    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false
    private val settings by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    /** True while the user sees the app. */
    var visible = false
        set(value) {
            field = value
            startTicking()
        }

    val now get() = SystemClock.elapsedRealtime()

    override fun onCreate() {
        super.onCreate()
        log = DiagnosisLog(File(filesDir, "logs"))
        log.add("app", "start\n${header()}")
        radio = newRadio(this, log)
        radio.onOther = { address -> onOtherBoard?.let { ask -> if (askedBoards.add(address)) ask(address) } }
        page = PageLink(this, log, onPage = { bridge.onPage(it, now) }, onGone = { bridge.onPageGone(now) })
        val defaults = Timing()
        val saved = defaults.copy(
            moveDelay = settings.getLong("moveDelay", defaults.moveDelay),
            moveRestore = settings.getLong("moveRestore", defaults.moveRestore),
        )
        bridge = Bridge(radio, page, log, timing = saved) { onScreen?.invoke(it) }
        logTiming()
        bridge.playPeople = settings.getBoolean("playPeople", true)
        bridge.nextPuzzle = settings.getBoolean("nextPuzzle", false)
        bridge.placeHints = settings.getBoolean("placeHints", true)
        bridge.unblock = settings.getBoolean("unblock", true)
        bridge.alertLights = settings.getBoolean("alertLights", true)
        logUnblock()
        if (settings.getBoolean("matchScreen", false)) bridge.orient(true, settings.getBoolean("otherSide", false), now)
        radio.driver = bridge.driver
    }

    fun saveTiming(moveDelay: Long, moveRestore: Long) {
        bridge.timing = bridge.timing.copy(moveDelay = moveDelay, moveRestore = moveRestore)
        settings.edit().putLong("moveDelay", moveDelay).putLong("moveRestore", moveRestore).apply()
        logTiming()
    }

    fun savePlayPeople(on: Boolean) {
        bridge.playPeople = on
        settings.edit().putBoolean("playPeople", on).apply()
        log.add("app", "play against people: $on")
    }

    fun saveNextPuzzle(on: Boolean) {
        bridge.nextPuzzle = on
        settings.edit().putBoolean("nextPuzzle", on).apply()
        log.add("app", "next puzzle by itself: $on")
    }

    fun savePlaceHints(on: Boolean) {
        bridge.placeHints = on
        settings.edit().putBoolean("placeHints", on).apply()
        log.add("app", "hints about badly placed pieces: $on")
    }

    fun saveUnblock(on: Boolean) {
        bridge.unblock = on
        settings.edit().putBoolean("unblock", on).apply()
        logUnblock()
    }

    fun saveAlertLights(on: Boolean) {
        bridge.alertLights = on
        settings.edit().putBoolean("alertLights", on).apply()
        log.add("app", "red lights on the board: $on")
    }

    /** Only the sounds of this app. Those of chess.com have their own setting on the page. */
    var alertSounds: Boolean
        get() = settings.getBoolean("alertSounds", true)
        set(on) {
            settings.edit().putBoolean("alertSounds", on).apply()
            log.add("app", "sounds: $on")
        }

    /** Call it with each [screen] that the user sees. */
    fun sound(screen: Screen) {
        val alert = alerts.next(screen) ?: return
        if (alertSounds) sounds.play(alert)
    }

    fun saveMatchScreen(on: Boolean) {
        bridge.orient(on, otherSide = false, now)
        saveOrientation()
    }

    fun turnBoard() {
        bridge.turnBoard(now)
        saveOrientation()
    }

    private fun saveOrientation() =
        settings.edit().putBoolean("matchScreen", bridge.matchScreen).putBoolean("otherSide", bridge.otherSide).apply()

    /** Also at the start: without it, a refused move with no detour after it looks like a defect. */
    private fun logUnblock() = log.add("app", "free a stuck board: ${bridge.unblock}")

    private fun logTiming() = log.add("app", "move delay ${bridge.timing.moveDelay} ms, move restore ${bridge.timing.moveRestore} ms")

    fun useBoard(address: String) = radio.use(address)

    fun connect() {
        askedBoards.clear()
        bridge.driver.connect(now)
        LinkService.start(this)
        startTicking()
    }

    fun disconnect() {
        bridge.driver.disconnect(now)
        LinkService.stop(this)
    }

    fun header(): String {
        val memory = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return "Chessboard Bridge ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
            "${Build.MANUFACTURER} ${Build.MODEL}, memory ${memory.totalMem / 1_000_000} MB, " +
            "WebView ${WebView.getCurrentWebViewPackage()?.versionName ?: "missing"}"
    }

    private fun startTicking() {
        if (ticking) return
        ticking = true
        handler.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            bridge.tick(now)
            ticking = visible || bridge.driver.link != Link.OFF
            if (ticking) handler.postDelayed(this, 100)
        }
    }
}
