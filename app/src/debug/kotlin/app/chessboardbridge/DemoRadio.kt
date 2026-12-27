package app.chessboardbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.chessboardbridge.core.BoardDriver
import app.chessboardbridge.core.EMPTY
import app.chessboardbridge.core.Journal
import app.chessboardbridge.core.Loss
import app.chessboardbridge.core.MoveProtocol
import app.chessboardbridge.core.PieceBattery
import app.chessboardbridge.core.Placement
import app.chessboardbridge.core.Spot
import app.chessboardbridge.core.spot
import kotlin.math.roundToInt

/**
 * A simulated Chessnut Move for the emulator, which has no Bluetooth board. It behaves as the real one was measured:
 * silent while it moves, captured pieces in the strips, no motion while a piece stands in a bad place.
 *
 * `./dev demo e2e4` moves a piece by hand, `a7a8n` promotes to a knight. Other words: `edge` puts a captured piece on the front edge,
 * `good` takes it away from there, `drop` ends the link.
 */
class DemoRadio(context: Context, private val journal: Journal) : DrivenRadio {
    override lateinit var driver: BoardDriver
    private val handler = Handler(Looper.getMainLooper())
    private val now get() = SystemClock.elapsedRealtime()
    private var away = false
    private var open = false
    private var moving = false

    private val pieces = "PPPPPPPPRRNNBBQQKpppppppprrnnbbqqk".mapIndexed { index, piece ->
        PieceBattery(piece.toString(), 0, 0, if (index == 20) 14 else 71 + index * 17 % 30)
    }.toTypedArray()

    init {
        arrange(Placement.fromFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR")!!)
        val commands = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = byHand(intent.getStringExtra("do").orEmpty())
        }
        ContextCompat.registerReceiver(context, commands, IntentFilter("app.chessboardbridge.DEMO"), ContextCompat.RECEIVER_EXPORTED)
    }

    private fun byHand(order: String) {
        journal.add("demo", order)
        val beside = pieces.indices.lastOrNull { pieces[it].spot.isBeside && pieces[it].name != "Q" }
        when (order) {
            "drop" -> driver.onLost(Loss.ENDED, "link lost", now)
            "away" -> { away = true; driver.onLost(Loss.ENDED, "switched off", now) }
            "back" -> away = false
            "edge" -> beside?.let { pieces[it] = pieces[it].copy(x = 255, y = 0) }
            "good" -> pieces.indices.filter { pieces[it].y == 0 }.forEach(::park)
            else -> {
                val (from, to) = order.take(4).chunked(2).map { (it[0] - 'a') + 8 * ('8' - it[1]) }
                val mover = at(from) ?: return
                at(to)?.let(::park)
                put(mover, Spot.of(to))
                // "a7a8n": the hand puts another piece on the square instead of the pawn.
                order.getOrNull(4)?.let { kind ->
                    val name = if (pieces[mover].name[0].isUpperCase()) kind.uppercaseChar() else kind
                    val other = pieces.indices.firstOrNull { pieces[it].spot.isBeside && pieces[it].name[0] == name } ?: return@let
                    park(mover)
                    put(other, Spot.of(to))
                }
            }
        }
        report()
    }

    private fun at(square: Int) = pieces.indices.firstOrNull { !pieces[it].spot.isBeside && pieces[it].spot.square == square }

    private fun put(index: Int, spot: Spot) {
        // A hand and the motors are never exact.
        val x = (217 - 25.4 * spot.column).roundToInt() + index % 5 - 2
        val y = (239 - 31.9 * spot.row).roundToInt() + index % 3 - 1
        pieces[index] = pieces[index].copy(x = x.coerceIn(0, 255), y = y.coerceIn(1, 254))
    }

    private fun park(index: Int) {
        val side = if (pieces[index].name[0].isUpperCase()) listOf(8.4, -1.4) else listOf(-1.4, 8.4)
        val free = side.flatMap { column -> (0..15).map { Spot(column, it * 0.5 - 0.35) } }
            .first { place -> pieces.indices.none { it != index && pieces[it].onBoard && pieces[it].spot.distance(place) < 0.45 } }
        put(index, free)
    }

    /** Each square takes the nearest free piece of its kind. The others go to the strips. */
    private fun arrange(target: Placement) {
        val free = pieces.indices.toMutableSet()
        val squares = target.cells.indices.filter { target[it] != EMPTY }
        val stay = squares.associateWith { square -> at(square)?.takeIf { pieces[it].onBoard && pieces[it].name[0] == target[square] } }
        free -= stay.values.filterNotNull().toSet()
        for (square in squares.filter { stay[it] == null }) {
            val index = free.filter { pieces[it].name[0] == target[square] }.minBy { pieces[it].spot.distance(Spot.of(square)) }
            free -= index
            put(index, Spot.of(square))
        }
        free.filter { !pieces[it].spot.isBeside || !pieces[it].onBoard }.forEach(::park)
    }

    override fun open() {
        handler.postDelayed({
            if (away) return@postDelayed driver.onLost(Loss.NOT_FOUND, "switched off", now)
            open = true
            driver.onOpened("simulated board", now)
        }, 1_200)
    }

    override fun close() {
        open = false
        moving = false
        handler.removeCallbacksAndMessages(null)
    }

    override fun write(data: ByteArray, withReply: Boolean): Boolean {
        if (!open) return false
        handler.postDelayed({ driver.onWritten(true, now); handle(data) }, 30)
        return true
    }

    private fun handle(data: ByteArray) {
        when {
            data.contentEquals(MoveProtocol.ENABLE_REPORTS) -> report()
            data.contentEquals(MoveProtocol.ASK_BATTERY) -> answer(0x0C, 0, 52)
            data.contentEquals(MoveProtocol.ASK_FIRMWARE) -> answer(0x09, *"Demo 1".map { it.code }.toIntArray())
            data.contentEquals(MoveProtocol.ASK_PIECES) ->
                answer(0x0B, *pieces.flatMapIndexed { i, piece -> listOf(i, piece.x, piece.y, piece.percent ?: 255) }.toIntArray())
            data[0] == 0x42.toByte() && !data.contentEquals(MoveProtocol.STOP) -> {
                val refused = pieces.any { it.onBoard && it.y == 0 }
                if (!refused && !moving) {
                    moving = true
                    handler.postDelayed({ moving = false; arrange(MoveProtocol.decodePlacement(data, 2)); report() }, 2_400)
                }
            }
        }
    }

    private fun answer(kind: Int, vararg values: Int) =
        driver.onResponseData(byteArrayOf(0x41, values.size.toByte(), kind.toByte()) + ByteArray(values.size) { values[it].toByte() }, now)

    private fun report() {
        if (!open || moving) return
        val cells = CharArray(64) { EMPTY }
        pieces.filter { !it.spot.isBeside }.forEach { cells[it.spot.square] = it.name[0] }
        driver.onPositionData(byteArrayOf(1, 0x24) + MoveProtocol.target(Placement(String(cells))).copyOfRange(2, 34) + ByteArray(4), now)
    }
}
