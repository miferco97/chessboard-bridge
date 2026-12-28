package app.chessboardbridge

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.chessboardbridge.core.DrawnPiece
import app.chessboardbridge.core.Screen
import app.chessboardbridge.core.Timing
import app.chessboardbridge.core.pieceName
import app.chessboardbridge.core.squareName

/** The live board and the settings. Each change works at once. [context] speaks the chosen language. */
class BoardPage(private val context: Context, private val app: App, private val onLanguage: () -> Unit) {
    val view: View = LayoutInflater.from(context).inflate(R.layout.board, null)
    private val drawing = view.findViewById<BoardView>(R.id.drawing)
    private val delay = view.findViewById<SeekBar>(R.id.delay)
    private val restore = view.findViewById<SeekBar>(R.id.restore)
    private val match = view.findViewById<Switch>(R.id.match)
    private val people = view.findViewById<Switch>(R.id.people)
    private val puzzle = view.findViewById<Switch>(R.id.puzzle)
    private val unblock = view.findViewById<Switch>(R.id.unblock)
    private val lights = view.findViewById<Switch>(R.id.lights)
    private val hints = view.findViewById<Switch>(R.id.hints)
    private val sounds = view.findViewById<Switch>(R.id.sounds)

    // The ranges and steps are those of the Chessnut Next app.
    private val moveDelay get() = delay.progress * 50L
    private val moveRestore get() = 250 + restore.progress * 250L

    init {
        val screen = context.resources.configuration
        if (screen.isWide) {
            view.findViewById<LinearLayout>(R.id.columns).orientation = LinearLayout.HORIZONTAL
            for ((id, share) in listOf(R.id.boardColumn to 1.2f, R.id.settingsColumn to 1f)) {
                view.findViewById<View>(id).layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, share)
                    .apply { if (id == R.id.settingsColumn) marginStart = (32 * context.resources.displayMetrics.density).toInt() }
            }
        }
        val changes = object : SeekBar.OnSeekBarChangeListener {
            private var touched = false

            override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) {
                showTimes()
                // A keyboard or a screen reader changes the value without a touch.
                if (byUser && !touched) save()
            }

            override fun onStartTrackingTouch(bar: SeekBar) { touched = true }

            override fun onStopTrackingTouch(bar: SeekBar) {
                touched = false
                save()
            }
        }
        delay.setOnSeekBarChangeListener(changes)
        restore.setOnSeekBarChangeListener(changes)
        text(R.id.appVersion, context.getString(R.string.app_version, BuildConfig.VERSION_NAME))
        set(app.bridge.timing)
        match.isChecked = app.bridge.matchScreen
        match.setOnCheckedChangeListener { _, _ -> save() }
        people.isChecked = app.bridge.playPeople
        people.setOnCheckedChangeListener { _, _ -> save() }
        puzzle.isChecked = app.bridge.nextPuzzle
        puzzle.setOnCheckedChangeListener { _, _ -> save() }
        unblock.isChecked = app.bridge.unblock
        unblock.setOnCheckedChangeListener { _, _ -> save() }
        lights.isChecked = app.bridge.alertLights
        lights.setOnCheckedChangeListener { _, _ -> save() }
        hints.isChecked = app.bridge.placeHints
        hints.setOnCheckedChangeListener { _, _ -> save() }
        sounds.isChecked = app.alertSounds
        sounds.setOnCheckedChangeListener { _, _ -> save() }
        view.findViewById<Button>(R.id.defaults).setOnClickListener { useDefaults() }
        view.findViewById<Button>(R.id.turn).setOnClickListener { app.turnBoard() }
        view.findViewById<RadioGroup>(R.id.language).run {
            check(LANGUAGES.entries.first { it.value == app.language.choice }.key)
            setOnCheckedChangeListener { _, id ->
                app.language.choice = LANGUAGES.getValue(id)
                onLanguage()
            }
        }
        drawing.onChoice = { show(app.bridge.screen) }
        show(app.bridge.screen)
    }

    /** Opens the page over the whole screen. The chess.com page stays active below. */
    fun open(onClose: (Dialog) -> Unit): Dialog = Dialog(context, R.style.AppTheme).apply {
        setContentView(view)
        ViewCompat.setOnApplyWindowInsetsListener(view) { view, insets ->
            val edge = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(edge.left, edge.top, edge.right, edge.bottom)
            WindowInsetsCompat.CONSUMED
        }
        this@BoardPage.view.findViewById<View>(R.id.close).setOnClickListener { dismiss() }
        setOnDismissListener { save(); onClose(this) }
        show()
    }

    private fun set(timing: Timing) {
        delay.progress = (timing.moveDelay / 50).toInt()
        restore.progress = ((timing.moveRestore - 250) / 250).toInt()
        showTimes()
    }

    private fun showTimes() {
        text(R.id.delayValue, context.getString(R.string.seconds, moveDelay / 1000f))
        text(R.id.restoreValue, context.getString(R.string.seconds, moveRestore / 1000f))
    }

    private fun useDefaults() {
        set(Timing())
        match.isChecked = false
        people.isChecked = true
        puzzle.isChecked = false
        unblock.isChecked = true
        lights.isChecked = true
        hints.isChecked = true
        sounds.isChecked = true
        save()
    }

    fun save() {
        val now = app.bridge.timing
        if (moveDelay != now.moveDelay || moveRestore != now.moveRestore) app.saveTiming(moveDelay, moveRestore)
        if (match.isChecked != app.bridge.matchScreen) app.saveMatchScreen(match.isChecked)
        if (people.isChecked != app.bridge.playPeople) app.savePlayPeople(people.isChecked)
        if (puzzle.isChecked != app.bridge.nextPuzzle) app.saveNextPuzzle(puzzle.isChecked)
        if (unblock.isChecked != app.bridge.unblock) app.saveUnblock(unblock.isChecked)
        if (lights.isChecked != app.bridge.alertLights) app.saveAlertLights(lights.isChecked)
        if (hints.isChecked != app.bridge.placeHints) app.savePlaceHints(hints.isChecked)
        if (sounds.isChecked != app.alertSounds) app.alertSounds = sounds.isChecked
    }

    fun show(screen: Screen) {
        drawing.show(screen)
        view.findViewById<View>(R.id.chip).showStatus(screen, app.language.code)
        val unknown = context.getString(R.string.unknown)
        text(R.id.battery, screen.battery?.let { context.getString(if (it.charging) R.string.charging else R.string.percent, it.percent) } ?: unknown)
        text(R.id.firmware, screen.firmware ?: unknown)
        text(R.id.weakest, screen.pieces.filter { it.percent != null }.minByOrNull { it.percent!! }?.let { battery(it.name[0], it.percent) } ?: unknown)
        text(R.id.piece, drawing.chosen?.let(::describe) ?: context.getString(if (screen.sight.board == null) R.string.board_offline else R.string.rings))
    }

    private fun battery(piece: Char, percent: Int?): String {
        val name = pieceName(piece)[app.language.code].replaceFirstChar(Char::uppercase)
        return if (percent == null) name else context.getString(R.string.piece_battery, name, percent)
    }

    private fun describe(piece: DrawnPiece): String {
        val place = if (piece.spot.isBeside) R.string.in_strip else R.string.on_square
        val name = pieceName(piece.piece)[app.language.code].replaceFirstChar(Char::uppercase)
        val where = context.getString(place, name, squareName(piece.spot.square))
        return if (piece.percent == null) where else "$where, ${context.getString(R.string.percent, piece.percent)}"
    }

    private fun text(id: Int, text: String) = view.findViewById<TextView>(id).put(text)

    private companion object {
        val LANGUAGES = mapOf(R.id.automatic to "", R.id.english to "en", R.id.spanish to "es")
    }
}

/** Enough width for the board beside the settings. */
private val Configuration.isWide get() = screenWidthDp >= 720 && screenWidthDp > screenHeightDp
