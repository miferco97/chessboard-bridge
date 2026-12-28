package app.chessboardbridge.core

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Columns run from the a-file (0) to the h-file (7), rows from the eighth rank (0) to the first (7). Strips lie outside. */
data class Spot(val column: Double, val row: Double) {
    val square get() = row.roundToInt().coerceIn(0, 7) * 8 + column.roundToInt().coerceIn(0, 7)
    val isBeside get() = column < -0.5 || column > 7.5
    fun rotated() = Spot(7 - column, 7 - row)
    fun distance(other: Spot) = hypot(column - other.column, row - other.row)

    /** The block of four squares around this place, or at the border next to it. */
    fun block(): List<Int> {
        // The board parks its pieces beside the middle of a square. Without the shift two blocks would be equally near, and the choice would jump.
        fun first(place: Double) = floor(place + 0.15).toInt().coerceIn(0, 6)
        val square = first(row) * 8 + first(column)
        return listOf(square, square + 1, square + 8, square + 9)
    }

    companion object {
        fun of(square: Int) = Spot((square % 8).toDouble(), (square / 8).toDouble())
    }
}

/** Raw coordinates of the squares, measured: a8 = 217, 239 and h1 = 39, 16 with White at the lower side. */
val PieceBattery.spot get() = Spot((217 - x) / 25.4, (239 - y) / 31.9)

/** What is wrong. [AWAY] is only a hint, all others explain why the motors do not work. */
enum class Trouble { AWAY, MISSING, EDGE, CLOSE }

/**
 * [pieces]: their numbers in the list of the board. [to]: a better place, for a single piece.
 * [near]: the squares around it as they lie on the board, when it is on the board.
 * [hint]: a short text for the time before the motors stop. Null when only a refusal of the motors makes it a problem.
 */
data class PlaceProblem(val trouble: Trouble, val pieces: Set<Int>, val text: Text, val hint: Text? = null, val to: Spot? = null, val near: List<Int> = emptyList()) {
    /** The texts can change while a piece slides, but it stays the same problem. */
    val key get() = trouble to pieces

    /** The [text] for a window. [lit]: the squares [near] blink on the board. */
    fun explain(lit: Boolean) =
        if (!lit || near.isEmpty()) text else Text("$text It is where the lights blink.", "${text.es} Está donde parpadean las luces.")
}

/**
 * Finds pieces that stop the motors. Beside the a-file and the h-file the board has a free strip for captured pieces.
 *
 * The board gives no reason when it refuses a motor command. For firmware 1.0.39, checked with real games:
 * - A piece that stands over the outer edge (y = 0 or 255) stops nearly every motion.
 * - Two pieces with less space than [CLOSE] stop every legal move. For other changes the board makes space, see [GameCore].
 * - The number of pieces in a strip does not matter.
 */
class Places(private val pieces: List<PieceBattery>) {
    private val PieceBattery.toEdge get() = min(y, 255 - y)

    /** Just after the start the board does not know its pieces yet. */
    private val known = pieces.any { it.percent != null }

    /**
     * What the user should know before the motors stop. [away]: a piece that has left the board, if there is one.
     * [turned]: the board stands the other way round, so the names of the squares change.
     */
    fun warning(turned: Boolean, away: Int?): PlaceProblem? {
        if (!known) return null
        return onTheEdge(turned) ?: away?.let { index -> PlaceTexts.away(pieces[index].name[0]).let { PlaceProblem(Trouble.AWAY, setOf(index), it, it) } }
    }

    /**
     * Why a motion failed, the surest reason first. [refused]: the motors did not start. Only then a small distance counts,
     * because the reports are rounded, and pieces that nearly touch often are no problem.
     * [named]: the pieces that the text names now. They stay the reason until they stand well.
     */
    fun reason(want: Placement, turned: Boolean, refused: Boolean, named: Set<Int>): PlaceProblem? {
        if (!known) return null
        return missing(want) ?: onTheEdge(turned) ?: if (refused) tooClose(turned, named) else null
    }

    private fun missing(want: Placement): PlaceProblem? {
        for ((index, piece) in pieces.withIndex()) {
            val needed = want.cells.count { it == piece.name[0] }
            if (!piece.onBoard && needed > pieces.count { it.name == piece.name && it.onBoard }) {
                return PlaceProblem(Trouble.MISSING, setOf(index), PlaceTexts.missing(piece.name[0]))
            }
        }
        return null
    }

    private fun onTheEdge(turned: Boolean): PlaceProblem? {
        val index = pieces.indexOfFirst { it.onBoard && it.toEdge <= 2 }
        if (index < 0) return null
        val free = freePlace(index)
        val piece = pieces[index].name[0]
        val beside = name(pieces[index].spot, turned)
        return PlaceProblem(
            Trouble.EDGE, setOf(index), PlaceTexts.onTheEdge(piece, beside, free?.let { name(it, turned) }), PlaceTexts.offTheEdge(piece, beside), free,
            near = pieces[index].spot.block(),
        )
    }

    /** The two pieces with the least space between them. It is enough to move one of them. */
    private fun tooClose(turned: Boolean, named: Set<Int>): PlaceProblem? {
        val on = pieces.indices.filter { pieces[it].onBoard }
        fun space(a: Int, b: Int) =
            pieces[a].spot.distance(pieces[b].spot) - if (pieces[a].spot.isBeside && pieces[b].spot.isBeside) CLOSE_BESIDE else CLOSE
        val close = on.flatMap { a -> on.filter { it > a && space(a, it) < ROUNDING }.map { a to it } }
        val (a, b) = close.filter { (a, b) -> a in named || b in named }.ifEmpty { close }.minByOrNull { (a, b) -> space(a, b) } ?: return null
        val beside = listOf(a, b).filter { pieces[it].spot.isBeside }
        if (beside.isEmpty()) {
            val index = listOf(a, b).run { firstOrNull(named::contains) ?: maxBy { pieces[it].spot.run { distance(Spot.of(square)) } } }
            return PlaceProblem(Trouble.CLOSE, setOf(index), PlaceTexts.offCentre(pieces[index].name[0], name(pieces[index].spot, turned)), near = pieces[index].spot.block())
        }
        // Of two pieces in a strip, the one that has less space to its other neighbours.
        val index = beside.firstOrNull(named::contains) ?: beside.minBy { piece -> on.filter { it != a && it != b }.minOfOrNull { space(piece, it) } ?: 0.0 }
        val free = freePlace(index)
        return PlaceProblem(
            Trouble.CLOSE, setOf(index),
            PlaceTexts.tooClose(pieces[index].name[0], name(pieces[index].spot, turned), free?.let { name(it, turned) }), to = free, near = pieces[index].spot.block(),
        )
    }

    /** The nearest place in a strip with one square of space around it. When there is none, the place with the most space. */
    private fun freePlace(index: Int): Spot? {
        val others = pieces.filterIndexed { i, other -> i != index && other.onBoard }
        fun space(place: Spot) = others.minOfOrNull { it.spot.distance(place) } ?: 8.0
        val places = listOf(-1.4, 8.4).flatMap { column -> (0..7).map { Spot(column, it.toDouble()) } }
        return places.filter { space(it) >= 1.0 }.minByOrNull { pieces[index].spot.distance(it) }
            ?: places.maxBy(::space).takeIf { space(it) >= ENOUGH }
    }

    private fun name(spot: Spot, turned: Boolean) = squareName(if (turned) 63 - spot.square else spot.square)

    private companion object {
        /** In squares: the least distance that the board accepts, and for two pieces in a strip. It parks pieces about 0.8 apart. */
        const val CLOSE = 0.655
        const val CLOSE_BESIDE = 0.6
        /** The reports hold whole numbers, so a distance can be this much smaller. */
        const val ROUNDING = 0.04
        /** For a piece in a strip, when there is no better place. */
        const val ENOUGH = 0.8
    }
}

/** What a drawing of the board needs. Squares are named as on chess.com. */
data class Sight(
    val board: Placement? = null,
    val want: Placement? = null,
    /** The board stands the other way round, so its raw places must be turned too. */
    val turned: Boolean = false,
    /** The user sits at the side of the black pieces. */
    val fromBlack: Boolean = false,
    val lights: Map<Int, Light> = emptyMap(),
    val problem: PlaceProblem? = null,
)

/** One piece in a drawing. [index] is its number in the list of the board, or null when that is not known. */
data class DrawnPiece(val piece: Char, val spot: Spot, val index: Int?, val percent: Int?)

/**
 * Joins the two reports of the board. The position arrives at once, but holds only the squares.
 * The places arrive every few seconds and hold the strips and the batteries.
 */
fun drawnPieces(sight: Sight, pieces: List<PieceBattery>): List<DrawnPiece> {
    val board = sight.board ?: return emptyList()
    fun spot(piece: PieceBattery) = if (sight.turned) piece.spot.rotated() else piece.spot
    val rest = pieces.withIndex().filter { it.value.onBoard }.toMutableList()
    val squares = board.cells.indices.filter { board[it] != EMPTY }
    fun take(square: Int, limit: Double) = rest
        .filter { it.value.name[0] == board[square] && !spot(it.value).isBeside && spot(it.value).distance(Spot.of(square)) < limit }
        .minByOrNull { spot(it.value).distance(Spot.of(square)) }
        ?.also { rest -= it }
    val here = squares.associateWith { take(it, 0.7) }
    val onSquares = squares.map { square ->
        val known = here[square]
        // A piece that has just moved keeps its battery, but its old place is out of date.
        val moved = if (known == null) take(square, 20.0) else null
        DrawnPiece(board[square], known?.let { spot(it.value) } ?: Spot.of(square), (known ?: moved)?.index, (known ?: moved)?.value?.percent)
    }
    return onSquares + rest.filter { spot(it.value).isBeside }.map { DrawnPiece(it.value.name[0], spot(it.value), it.index, it.value.percent) }
}
