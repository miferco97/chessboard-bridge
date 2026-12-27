package app.chessboardbridge.core

const val EMPTY = '.'

fun squareName(square: Int): String = "${'a' + square % 8}${8 - square / 8}"

/** Where the pieces stand: 64 characters in FEN order. Index 0 is a8, index 63 is h1. */
data class Placement(val cells: String) {
    operator fun get(square: Int): Char = cells[square]

    val pieceCount: Int get() = cells.count { it != EMPTY }

    /** The same pieces seen from the other side of the table. */
    fun rotated() = Placement(cells.reversed())

    fun diff(other: Placement): List<Int> = cells.indices.filter { cells[it] != other.cells[it] }

    fun toFen(): String = cells.chunked(8).joinToString("/") { row ->
        buildString {
            var empty = 0
            for (cell in row) {
                if (cell == EMPTY) { empty++; continue }
                if (empty > 0) append(empty)
                empty = 0
                append(cell)
            }
            if (empty > 0) append(empty)
        }
    }

    companion object {
        /** Reads the first field of a FEN text. Returns null when it is not a chess position. */
        fun fromFen(fen: String): Placement? {
            val cells = StringBuilder(64)
            val rows = fen.trim().substringBefore(' ').split('/')
            if (rows.size != 8) return null
            for ((index, row) in rows.withIndex()) {
                for (char in row) {
                    when (char) {
                        in '1'..'8' -> repeat(char - '0') { cells.append(EMPTY) }
                        in "KQRBNPkqrbnp" -> cells.append(char)
                        else -> return null
                    }
                }
                if (cells.length != (index + 1) * 8) return null
            }
            return Placement(cells.toString())
        }
    }
}

data class Move(val from: Int, val to: Int, val promotion: Char? = null) {
    override fun toString() = squareName(from) + squareName(to) + (promotion?.lowercase() ?: "")
}

/**
 * A position with the rules needed to recognise a legal move.
 * It accepts boards without kings, because lessons use them.
 */
class Position private constructor(
    val placement: Placement,
    val whiteToMove: Boolean,
    private val castling: String,
    private val enPassant: Int,
) {
    private val cells = placement.cells

    fun legalMoves(): List<Move> = pseudoMoves().filter { move ->
        val after = play(move).cells
        val king = after.indexOf(if (whiteToMove) 'K' else 'k')
        king < 0 || !attacked(after, king, byWhite = !whiteToMove)
    }

    /** The king of the side to move is attacked. */
    val inCheck: Boolean get() {
        val king = cells.indexOf(if (whiteToMove) 'K' else 'k')
        return king >= 0 && attacked(cells, king, byWhite = !whiteToMove)
    }

    fun play(move: Move): Position {
        val next = cells.toCharArray()
        val piece = next[move.from]
        val kind = piece.lowercaseChar()
        next[move.from] = EMPTY
        next[move.to] = move.promotion?.let { if (whiteToMove) it.uppercaseChar() else it.lowercaseChar() } ?: piece
        if (kind == 'p' && move.to == enPassant) next[capturedByEnPassant(move)] = EMPTY
        if (isCastling(move)) {
            val (rookFrom, rookTo) = castlingRook(move)
            next[rookTo] = next[rookFrom]
            next[rookFrom] = EMPTY
        }
        val rights = castling.filterNot { right ->
            val rook = when (right) { 'K' -> 63; 'Q' -> 56; 'k' -> 7; else -> 0 }
            val king = if (right.isUpperCase()) 60 else 4
            move.from == king || move.from == rook || move.to == rook
        }
        val skipped = if (kind == 'p' && kotlin.math.abs(move.to - move.from) == 16) (move.from + move.to) / 2 else -1
        return Position(Placement(String(next)), !whiteToMove, rights, skipped)
    }

    fun isCastling(move: Move): Boolean =
        cells[move.from].lowercaseChar() == 'k' && kotlin.math.abs(move.to - move.from) == 2

    /** Start and end square of the rook when the king castles. */
    fun castlingRook(move: Move): Pair<Int, Int> =
        if (move.to > move.from) move.to + 1 to move.to - 1 else move.to - 2 to move.to + 1

    fun isEnPassant(move: Move): Boolean = move.to == enPassant && cells[move.from].lowercaseChar() == 'p'

    fun capturedByEnPassant(move: Move): Int = move.from / 8 * 8 + move.to % 8

    private fun mine(piece: Char) = piece != EMPTY && piece.isUpperCase() == whiteToMove

    private fun pseudoMoves(): List<Move> = buildList {
        for (from in 0..63) {
            if (!mine(cells[from])) continue
            when (cells[from].lowercaseChar()) {
                'p' -> pawnMoves(from)
                'n' -> steps(from, KNIGHT)
                'k' -> { steps(from, ALL_WAYS); castles(from) }
                'b' -> slides(from, DIAGONAL)
                'r' -> slides(from, STRAIGHT)
                'q' -> slides(from, ALL_WAYS)
            }
        }
    }

    private fun MutableList<Move>.pawnMoves(from: Int) {
        val ahead = if (whiteToMove) -1 else 1
        val one = target(from, ahead, 0)
        if (one >= 0 && cells[one] == EMPTY) {
            addPawn(from, one)
            val two = target(from, 2 * ahead, 0)
            if (from / 8 == (if (whiteToMove) 6 else 1) && cells[two] == EMPTY) add(Move(from, two))
        }
        for (side in intArrayOf(-1, 1)) {
            val to = target(from, ahead, side)
            if (to < 0) continue
            val capture = cells[to] != EMPTY && !mine(cells[to])
            if (capture || to == enPassant) addPawn(from, to)
        }
    }

    private fun MutableList<Move>.addPawn(from: Int, to: Int) {
        if (to / 8 == 0 || to / 8 == 7) "qrbn".forEach { add(Move(from, to, it)) } else add(Move(from, to))
    }

    private fun MutableList<Move>.steps(from: Int, ways: Array<IntArray>) {
        for ((rows, files) in ways) {
            val to = target(from, rows, files)
            if (to >= 0 && !mine(cells[to])) add(Move(from, to))
        }
    }

    private fun MutableList<Move>.slides(from: Int, ways: Array<IntArray>) {
        for ((rows, files) in ways) {
            var to = target(from, rows, files)
            while (to >= 0 && !mine(cells[to])) {
                add(Move(from, to))
                if (cells[to] != EMPTY) break
                to = target(to, rows, files)
            }
        }
    }

    private fun MutableList<Move>.castles(from: Int) {
        val home = if (whiteToMove) 60 else 4
        if (from != home || attacked(cells, home, !whiteToMove)) return
        val rook = if (whiteToMove) 'R' else 'r'
        fun free(vararg squares: Int) = squares.all { cells[it] == EMPTY }
        if ((if (whiteToMove) 'K' else 'k') in castling && cells[home + 3] == rook &&
            free(home + 1, home + 2) && !attacked(cells, home + 1, !whiteToMove)
        ) add(Move(home, home + 2))
        if ((if (whiteToMove) 'Q' else 'q') in castling && cells[home - 4] == rook &&
            free(home - 1, home - 2, home - 3) && !attacked(cells, home - 1, !whiteToMove)
        ) add(Move(home, home - 2))
    }

    companion object {
        private val DIAGONAL = arrayOf(intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1))
        private val STRAIGHT = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
        private val ALL_WAYS = DIAGONAL + STRAIGHT
        private val KNIGHT = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1),
        )

        fun fromFen(fen: String): Position? {
            val placement = Placement.fromFen(fen) ?: return null
            val fields = fen.trim().split(' ')
            val square = fields.getOrElse(3) { "-" }
            val enPassant = if (square.length == 2 && square[0] in 'a'..'h' && square[1] in '1'..'8') {
                (square[0] - 'a') + ('8' - square[1]) * 8
            } else -1
            return Position(placement, fields.getOrElse(1) { "w" } != "b", fields.getOrElse(2) { "-" }, enPassant)
        }

        private fun target(from: Int, rows: Int, files: Int): Int {
            val row = from / 8 + rows
            val file = from % 8 + files
            return if (row in 0..7 && file in 0..7) row * 8 + file else -1
        }

        private fun attacked(cells: String, square: Int, byWhite: Boolean): Boolean {
            fun piece(kind: Char) = if (byWhite) kind.uppercaseChar() else kind
            fun near(ways: Array<IntArray>, kind: Char) = ways.any { (rows, files) ->
                val at = target(square, rows, files)
                at >= 0 && cells[at] == piece(kind)
            }
            fun far(ways: Array<IntArray>, kind: Char) = ways.any { (rows, files) ->
                var at = target(square, rows, files)
                while (at >= 0 && cells[at] == EMPTY) at = target(at, rows, files)
                at >= 0 && (cells[at] == piece(kind) || cells[at] == piece('q'))
            }
            val pawnRow = if (byWhite) 1 else -1
            return near(KNIGHT, 'n') || near(ALL_WAYS, 'k') || far(DIAGONAL, 'b') || far(STRAIGHT, 'r') ||
                near(arrayOf(intArrayOf(pawnRow, -1), intArrayOf(pawnRow, 1)), 'p')
        }
    }
}
