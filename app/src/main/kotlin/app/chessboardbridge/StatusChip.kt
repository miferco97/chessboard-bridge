package app.chessboardbridge

import android.graphics.Color
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import app.chessboardbridge.core.BoardDriver
import app.chessboardbridge.core.Link
import app.chessboardbridge.core.Phase
import app.chessboardbridge.core.Screen

/** The look of a state. [chip] is null when the state needs no attention. */
private class Look(val icon: Int, val chip: Int?)

private val Screen.look
    get() = when (status.phase) {
        Phase.ASKING -> Look(R.drawable.ic_wait, null)
        Phase.IN_SYNC -> if (status.yourTurn) Look(R.drawable.piece_p, R.color.good) else Look(R.drawable.ic_wait, null)
        Phase.MOVING -> Look(R.drawable.ic_busy, R.color.busy)
        Phase.SENDING, Phase.USER_MOVING -> Look(R.drawable.ic_send, R.color.surface)
        Phase.STUCK, Phase.WRONG, Phase.REFUSED, Phase.PAGE_CHANGED, Phase.BAD_PLACE, Phase.NO_POSITION -> Look(R.drawable.ic_bad, R.color.bad)
        Phase.OVER -> Look(R.drawable.ic_good, null)
        else -> Look(R.drawable.ic_idle, null)
    }

val Screen.isProblem get() = look.icon == R.drawable.ic_bad

/** Each new text costs a layout, and a screen reader says it again. */
fun TextView.put(next: String) { if (text.toString() != next) text = next }

/** Fills `status.xml`. [short]: only the name of a problem, because the notice over the page explains it. */
fun View.showStatus(screen: Screen, language: String, short: Boolean = false) {
    val look = screen.look
    val searching = screen.link != Link.OFF && screen.link != Link.READY && screen.status.phase in setOf(Phase.OFFLINE, Phase.NO_PAGE, Phase.NO_GAME)
    findViewById<TextView>(R.id.status).put(if (searching) {
        if (screen.linkReason == BoardDriver.STARTING) BoardDriver.STARTING[language]
        else listOfNotNull(screen.link.label, screen.linkReason.takeIf { screen.link == Link.WAITING }).joinToString(": ") { it[language] }
    } else (screen.status.headline.takeIf { short } ?: screen.status.full)[language])
    findViewById<ImageView>(R.id.statusIcon).setImageResource(look.icon)
    findViewById<View>(R.id.chip).background.mutate().setTint(look.chip?.let(context::getColor) ?: Color.TRANSPARENT)
}
