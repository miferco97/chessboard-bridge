package app.movebridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.movebridge.core.Link
import app.movebridge.core.Phase
import app.movebridge.core.Screen
import java.io.File

class MainActivity : Activity() {
    private val app get() = application as App
    private lateinit var web: WebView
    private lateinit var logView: TextView
    private lateinit var logPanel: ScrollView
    private var boardPage: BoardPage? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        logView = findViewById(R.id.log)
        logPanel = findViewById(R.id.logPanel)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { view, insets ->
            val edge = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(edge.left, edge.top, edge.right, edge.bottom)
            WindowInsetsCompat.CONSUMED
        }
        findViewById<Button>(R.id.connect).setOnClickListener {
            if (app.bridge.driver.link == Link.OFF) connect() else {
                settingsAutoConnect = false
                app.disconnect()
            }
        }
        findViewById<Button>(R.id.menu).setOnClickListener(::showMenu)
        openWeb(getPreferences(MODE_PRIVATE).getString("address", null) ?: BOTS)
        if (settingsAutoConnect && missingPermissions().isEmpty()) connect()
    }

    override fun onStart() {
        super.onStart()
        app.visible = true
        app.onScreen = ::show
        show(app.bridge.screen)
    }

    override fun onStop() {
        // Open the same game again if Android closes the app in the background.
        web.url?.takeIf { Uri.parse(it).host == "www.chess.com" }
            ?.let { getPreferences(MODE_PRIVATE).edit().putString("address", it).apply() }
        CookieManager.getInstance().flush()
        app.onScreen = null
        app.visible = false
        super.onStop()
    }

    override fun onDestroy() {
        app.log.onLine = null
        app.bridge.onPageGone(app.now)
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Enough for one screen")
    @Suppress("DEPRECATION", "GestureBackNavigation")
    override fun onBackPressed() = if (web.canGoBack()) web.goBack() else super.onBackPressed()

    @SuppressLint("SetJavaScriptEnabled") // chess.com does not work without it.
    private fun openWeb(address: String) {
        val holder = findViewById<FrameLayout>(R.id.page)
        holder.removeAllViews()
        web = WebView(this)
        holder.addView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = WebChromeClient()
        val works = app.page.attach(web) {
            val last = web.url ?: BOTS
            holder.removeAllViews()
            web.destroy()
            openWeb(last)
        }
        if (!works) Toast.makeText(this, R.string.old_webview, Toast.LENGTH_LONG).show()
        web.loadUrl(address)
    }

    // ---------- connection ----------

    private var settingsAutoConnect: Boolean
        get() = getPreferences(MODE_PRIVATE).getBoolean("autoConnect", false)
        set(value) = getPreferences(MODE_PRIVATE).edit().putBoolean("autoConnect", value).apply()

    private fun missingPermissions(): List<String> {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    }

    @SuppressLint("MissingPermission")
    private fun connect() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            val notify = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
            return requestPermissions((missing + notify).toTypedArray(), ASK_PERMISSIONS)
        }
        if (getSystemService(BluetoothManager::class.java).adapter?.isEnabled == false) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 0)
        }
        settingsAutoConnect = true
        app.connect()
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (code == ASK_PERMISSIONS && missingPermissions().isEmpty()) connect()
        else app.log.add("app", "the user did not allow Bluetooth")
    }

    // ---------- screen ----------

    private fun show(screen: Screen) {
        boardPage?.show(screen)
        val battery = screen.battery?.let { ", ${it.percent} %${if (it.charging) " charging" else ""}" }.orEmpty()
        val weak = if (screen.weakPieces.isEmpty()) "" else ", ${screen.weakPieces.size} pieces below 20 %"
        val board = if (screen.link == Link.READY) screen.link.label + battery + weak else "${screen.link.label}: ${screen.linkReason}"
        findViewById<TextView>(R.id.link).text = "Board: ${board.removeSuffix(": ")}\nPage: ${screen.mode?.label ?: "loading"}"
        findViewById<Button>(R.id.connect).setText(if (screen.link == Link.OFF) R.string.connect else R.string.disconnect)
        findViewById<TextView>(R.id.status).text = screen.status.text
        findViewById<View>(R.id.statusRow).setBackgroundColor(
            getColor(
                when (screen.status.phase) {
                    Phase.IN_SYNC -> R.color.good
                    Phase.MOVING, Phase.SENDING, Phase.USER_MOVING -> R.color.busy
                    Phase.STUCK, Phase.WRONG, Phase.REFUSED, Phase.PAGE_CHANGED, Phase.BAD_PLACE -> R.color.bad
                    else -> R.color.idle
                },
            ),
        )
        val action = findViewById<Button>(R.id.action)
        val canRetry = screen.link == Link.WAITING || screen.status.phase in setOf(Phase.STUCK, Phase.WRONG, Phase.PAUSED)
        when {
            screen.status.phase == Phase.MOVING -> action.offer(R.string.stop) { app.bridge.stop(app.now) }
            canRetry -> action.offer(R.string.retry) { app.bridge.retry(app.now) }
            else -> action.visibility = View.GONE
        }
        val keepOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (screen.link == Link.OFF) window.clearFlags(keepOn) else window.addFlags(keepOn)
    }

    private fun Button.offer(text: Int, run: () -> Unit) {
        setText(text)
        setOnClickListener { run() }
        visibility = View.VISIBLE
    }

    private fun showMenu(anchor: View) {
        val actions = listOf(
            R.string.bots to { web.loadUrl(BOTS) },
            R.string.puzzles to { web.loadUrl("https://www.chess.com/puzzles") },
            R.string.lessons to { web.loadUrl("https://www.chess.com/lessons") },
            R.string.analysis to { web.loadUrl("https://www.chess.com/analysis") },
            R.string.board to ::showBoardPage,
            R.string.turn to { app.turnBoard() },
            R.string.reload to { web.reload() },
            R.string.log to ::toggleLog,
            R.string.share to ::share,
        )
        PopupMenu(this, anchor).run {
            actions.forEachIndexed { index, (title, _) -> menu.add(0, index, index, title) }
            setOnMenuItemClickListener { actions[it.itemId].second(); true }
            show()
        }
    }

    private fun showBoardPage() {
        app.bridge.askPieces()
        val page = BoardPage(layoutInflater.inflate(R.layout.board, null), app).also { boardPage = it }
        AlertDialog.Builder(this).setTitle(R.string.board).setView(page.view)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.defaults) { _, _ -> page.useDefaults() }
            .setOnDismissListener { boardPage = null; page.save() }
            .show()
    }

    private fun toggleLog() {
        val opening = logPanel.visibility == View.GONE
        logPanel.visibility = if (opening) View.VISIBLE else View.GONE
        app.log.onLine = if (opening) { _ -> logView.post(::refreshLog) } else null
        refreshLog()
    }

    private fun refreshLog() {
        logView.text = app.log.recentLines()
        logPanel.post { logPanel.fullScroll(View.FOCUS_DOWN) }
    }

    private fun share() {
        val file = File(cacheDir, "share/move-bridge-diagnosis.txt")
        app.log.export("${app.header()}\n${app.bridge.screen}", file) {
            runOnUiThread {
                val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(send, getString(R.string.share)))
            }
        }
    }

    private companion object {
        const val BOTS = "https://www.chess.com/play/computer"
        const val ASK_PERMISSIONS = 1
    }
}
