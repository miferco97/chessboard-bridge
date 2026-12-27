package app.movebridge.core

import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** A piece that stops the motors. [piece] is its number in the list of the board. */
data class PlaceProblem(val piece: Int, val text: String)

/**
 * Finds pieces that stop the motors. Beside the a-file and the h-file the board has a free strip for captured pieces.
 *
 * Seen on a real board: with a captured pawn on the outer edge (y = 0), half a square from other pieces,
 * the board refused every motor command and gave no reason. A distance of 0.67 square was accepted.
 */
class Places(private val pieces: List<PieceBattery>) {
    // Raw coordinates of the squares, measured: a8 = 217, 239 and h1 = 39, 16 with White at the lower side.
    private val PieceBattery.column get() = (217 - x) / 25.4
    private val PieceBattery.row get() = (239 - y) / 31.9
    private val PieceBattery.isBeside get() = column < -0.5 || column > 7.5
    private val PieceBattery.toEdge get() = min(y, 255 - y)

    /** [turned]: the board stands the other way round, so the names of the squares change. */
    fun problem(want: Placement, turned: Boolean): PlaceProblem? {
        // Just after the start the board does not know its pieces yet.
        if (pieces.none { it.percent != null }) return null
        return missing(want) ?: onTheEdge(turned) ?: tooClose(turned)
    }

    private fun missing(want: Placement): PlaceProblem? {
        for ((index, piece) in pieces.withIndex()) {
            val needed = want.cells.count { it == piece.name[0] }
            if (!piece.onBoard && needed > pieces.count { it.name == piece.name && it.onBoard }) {
                return PlaceProblem(index, "A ${pieceName(piece.name[0])} is not on the board. Put it into the strip beside the squares.")
            }
        }
        return null
    }

    private fun onTheEdge(turned: Boolean): PlaceProblem? {
        val index = pieces.indexOfFirst { it.onBoard && it.toEdge <= 2 }
        return if (index < 0) null else problem(index, "stands on the edge", turned)
    }

    private fun tooClose(turned: Boolean): PlaceProblem? {
        for (a in pieces.indices) for (b in a + 1 until pieces.size) {
            val pair = listOf(a, b).filter { pieces[it].isBeside }
            if (pair.isEmpty() || !pieces[a].onBoard || !pieces[b].onBoard) continue
            if (hypot(pieces[a].column - pieces[b].column, pieces[a].row - pieces[b].row) >= 0.6) continue
            val index = pair.minBy { pieces[it].toEdge }
            return problem(index, "is too close to the ${pieceName(pieces[a + b - index].name[0])}", turned)
        }
        return null
    }

    private fun problem(index: Int, reason: String, turned: Boolean): PlaceProblem {
        val piece = pieces[index]
        val free = freePlace(index)?.let { "to the free place beside ${square(it.first, it.second, turned)}" } ?: "away from it"
        val name = pieceName(piece.name[0]).replaceFirstChar(Char::uppercase)
        return PlaceProblem(index, "$name beside ${square(piece.column, piece.row, turned)} $reason. Move it $free.")
    }

    /** The nearest place in a strip with one square of space around it. */
    private fun freePlace(index: Int): Pair<Double, Double>? {
        val piece = pieces[index]
        val others = pieces.filterIndexed { i, other -> i != index && other.onBoard }
        return listOf(-1.4, 8.4).flatMap { column -> (0..7).map { column to it.toDouble() } }
            .filter { (column, row) -> others.all { hypot(it.column - column, it.row - row) >= 1.0 } }
            .minByOrNull { (column, row) -> hypot(piece.column - column, piece.row - row) }
    }

    private fun square(column: Double, row: Double, turned: Boolean): String {
        val index = row.roundToInt().coerceIn(0, 7) * 8 + column.roundToInt().coerceIn(0, 7)
        return squareName(if (turned) 63 - index else index)
    }
}

fun pieceName(piece: Char): String {
    val kind = when (piece.lowercaseChar()) {
        'k' -> "king"; 'q' -> "queen"; 'r' -> "rook"; 'b' -> "bishop"; 'n' -> "knight"; else -> "pawn"
    }
    return (if (piece.isUpperCase()) "white " else "black ") + kind
}
