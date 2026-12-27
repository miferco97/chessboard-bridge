package app.chessboardbridge.core

/** The set has so many queens, rooks, bishops and knights of each colour. */
private const val OF_EACH = 2

private fun pawnFor(piece: Char) = if (piece.isUpperCase()) 'P' else 'p'

/**
 * A position as the real pieces show it. After a promotion to a piece that the set does not have, for example a third rook,
 * the pawn stays and stands for it. So there is always a piece for it. When a real one is captured, the motors put it there instead.
 * [standIns]: the squares of these pawns.
 */
class Shown(val position: Position, val standIns: Set<Int> = emptySet()) {
    val placement = if (standIns.isEmpty()) position.placement else Placement(
        String(CharArray(64) { square -> position.placement[square].let { if (square in standIns) pawnFor(it) else it } }),
    )

    /** What the hand of a player does. */
    fun play(move: Move): Shown {
        val next = position.play(move)
        val rook = if (position.isCastling(move)) position.castlingRook(move) else null
        val moved = standIns.filter { it != move.to }.map { if (it == move.from) move.to else if (it == rook?.first) rook.second else it }.toSet()
        val new = next.placement[move.to]
        val lacking = move.promotion != null && next.placement.cells.indices.count { next.placement[it] == new && it !in moved } > OF_EACH
        return Shown(next, if (lacking) moved + move.to else moved)
    }

    /** The [next] position with the same pawns, as far as they are still needed. Null when it is not the same position and not one move later. */
    fun follow(next: Position): Shown? {
        if (next.placement == position.placement) return Shown(next, standIns)
        val move = position.legalMoves().firstOrNull { position.play(it).placement == next.placement } ?: return null
        val pawns = play(move).standIns
        return fit(next) { if (it in pawns) 1 else 0 }
    }

    /** The pieces that the user can put on the last rank instead of the pawn of [move]. */
    fun choices(move: Move) = "qrbn".filter { move.to !in play(move.copy(promotion = it)).standIns }

    companion object {
        /** A position that no single move explains. [board]: the pieces as they stand now, from either side. */
        fun of(next: Position, board: Placement?): Shown {
            val near = board?.let { listOf(it, it.rotated()).minBy { side -> side.diff(next.placement).size } }
            return fit(next) { square ->
                val piece = next.placement[square]
                when (near?.get(square)) { piece -> 0; pawnFor(piece) -> 2; else -> 1 }
            }
        }

        /** As few pawns as possible, where [order] is highest: where one stands already, and not where the real piece stands. */
        private fun fit(next: Position, order: (Int) -> Int): Shown {
            val cells = next.placement.cells
            return Shown(next, "QRBNqrbn".flatMap { piece -> cells.indices.filter { cells[it] == piece }.sortedBy(order).drop(OF_EACH) }.toSet())
        }
    }
}
