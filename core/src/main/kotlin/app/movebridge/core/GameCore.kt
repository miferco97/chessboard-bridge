package app.movebridge.core

enum class Mode(val label: String, val maySend: Boolean) {
    BOT("Bot game", true),
    PUZZLE("Puzzle", true),
    LESSON("Lesson", true),
    ANALYSIS("Analysis", true),
    PEOPLE("Game against a person", false),
    UNKNOWN("Page not supported", false),
}

/** What the chess.com page shows. [userIsWhite] is null when the page does not say it. */
data class Page(
    val mode: Mode,
    val fen: String?,
    val userIsWhite: Boolean? = null,
    val flipped: Boolean = false,
    val over: Boolean = false,
    val missing: List<String> = emptyList(),
)

enum class Phase { OFFLINE, NO_PAGE, NO_GAME, PAGE_CHANGED, NO_POSITION, PAUSED, MOVING, STUCK, SENDING, REFUSED, IN_SYNC, BAD_PLACE, USER_MOVING, WRONG, OVER }

data class Status(val phase: Phase, val text: String)

/**
 * Times in milliseconds. The motion times come from a real board.
 * [moveDelay] and [moveRestore] are user settings. Their defaults are those of the Chessnut Next app.
 */
data class Timing(
    val moveDelay: Long = 800,
    val moveRestore: Long = 2_000,
    val settleUnfinished: Long = 1_500,
    val settleMaybeCastling: Long = 2_500,
    val pageSettle: Long = 150,
    val pageLoad: Long = 3_000,
    val pageSilent: Long = 12_000,
    val playTimeout: Long = 2_500,
    /** The board needs up to this time to start a motion. */
    val motionStart: Long = 1_000,
    val motionConfirm: Long = 300,
    val motionAsk: Long = 300,
    /** A silent board is a moving board, but not for ever. The longest real motion took 10 s. */
    val motionLimit: Long = 15_000,
    val motionLimitPerSquare: Long = 700,
    val motionTries: Int = 3,
    /** How often the board is asked where its pieces stand, at rest and after something looked wrong. */
    val placesEvery: Long = 3_000,
    val placesAgain: Long = 1_000,
) {
    val takeBack get() = moveDelay + moveRestore
}

/**
 * Keeps the physical board and the chess.com page equal.
 *
 * Rules:
 * - The page is always right.
 * - A move of the user counts only when the board was equal to the page before it ([armed]).
 *   Pieces moved by the motors, or a piece that got stuck, can therefore never become a move.
 * - A move is sent when the page shows it, not when we asked for it.
 * - The board gives no "finished" message, so each motor command is checked and repeated.
 *   The board sends no position while it moves, so the first answers show that it has finished.
 * - The board may stand either way round. The view follows the pieces, unless the user wants [matchScreen].
 */
class GameCore(private val output: Output, timing: Timing = Timing()) {
    interface Output {
        fun moveBoard(target: Placement)
        /** A moving board does not answer. The answer comes to [onBoard]. */
        fun askPosition()
        /** The answer comes to [onPieces]. */
        fun askPieces()
        fun stopBoard()
        fun lights(squares: Map<Int, Light>)
        fun play(move: Move, attempt: Int)
        fun status(status: Status)
        fun journal(text: String)
    }

    var timing = timing
        set(value) {
            field = value
            candidates = page?.let(::findCandidates) ?: emptyMap()
        }

    private class Candidate(val move: Move, val settle: Long)
    /** [target] is the position as it stands on the board, because the page can turn during a motion. */
    private class Motion(val target: Placement, var sentAt: Long, val squares: Int) {
        /** False while the command still waits for the radio. Then [sentAt] is the time of the request. */
        var sent = false
        var askedAt = 0L
        /** First and last position report with the same pieces, after the start of the motion. */
        var stillFrom = 0L
        var stillTo = 0L
    }
    private class Pending(val move: Move, val deadline: Long, val attempt: Int)

    private var linkReady = false
    private var page: Page? = null
    private var pageSeenAt = 0L
    private var position: Position? = null
    private var candidates: Map<Placement, Candidate> = emptyMap()

    private var raw: Placement? = null
    private var board: Placement? = null
    private var boardSince = 0L
    /** With [matchScreen]: the user sits at the other side of the board. */
    var turnedByUser = false
        private set
    /** The motors turn the pieces around, so that the board always stands as on the screen. */
    var matchScreen = false
        private set
    private var turned = false
    private var checkView = false

    private var want: Placement? = null
    private var wantSince = 0L
    private var loadedAt = 0L
    private var lastMove: List<Int> = emptyList()

    private var armed: Placement? = null
    private var motion: Motion? = null
    private var attempts = 0
    private var driveAnyway = false
    private var piecesAskedAt = 0L
    /** Seen in the last answer. It counts only when a later answer repeats it: a hand may carry the piece. */
    private var suspect: PlaceProblem? = null
    private var suspectSince = 0L
    private var problem: PlaceProblem? = null
    private var pending: Pending? = null
    private var refused: Move? = null
    private var refusedAt = 0L
    private var paused = false

    private var shownStatus: Status? = null
    private var shownLights: Map<Int, Light>? = null

    fun onLink(ready: Boolean, now: Long) {
        if (ready == linkReady) return
        linkReady = ready
        raw = null
        board = null
        motion = null
        attempts = 0
        suspect = null
        problem = null
        shownLights = null
        checkView = true
        step(now)
    }

    fun onMotorsSent(now: Long) {
        motion?.let {
            it.sent = true
            it.sentAt = now
        }
    }

    fun onBoard(placement: Placement, now: Long) {
        motion?.takeIf { it.sent && now - it.sentAt >= timing.motionStart }?.let {
            if (it.stillFrom == 0L || placement != raw) it.stillFrom = now
            it.stillTo = now
        }
        if (placement != raw) {
            raw = placement
            updateBoard(now)
            output.journal("board shows ${board?.toFen()}")
        }
        step(now)
    }

    fun onPieces(pieces: List<PieceBattery>, now: Long) {
        val want = want ?: return
        // During a motion the board repeats the old places.
        if (motion != null) return
        val found = Places(pieces).problem(want, turned)
        if (found?.piece != suspect?.piece) {
            suspectSince = now
        } else if (now - suspectSince >= timing.placesAgain) {
            if (found?.piece != problem?.piece) output.journal("places: ${found?.text ?: "good again"}")
            if (found == null && problem != null) attempts = 0
            problem = found
        }
        suspect = found
        step(now)
    }

    fun onPage(next: Page, now: Long) {
        pageSeenAt = now
        val before = page
        if (next != before) {
            page = next
            output.journal("page: $next")
            val usable = next.mode != Mode.UNKNOWN && next.missing.isEmpty()
            if (position == null) loadedAt = now
            if (position == null || before?.flipped != next.flipped) checkView = true
            position = next.fen?.takeIf { usable }?.let(Position::fromFen)
            candidates = findCandidates(next)
            changeWant(position?.placement, now)
            updateTurn(now)
        }
        step(now)
    }

    fun onPageGone(now: Long) {
        page = null
        position = null
        candidates = emptyMap()
        changeWant(null, now)
        step(now)
    }

    fun tick(now: Long) = step(now)

    /** The user wants another attempt, or continues after [stop]. */
    fun retry(now: Long) {
        output.journal("user: retry")
        paused = false
        motion = null
        attempts = 0
        refused = null
        armed = null
        step(now)
    }

    fun stop(now: Long) {
        output.journal("user: stop")
        paused = true
        motion = null
        pending = null
        output.stopBoard()
        step(now)
    }

    fun turnBoard(now: Long) {
        turnedByUser = !turnedByUser
        checkView = false
        output.journal("user: turn the board, turnedByUser=$turnedByUser")
        updateTurn(now)
        step(now)
    }

    fun orient(matchScreen: Boolean, otherSide: Boolean, now: Long) {
        output.journal("match the screen orientation: $matchScreen, other side: $otherSide")
        this.matchScreen = matchScreen
        turnedByUser = otherSide
        checkView = true
        updateTurn(now)
        step(now)
    }

    private fun updateTurn(now: Long) {
        val next = (page?.flipped ?: false) != turnedByUser
        if (next == turned) return
        turned = next
        armed = null
        attempts = 0
        updateBoard(now)
    }

    private fun updateBoard(now: Long) {
        board = raw?.let(::view)
        boardSince = now
    }

    private fun view(placement: Placement) = if (turned) placement.rotated() else placement

    private fun changeWant(next: Placement?, now: Long) {
        val before = want
        if (next == before) return
        pending?.let { output.journal("page answered ${it.move}") }
        lastMove = if (before != null && next != null) before.diff(next).takeIf { it.size <= 4 }.orEmpty() else emptyList()
        want = next
        wantSince = now
        attempts = 0
        pending = null
        refused = null
    }

    private fun step(now: Long) {
        val page = page
        val want = want
        val board = board
        when {
            paused -> return show(Phase.PAUSED, "Stopped. Press Retry to continue.")
            page == null -> return show(Phase.NO_PAGE, "Open a game on chess.com.")
            now - pageSeenAt > timing.pageSilent -> return show(Phase.NO_PAGE, "The chess.com page does not answer. Reload it.")
            page.missing.isNotEmpty() ->
                return show(Phase.PAGE_CHANGED, "chess.com changed: ${page.missing.joinToString()} is missing. Nothing is sent.")
            page.mode == Mode.UNKNOWN -> return show(Phase.NO_GAME, "This page is not supported.")
            want == null -> return show(Phase.NO_GAME, "No board on this page yet.")
            !linkReady -> return show(Phase.OFFLINE, "The board is not connected.")
            board == null -> return show(Phase.NO_POSITION, "The board sends no position. Lift a piece and put it back.")
        }
        if (motionRunning(board, want, now)) return
        val again = suspect != null || problem != null || attempts > 0
        if (now - piecesAskedAt >= if (again) timing.placesAgain else timing.placesEvery) {
            piecesAskedAt = now
            output.askPieces()
        }
        if (checkView && !matchScreen && standsOtherWay(board, want, now)) {
            output.journal("the board stands the other way round: turning the view, not the pieces")
            turnedByUser = !turnedByUser
            updateTurn(now)
            return step(now)
        }
        if (board == want && !driveAnyway) return inSync(page, want, now)
        if (armed == want && !driveAnyway) return userMoves(page, board, want, now)
        drive(board, want, now)
    }

    /** Decided once for each connection, loaded page or turned screen. */
    private fun standsOtherWay(board: Placement, want: Placement, now: Long): Boolean {
        val here = board.diff(want).size
        val there = board.rotated().diff(want).size
        val loading = now - loadedAt < timing.pageLoad
        val other = there == 0 && here > 0 || !loading && there * 2 < here
        if (other || here == 0 || !loading) checkView = false
        return other
    }

    private fun motionRunning(board: Placement, want: Placement, now: Long): Boolean {
        val motion = motion ?: return false
        if (raw == motion.target) {
            output.journal("target reached in ${now - motion.sentAt} ms, try $attempts")
            this.motion = null
            return false
        }
        if (now - motion.askedAt >= timing.motionAsk) {
            motion.askedAt = now
            output.askPosition()
        }
        val finished = motion.stillFrom > 0 && motion.stillTo - motion.stillFrom >= timing.motionConfirm
        val limit = timing.motionLimit + timing.motionLimitPerSquare * motion.squares
        if (!finished && now - motion.sentAt < limit) {
            show(Phase.MOVING, "The board is moving.")
            return true
        }
        val verdict = if (boardSince > motion.sentAt) "stopped part way" else "nothing moved"
        output.journal("target NOT reached: $verdict after ${now - motion.sentAt} ms, try $attempts: ${describe(board, view(motion.target))}")
        // The motors may still start late for an old target. Confirm the new one, even if it looks right.
        if (motion.target != view(want)) driveAnyway = true
        this.motion = null
        return false
    }

    private fun inSync(page: Page, want: Placement, now: Long) {
        armed = want
        attempts = 0
        refused = null
        if (pending.let { it != null && now >= it.deadline }) pending = null
        light(lastMove.associateWith { Light.GREEN })
        val problem = problem
        when {
            page.over -> show(Phase.OVER, "Game over.")
            problem != null -> show(Phase.BAD_PLACE, problem.text)
            !page.mode.maySend -> show(Phase.IN_SYNC, "Following. Play your move on the screen.")
            candidates.isNotEmpty() -> show(Phase.IN_SYNC, "Your move.")
            else -> show(Phase.IN_SYNC, "Waiting for the other side.")
        }
    }

    private fun userMoves(page: Page, board: Placement, want: Placement, now: Long) {
        val pending = pending
        if (pending != null) {
            if (now < pending.deadline) return show(Phase.SENDING, "Sending ${pending.move}.")
            // The page still shows the old position, so the move was not played.
            this.pending = null
            if (candidates[board]?.move == pending.move) {
                if (pending.attempt < 2) return play(pending.move, pending.attempt + 1, now)
                output.journal("page did not accept ${pending.move}")
                refused = pending.move
                refusedAt = now
            }
        }
        if (page.over) return show(Phase.OVER, "Game over.")
        val still = now - boardSince
        val candidate = candidates[board]
        if (candidate != null && candidate.move != refused) {
            if (!page.mode.maySend) {
                light(want.diff(board).associateWith { Light.BLUE })
                return show(Phase.USER_MOVING, "Game against a person: play ${candidate.move} on the screen.")
            }
            if (still < candidate.settle) return show(Phase.USER_MOVING, "Reading your move.")
            return play(candidate.move, 1, now)
        }
        val missing = want.pieceCount - board.pieceCount
        if (missing < 0 && still < timing.takeBack && want.diff(board).all { want[it] == EMPTY }) {
            return show(Phase.USER_MOVING, "Put the captured piece into the strip beside the squares.")
        }
        if (missing > 0 && still < timing.takeBack) return show(Phase.USER_MOVING, "Reading your move.")
        light(want.diff(board).associateWith { Light.RED })
        if (missing > 0) {
            // Somebody may hold the piece, so the motors stay still.
            return show(Phase.WRONG, "Not a legal move yet: ${describe(board, want)}. Retry puts the pieces back.")
        }
        val problem = refused?.let { "chess.com did not accept $it" } ?: "This is not a legal move"
        if (now - maxOf(boardSince, wantSince, refusedAt) < timing.takeBack) {
            return show(if (refused != null) Phase.REFUSED else Phase.WRONG, "$problem. The board will take it back.")
        }
        output.journal("$problem: taking back ${describe(board, want)}")
        armed = null
        drive(board, want, now)
    }

    private fun play(move: Move, attempt: Int, now: Long) {
        output.journal("play $move, attempt $attempt")
        pending = Pending(move, now + timing.playTimeout, attempt)
        output.play(move, attempt)
        show(Phase.SENDING, "Sending $move.")
    }

    private fun drive(board: Placement, want: Placement, now: Long) {
        if (now - wantSince < timing.pageSettle) return show(Phase.MOVING, "The position changed.")
        // While chess.com loads a game, it first shows the start position.
        if (now - loadedAt < timing.pageLoad) return show(Phase.MOVING, "The page is loading.")
        val problem = problem
        if (attempts >= timing.motionTries || attempts > 0 && problem != null) {
            light(want.diff(board).associateWith { Light.RED })
            return show(Phase.STUCK, problem?.let { "The motors do not start. ${it.text}" } ?: "The board is stuck. Finish by hand: ${describe(board, want)}")
        }
        attempts++
        driveAnyway = false
        motion = Motion(view(want), now, board.diff(want).size)
        output.journal("move board, try $attempts: ${describe(board, want)}")
        output.moveBoard(view(want))
        light(emptyMap())
        show(Phase.MOVING, "The board is moving.")
    }

    /** All board positions that mean "the user made this move". */
    private fun findCandidates(page: Page): Map<Placement, Candidate> {
        val position = position ?: return emptyMap()
        val bothSides = page.mode == Mode.ANALYSIS || page.mode == Mode.LESSON
        val userIsWhite = page.userIsWhite ?: !page.flipped
        if (page.over || !bothSides && position.whiteToMove != userIsWhite) return emptyMap()
        val moves = position.legalMoves()
        val castlingRooks = moves.filter(position::isCastling).map(position::castlingRook).toSet()
        val found = HashMap<Placement, Candidate>()
        for (move in moves) {
            val maybeCastling = move.from to move.to in castlingRooks
            found[position.play(move).placement] =
                Candidate(move, if (maybeCastling) maxOf(timing.settleMaybeCastling, timing.moveDelay) else timing.moveDelay)
        }
        // Unfinished by hand, but clear. The motors complete it after the page accepts the move.
        for (move in moves) {
            val after = position.play(move).placement.cells.toCharArray()
            when {
                position.isCastling(move) -> {
                    val (rookFrom, rookTo) = position.castlingRook(move)
                    after[rookFrom] = after[rookTo]
                    after[rookTo] = EMPTY
                }
                position.isEnPassant(move) -> {
                    val captured = position.capturedByEnPassant(move)
                    after[captured] = position.placement[captured]
                }
                move.promotion == 'q' -> after[move.to] = position.placement[move.from]
                else -> continue
            }
            found.putIfAbsent(Placement(String(after)), Candidate(move, maxOf(timing.settleUnfinished, timing.moveDelay)))
        }
        return found
    }

    private fun light(squares: Map<Int, Light>) {
        val onBoard = if (turned) squares.mapKeys { 63 - it.key } else squares
        if (onBoard == shownLights) return
        shownLights = onBoard
        output.lights(onBoard)
    }

    private fun show(phase: Phase, text: String) {
        val status = Status(phase, text)
        if (status == shownStatus) return
        if (phase != shownStatus?.phase) output.journal("$phase: $text")
        shownStatus = status
        output.status(status)
    }

    private fun describe(board: Placement, want: Placement): String {
        val squares = board.diff(want)
        val list = squares.take(6).joinToString { "${squareName(it)} ${want[it].let { p -> if (p == EMPTY) "empty" else pieceName(p) }}" }
        return if (squares.size > 6) "$list and ${squares.size - 6} more" else list
    }
}
