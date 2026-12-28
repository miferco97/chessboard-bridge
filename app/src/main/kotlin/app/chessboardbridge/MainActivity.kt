package app.chessboardbridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.chessboardbridge.core.Link
import app.chessboardbridge.core.Mode
import app.chessboardbridge.core.Phase
import app.chessboardbridge.core.Screen
import app.chessboardbridge.core.Status
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val app get() = application as App
    /** Speaks the chosen language. */
    private lateinit var words: Context
    private lateinit var web: WebView
    private var logOpen = false
    private var boardPage: BoardPage? = null
    private var boardDialog: Dialog? = null
    /** A notice that comes until the user accepts it. */
    private var acceptDialog: Dialog? = null
    /** After a crash of the page: its address, until the user sees the app again. */
    private var waiting: String? = null
    private var crashedAt = Long.MIN_VALUE / 2
    private var awakeUntil = 0L
    private val shower: (Screen) -> Unit = ::show

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        build()
        openWeb(getPreferences(MODE_PRIVATE).getString("address", null) ?: app.language.address(BOTS))
        if (settingsAutoConnect && missingPermissions().isEmpty()) connect()
        askAcceptance()
    }

    private val accepted get() = getPreferences(MODE_PRIVATE).getBoolean("accepted", false)

    /** Once, at the first start. Who installs only the APK does not see the README. */
    private fun askAcceptance() {
        if (!accepted) askToAccept("accepted", R.layout.first_start, ::tellAgedWebView)
    }

    /** On the way to the first game against a person. The user must know that the board plays there too, and how to stop that. */
    private fun askAboutPeople(mode: Mode?) {
        if (mode != Mode.PEOPLE || !app.bridge.playPeople || !accepted || acceptDialog?.isShowing == true) return
        if (!getPreferences(MODE_PRIVATE).getBoolean("acceptedPeople", false)) askToAccept("acceptedPeople", R.layout.first_people)
    }

    private fun askToAccept(key: String, layout: Int, then: () -> Unit = {}) {
        acceptDialog = Dialog(words, android.R.style.Theme_Material_Dialog_NoActionBar).apply {
            setContentView(layout)
            setCancelable(false)
            findViewById<View>(R.id.accept).setOnClickListener {
                getPreferences(MODE_PRIVATE).edit().putBoolean(key, true).apply()
                app.log.add("app", "the user accepted: $key")
                dismiss()
                then()
            }
            window?.run {
                setBackgroundDrawableResource(R.drawable.dialog)
                setLayout(noticeWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            show()
        }
    }

    private val noticeWidth get() =
        minOf(resources.getDimensionPixelSize(R.dimen.notice_width), ((resources.configuration.screenWidthDp - 20) * resources.displayMetrics.density).toInt())

    /** Makes the screen for the present language and size. The chess.com page is only moved, so a game goes on. */
    private fun build() {
        words = app.language.wrap(this)
        val root = LayoutInflater.from(words).inflate(R.layout.main, null) as LinearLayout
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val edge = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(edge.left, edge.top, edge.right, edge.bottom)
            WindowInsetsCompat.CONSUMED
        }
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            root.findViewById<FrameLayout>(R.id.page).addView(web)
        }
        setContentView(root)
        findViewById<View>(R.id.menu).setOnClickListener(::showMenu)
        findViewById<View>(R.id.bar).setOnClickListener {
            if (app.bridge.screen.noticeClosed) app.bridge.openNotice(app.now) else showBoardPage()
        }
        for (id in listOf(R.id.notice, R.id.noticeText, R.id.noticeClose)) findViewById<View>(id).setOnClickListener { app.bridge.closeNotice() }
        // A low screen needs the whole width, or a long text hides below the button.
        val low = resources.configuration.screenHeightDp < 480
        if (wide && !low) findViewById<View>(R.id.notice).layoutParams.width = noticeWidth
        findViewById<View>(R.id.markName).visibility = if (wide) View.VISIBLE else View.GONE
        findViewById<View>(R.id.line).addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> showWhatFits() }
        showLog()
    }

    /** The page stays: only the parts around it are made again. */
    override fun onConfigurationChanged(next: Configuration) {
        super.onConfigurationChanged(next)
        rebuild()
    }

    private fun rebuild() {
        val reopen = boardDialog != null
        boardPage?.save()
        boardDialog?.dismiss()
        boardPage = null
        boardDialog = null
        acceptDialog?.dismiss()
        build()
        askAcceptance()
        show(app.bridge.screen)
        if (reopen) showBoardPage()
    }

    override fun onStart() {
        super.onStart()
        app.visible = true
        app.bridge.driver.hurry(app.now)
        app.onScreen = shower
        app.onOtherBoard = { address -> explain(R.string.other_board, R.string.connect) { app.useBoard(address) } }
        show(app.bridge.screen)
        reopenAfterCrash()
    }

    override fun onStop() {
        // Open the same game again if Android closes the app in the background.
        (waiting ?: web.url)?.takeIf { Uri.parse(it).host == "www.chess.com" }
            ?.let { getPreferences(MODE_PRIVATE).edit().putString("address", it).apply() }
        CookieManager.getInstance().flush()
        // Android 11 and older can start the next screen before this one ends.
        if (app.onScreen === shower) {
            app.onScreen = null
            app.onOtherBoard = null
            app.visible = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        boardDialog?.dismiss()
        acceptDialog?.dismiss()
        if (app.onScreen == null) {
            app.log.onLine = null
            app.bridge.onPageGone(app.now)
        }
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Enough for one screen")
    @Suppress("DEPRECATION", "GestureBackNavigation")
    override fun onBackPressed() = if (web.canGoBack()) web.goBack() else super.onBackPressed()

    private fun openWeb(address: String) {
        makeWeb()
        web.loadUrl(address)
    }

    @SuppressLint("SetJavaScriptEnabled") // chess.com does not work without it.
    private fun makeWeb() {
        val holder = findViewById<FrameLayout>(R.id.page)
        holder.removeAllViews()
        web = WebView(this)
        holder.addView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webChromeClient = WebChromeClient()
        val works = app.page.attach(web, onOtherSite = { open(Intent(Intent.ACTION_VIEW, it)) }) {
            val last = web.url ?: app.language.address(BOTS)
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
            makeWeb()
            // In the background, or again and again, the memory is too small. Loading at once would make it worse.
            val again = app.now - crashedAt < 60_000
            crashedAt = app.now
            waiting = last
            if (app.visible) if (again) explain(R.string.page_crashed, R.string.reload, ::reload) else reopenAfterCrash()
        }
        if (works) tellAgedWebView() else explain(R.string.old_webview, R.string.open, ::updateWebView)
    }

    private fun updateWebView() {
        val name = WebView.getCurrentWebViewPackage()?.packageName ?: "com.google.android.webview"
        open(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$name")))
    }

    private fun tellAgedWebView() {
        // The first start shows one window at a time.
        if (!accepted) return
        val version = WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull() ?: return
        if (version >= GOOD_WEBVIEW || getPreferences(MODE_PRIVATE).getInt("toldWebView", 0) == version) return
        getPreferences(MODE_PRIVATE).edit().putInt("toldWebView", version).apply()
        explain(R.string.aged_webview, R.string.open, ::updateWebView)
    }

    private fun reload() = if (waiting == null) web.reload() else reopenAfterCrash()

    private fun reopenAfterCrash() {
        waiting?.let(web::loadUrl)
        waiting = null
    }

    /** Something that the user must do outside the app. It stays until the user has read it. */
    private fun explain(text: Int, button: Int? = null, solution: () -> Unit = {}) {
        AlertDialog.Builder(words, android.R.style.Theme_DeviceDefault_Dialog_Alert).setMessage(text).run {
            setNegativeButton(R.string.close, null)
            if (button != null) setPositiveButton(button) { _, _ -> solution() }
            show()
        }
    }

    /** With an [answer] code, the result comes to [onActivityResult]. */
    private fun open(place: Intent, answer: Int = -1) {
        try {
            startActivityForResult(place, answer)
        } catch (error: ActivityNotFoundException) {
            app.log.add("app", "cannot open: $error")
        }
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

    private fun disconnect() {
        settingsAutoConnect = false
        app.disconnect()
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<String>, results: IntArray) {
        if (code != ASK_PERMISSIONS || results.isEmpty()) return
        if (missingPermissions().isEmpty()) return connect()
        app.log.add("app", "the user did not allow Bluetooth")
        // After two refusals Android does not ask again, so only its settings help.
        explain(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) R.string.allow_bluetooth else R.string.allow_location,
            R.string.open,
        ) { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    // ---------- screen ----------

    private fun show(screen: Screen) {
        // On while the board is connected, and for some minutes after a loss, but not all night without a board.
        if (screen.link == Link.READY) awakeUntil = app.now + 300_000
        val awake = screen.link != Link.OFF && app.now < awakeUntil
        window.decorView.keepScreenOn = awake
        boardPage?.view?.keepScreenOn = awake
        boardPage?.show(screen)
        askAboutPeople(screen.mode)
        app.sound(screen)
        val code = app.language.code
        val ready = screen.link == Link.READY
        val bad = screen.isProblem
        findViewById<View>(R.id.chip).showStatus(screen, code, short = true)
        showNotice(screen.notice, code)
        // Only a problem fills the whole line with colour.
        findViewById<View>(R.id.bar).setBackgroundColor(getColor(if (bad) R.color.bad else R.color.chrome))
        findViewById<ImageView>(R.id.link).run {
            val (icon, colour) = when (screen.link) {
                Link.READY -> R.drawable.ic_board_on to R.color.good_icon
                Link.OFF -> R.drawable.ic_board_off to R.color.quiet
                else -> R.drawable.ic_board_search to R.color.low
            }
            setImageResource(icon)
            setColorFilter(getColor(if (bad) R.color.text else colour))
            contentDescription = words.getString(R.string.link_spoken, screen.link.label[code])
        }
        findViewById<View>(R.id.battery).visibility = if (ready) View.VISIBLE else View.GONE
        if (ready) {
            // Null for up to 40 s after the board was switched on, because it does not know its battery yet.
            val battery = screen.battery
            val percent = battery?.percent ?: 0
            val charging = battery?.charging == true
            findViewById<View>(R.id.battery).contentDescription =
                if (battery == null) words.getString(R.string.battery_unknown)
                else words.getString(if (charging) R.string.charging_spoken else R.string.battery_spoken, percent)
            findViewById<TextView>(R.id.batteryText).text = if (battery == null) "…" else words.getString(R.string.percent, percent)
            findViewById<ImageView>(R.id.batteryIcon).run {
                // The filled part of the picture lies between 4.5 and 16.5 of 24.
                drawable.level = ((4.5 + 0.12 * percent) / 24 * 10_000).toInt()
                val colour = if (charging) R.color.good_icon else if (battery != null && percent < 20) R.color.low else R.color.text
                setColorFilter(getColor(if (bad) R.color.text else colour))
                foreground = if (charging) getDrawable(R.drawable.ic_bolt) else null
            }
        }
        val action = findViewById<Button>(R.id.action)
        val paused = screen.status.phase == Phase.PAUSED
        val letters = resources.configuration.fontScale
        val crowded = !wide && letters > 1.5f
        // The notice has its own button. In a crowded line this one comes and goes with each try to connect, and would move the notice below a finger.
        val canRetry = screen.link == Link.WAITING && !(crowded && screen.notice != null) || screen.status.canRetry && screen.noticeClosed
        when {
            screen.link == Link.OFF -> action.offer(R.string.connect, ::connect)
            screen.status.phase == Phase.MOVING -> action.offer(R.string.stop) { app.bridge.stop(app.now) }
            paused -> action.offer(R.string.go_on) { app.bridge.retry(app.now) }
            canRetry -> action.offer(R.string.retry) { app.bridge.retry(app.now) }
            else -> action.visibility = View.GONE
        }
        // On a phone the name of a problem and its button need the whole line. After a stop the text must not break either.
        val offered = !wide && action.visibility == View.VISIBLE
        val tight = offered && (bad || paused || letters > 1.15f)
        // Beside a button the largest letters break inside a word. During a motion the line must not grow, and its text is short.
        stack(crowded && offered && screen.status.phase != Phase.MOVING)
        findViewById<View>(R.id.link).visibility = if (tight) View.GONE else View.VISIBLE
        if (tight) findViewById<View>(R.id.battery).visibility = View.GONE
        val strong = screen.link == Link.OFF || bad
        action.backgroundTintList = getColorStateList(if (strong) R.color.maple else R.color.surface)
        action.setTextColor(getColor(if (strong) R.color.chrome else R.color.text))
        // On a phone there is no space for this beside a button or a problem.
        val weak = screen.weakPieces.size.takeIf { ready && !bad } ?: 0
        val space = wide || action.visibility == View.GONE
        findViewById<TextView>(R.id.details).run {
            visibility = if (weak > 0 && space) View.VISIBLE else View.GONE
            text = words.resources.getQuantityString(R.plurals.weak_pieces, weak, weak)
        }
    }

    /** Puts the button below the text, or beside it. */
    private fun stack(below: Boolean) {
        val texts = findViewById<LinearLayout>(R.id.texts)
        val action = findViewById<View>(R.id.action)
        if ((action.parent === texts) == below) return
        (action.parent as ViewGroup).removeView(action)
        texts.orientation = if (below) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (below) texts.addView(action) else findViewById<ViewGroup>(R.id.line).addView(action, 1)
    }

    /** Shows the mark, and the number of weak pieces, only where they fit. Only the transparency changes, so this starts no new layout. */
    private fun showWhatFits() {
        val mark = findViewById<View>(R.id.mark)
        val details = findViewById<TextView>(R.id.details)
        details.alpha = if (details.showsWholeWords) 1f else 0f
        val texts = listOf(findViewById<View>(R.id.chip), details).filter { it.visibility == View.VISIBLE && it.alpha > 0 }
        val icons = listOf(R.id.action, R.id.link, R.id.battery, R.id.menu).map { findViewById<View>(it) }.filter { it.visibility == View.VISIBLE }
        val air = 8 * resources.displayMetrics.density
        fun left(view: View) = IntArray(2).also(view::getLocationInWindow)[0]
        val free = texts.all { left(it) + it.width + air < left(mark) } && icons.all { left(it) > left(mark) + mark.width + air }
        mark.alpha = if (free && !app.bridge.screen.isProblem) 0.4f else 0f
    }

    /** False when the text is cut, or breaks inside a word. */
    private val TextView.showsWholeWords get() = layout?.run {
        (0 until lineCount).all { getEllipsisCount(it) == 0 && (getLineEnd(it) == text.length || text[getLineEnd(it) - 1].isWhitespace()) }
    } ?: true

    private val wide get() = resources.configuration.screenWidthDp >= 600

    private val Status.canRetry get() = phase == Phase.STUCK || phase == Phase.WRONG

    private fun showNotice(notice: Status?, code: String) {
        findViewById<View>(R.id.notice).visibility = if (notice == null) View.GONE else View.VISIBLE
        if (notice == null) return
        // A hint has its own colour: nothing has stopped yet.
        findViewById<View>(R.id.notice).background.mutate().setTint(getColor(if (notice.hint != null) R.color.hint else R.color.bad))
        findViewById<TextView>(R.id.noticeHeadline).put(notice.headline!![code])
        findViewById<TextView>(R.id.noticeText).put(notice.text[code])
        findViewById<Button>(R.id.noticeAction).run {
            when {
                notice.phase == Phase.NO_PAGE -> offer(R.string.reload, ::reload)
                notice.canRetry && !notice.boardRepairs -> offer(R.string.retry) { app.bridge.retry(app.now) }
                else -> visibility = View.GONE
            }
        }
    }

    private fun Button.offer(text: Int, run: () -> Unit) {
        setText(text)
        setOnClickListener { run() }
        visibility = View.VISIBLE
    }

    private fun showMenu(anchor: View) {
        val actions = listOf(
            R.string.board to ::showBoardPage,
            if (app.bridge.driver.link == Link.OFF) R.string.connect_board to ::connect else R.string.disconnect to ::disconnect,
            R.string.reload to ::reload,
            (if (logOpen) R.string.hide_log else R.string.show_log) to { logOpen = !logOpen; showLog() },
            R.string.report to ::offerReport,
        )
        PopupMenu(words, anchor).run {
            actions.forEachIndexed { index, (title, _) -> menu.add(0, index, index, title) }
            setOnMenuItemClickListener { actions[it.itemId].second(); true }
            show()
        }
    }

    private fun showBoardPage() {
        if (boardDialog != null) return
        app.bridge.askPieces()
        val page = BoardPage(words, app) {
            // The language button is still inside its own touch, so the screen is made again just after it.
            window.decorView.post(::rebuild)
            web.url?.let { old -> app.language.translate(old).takeIf { it != old }?.let(web::loadUrl) }
        }
        boardPage = page
        boardDialog = page.open { closed ->
            // Android tells this late: a new page can already be open.
            if (boardDialog === closed) {
                boardPage = null
                boardDialog = null
            }
        }
        show(app.bridge.screen)
    }

    private fun showLog() {
        findViewById<View>(R.id.logPanel).visibility = if (logOpen) View.VISIBLE else View.GONE
        app.log.onLine = if (logOpen) { _ -> window.decorView.post(::refreshLog) } else null
        if (logOpen) refreshLog()
    }

    private fun refreshLog() {
        findViewById<TextView>(R.id.log).text = app.log.recentLines()
        findViewById<ScrollView>(R.id.logPanel).run { post { fullScroll(View.FOCUS_DOWN) } }
    }

    private fun offerReport() {
        AlertDialog.Builder(words, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(R.string.report).setMessage(R.string.report_hint)
            .setPositiveButton(R.string.save) { _, _ -> chooseReportPlace() }
            .setNegativeButton(R.string.send) { _, _ -> share() }
            .setNeutralButton(R.string.close, null)
            .show()
    }

    private fun share() {
        val file = File(cacheDir, "share/chessboard-bridge-report.txt")
        writeReport({ file.parentFile?.mkdirs(); file.outputStream() }) {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, words.getString(R.string.report)))
        }
    }

    /** Android asks the user for the folder, so the app needs no permission for the storage. */
    private fun chooseReportPlace() {
        val time = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date())
        open(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "chessboard-bridge-$time.txt"),
            SAVE_REPORT,
        )
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val place = data?.data
        if (code != SAVE_REPORT || result != RESULT_OK || place == null) return
        writeReport({ contentResolver.openOutputStream(place) ?: throw IOException("no stream for the report") }) { explain(R.string.report_saved) }
    }

    private fun writeReport(target: () -> OutputStream, done: () -> Unit) =
        app.log.export("${app.header()}\n${app.bridge.screen}", target) { written ->
            runOnUiThread { if (written) done() else explain(R.string.no_report) }
        }

    private companion object {
        const val BOTS = "play/computer"
        const val ASK_PERMISSIONS = 1
        const val SAVE_REPORT = 2
        /** Older ones put some small windows of chess.com outside the screen, as the one that confirms a resignation. */
        const val GOOD_WEBVIEW = 125
    }
}
