package app.chessboardbridge.core

import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Columns run from the a-file (0) to the h-file (7), rows from the eighth rank (0) to the first (7). Strips lie outside. */
data class Spot(val column: Double, val row: Double) {
    val square get() = row.roundToInt().coerceIn(0, 7) * 8 + column.roundToInt().coerceIn(0, 7)
    val isBeside get() = column < -0.5 || column > 7.5
    fun rotated() = Spot(7 - column, 7 - row)
    fun distance(other: Spot) = hypot(column - other.column, row - other.row)

    companion object {
        fun of(square: Int) = Spot((square % 8).toDouble(), (square / 8).toDouble())
    }
}

/** Raw coordinates of the squares, measured: a8 = 217, 239 and h1 = 39, 16 with White at the lower side. */
val PieceBattery.spot get() = Spot((217 - x) / 25.4, (239 - y) / 31.9)

/** A piece that stops the motors. [piece] is its number in the list of the board, [to] a better place for it. */
data class PlaceProblem(val piece: Int, val text: Text, val to: Spot? = null)

/**
 * Finds pieces that stop the motors. Beside the a-file and the h-file the board has a free strip for captured pieces.
 *
 * Seen on a real board: with a captured pawn on the outer edge (y = 0), half a square from other pieces,
 * the board refused every motor command and gave no reason. A distance of 0.67 square was accepted.
 */
class Places(private val pieces: List<PieceBattery>) {
    private val PieceBattery.toEdge get() = min(y, 255 - y)

    /**
     * [turned]: the board stands the other way round, so the names of the squares change.
     * [refused]: the motors did not start. Only then a small distance counts, because the board itself
     * may park many pieces close together, for example for a puzzle with few pieces. And only then a piece
     * is missing, because a piece in the hand looks the same.
     */
    fun problem(want: Placement, turned: Boolean, refused: Boolean): PlaceProblem? {
        // Just after the start the board does not know its pieces yet.
        if (pieces.none { it.percent != null }) return null
        return (if (refused) missing(want) else null) ?: onTheEdge(turned) ?: if (refused) tooClose(turned) else null
    }

    private fun missing(want: Placement): PlaceProblem? {
        for ((index, piece) in pieces.withIndex()) {
            val needed = want.cells.count { it == piece.name[0] }
            if (!piece.onBoard && needed > pieces.count { it.name == piece.name && it.onBoard }) {
                return PlaceProblem(index, PlaceTexts.missing(piece.name[0]))
            }
        }
        return null
    }

    private fun onTheEdge(turned: Boolean): PlaceProblem? {
        val index = pieces.indexOfFirst { it.onBoard && it.toEdge <= 2 }
        if (index < 0) return null
        val free = freePlace(index)
        return PlaceProblem(index, PlaceTexts.onTheEdge(pieces[index].name[0], name(pieces[index].spot, turned), free?.let { name(it, turned) }), free)
    }

    private fun tooClose(turned: Boolean): PlaceProblem? {
        for (a in pieces.indices) for (b in a + 1 until pieces.size) {
            val pair = listOf(a, b).filter { pieces[it].spot.isBeside }
            if (pair.isEmpty() || !pieces[a].onBoard || !pieces[b].onBoard) continue
            if (pieces[a].spot.distance(pieces[b].spot) >= 0.6) continue
            val index = pair.minBy { pieces[it].toEdge }
            val free = freePlace(index)
            val text = PlaceTexts.tooClose(
                pieces[index].name[0], name(pieces[index].spot, turned), free?.let { name(it, turned) }, pieces[a + b - index].name[0],
            )
            return PlaceProblem(index, text, free)
        }
        return null
    }

    /** The nearest place in a strip with one square of space around it. */
    private fun freePlace(index: Int): Spot? {
        val others = pieces.filterIndexed { i, other -> i != index && other.onBoard }
        return listOf(-1.4, 8.4).flatMap { column -> (0..7).map { Spot(column, it.toDouble()) } }
            .filter { place -> others.all { it.spot.distance(place) >= 1.0 } }
            .minByOrNull { pieces[index].spot.distance(it) }
    }

    private fun name(spot: Spot, turned: Boolean) = squareName(if (turned) 63 - spot.square else spot.square)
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
