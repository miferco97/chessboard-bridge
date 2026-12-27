package app.movebridge

import android.view.View
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.movebridge.core.PieceBattery
import app.movebridge.core.Screen
import app.movebridge.core.Timing

/** The board settings: two waiting times, the orientation, the batteries and the firmware version. */
class BoardPage(val view: View, private val app: App) {
    private val delay = view.findViewById<SeekBar>(R.id.delay)
    private val restore = view.findViewById<SeekBar>(R.id.restore)
    private val match = view.findViewById<Switch>(R.id.match)

    // The ranges and steps are those of the Chessnut Next app.
    private val moveDelay get() = delay.progress * 50L
    private val moveRestore get() = 250 + restore.progress * 250L

    init {
        val changes = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, byUser: Boolean) = showTimes()
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = Unit
        }
        delay.setOnSeekBarChangeListener(changes)
        restore.setOnSeekBarChangeListener(changes)
        set(app.bridge.timing)
        match.isChecked = app.bridge.matchScreen
        show(app.bridge.screen)
    }

    private fun set(timing: Timing) {
        delay.progress = (timing.moveDelay / 50).toInt()
        restore.progress = ((timing.moveRestore - 250) / 250).toInt()
        showTimes()
    }

    private fun showTimes() {
        view.findViewById<TextView>(R.id.delayLabel).text = view.context.getString(R.string.move_delay, moveDelay / 1000f)
        view.findViewById<TextView>(R.id.restoreLabel).text = view.context.getString(R.string.move_restore, moveRestore / 1000f)
    }

    fun useDefaults() {
        set(Timing())
        match.isChecked = false
    }

    fun save() {
        val now = app.bridge.timing
        if (moveDelay != now.moveDelay || moveRestore != now.moveRestore) app.saveTiming(moveDelay, moveRestore)
        if (match.isChecked != app.bridge.matchScreen) app.saveMatchScreen(match.isChecked)
    }

    fun show(screen: Screen) {
        val context = view.context
        val unknown = context.getString(R.string.unknown)
        val battery = screen.battery?.let { "${it.percent} %${if (it.charging) ", charging" else ""}" }
        view.findViewById<TextView>(R.id.details).text = listOf(
            context.getString(R.string.board_battery, battery ?: unknown),
            context.getString(R.string.firmware, screen.firmware ?: unknown),
            *pieces(screen.pieces).toTypedArray(),
        ).joinToString("\n")
    }

    /** One line for each kind of piece, for example "White rooks: 90, 85 %". */
    private fun pieces(all: List<PieceBattery>) = all.groupBy { it.name }.map { (name, same) ->
        val side = if (name[0].isUpperCase()) "White" else "Black"
        "$side ${KINDS[name.uppercase()]}: ${same.joinToString { it.percent?.toString() ?: "?" }} %"
    }

    private companion object {
        val KINDS = mapOf("P" to "pawns", "R" to "rooks", "N" to "knights", "B" to "bishops", "Q" to "queens", "K" to "king")
    }
}
