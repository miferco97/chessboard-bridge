package app.chessboardbridge.core

enum class Light(val code: Int) { RED(1), GREEN(2), BLUE(3) }

/** [x] and [y] are the raw coordinates of the board, 0 to 255. Both are 0 when the piece is not on the board. */
data class PieceBattery(val name: String, val x: Int, val y: Int, val percent: Int?) {
    val onBoard get() = x != 0 || y != 0
}

sealed interface BoardMessage {
    data class Pieces(val placement: Placement) : BoardMessage
    data class Battery(val percent: Int, val charging: Boolean) : BoardMessage
    data class PieceBatteries(val pieces: List<PieceBattery>) : BoardMessage
    data class Firmware(val version: String) : BoardMessage
    /** The board confirms each command with 23 01 00. */
    data object Receipt : BoardMessage
    data class Other(val hex: String) : BoardMessage
}

fun ByteArray.hex(): String = joinToString(" ") { "%02x".format(it) }

/**
 * Bytes of the Chessnut Move.
 * Source: github.com/chessnutech/chess_move_api. Commands marked (app) come from
 * reading the vendor's app and are not in that document.
 */
object MoveProtocol {
    const val NAME = "Chessnut Move"
    const val POSITION_SERVICE = "1b7e8261-2877-41c3-b46e-cf057c562023"
    const val POSITION_NOTIFY = "1b7e8262-2877-41c3-b46e-cf057c562023"
    const val COMMAND_SERVICE = "1b7e8271-2877-41c3-b46e-cf057c562023"
    const val COMMAND_WRITE = "1b7e8272-2877-41c3-b46e-cf057c562023"
    const val COMMAND_NOTIFY = "1b7e8273-2877-41c3-b46e-cf057c562023"

    val ENABLE_REPORTS = bytes(0x21, 0x01, 0x00)
    val ASK_BATTERY = bytes(0x41, 0x01, 0x0C)
    val ASK_PIECES = bytes(0x41, 0x01, 0x0B)
    val ASK_FIRMWARE = bytes(0x41, 0x01, 0x09) // (app)
    val STOP = bytes(0x42, 0x21) + ByteArray(33)

    private const val CODES = ".qkbpnRPrBNQK"
    private const val POSITION_LENGTH = 38

    /**
     * Asks the board to move its pieces to this position. With the last byte 1 the motors stop when a hand moves a piece.
     * With 0 the board works against the hand and is silent for 8 s.
     */
    fun target(placement: Placement): ByteArray =
        bytes(0x42, 0x21) + pack { CODES.indexOf(placement[it]).coerceAtLeast(0) } + 1

    fun lights(squares: Map<Int, Light>): ByteArray = bytes(0x43, 0x20) + pack { squares[it]?.code ?: 0 }

    fun decodePlacement(data: ByteArray, offset: Int): Placement {
        val cells = CharArray(64)
        for (n in 0..63) {
            val value = data[offset + n / 2].toInt()
            val code = if (n % 2 == 0) value and 0x0F else value shr 4 and 0x0F
            cells[square(n)] = CODES.getOrElse(code) { '?' }
        }
        return Placement(String(cells))
    }

    /** The board counts from h8 to a1; the low half of each byte comes first. */
    private fun square(n: Int) = n / 8 * 8 + 7 - n % 8

    private fun pack(code: (Int) -> Int) =
        ByteArray(32) { (code(square(it * 2)) or (code(square(it * 2 + 1)) shl 4)).toByte() }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** Turns notifications into messages. It joins position reports that a small packet size cut. */
    class Reader {
        private var partial = ByteArray(0)
        val incomplete get() = partial.isNotEmpty()

        fun position(data: ByteArray): BoardMessage? {
            val starts = data.size >= 2 && data[0] == 0x01.toByte() && data[1] == 0x24.toByte()
            if (!starts && partial.isEmpty()) return null
            partial = if (starts) data else partial + data
            if (partial.size < POSITION_LENGTH) return null
            return BoardMessage.Pieces(decodePlacement(partial, 2)).also { partial = ByteArray(0) }
        }

        fun response(data: ByteArray): BoardMessage {
            val u = IntArray(data.size) { data[it].toInt() and 0xFF }
            if (u.size == 3 && u[0] == 0x23) return BoardMessage.Receipt
            if (u.size < 3 || u[0] != 0x41) return BoardMessage.Other(data.hex())
            return when {
                u[2] == 0x0C && u.size >= 5 -> BoardMessage.Battery(u[4], u[3] == 1)
                u[2] == 0x09 -> BoardMessage.Firmware(String(data, 3, data.size - 3, Charsets.US_ASCII).trim { it <= ' ' })
                u[2] == 0x0B && u.size >= 3 + 4 * PIECE_ORDER.length -> BoardMessage.PieceBatteries(
                    PIECE_ORDER.mapIndexed { index, piece ->
                        val at = 3 + 4 * index
                        // (app) 255 % means "not detected".
                        PieceBattery(piece.toString(), u[at + 1], u[at + 2], u[at + 3].takeIf { it <= 100 })
                    },
                )
                else -> BoardMessage.Other(data.hex())
            }
        }
    }

    private const val PIECE_ORDER = "PPPPPPPPRRNNBBQQKpppppppprrnnbbqqk"
}
