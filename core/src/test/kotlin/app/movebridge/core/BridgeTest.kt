package app.movebridge.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BridgeTest {
    private fun ready(table: Table) = table.apply { start(); waitFor(Phase.IN_SYNC); }

    private fun Table.pageHas(vararg moves: String) = assertEquals(moves.toList(), page.userMoves.map { it.toString() }, journal.joinToString("\n"))

    @Test fun userMoveAndReply() = ready(Table(1)).run {
        userPlays(move("e2e4"))
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        pageHas("e2e4")
        assertEquals(page.placement, board.pieces)
        assertEquals(1, board.targets, "one command for the reply and none for the user's own move")
    }

    /** Seen on the real board: it stood the other way round and all 32 pieces changed sides. */
    @Test fun theViewFollowsTheBoardAndNotTheOtherWay() {
        for (white in listOf(true, false)) for (reversed in listOf(true, false)) Table(2, userIsWhite = white, reversed = reversed).run {
            start()
            waitFor(Phase.IN_SYNC)
            assertEquals(0, board.targets, "white=$white reversed=$reversed")
            if (!white) page.reply()
            assertTrue(run(90_000) { page.usersTurn && status.phase == Phase.IN_SYNC })
            assertEquals(view(page.placement), board.pieces)
            val move = page.position.legalMoves().first()
            userPlays(move)
            assertTrue(run(30_000) { page.userMoves == listOf(move) })
        }
    }

    @Test fun matchScreenTurnsThePiecesWithThePage() = Table(21, userIsWhite = false).run {
        bridge.orient(true, false, world.now)
        start()
        waitFor(Phase.IN_SYNC)
        assertEquals(page.placement.rotated(), board.pieces, "black stands at the bottom, as on the screen")
        assertEquals(1, board.targets)
        board.drop()
        run(200)
        waitFor(Phase.IN_SYNC)
        assertEquals(1, board.targets, "a new connection changes nothing")
        bridge.turnBoard(world.now)
        run(500)
        waitFor(Phase.IN_SYNC)
        assertEquals(page.placement, board.pieces, "the user sits at the other side")
        bridge.orient(false, false, world.now)
        run(500)
        waitFor(Phase.IN_SYNC)
        assertEquals(2, board.targets, "switched off: the view follows the pieces")
        assertEquals(page.placement, board.pieces)
    }

    /** Seen on the real board: a new game turned the page while the pieces were still on their way. */
    @Test fun pageTurnsDuringAMotion() = ready(Table(22)).run {
        bridge.orient(true, false, world.now)
        run(3_500) // the page has loaded
        board.extraTime = 3_000
        bridge.onPage(Page(Mode.BOT, START, userIsWhite = false, flipped = true), world.now)
        assertTrue(run(1_000) { board.targets == 1 })
        page.publish()
        waitFor(Phase.IN_SYNC)
        assertEquals(2, board.targets)
        assertEquals(page.placement, board.pieces)
        assertTrue(journal.none { "NOT reached" in it }, journal.takeLast(20).joinToString("\n"))
    }

    /** Seen on the real board: a captured pawn on the front edge stopped all motions. */
    @Test fun pieceOnTheEdgeIsNamedAndTheMotionTriedAgain() {
        for ((reversed, square) in listOf(false to "a1", true to "h8")) ready(Table(23, reversed = reversed)).run {
            board.beside[32] = 255 to 0
            waitFor(Phase.BAD_PLACE, 8_000)
            assertTrue("Black queen beside $square stands on the edge. Move it to the free place beside" in status.text, status.text)
            userPlays(move("e2e4"))
            waitFor(Phase.STUCK, 20_000)
            assertTrue("Black queen beside $square" in status.text, status.text)
            assertEquals(1, board.targets, "one refusal is enough")
            board.beside[32] = 254 to 143
            assertTrue(run(8_000) { status.phase == Phase.IN_SYNC && board.pieces == view(page.placement) }, "no Retry needed: $status")
        }
    }

    @Test fun piecesThatTouchAreNamed() = ready(Table(24)).run {
        board.beside[15] = 1 to 110
        board.beside[32] = 1 to 96
        waitFor(Phase.BAD_PLACE, 8_000)
        assertEquals("Black queen beside h4 is too close to the white queen. Move it to the free place beside h5.", status.text)
        board.beside[32] = 1 to 60
        waitFor(Phase.IN_SYNC, 8_000)
        assertEquals(0, board.targets)
    }

    @Test fun missingPieceIsNamed() = ready(Table(25)).run {
        board.beside[7] = 0 to 0
        board.hand(without(page.placement, 48))
        waitFor(Phase.WRONG)
        bridge.retry(world.now)
        waitFor(Phase.STUCK)
        assertTrue(run(5_000) { "A white pawn is not on the board" in status.text }, status.text)
        board.beside.remove(7)
        waitFor(Phase.IN_SYNC, 10_000)
        assertEquals(page.placement, board.pieces)
    }

    /** A hand that carries a captured piece past the edge is no reason for a warning. */
    @Test fun shortVisitToTheEdgeIsIgnored() = ready(Table(26)).run {
        repeat(5) {
            board.beside[32] = 255 to 0
            run(900)
            board.beside.remove(32)
            run(4_000)
        }
        assertTrue(journal.none { "BAD_PLACE" in it }, journal.takeLast(20).joinToString("\n"))
    }

    @Test fun turnBoardButtonMovesThePieces() = ready(Table(17)).run {
        bridge.turnBoard(world.now)
        run(500)
        waitFor(Phase.IN_SYNC)
        assertEquals(page.placement.rotated(), board.pieces)
        board.drop()
        run(200)
        waitFor(Phase.IN_SYNC)
        assertEquals(1, board.targets, "a new connection does not turn it back")
    }

    /** Seen on the real board: a promotion with a capture took about 10 s without any report. */
    @Test fun slowMotionGetsNoSecondCommand() = ready(Table(18)).run {
        repeat(3) { round ->
            board.extraTime = 12_000
            board.startDelay = 700
            val before = board.targets
            userPlays(page.position.legalMoves().first { page.placement[it.to] == '.' && page.placement[it.from] == 'P' })
            assertTrue(run(60_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == round + 1 })
            assertEquals(before + 1, board.targets, journal.takeLast(30).joinToString("\n"))
        }
    }

    @Test fun blockedPieceIsSeenQuickly() = ready(Table(19)).run {
        userPlays(move("e2e4"))
        assertTrue(run(60_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        board.ignoreTargets = 1
        page.touch(page.position.legalMoves().first())
        val start = world.now
        assertTrue(run(60_000) { journal.any { "nothing moved" in it } })
        assertTrue(world.now - start < 3_000, "took ${world.now - start} ms")
    }

    @Test fun capturedPieceOnItsWayOutIsNotAWrongMove() = ready(Table(20)).run {
        val spare = Placement(page.placement.cells.replaceRange(31, 32, "b"))
        board.hand(spare)
        run(1_500)
        assertEquals(Phase.USER_MOVING, status.phase)
        board.hand(page.placement)
        waitFor(Phase.IN_SYNC)
        assertEquals(0, board.targets)
        pageHas()
    }

    /** The reported failure: the board ignores a command and nothing moves. */
    @Test fun ignoredCommandIsRepeated() = ready(Table(3)).run {
        board.ignoreTargets = 2
        userPlays(move("e2e4"))
        assertTrue(run(60_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        assertEquals(3, board.targets)
        assertTrue(journal.any { "nothing moved" in it })
        pageHas("e2e4")
    }

    @Test fun stuckPieceIsFinishedByHand() = ready(Table(4)).run {
        board.stickTargets = 3
        userPlays(move("e2e4"))
        waitFor(Phase.STUCK)
        assertTrue("Finish by hand" in status.text, status.text)
        run(30_000)
        assertEquals(3, board.targets, "the motors stay still while a person helps")
        board.hand(page.placement)
        waitFor(Phase.IN_SYNC)
        pageHas("e2e4")
    }

    @Test fun retryButtonStartsAgain() = ready(Table(4)).run {
        board.ignoreTargets = 3
        userPlays(move("e2e4"))
        waitFor(Phase.STUCK)
        bridge.retry(world.now)
        waitFor(Phase.IN_SYNC)
        assertEquals(page.placement, board.pieces)
    }

    @Test fun moveMadeWhileTheLinkIsDown() = ready(Table(5)).run {
        board.reachable = false
        board.drop()
        userPlays(move("g1f3"))
        run(5_000)
        assertEquals(Phase.OFFLINE, status.phase)
        board.reachable = true
        assertTrue(run(90_000) { page.userMoves.size == 1 })
        pageHas("g1f3")
    }

    @Test fun replyWhileTheLinkIsDownIsNotAUserMove() = ready(Table(6)).run {
        userPlays(move("e2e4"))
        assertTrue(run(10_000) { page.userMoves.size == 1 })
        board.reachable = false
        board.drop()
        assertTrue(run(10_000) { page.usersTurn })
        board.reachable = true
        assertTrue(run(90_000) { status.phase == Phase.IN_SYNC && board.pieces == page.placement })
        pageHas("e2e4")
    }

    @Test fun thirtyDropsAndThirtyRecoveries() = ready(Table(7)).run {
        repeat(30) { round ->
            run(random.nextLong(100, 4_000))
            board.reachable = random.nextBoolean()
            board.drop()
            run(random.nextLong(0, 20_000))
            board.reachable = true
            assertTrue(run(60_000) { status.phase == Phase.IN_SYNC }, "round $round: $status")
        }
        pageHas()
    }

    @Test fun boardThatConnectsButStaysSilent() = Table(8).run {
        board.neverReports = true
        start()
        waitFor(Phase.NO_POSITION, 120_000)
        assertEquals(3, board.opens, "two fresh connections, then an explanation on the screen")
        board.neverReports = false
        bridge.driver.disconnect(world.now)
        bridge.driver.connect(world.now)
        waitFor(Phase.IN_SYNC)
    }

    @Test fun refusedMoveIsTriedTwiceAndTakenBack() = ready(Table(9)).run {
        page.refuse = 99
        userPlays(move("e2e4"))
        waitFor(Phase.REFUSED)
        waitFor(Phase.IN_SYNC)
        assertEquals(2, page.calls)
        assertEquals(page.placement, board.pieces)
        page.refuse = 1
        userPlays(move("e2e4"))
        assertTrue(run(20_000) { page.userMoves.size == 1 })
    }

    @Test fun illegalMoveIsTakenBackButAHeldPieceIsNot() = ready(Table(10)).run {
        val start = page.placement
        byHand(without(start, 52))
        run(60_000)
        assertEquals(0, board.targets, "somebody holds the pawn")
        val wrong = Placement(without(start, 52).cells.replaceRange(28, 29, "P")) // e2 to e5
        byHand(wrong)
        waitFor(Phase.WRONG)
        waitFor(Phase.IN_SYNC)
        assertEquals(start, board.pieces)
        pageHas()
    }

    @Test fun slidingPieceDoesNotStopEarly() = ready(Table(11)).run {
        userPlays(move("e2e4"))
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        val before = page.position
        val slide = listOf("f1e2", "f1d3", "f1c4").map { text -> before.legalMoves().first { it.toString() == text } }
        byHand(*slide.map { before.play(it).placement }.toTypedArray(), pause = 300)
        assertTrue(run(5_000) { page.userMoves.size == 2 })
        assertEquals("f1c4", page.userMoves.last().toString())
    }

    @Test fun peopleGameFollowsButNeverSends() = ready(Table(12, mode = Mode.PEOPLE)).run {
        val move = move("e2e4")
        userPlays(move)
        run(20_000)
        assertEquals(0, page.calls)
        assertEquals(Phase.USER_MOVING, status.phase)
        page.touch(move)
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC })
        assertEquals(page.placement, board.pieces)
        assertEquals(0, page.calls)
    }

    @Test fun waitingTimesFollowTheSettings() = ready(Table(16)).run {
        assertEquals(listOf(800L, 2_800L), Timing().run { listOf(moveDelay, takeBack) }, "defaults of the Chessnut Next app")
        bridge.timing = Timing(moveDelay = 3_000, moveRestore = 5_000)
        userPlays(move("e2e4"))
        run(2_500)
        pageHas()
        run(1_000)
        pageHas("e2e4")
        assertTrue(run(60_000) { page.usersTurn && status.phase == Phase.IN_SYNC })
        val before = board.targets
        val pawn = page.placement.cells.indexOf('P')
        board.hand(Placement(page.placement.cells.replaceRange(pawn, pawn + 1, ".").replaceRange(32, 33, "P")))
        run(7_500)
        assertEquals(before, board.targets, "the wrong move is not taken back yet")
        run(5_000)
        assertEquals(before + 1, board.targets)
    }

    /** Seen on chess.com: a page that loads in mid-game first reports the start position for 0.5 s. */
    @Test fun loadingPageDoesNotSendThePiecesHome() = ready(Table(15)).run {
        userPlays(move("e2e4"))
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        val before = board.targets
        bridge.onPageGone(world.now)
        run(2_000)
        bridge.onPage(Page(Mode.BOT, START, userIsWhite = true), world.now)
        run(1_500)
        page.publish()
        waitFor(Phase.IN_SYNC)
        run(10_000)
        assertEquals(before, board.targets, "the motors must not move")
        pageHas("e2e4")
    }

    @Test fun changedOrUnknownPageStopsEverything() = ready(Table(13)).run {
        bridge.onPage(Page(Mode.BOT, START, missing = listOf("getFEN")), world.now)
        assertEquals(Phase.PAGE_CHANGED, status.phase)
        assertTrue("getFEN" in status.text)
        bridge.onPage(Page(Mode.UNKNOWN, "8/8/8/8/8/8/8/K1k5 w - - 0 1"), world.now)
        assertEquals(Phase.NO_GAME, status.phase)
        bridge.tick(world.now + 2_000)
        assertEquals(0, board.targets)
    }

    @Test fun stopKeepsTheMotorsStillUntilRetry() = ready(Table(14)).run {
        bridge.stop(world.now)
        page.touch(move("e2e4"))
        run(20_000)
        assertEquals(0, board.targets)
        bridge.retry(world.now)
        assertTrue(run(60_000) { status.phase == Phase.IN_SYNC && board.pieces == page.placement })
    }

    @Test fun unfinishedCastlingAndPromotion() {
        for ((fen, text) in listOf(
            "4k3/8/8/8/8/8/8/4K2R w K - 0 1" to "e1g1",
            "7k/P7/8/8/8/8/8/K7 w - - 0 1" to "a7a8q",
        )) {
            val sent = mutableListOf<String>()
            val core = GameCore(object : GameCore.Output {
                override fun moveBoard(target: Placement) = Unit
                override fun askPosition() = Unit
                override fun askPieces() = Unit
                override fun stopBoard() = Unit
                override fun lights(squares: Map<Int, Light>) = Unit
                override fun play(move: Move, attempt: Int) { sent += move.toString() }
                override fun status(status: Status) = Unit
                override fun journal(text: String) = Unit
            })
            val table = Table(1)
            val position = Position.fromFen(fen)!!
            core.onLink(true, 0)
            core.onPage(Page(Mode.PUZZLE, fen, userIsWhite = true), 0)
            core.onBoard(position.placement, 100)
            val move = position.legalMoves().first { it.toString() == text }
            val half = if (position.isCastling(move)) table.without(position.placement, 60).cells.replaceRange(62, 63, "K")
            else table.without(position.placement, move.from).cells.replaceRange(move.to, move.to + 1, "P")
            core.onBoard(Placement(half), 1_000)
            core.tick(2_000)
            assertEquals(emptyList(), sent, "a person may still finish it")
            core.tick(2_600)
            assertEquals(listOf(text), sent)
        }
    }

    /** Whole games with random faults: no move is lost, repeated or invented. */
    @Test fun wholeGamesWithFaults() {
        var moves = 0
        var faults = 0
        for (seed in 1..40) Table(seed, seed % 2 == 0, streams = seed % 3 != 0, reversed = seed % 7 < 3).run {
            start()
            if (!page.usersTurn) page.reply()
            val intended = mutableListOf<Move>()
            for (turn in 1..40) {
                val ok = run(400_000) {
                    if (status.phase == Phase.STUCK) board.hand(view(page.placement))
                    status.phase == Phase.OVER || page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == intended.size
                }
                assertTrue(ok, "seed $seed turn $turn: $status\n${journal.takeLast(30).joinToString("\n")}")
                assertEquals(view(page.placement), board.pieces, "seed $seed turn $turn")
                if (status.phase == Phase.OVER) break
                board.startDelay = random.nextLong(0, 700)
                board.extraTime = if (random.nextInt(4) == 0) random.nextLong(0, 14_000) else 0
                when (random.nextInt(8)) {
                    0 -> { faults++; board.ignoreTargets = random.nextInt(1, 5) }
                    1 -> { faults++; board.stickTargets = random.nextInt(1, 5) }
                    2 -> { faults++; page.refuse = 1 }
                    3 -> { faults++; world.after(random.nextLong(0, 6_000)) { board.drop() } }
                    4 -> {
                        faults++
                        world.after(random.nextLong(0, 4_000)) { board.reachable = false; board.drop() }
                        world.after(random.nextLong(6_000, 40_000)) { board.reachable = true }
                    }
                }
                val move = page.position.legalMoves().random(random)
                val simple = move.takeIf { it.promotion == null || it.promotion == 'q' } ?: move.copy(promotion = 'q')
                intended += simple
                moves++
                userPlays(simple, complete = random.nextBoolean())
            }
            run(60_000)
            assertEquals(intended, page.userMoves, "seed $seed\n${journal.takeLast(40).joinToString("\n")}")
        }
        println("whole games: $moves moves, $faults faults")
        assertFalse(moves < 500, "the test must play enough moves, got $moves")
    }
}
