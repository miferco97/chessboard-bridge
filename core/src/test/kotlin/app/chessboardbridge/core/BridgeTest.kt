package app.chessboardbridge.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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
            assertTrue("Black queen beside $square stands on the edge. Move it " in status.text.en, status.text.en)
            userPlays(move("e2e4"))
            waitFor(Phase.STUCK, 20_000)
            assertTrue("Black queen beside $square" in status.text.en, status.text.en)
            assertEquals(1, board.targets, "one refusal is enough")
            board.beside[32] = 254 to 143
            assertTrue(run(8_000) { status.phase == Phase.IN_SYNC && board.pieces == view(page.placement) }, "no Retry needed: $status")
        }
    }

    /** Seen on the real board: after three tries it said only "finish by hand", and the pawn on the edge 7 s later. */
    @Test fun refusedMotionIsExplainedAtOnce() = ready(Table(23)).run {
        run(5_000)
        userPlays(move("e2e4"))
        board.beside[32] = 255 to 0
        waitFor(Phase.STUCK, 20_000)
        assertTrue("Black queen beside a1 stands on the edge" in status.text.en, status.text.en)
        assertEquals(1, board.targets, "one refusal is enough")
        board.beside[32] = 254 to 143
        assertTrue(run(8_000) { status.phase == Phase.IN_SYNC && board.pieces == page.placement }, "no Retry needed: $status")
    }

    /** The board itself may park pieces close together, so this counts only after the motors refused. */
    @Test fun piecesThatTouchAreNamedAfterARefusal() = ready(Table(24)).run {
        board.beside[15] = 1 to 110
        board.beside[32] = 1 to 96
        run(8_000)
        assertEquals(Phase.IN_SYNC, status.phase)
        userPlays(move("e2e4"))
        waitFor(Phase.STUCK, 20_000)
        assertTrue(run(5_000) { "Black queen beside h4 is too close to the white queen." in status.text.en }, status.text.en)
        assertTrue(
            "La dama negra junto a h4 está demasiado cerca de la dama blanca. Muévela al sitio libre junto a" in status.text["es"],
            status.text["es"],
        )
        board.beside[32] = 1 to 60
        assertTrue(run(8_000) { status.phase == Phase.IN_SYNC && board.pieces == page.placement }, "no Retry needed: $status")
    }

    /** The screen shows this as a colour, so it must be right in every kind of game. */
    @Test fun statusSaysWhoseTurnItIs() {
        for (mode in listOf(Mode.BOT, Mode.PEOPLE)) ready(Table(28, userIsWhite = false, mode = mode)).run {
            assertEquals(false, status.yourTurn, "$mode: $status")
            page.reply()
            assertTrue(run(8_000) { status.phase == Phase.IN_SYNC && status.yourTurn }, "$mode: $status")
        }
    }

    @Test fun spanishKnowsTheGenderOfThePieces() {
        assertEquals("Falta un peón blanco. Ponlo en la franja lateral, junto a las casillas.", PlaceTexts.missing('P').es)
        assertEquals("El alfil negro junto a a1 está en el borde. Apártalo del borde.", PlaceTexts.onTheEdge('b', "a1", "a1").es)
        assertEquals("La torre blanca junto a a1 está demasiado cerca del rey negro. Sepárala un poco más.", PlaceTexts.tooClose('R', "a1", null, 'k').es)
    }

    /** The drawing names squares as chess.com does, also when the board stands the other way round. */
    @Test fun drawingShowsEveryPiece() {
        for (reversed in listOf(false, true)) ready(Table(27, reversed = reversed)).run {
            run(4_000)
            fun drawn() = drawnPieces(bridge.screen.sight, bridge.screen.pieces)
            assertEquals(34, drawn().size)
            val king = drawn().single { it.piece == 'K' }
            assertEquals("e1", squareName(king.spot.square))
            assertTrue(king.spot.distance(Spot.of(60)) < 0.1, "$king")
            assertEquals(listOf('Q', 'q'), drawn().filter { it.spot.isBeside }.map { it.piece })
            assertEquals(!reversed, drawn().first { it.spot.isBeside }.spot.column < 0, "the strip turns with the board")

            // The square is right at once. The battery comes from the old report until the next one.
            val after = page.position.play(move("e2e4")).placement
            val moved = drawnPieces(bridge.screen.sight.copy(board = after), bridge.screen.pieces)
            val pawn = moved.single { it.spot == Spot.of(36) }
            assertEquals('P' to 90, pawn.piece to pawn.percent)
            assertEquals(34, moved.size)
            assertTrue(moved.none { it.spot.square == 52 }, "no pawn stays on e2")
        }
        assertEquals(emptyList(), drawnPieces(Sight(), emptyList()))
    }

    @Test fun missingPieceIsNamed() = ready(Table(25)).run {
        board.beside[7] = 0 to 0
        board.hand(without(page.placement, 48))
        waitFor(Phase.WRONG)
        bridge.retry(world.now)
        waitFor(Phase.STUCK)
        assertTrue(run(5_000) { "A white pawn is missing" in status.text.en }, status.text.en)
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
        val spare = Placement(page.placement.cells.replaceRange(31, 32, "q"))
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
        assertTrue("Finish by hand" in status.text.en, status.text.en)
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
        assertEquals(5, board.opens, "four fresh connections, then an explanation on the screen")
        run(16_000)
        assertTrue("does not answer" in status.full.en, "$status")
        board.neverReports = false
        waitFor(Phase.IN_SYNC, 5_000)
        assertEquals(5, board.opens, "a board that wakes up late needs no new connection")
    }

    /** The real board accepted the connection at once, but sent its first position 21 and 33 s after it was switched on. */
    @Test fun boardThatWasJustSwitchedOnConnectsSoonAndSaysWhy() = Table(8).run {
        board.neverReports = true
        val on = world.now
        start()
        run(12_000)
        val texts = mutableSetOf<Text>()
        run(20_000) { texts += status.full; false }
        assertEquals<Set<Text>>(setOf(BoardDriver.STARTING), texts, "one calm text, not a new one at each try")
        run(33_000 - (world.now - on))
        board.neverReports = false
        waitFor(Phase.IN_SYNC, 4_000)
    }

    /** Seen on the tablet: the board was off for a while, and the user had to touch "Retry" twice. */
    @Test fun boardThatWasOffForAWhileConnectsWithoutATouch() = Table(33).run {
        board.reachable = false
        start()
        run(100_000)
        board.reachable = true
        board.neverReports = true
        val on = world.now
        assertTrue(run(12_000) { bridge.screen.link == Link.WAKING }, "at most one try and 5 s: ${bridge.screen}")
        var button = false
        run(30_000 - (world.now - on)) { button = button || bridge.screen.link == Link.WAITING || status.headline != null; false }
        assertFalse(button, "the board starts, so there is nothing to do for the user")
        assertEquals(0, board.oldLinks, "the app waits until Android has ended the old link")
        board.neverReports = false
        waitFor(Phase.IN_SYNC, 12_000)
    }

    /** After some minutes without a board the app looks for it less often, until the user touches Retry. */
    @Test fun pausesGrowOnlyAfterSomeMinutes() = Table(34).run {
        board.reachable = false
        start()
        fun longest(time: Long): Long {
            var since = 0L
            var longest = 0L
            run(time) {
                if (bridge.screen.link != Link.WAITING) since = 0 else if (since == 0L) since = world.now
                if (since > 0) longest = maxOf(longest, world.now - since)
                false
            }
            return longest
        }
        assertTrue(longest(290_000) in 4_000..5_100)
        run(60_000)
        assertTrue(longest(120_000) in 29_000..30_100)
        bridge.retry(world.now)
        assertTrue(longest(60_000) in 4_000..5_100)
        run(400_000)
        assertTrue(run(60_000) { bridge.screen.link == Link.CONNECTING })
        bridge.driver.hurry(world.now)
        assertTrue(longest(60_000) in 4_000..5_100, "the user opens the app during a try")
    }

    /** The user disconnects and connects again at once, so Android still has the old link. */
    @Test fun oldLinkOfAndroidIsTriedAgainSoon() = ready(Table(35)).run {
        bridge.driver.disconnect(world.now)
        run(200)
        bridge.driver.connect(world.now)
        assertTrue(run(4_000) { status.headline == null && bridge.screen.link == Link.READY }, "$status")
        assertEquals(1, board.oldLinks)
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

    /** The captured piece is off the squares, but nobody holds the piece that moved. */
    @Test fun illegalCaptureIsTakenBackToo() {
        for ((fen, after, text) in listOf(
            Triple("4k3/8/8/8/2b5/8/4r3/4K3 w - - 0 1", "4k3/8/8/8/2b5/8/4K3/8", "Estás en jaque. El tablero devuelve las piezas. Prueba otra vez."),
            Triple("4k3/8/8/8/4r3/1n6/P7/4K3 w - - 0 1", "4k3/8/8/8/4r3/1P6/8/4K3", "Estás en jaque. El tablero devuelve las piezas. Prueba otra vez."),
            Triple("4k3/8/8/8/3n4/8/P7/4K3 w - - 0 1", "4k3/8/8/8/3P4/8/8/4K3", "El tablero devuelve las piezas. Prueba otra vez."),
            Triple("4k3/8/8/8/4r3/8/P7/4K3 w - - 0 1", "4k3/8/8/8/4r3/P7/8/4K3", "Estás en jaque. El tablero devuelve la pieza. Prueba otra vez."),
        )) Rig().run {
            val before = start(fen)
            core.onBoard(Placement.fromFen(after)!!, 1_000)
            core.tick(1_100)
            assertEquals("Jugada no permitida", status!!.headline?.es, fen)
            assertEquals(text, status!!.text.es)
            ticks(1_200, 4_500)
            assertEquals(listOf(before.placement), targets, fen)
            assertEquals(emptyList<String>(), sent)
        }
    }

    @Test fun illegalMoveIsExplainedInLargeLettersUntilThePieceIsBack() = ready(Table(10)).run {
        val start = page.placement
        for (round in 1..2) {
            byHand(Placement(without(start, 52).cells.replaceRange(28, 29, "P"))) // e2 to e5
            assertTrue(run(1_500) { bridge.screen.notice?.headline?.es == "Jugada no permitida" }, "round $round: ${bridge.screen}")
            val opened = world.now
            waitFor(Phase.MOVING)
            run(200)
            assertNotNull(bridge.screen.notice, "the board still works")
            assertTrue(run(15_000) { bridge.screen.notice == null })
            assertEquals(Phase.IN_SYNC, status.phase)
            assertTrue(world.now - opened >= 6_500, "time to read it")
        }
    }

    @Test fun noticeStaysUntilTheUserHasPutThePieceBack() = ready(Table(10)).run {
        val start = page.placement
        byHand(without(start, 52))
        assertFalse(run(9_500) { bridge.screen.status.headline != null }, "a player can think with a piece in the hand")
        assertEquals("Finish your move", status.text.en)
        assertTrue(run(3_000) { bridge.screen.notice?.headline?.en == "A piece is missing" })
        assertTrue(status.text.en.startsWith("White pawn on e2. Finish your move"), status.text.en)
        run(60_000)
        assertNotNull(bridge.screen.notice)
        byHand(start)
        assertEquals(null, bridge.screen.notice)

        byHand(without(start, 52))
        assertTrue(run(15_000) { bridge.screen.notice != null })
        bridge.closeNotice()
        run(20_000)
        assertEquals(null, bridge.screen.notice, "closed stays closed")
        assertTrue(bridge.screen.noticeClosed)
        bridge.openNotice(world.now)
        assertEquals("A piece is missing", bridge.screen.notice?.headline?.en, "a touch on the line opens it at once")
        bridge.closeNotice()
        byHand(start)
        run(500)
        assertFalse(bridge.screen.noticeClosed)
        byHand(without(start, 52))
        assertTrue(run(15_000) { bridge.screen.notice != null }, "a new problem opens it again")
    }

    @Test fun boardThatIsOffIsExplainedUntilItIsBack() = ready(Table(5)).run {
        board.reachable = false
        board.drop()
        assertEquals(null, bridge.screen.notice)
        assertEquals("Reconnecting", status.full.en, "the first break is probably short")
        assertTrue(run(20_000) { bridge.screen.notice?.headline?.es == "No se encuentra el tablero" }, "$status")
        assertFalse(run(60_000) { bridge.screen.notice == null }, "it stays, also while the app searches")
        bridge.closeNotice()
        assertFalse(run(60_000) { bridge.screen.notice != null }, "closed stays closed")
        board.reachable = true
        waitFor(Phase.IN_SYNC)
        run(500)
        board.reachable = false
        board.drop()
        assertTrue(run(20_000) { bridge.screen.notice != null }, "the next time it opens again")
        board.reachable = true
        assertTrue(run(60_000) { bridge.screen.notice == null })
    }

    @Test fun stopClosesTheNoticeAboutARepair() = ready(Table(10)).run {
        byHand(Placement(without(page.placement, 52).cells.replaceRange(28, 29, "P"))) // e2 to e5
        waitFor(Phase.MOVING)
        assertNotNull(bridge.screen.notice)
        bridge.stop(world.now)
        run(300)
        assertEquals(Phase.PAUSED, status.phase)
        assertEquals(null, bridge.screen.notice, "after Stop the board puts nothing back")
    }

    @Test fun shortBreakShowsNoNotice() = ready(Table(6)).run {
        board.drop()
        assertFalse(run(10_000) { bridge.screen.status.headline != null })
        assertEquals(Phase.IN_SYNC, status.phase)
    }

    /** Several quick failures in a row are no short break. */
    @Test fun secondLossIsExplained() {
        val seen = mutableListOf<String?>()
        var headline: String? = null
        val radio = object : Radio {
            override fun open() = Unit
            override fun close() = Unit
            override fun write(data: ByteArray, withReply: Boolean) = true
        }
        val driver = BoardDriver(radio, { _, _ -> }, object : BoardDriver.Listener {
            override fun onLink(link: Link, status: Status, now: Long) { headline = status.headline?.en }
            override fun onBoardMessage(message: BoardMessage, now: Long) = Unit
            override fun onSent(name: String, now: Long) = Unit
        })
        driver.connect(0)
        for ((n, loss) in listOf(Loss.ENDED, Loss.ENDED, Loss.NOT_FOUND, Loss.ENDED, Loss.BLUETOOTH_OFF, Loss.SILENT).withIndex()) {
            driver.onLost(loss, "test", n * 100_000L)
            seen += headline
            driver.tick(n * 100_000L + 50_000)
        }
        assertEquals(listOf(null, "Connection lost", "Board not found", "Board not found", "Bluetooth is off", "The board does not answer"), seen)
    }

    @Test fun silentPageIsExplained() = ready(Table(13)).run {
        for (now in world.now..world.now + 20_000 step 100) bridge.tick(now)
        assertEquals("chess.com does not answer", bridge.screen.notice?.headline?.en)
        bridge.onPageGone(world.now + 20_000)
        bridge.tick(world.now + 20_100)
        assertEquals(null, bridge.screen.notice, "the user reloads the page")
    }

    @Test fun moveForTheScreenIsWrittenForPeople() {
        val pawn = Move(12, 4, 'q')
        assertEquals("Ahora juega de e7 a e8 en la pantalla y elige la dama.", playOnScreen(pawn).es)
        assertEquals("Now play e7 to e8 on the screen and choose the knight.", playOnScreen(pawn.copy(promotion = 'n')).en)
        assertEquals("Ahora juega de e2 a e4 en la pantalla.", playOnScreen(Move(52, 36)).es)
    }

    @Test fun retryInVainOpensTheNoticeAgain() = ready(Table(4)).run {
        board.stickTargets = 9
        userPlays(move("e2e4"))
        repeat(2) {
            waitFor(Phase.STUCK)
            assertTrue(run(2_000) { bridge.screen.notice?.phase == Phase.STUCK }, "round $it")
            bridge.closeNotice()
            run(10_000)
            assertEquals(null, bridge.screen.notice)
            bridge.retry(world.now)
            waitFor(Phase.MOVING)
        }
    }

    @Test fun slidingPieceShowsNoNotice() = ready(Table(10)).run {
        val start = page.placement
        byHand(without(start, 52), Placement(without(start, 52).cells.replaceRange(28, 29, "P")), pause = 900)
        byHand(page.position.play(move("e2e4")).placement)
        assertFalse(run(10_000) { bridge.screen.notice != null })
        assertEquals("e2e4", page.userMoves.first().toString())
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

    @Test fun peopleGameNeverSendsWhenSwitchedOff() = ready(Table(12, mode = Mode.PEOPLE)).run {
        bridge.playPeople = false
        run(200)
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

    @Test fun peopleGameSendsUntilSwitchedOff() = ready(Table(12, mode = Mode.PEOPLE)).run {
        assertEquals("Your move", status.text.en)
        userPlays(move("e2e4"))
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        assertEquals(1, page.calls)
        assertEquals(page.placement, board.pieces)
        bridge.playPeople = false
        userPlays(page.position.legalMoves().first())
        run(20_000)
        assertEquals(1, page.calls, "off again")
    }

    @Test fun gameOfOtherPeopleGetsNoMove() = Rig(Mode.PEOPLE).run {
        val fen = "4k3/8/8/8/8/8/4P3/4K3 w - - 0 1"
        val before = start(fen)
        core.onPage(Page(Mode.PEOPLE, fen, userIsWhite = null), 5_000)
        assertEquals("Waiting for your game to start", status!!.text.en)
        core.onBoard(before.play(before.move("e2e4")).placement, 6_000)
        ticks(6_000, 15_000)
        assertEquals(emptyList<String>(), sent)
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
        assertTrue(journal.any { "getFEN" in it }, "the name of the function is only for the log")
        assertFalse("getFEN" in status.full.en)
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

    @Test fun pawnOnTheLastRankWaitsForTheNewPiece() {
        val fen = "1n5k/P7/8/8/8/8/8/K7 w - - 0 1"
        fun ranks(eight: String, seven: String = "8") = Placement.fromFen("$eight/$seven/8/8/8/8/8/K7")!!
        for ((pawn, piece, move) in listOf(
            Triple("Pn5k", "Nn5k", "a7a8n"), Triple("Pn5k", "Qn5k", "a7a8q"), Triple("1P5k", "1R5k", "a7b8r"), Triple("1P5k", "1B5k", "a7b8b"),
        )) Rig(Mode.PEOPLE).run {
            start(fen)
            core.onBoard(ranks(pawn), 1_000)
            core.tick(1_100)
            assertEquals("Pon en ${move.substring(2, 4)} la pieza que quieras", status!!.text.es)
            ticks(1_200, 11_000)
            assertEquals("Elige la pieza nueva", status!!.headline?.es)
            // The page reports again and again, and the user takes a long time.
            for (now in 11_000L..60_000L step 4_000) { core.onPage(Page(mode, fen, userIsWhite = true, flipped = now % 8_000 == 0L), now); core.onPage(Page(mode, fen, userIsWhite = true), now + 10); ticks(now + 100, now + 3_900) }
            assertEquals(emptyList<String>() to emptyList<Placement>(), sent to targets, "nothing is sent, and the motors stay still")
            core.onBoard(ranks(if (pawn[0] == 'P') "1n5k" else "7k"), 64_000)
            ticks(64_100, 66_000)
            core.onBoard(ranks(piece), 66_100)
            ticks(66_200, 67_000)
            assertEquals(listOf(move), sent)
        }
        // The new piece stands there already, and the pawn was forgotten. The motors take it away later.
        Rig().run {
            start(fen)
            core.onBoard(ranks("Nn5k", "P7"), 1_000)
            ticks(1_100, 2_400)
            assertEquals(emptyList<String>(), sent)
            ticks(2_500, 2_600)
            assertEquals(listOf("a7a8n"), sent)
        }
        // The app may not send: the user chooses on the screen.
        Rig(Mode.PEOPLE).run {
            core.playPeople = false
            start(fen)
            core.onBoard(ranks("Pn5k"), 1_000)
            ticks(1_100, 10_000)
            assertEquals("Ahora juega de a7 a a8 en la pantalla.", status!!.text.es)
            assertEquals(emptyList<String>() to emptyList<Placement>(), sent to targets)
        }
    }

    /** Seen on the real board: both white rooks stood on their squares, and the app asked the motors for a third one. */
    @Test fun promotedPawnStandsForAPieceThatTheSetDoesNotHave() = Rig(Mode.ANALYSIS).run {
        val before = start("1nb1kbnr/P1pppppp/8/1p6/5q2/8/1PPPBPPP/RNBQK2R w KQk - 2 2")
        val pawnOnA8 = Placement.fromFen("Pnb1kbnr/2pppppp/8/1p6/5q2/8/1PPPBPPP/RNBQK2R")!!
        core.onBoard(pawnOnA8, 1_000)
        ticks(1_100, 9_000)
        assertEquals("Elige la pieza nueva", status!!.headline?.es)
        assertEquals("Cambia el peón de a8 por una dama o un caballo. Para otra pieza, haz esta jugada en la pantalla: el peón se queda y cuenta como esa pieza.", status!!.text.es)
        val rook = before.play(before.move("a7a8r"))
        page(rook, "b", 9_050)
        ticks(9_100, 15_000)
        assertEquals("Te toca. El peón de a8 es una torre.", status!!.text.es)
        // The pawn moves like a rook, and only like a rook.
        val queen = rook.play(rook.move("f4f5"))
        core.onBoard(Placement.fromFen("Pnb1kbnr/2pppppp/8/1p3q2/8/8/1PPPBPPP/RNBQK2R")!!, 16_000)
        ticks(16_100, 17_000)
        page(queen, "w", 17_050)
        core.onBoard(Placement.fromFen("1nb1kbnr/1Ppppppp/8/1p3q2/8/8/1PPPBPPP/RNBQK2R")!!, 18_000)
        ticks(18_100, 20_700)
        assertEquals("Jugada no permitida", status!!.headline?.es)
        assertEquals(emptyList(), targets)
        ticks(20_800, 21_000)
        val back = Placement.fromFen("Pnb1kbnr/2pppppp/8/1p3q2/8/8/1PPPBPPP/RNBQK2R")!!
        assertEquals(listOf(back), targets)
        core.onMotorsSent(21_050)
        core.onBoard(back, 23_000)
        core.onBoard(Placement.fromFen("1nb1kbnr/2pppppp/8/Pp3q2/8/8/1PPPBPPP/RNBQK2R")!!, 24_000)
        ticks(24_100, 25_000)
        assertEquals(listOf("f4f5", "a8a5"), sent)
        page(queen.play(queen.move("a8a5")), "b", 25_050)
        core.tick(25_100)
        assertEquals("Te toca. El peón de a5 es una torre.", status!!.text.es)
        assertEquals(1, targets.size)
    }

    @Test fun opponentPromotesToAPieceThatTheSetDoesNotHave() = Rig().run {
        core.onLink(true, 0)
        val fen = "4k3/8/8/8/8/8/p6K/3rr3 b - - 0 1"
        val before = Position.fromFen(fen)!!
        core.onPage(Page(mode, fen, userIsWhite = true), 0)
        core.onBoard(before.placement, 100)
        val rook = before.play(before.move("a2a1r"))
        page(rook, "w", 4_000)
        ticks(4_100, 5_000)
        val pawn = Placement.fromFen("4k3/8/8/8/8/8/7K/p2rr3")!!
        assertEquals(listOf(pawn), targets, "the motors move the pawn and look for no rook")
        core.onMotorsSent(5_000)
        core.onBoard(pawn, 7_000)
        assertEquals("Te toca. El peón de a1 es una torre.", status!!.text.es)

        // The page loads again and first shows the start position.
        core.onPageGone(8_000)
        page(Position.fromFen(START)!!, "w", 8_500)
        page(rook, "w", 9_000)
        ticks(9_100, 15_000)
        assertEquals(1, targets.size)
        assertEquals("Te toca. El peón de a1 es una torre.", status!!.text.es)

    }

    /** Seen on the real board: a rook was captured, and the pawn still stood for another one. */
    @Test fun capturedPieceTakesThePlaceOfThePawn() {
        val page = Position.fromFen("4k3/8/8/8/8/2K5/2N5/r2rr3 w - - 0 1")!!
        val board = Placement.fromFen("4k3/8/8/8/8/2K5/2N5/p2rr3")!!
        fun rig(played: String, after: String, fitted: String) = Rig().run {
            core.onLink(true, 0)
            page(page, "w", 0)
            core.onBoard(board, 100)
            // The first report of the page came before the board, so the motors would exchange two rooks. A new page finds the pawn.
            core.onPageGone(200)
            page(page, "w", 300)
            ticks(400, 4_000)
            assertEquals("Te toca. El peón de a1 es una torre.", status!!.text.es)
            core.onBoard(Placement.fromFen(after)!!, 5_000)
            ticks(5_100, 6_000)
            assertEquals(listOf(played), sent, "the hand leaves the pawn where it is")
            page(page.play(page.move(played)), "b", 6_050)
            ticks(6_100, 7_000)
            assertEquals(listOfNotNull(Placement.fromFen(fitted).takeIf { fitted != after }), targets)
        }
        rig("c2e1", "4k3/8/8/8/8/2K5/8/p2rN3", "4k3/8/8/8/8/2K5/8/r2rN3")
        rig("c2a1", "4k3/8/8/8/8/2K5/8/N2rr3", "4k3/8/8/8/8/2K5/8/N2rr3")
    }

    /** After a new start the app knows nothing. A pawn that already stands there tells it. */
    @Test fun aNewStartFindsThePawnOnTheBoard() {
        val position = Position.fromFen("4k3/8/8/8/8/8/7K/r2rr3 w - - 0 1")!!
        for (square in listOf(56, 59, 60)) for (turned in listOf(false, true)) {
            val board = Placement(position.placement.cells.replaceRange(square, square + 1, "p"))
            assertEquals(board, Shown.of(position, if (turned) board.rotated() else board).placement)
        }
        assertEquals(1, Shown.of(position, null).standIns.size)
        // Seen on the real board: back over a capture in the analysis, a real knight left its square for a pawn.
        for (missing in listOf(56, 59, 60)) {
            val board = Placement(position.placement.cells.replaceRange(missing, missing + 1, "."))
            assertEquals(setOf(missing), Shown.of(position, board).standIns, "the real pieces stay where they are")
        }
        val enough = Position.fromFen("4k3/8/8/8/8/8/7K/3rr3 w - - 0 1")!!
        assertEquals(enough.placement, Shown.of(enough, Placement.fromFen("4k3/8/8/8/8/8/7K/3pr3")).placement, "the set has both rooks")
    }

    @Test fun textsForTheNewPiece() {
        assertEquals("Cambia el peón de b1 por una dama, una torre, un alfil o un caballo. Si no tienes la pieza, haz esta jugada en la pantalla.", choosePiece("b1", "qrbn").es)
        assertEquals("Replace the pawn on b1 with a queen. For another piece, play this move on the screen: the pawn stays and counts as that piece.", choosePiece("b1", "q").en)
        assertEquals("Haz esta jugada en la pantalla y elige allí la pieza. El peón se queda en b1 y cuenta como esa pieza.", choosePiece("b1", "").es)
    }

    /** Seen on the real board: 0 % stayed on the screen for up to 40 s after its start, and the cable showed up to 30 s late. */
    @Test fun batteryShowsOnlyRealValuesAndTheCableSoon() = Table(31).run {
        board.battery = 0
        start()
        assertFalse(run(25_000) { bridge.screen.battery != null }, "the board does not know its battery yet")
        board.battery = 62
        assertTrue(run(3_500) { bridge.screen.battery == BoardMessage.Battery(62, charging = false) })
        board.charging = true
        assertTrue(run(5_500) { bridge.screen.battery?.charging == true })
        board.charging = false
        assertTrue(run(5_500) { bridge.screen.battery?.charging == false })
        // Switched off and on again: the old value is not true any more.
        board.battery = 0
        board.drop()
        assertFalse(run(20_000) { bridge.screen.link == Link.READY && bridge.screen.battery != null })
    }

    /** Android sometimes refuses the first try. The app was not connected yet, so it must not say "Reconnecting" or offer a button. */
    @Test fun firstRefusedTryLooksLikeTheSearch() = Table(32).run {
        fun seen(until: () -> Boolean) = mutableListOf<Pair<Link, String>>().also { list ->
            assertTrue(run(30_000) { (bridge.screen.link to bridge.screen.status.full.en).let { if (list.lastOrNull() != it) list += it }; until() })
        }
        board.refusedOpens = 1
        start()
        val first = seen { bridge.screen.link == Link.READY }
        assertEquals(2, board.opens)
        assertEquals(emptyList(), first.filter { it.first == Link.WAITING || "econnect" in it.second || "not connected" in it.second }, "$first")
        // A break after the connection is another thing.
        board.drop()
        assertTrue(seen { bridge.screen.link == Link.READY }.any { it == Link.WAITING to "Reconnecting" })
        // A board that is really away is still explained.
        board.reachable = false
        board.drop()
        assertTrue(run(60_000) { bridge.screen.link == Link.WAITING && bridge.screen.status.headline?.en == "Board not found" })
    }

    @Test fun unfinishedCastling() {
        for ((fen, text) in listOf("4k3/8/8/8/8/8/8/4K2R w K - 0 1" to "e1g1")) {
            val sent = mutableListOf<String>()
            val core = GameCore(object : GameCore.Output {
                override fun moveBoard(target: Placement) = Unit
                override fun askPosition() = Unit
                override fun askPieces() = Unit
                override fun sight(sight: Sight) = Unit
                override fun stopBoard() = Unit
                override fun lights(squares: Map<Int, Light>) = Unit
                override fun play(move: Move, attempt: Int) { sent += move.toString() }
                override fun nextPuzzle() = Unit
                override fun status(status: Status) = Unit
                override fun journal(text: String) = Unit
            })
            val table = Table(1)
            val position = Position.fromFen(fen)!!
            core.onLink(true, 0)
            core.onPage(Page(Mode.PUZZLE, fen, userIsWhite = true), 0)
            core.onBoard(position.placement, 100)
            val move = position.legalMoves().first { it.toString() == text }
            val half = table.without(position.placement, move.from).cells.replaceRange(move.to, move.to + 1, "K")
            core.onBoard(Placement(half), 1_000)
            core.tick(2_000)
            assertEquals(emptyList(), sent, "a person may still finish it")
            core.tick(2_600)
            assertEquals(listOf(text), sent)
        }
    }

    /** The core alone, with exact times. */
    private class Rig(val mode: Mode = Mode.BOT) : GameCore.Output {
        val sent = mutableListOf<String>()
        val targets = mutableListOf<Placement>()
        var status: Status? = null
        var puzzles = 0
        val core = GameCore(this)
        override fun moveBoard(target: Placement) { targets += target }
        override fun askPosition() = Unit
        override fun askPieces() = Unit
        override fun sight(sight: Sight) = Unit
        override fun stopBoard() = Unit
        override fun lights(squares: Map<Int, Light>) = Unit
        override fun play(move: Move, attempt: Int) { sent += move.toString() }
        override fun nextPuzzle() { puzzles++ }
        override fun status(status: Status) { this.status = status }
        override fun journal(text: String) = Unit

        fun page(position: Position, side: String, now: Long, mode: Mode = this.mode) =
            core.onPage(Page(mode, "${position.placement.toFen()} $side - - 0 1", userIsWhite = true), now)
        /** Board and page are equal from the time 100 on. */
        fun start(fen: String) = Position.fromFen(fen)!!.also {
            core.onLink(true, 0)
            core.onPage(Page(mode, fen, userIsWhite = true), 0)
            core.onBoard(it.placement, 100)
            assertEquals(Phase.IN_SYNC, status?.phase)
        }
        fun ticks(from: Long, to: Long) { for (now in from..to step 100) core.tick(now) }
    }

    private fun Position.move(text: String) = legalMoves().first { it.toString() == text }

    @Test fun retryWithoutConnectionKeepsTheMove() = ready(Table(5)).run {
        board.reachable = false
        board.drop()
        userPlays(move("g1f3"))
        bridge.retry(world.now)
        board.reachable = true
        assertTrue(run(90_000) { page.userMoves.size == 1 }, journal.takeLast(20).joinToString("\n"))
        pageHas("g1f3")
    }

    @Test fun moveMadeWhileStoppedIsSentAfterRetry() = ready(Table(37)).run {
        bridge.stop(world.now)
        run(500)
        userPlays(move("e2e4"))
        run(5_000)
        pageHas()
        bridge.retry(world.now)
        assertTrue(run(5_000) { page.userMoves.size == 1 }, journal.takeLast(20).joinToString("\n"))
        assertEquals(0, board.targets)
    }

    /** A fast player takes the next piece before the board has reported the end of the motion. */
    @Test fun fastReplyIsNotTakenBack() {
        for (complete in listOf(false, true)) for (seed in 30..37) ready(Table(seed)).run {
            userPlays(move("e2e4"))
            assertTrue(run(30_000) { page.userMoves.size == 1 })
            var reply: Move? = null
            board.handAtTheEnd = { pieces ->
                // Takes back the piece of the opponent when that is possible.
                val moves = page.position.legalMoves()
                reply = moves.firstOrNull { page.placement[it.to] != EMPTY } ?: moves.random(random)
                if (complete) page.position.play(reply!!).placement else without(pieces, reply!!.from)
            }
            assertTrue(run(30_000) { reply != null })
            run(1_000)
            if (!complete) board.hand(page.position.play(reply!!).placement)
            val targets = board.targets
            assertTrue(run(10_000) { page.userMoves.size == 2 }, "seed $seed complete=$complete $reply\n${journal.takeLast(20).joinToString("\n")}")
            assertEquals(reply, page.userMoves.last())
            assertEquals(1, targets, "the motors stay still under the hand")
        }
    }

    /** The page goes one move forward and back again while the pieces are on their way. */
    @Test fun positionMadeByTheMotorsIsNoUserMove() = Rig(Mode.ANALYSIS).run {
        val before = start("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1")
        val after = before.play(before.move("e2e4"))
        page(after, "b", 5_000)
        ticks(5_000, 5_500)
        assertEquals(listOf(after.placement), targets)
        core.onMotorsSent(5_500)
        page(before, "w", 6_000)
        core.onBoard(after.placement, 8_000)
        ticks(8_000, 12_000)
        assertEquals(emptyList(), sent)
        assertEquals(before.placement, targets.last())
    }

    /** The motors bring a bishop back to f1, but it stays on e2. That looks like the move f1e2. */
    @Test fun pieceThatStopsOnItsWayIsNoUserMove() = Rig().run {
        val before = start("4k3/8/8/8/2B5/8/8/4K3 b - - 0 1")
        val after = Position.fromFen("4k3/8/8/8/8/8/8/4KB2 w - - 0 1")!!
        assertEquals("....k.......................................................K...", before.placement.cells.replace('B', '.'))
        page(after, "w", 5_000)
        ticks(5_000, 5_800)
        core.onMotorsSent(5_800)
        val stuck = after.play(after.move("f1e2")).placement
        for (now in 7_000L..7_600L step 100) core.onBoard(stuck, now)
        ticks(7_600, 12_000)
        assertEquals(emptyList(), sent)
        assertEquals(after.placement, targets.last())
        assertTrue(targets.size > 1, "the motors try again")
    }

    @Test fun motorsWaitForAPieceInTheHand() = ready(Table(31, userIsWhite = false)).run {
        run(4_000)
        val held = page.placement.cells.indexOf('n')
        board.hand(without(page.placement, held))
        run(300)
        val before = page.placement
        page.reply()
        run(1_500)
        assertEquals(0, board.targets, "somebody holds the knight")
        board.hand(before)
        waitFor(Phase.IN_SYNC, 6_000)
        assertEquals(1, board.targets)
    }

    @Test fun motorsWaitForTheRookOfACastling() {
        for (byHand in listOf(true, false)) Rig().run {
            val before = start("4k3/8/8/8/8/8/8/4K2R w K - 0 1")
            val after = before.play(before.move("e1g1"))
            val half = Placement(before.placement.cells.replaceRange(60, 61, ".").replaceRange(62, 63, "K"))
            core.onBoard(half, 5_000)
            ticks(5_000, 6_600)
            assertEquals(listOf("e1g1"), sent)
            page(after, "b", 6_700)
            ticks(6_700, 7_400)
            assertEquals(0, targets.size, "the hand is on its way to the rook")
            if (byHand) core.onBoard(after.placement, 7_400)
            ticks(7_400, 9_000)
            assertEquals(if (byHand) emptyList() else listOf(after.placement), targets)
        }
    }

    @Test fun moveDuringAReloadIsNotTakenBack() = ready(Table(32, userIsWhite = false)).run {
        page.reply()
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC })
        run(4_000)
        val targets = board.targets
        val fen = "${page.placement.toFen()} b KQkq - 0 1"
        bridge.onPageGone(world.now)
        run(1_000)
        bridge.onPage(Page(Mode.BOT, fen, userIsWhite = false, flipped = false), world.now)
        run(500)
        val move = move("g8f6")
        userPlays(move)
        run(300)
        bridge.onPage(Page(Mode.BOT, fen, userIsWhite = false, flipped = true), world.now)
        assertTrue(run(20_000) { page.userMoves.size == 1 }, journal.takeLast(20).joinToString("\n"))
        pageHas("g8f6")
        assertEquals(targets, board.targets)
    }

    @Test fun retryRightAfterStopWaitsForTheEndOfTheMotion() = ready(Table(33)).run {
        board.extraTime = 3_000
        page.touch(move("e2e4"))
        assertTrue(run(10_000) { board.targets > 0 })
        run(600)
        bridge.stop(world.now)
        run(200)
        bridge.retry(world.now)
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && board.pieces == page.placement })
    }

    /** The board sends 0, 0 for a piece in the air. */
    @Test fun pieceInTheHandIsNotMissing() = ready(Table(34)).run {
        board.beside[7] = 0 to 0
        board.hand(without(page.placement, 52))
        run(4_000)
        board.beside.remove(7)
        board.hand(page.position.play(move("e2e4")).placement)
        assertTrue(run(20_000) { page.userMoves.size == 1 })
        run(4_000)
        assertTrue(journal.none { "BAD_PLACE" in it || "not on the board" in it }, journal.joinToString("\n"))
    }

    /** A slow tablet can show the start position for a long time while it loads a game. */
    @Test fun startPositionWithoutAColourIsNotAGame() = ready(Table(35)).run {
        userPlays(move("e2e4"))
        assertTrue(run(30_000) { page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == 1 })
        val before = board.targets
        bridge.onPageGone(world.now)
        run(2_000)
        repeat(3) { bridge.onPage(Page(Mode.BOT, START), world.now); run(2_000) }
        page.publish()
        waitFor(Phase.IN_SYNC)
        run(5_000)
        assertEquals(before, board.targets, "the motors must not move")
        bridge.onPage(Page(Mode.BOT, START), world.now)
        run(1_000)
        bridge.onPage(Page(Mode.BOT, START, userIsWhite = true), world.now)
        assertTrue(run(1_000) { board.targets == before + 1 }, "a game that starts does not wait")
    }

    @Test fun refusedCaptureIsTakenBack() = Rig().run {
        val before = start("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1")
        core.onBoard(before.play(before.move("e4d5")).placement, 2_000)
        ticks(2_000, 8_000)
        assertTrue("not accepted" in status!!.full.en, "$status")
        ticks(8_000, 11_000)
        assertEquals(listOf("e4d5", "e4d5"), sent)
        assertEquals(before.placement, targets.firstOrNull())
    }

    @Test fun puzzleIsSetUpInOneMotion() = Rig(Mode.PUZZLE).run {
        start("k3Q3/pp6/8/8/8/8/8/6K1 b - - 2 2")
        // A new puzzle first shows the position before the last move of the opponent.
        page(Position.fromFen("kQ3r2/pp6/4N3/8/8/8/8/6K1 b - - 0 1")!!, "b", 10_000)
        ticks(10_000, 10_500)
        val puzzle = Position.fromFen("kr6/pp6/4N3/8/8/8/8/6K1 w - - 0 2")!!
        page(puzzle, "w", 10_520)
        ticks(10_600, 11_000)
        assertEquals(listOf(puzzle.placement), targets)
    }

    /** Real case: the reply was h7h5, and the user moved the rook while the pawn was still on its way. */
    private fun Rig.motorsStopAtTheHand(change: (String) -> String): Position {
        val before = start("1nb1k2r/rp2p2p/3p2p1/p1p2p2/2BbPP1P/3P2P1/PP5K/4RN2 b k - 1 20")
        val after = before.play(before.move("h7h5"))
        page(after, "w", 5_000)
        ticks(5_000, 5_200)
        core.onMotorsSent(5_200)
        assertEquals(listOf(after.placement), targets)
        val stopped = Placement(change(before.placement.cells))
        for (now in 6_300L..7_600L step 100) { core.onBoard(stopped, now); core.tick(now) }
        return after
    }

    @Test fun moveDuringAMotionIsSentAndNotTakenBack() = Rig().run {
        val after = motorsStopAtTheHand { it.replaceRange(57, 61, "R...") }
        assertEquals(listOf("e1b1"), sent)
        assertEquals(1, targets.size, "the motors do not take the move back")
        val both = after.play(after.move("e1b1"))
        page(both, "b", 7_700)
        ticks(7_700, 11_000)
        assertEquals(both.placement, targets.last(), "then they finish the reply of the opponent")
        assertEquals(listOf("e1b1"), sent)
    }

    @Test fun pieceLiftedDuringAMotionCanStillBePutDown() = Rig().run {
        val after = motorsStopAtTheHand { it.replaceRange(60, 61, ".") }
        assertEquals(1, targets.size, "the motors wait for the hand")
        val put = Placement(after.placement.cells.replaceRange(57, 61, "R...").replaceRange(15, 16, "p").replaceRange(31, 32, "."))
        for (now in 8_000L..9_000L step 100) { core.onBoard(put, now); core.tick(now) }
        assertEquals(listOf("e1b1"), sent)
        assertEquals(1, targets.size)
    }

    @Test fun moveDuringAMotionMustBeClear() {
        // Not allowed, on a square of the motors, a piece in the hand, and two moves at once.
        val changes = listOf<(String) -> String>(
            { it.replaceRange(60, 61, ".").replaceRange(51, 52, "R") },
            { it.replaceRange(15, 16, "R").replaceRange(60, 61, ".") },
            { it.replaceRange(60, 61, ".") },
            { it.replaceRange(57, 61, "R...").replaceRange(48, 49, ".").replaceRange(40, 41, "P") },
        )
        for (change in changes) Rig().run {
            motorsStopAtTheHand(change)
            assertEquals(emptyList(), sent)
        }
    }

    @Test fun nextPuzzleComesOnceAndOnlyWhenTheUserWantsIt() = Rig(Mode.PUZZLE).run {
        val before = start("k7/pp6/8/1Q6/8/8/8/6K1 w - - 1 2")
        val after = before.play(before.move("b5e8"))
        val solved = Page(Mode.PUZZLE, "${after.placement.toFen()} b - - 2 2", solved = true)
        core.onBoard(after.placement, 1_000)
        core.onPage(solved, 2_000)
        ticks(2_000, 9_000)
        assertEquals(0, puzzles, "off until the user wants it")
        assertEquals("Puzzle solved", status?.text?.en)
        core.nextPuzzle = true
        core.onPage(solved.copy(solved = false), 10_000)
        core.onPage(solved, 10_300)
        ticks(10_300, 12_200)
        assertEquals(0, puzzles, "some time to look at the solution")
        ticks(12_300, 20_000)
        assertEquals(1, puzzles)
    }

    @Test fun replyOfTheOpponentStartsTheMotorsAtOnce() = Rig().run {
        val before = start("4k3/3p4/8/8/8/8/4P3/4K3 b - - 0 1")
        page(before.play(before.move("d7d5")), "w", 10_000)
        ticks(10_100, 10_200)
        assertEquals(1, targets.size)
    }

    @Test fun secondAttemptChecksTheModeAgain() = Rig().run {
        core.playPeople = false
        val before = start("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1")
        core.onBoard(before.play(before.move("e2e4")).placement, 5_000)
        ticks(5_000, 6_000)
        page(before, "w", 6_100, Mode.PEOPLE)
        ticks(6_100, 15_000)
        assertEquals(1, sent.size)
    }

    @Test fun newConnectionDoesNotStartTheMotorsAgain() = ready(Table(4)).run {
        board.stickTargets = 3
        userPlays(move("e2e4"))
        waitFor(Phase.STUCK)
        board.drop()
        run(500)
        waitFor(Phase.STUCK)
        run(10_000)
        assertEquals(3, board.targets, "a person finishes by hand")
    }

    @Test fun oldWarningGoesAwayWithTheGame() = ready(Table(36)).run {
        board.beside[32] = 255 to 0
        waitFor(Phase.BAD_PLACE, 8_000)
        bridge.onPageGone(world.now)
        assertEquals(null, bridge.screen.sight.problem)
    }

    /** Whole games with random faults: no move is lost, repeated or invented. */
    @Test fun wholeGamesWithFaults() {
        var moves = 0
        var faults = 0
        var puzzles = 0
        var early = 0
        var promotions = ""
        var standIns = 0
        for (seed in 1..(System.getenv("GAMES")?.toInt() ?: 40)) Table(
            seed, seed % 2 == 0, streams = seed % 3 != 0, mode = when (seed % 5) { 0, 1 -> Mode.PEOPLE; 2 -> Mode.PUZZLE; else -> Mode.BOT }, reversed = seed % 7 < 3,
        ).run {
            bridge.nextPuzzle = true
            start()
            if (!page.usersTurn) page.reply()
            val intended = mutableListOf<Move>()
            for (turn in 1..40) {
                val ok = run(400_000) {
                    if (status.phase == Phase.STUCK) board.hand(view(bridge.screen.sight.want!!))
                    status.phase == Phase.OVER && page.mode != Mode.PUZZLE || page.usersTurn && status.phase == Phase.IN_SYNC && page.userMoves.size == intended.size
                }
                assertTrue(ok, "seed $seed turn $turn: $status\n${journal.takeLast(30).joinToString("\n")}")
                assertTrue(shows(page.placement, view(board.pieces)), "seed $seed turn $turn: ${view(board.pieces).toFen()}\n${journal.takeLast(30).joinToString("\n")}")
                if (page.placement != view(board.pieces)) standIns++
                if (status.phase == Phase.OVER) break
                board.startDelay = random.nextLong(0, 700)
                board.extraTime = if (random.nextInt(4) == 0) random.nextLong(0, 14_000) else 0
                when (random.nextInt(12)) {
                    0 -> { faults++; board.ignoreTargets = random.nextInt(1, 5) }
                    1 -> { faults++; board.stickTargets = random.nextInt(1, 5) }
                    2 -> { faults++; page.refuse = 1 }
                    3 -> { faults++; world.after(random.nextLong(0, 6_000)) { board.drop() } }
                    4 -> {
                        faults++
                        world.after(random.nextLong(0, 4_000)) { board.reachable = false; board.drop() }
                        world.after(random.nextLong(6_000, 40_000)) { board.reachable = true }
                    }
                    5 -> {
                        faults++
                        world.after(random.nextLong(1_500, 6_000)) { bridge.stop(world.now) }
                        world.after(random.nextLong(6_000, 9_000)) { bridge.retry(world.now) }
                    }
                    6 -> { faults++; world.after(random.nextLong(1_500, 6_000)) { bridge.onPageGone(world.now) } }
                    7 -> {
                        faults++
                        world.after(random.nextLong(0, 4_000)) { board.drop(); bridge.retry(world.now) }
                    }
                }
                val illegal = if (random.nextInt(5) == 0) illegalCapture() else null
                if (illegal != null) {
                    faults++
                    byHand(*illegal)
                    continue
                }
                val move = page.position.legalMoves().random(random)
                intended += move
                moves++
                if (random.nextInt(3) == 0) board.handAtTheEnd = { pieces ->
                    val next = quickMoves(view(pieces)).randomOrNull(random)
                    // A piece that the motors have just placed does not count, see userWasFaster.
                    // Nor does a move while the motors still work for an older position.
                    if (next == null || !page.usersTurn || !shows(page.placement, view(pieces)) || board.target != pieces || (if (reversed) 63 - next.from else next.from) in board.placed) pieces
                    else view(played(view(pieces), page.position, next)).also { intended += next; moves++ }
                }
                // The user is faster than the motors, which then stop.
                if (random.nextInt(3) == 0) {
                    val calls = page.calls
                    val targets = board.targets
                    val from = page.position
                    fun duringMotion() {
                        if (page.usersTurn && page.calls > calls && board.targets == targets + 1 && page.position != from) {
                            val goal = board.target?.let(::view) ?: return
                            val next = quickMoves(goal).randomOrNull(random) ?: return
                            val after = played(goal, page.position, next)
                            val moved = goal.diff(after)
                            if (moved.any { (if (reversed) 63 - it else it) in board.placed } || board.placed.size > 4) return
                            // The motors still complete the last move of the user: then the app takes this one back.
                            if (!shows(page.placement, goal)) return
                            val interrupted = board.handDuringMotion(
                                change = { pieces ->
                                    val cells = view(pieces).cells.toCharArray()
                                    moved.forEach { cells[it] = after[it] }
                                    view(Placement(String(cells)))
                                },
                                done = { random.nextInt(3) == 0 }, empty = { random.nextInt(3) == 0 },
                            )
                            if (!interrupted) return
                            intended += next
                            moves++
                            early++
                        } else if (page.calls <= calls + 1) world.after(100) { duringMotion() }
                    }
                    world.after(1_000) { duringMotion() }
                }
                userPlays(move, complete = random.nextBoolean())
            }
            run(60_000)
            assertEquals(intended, page.userMoves, "seed $seed\n${journal.takeLast(40).joinToString("\n")}")
            puzzles += page.puzzles
            promotions += intended.mapNotNull { it.promotion }.joinToString("")
        }
        println("whole games: $moves moves, $faults faults, $puzzles puzzles, $early moves during a motion, promotions ${promotions.groupingBy { it }.eachCount()}, $standIns turns with a pawn for another piece")
        assertTrue(early > 50, "the user must be faster than the motors, got $early")
        assertTrue(puzzles > 20, "the next puzzle must come, got $puzzles")
        assertFalse(moves < 500, "the test must play enough moves, got $moves")
    }
}
