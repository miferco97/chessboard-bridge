package app.chessboardbridge.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

class ChessTest {
    private fun count(position: Position, depth: Int): Long =
        if (depth == 0) 1 else position.legalMoves().sumOf { count(position.play(it), depth - 1) }

    private fun check(fen: String, vararg expected: Long) = expected.forEachIndexed { index, nodes ->
        assertEquals(nodes, count(Position.fromFen(fen)!!, index + 1), "$fen depth ${index + 1}")
    }

    /** Published move counts (chessprogramming.org/Perft_Results). They cover every rule. */
    @Test fun moveCounts() {
        check(START, 20, 400, 8902, 197281)
        check("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", 48, 2039, 97862)
        check("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", 14, 191, 2812, 43238)
        check("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1", 6, 264, 9467)
        check("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8", 44, 1486, 62379)
    }

    @Test fun fenRoundTripAndBadInput() {
        val fen = "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R"
        assertEquals(fen, Placement.fromFen("$fen w KQkq - 0 1")!!.toFen())
        listOf("", "null", "8/8/8", "9/8/8/8/8/8/8/8", "x7/8/8/8/8/8/8/8").forEach { assertNull(Placement.fromFen(it), it) }
    }

    @Test fun boardWithoutKingsHasMoves() {
        assertTrue(Position.fromFen("8/8/8/8/8/8/4P3/8 w - - 0 1")!!.legalMoves().map { it.toString() } == listOf("e2e3", "e2e4"))
    }
}

class MoveProtocolTest {
    private val start = Placement.fromFen(START)!!
    private val afterE4 = Placement.fromFen("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR")!!

    private fun String.bytes() = split(' ').map { it.toInt(16).toByte() }.toByteArray()

    /** Position bytes captured by another project from a real Chessnut Air (same coding). */
    @Test fun decodesRealStartPosition() {
        val report = ("01 24 58 23 31 85 44 44 44 44 " + "00 ".repeat(16) + "77 77 77 77 a6 c9 9b 6a cb 01 00 00").bytes()
        assertEquals(BoardMessage.Pieces(start), MoveProtocol.Reader().position(report))
        val reader = MoveProtocol.Reader()
        assertNull(reader.position(report.copyOfRange(20, 38)), "a tail alone is not a report")
        assertNull(reader.position(report.copyOfRange(0, 20)))
        assertEquals(BoardMessage.Pieces(start), reader.position(report.copyOfRange(20, 38)))
    }

    @Test fun commands() {
        assertEquals(
            "42 21 58 23 31 85 44 44 44 44 00 00 00 00 00 00 00 00 00 70 00 00 00 00 00 00 77 07 77 77 a6 c9 9b 6a 00",
            MoveProtocol.target(afterE4).hex(),
        )
        assertEquals(35, MoveProtocol.STOP.size)
        val lights = MoveProtocol.lights(mapOf(7 to Light.RED, 6 to Light.GREEN, 56 to Light.BLUE))
        assertEquals(34, lights.size)
        assertEquals("43 20 21", lights.copyOf(3).hex())
        assertEquals("30", lights.copyOfRange(33, 34).hex())
    }

    @Test fun responses() {
        val reader = MoveProtocol.Reader()
        assertEquals(BoardMessage.Battery(87, true), reader.response("41 03 0c 01 57".bytes()))
        val pieces = "41 89 0b".bytes() + ByteArray(136) { if (it % 4 == 3) (if (it == 3) 255 else 15).toByte() else 1 }
        val list = (reader.response(pieces) as BoardMessage.PieceBatteries).pieces
        assertEquals(34, list.size)
        assertNull(list[0].percent)
        assertEquals(15, list[1].percent)
        assertEquals(BoardMessage.Other("99 01"), reader.response("99 01".bytes()))
    }
}
