package app.chessboardbridge.core

import kotlin.math.abs

enum class Mode(val maySend: Boolean) {
    BOT(true),
    PUZZLE(true),
    LESSON(true),
    ANALYSIS(true),
    /** A game against a person: with [GameCore.playPeople] off the app only follows it. */
    PEOPLE(false),
    UNKNOWN(false),
}

private const val START_PIECES = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
/** Hands off: the board moves pieces that nobody expects. */
private val ALARM = redOn((0..63).toList())

private fun redOn(squares: List<Int>) = squares.associateWith { Light.RED }

/** What the chess.com page shows. [userIsWhite] is null when the page does not say it. */
data class Page(
    val mode: Mode,
    val fen: String?,
    val userIsWhite: Boolean? = null,
    val flipped: Boolean = false,
    val over: Boolean = false,
    val missing: List<String> = emptyList(),
    /** The user found the solution of the puzzle, and the page offers the next one. */
    val solved: Boolean = false,
)

enum class Phase { OFFLINE, NO_PAGE, NO_GAME, PAGE_CHANGED, ASKING, NO_POSITION, PAUSED, MOVING, STUCK, SENDING, REFUSED, IN_SYNC, USER_MOVING, WRONG, OVER }

/**
 * [headline] names a problem in a few words, and [text] then says what to do. Without a problem it is null.
 * [boardRepairs]: the board solves the problem itself, so the user only needs to know.
 * [hint]: the part of [text] about a piece that can stop the motors later.
 */
data class Status(
    val phase: Phase,
    val text: Text,
    val yourTurn: Boolean = false,
    val headline: Text? = null,
    val boardRepairs: Boolean = false,
    val hint: Text? = null,
) {
    val full get() = headline?.let { Text("$it. $text", "${it.es}. ${text.es}") } ?: text
}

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
    /** A new puzzle first shows the position before the last move of the opponent, for about 500 ms. */
    val newPosition: Long = 700,
    /** Time to look at a solved puzzle. */
    val nextPuzzle: Long = 2_000,
    val pageLoad: Long = 3_000,
    /** The start position without a colour for the user is a page that still loads, or a game that has not started. */
    val gameStart: Long = 10_000,
    val pageSilent: Long = 12_000,
    val playTimeout: Long = 2_500,
    /** The board needs up to this time to start a motion. */
    val motionStart: Long = 1_000,
    val motionConfirm: Long = 300,
    val motionAsk: Long = 300,
    val boardAsk: Long = 1_000,
    /** A silent board is a moving board, but not for ever. The longest real motion took 10 s. */
    val motionLimit: Long = 15_000,
    val motionLimitPerSquare: Long = 700,
    val motionTries: Int = 3,
    /** How often the board is asked where its pieces stand, at rest and after something looked wrong. */
    val placesEvery: Long = 3_000,
    val placesAgain: Long = 1_000,
    /** The board answers in 0.3 s. */
    val placesAnswer: Long = 1_000,
    /** A player can think with a piece in the hand, also with a captured one. After this time the app says that a piece is missing. */
    val pieceMissing: Long = 10_000,
    /** Time to read that a captured piece belongs off the squares, before the motors do it. */
    val putAside: Long = 4_000,
    /** Lights that blink are on for this time, and then as long off. */
    val blink: Long = 600,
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
 * - The motors do not start while a person moves the pieces, and stop when a person moves one.
 *   A clear move of the user is sent then, and the motors finish the reply of the opponent after it.
 * - The board refuses a legal move while other pieces stand too close together. Then one piece takes a [detour].
 * - The set has no third rook. A promoted pawn then stays and stands for the piece, see [Shown].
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
        /** All other squares are dark. [repeats]: the same lights again and again, because they blink. */
        fun lights(squares: Map<Int, Light>, repeats: Boolean)
        fun play(move: Move, attempt: Int)
        fun nextPuzzle()
        fun status(status: Status)
        fun sight(sight: Sight)
        fun journal(text: String)
    }

    var timing = timing
        set(value) {
            field = value
            candidates = page?.let(::findCandidates) ?: emptyMap()
        }

    /** [choose]: the pawn stands on the last rank, and the user has not put the new piece there yet. */
    private class Candidate(val move: Move, val settle: Long, val choose: Boolean = false)
    /**
     * [start], [target] and [goal] are positions as they stand on the board, because the page can turn during a motion.
     * [goal]: the position after all steps. Only a detour has another [target].
     * [frees]: a detour, or the way back from it.
     */
    private class Motion(val start: Placement, val target: Placement, val goal: Placement, val frees: Boolean, var sentAt: Long) {
        val squares = start.diff(target).size
        val isDetour = target != goal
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
    private var shown: Shown? = null
    /** The last position that board and page had both. After the page has loaded again, the same pawns stand for other pieces. */
    private var stood: Shown? = null
    private var candidates: Map<Placement, Candidate> = emptyMap()

    private var raw: Placement? = null
    private var board: Placement? = null
    private var boardSince = 0L
    private var boardAskedAt = 0L
    private var forgottenAt = 0L
    private var motorsAt = Long.MIN_VALUE / 2
    /** With [matchScreen]: the user sits at the other side of the board. */
    var turnedByUser = false
        private set
    /** Send the moves of the user in games against people too. On until the user switches it off. */
    var playPeople = true
    /** Open the next puzzle after a solved one. */
    var nextPuzzle = false
    /** Say in the line at the top when a piece stands on the edge or has left the board. A blocked board always gives its reason. */
    var placeHints = true
    /** When the board refuses a legal move, let a piece take a [detour]. Without it the user gets the reason at once. */
    var unblock = true
    /** Red lights on the board: something is wrong, or nobody should touch the pieces. The other colours do not depend on it. */
    var alertLights = true
    private var solvedAt = 0L
    private var nextAsked = false
    /** The motors turn the pieces around, so that the board always stands as on the screen. */
    var matchScreen = false
        private set
    private var turned = false
    private var checkView = false

    private var want: Placement? = null
    private var wantBefore: Placement? = null
    private var wantSince = 0L
    private var wantSettle = 0L
    private var loadedAt = 0L
    private var lastMove: List<Int> = emptyList()

    /** The position that was equal to the page, as it stands on the board, because the page can turn while it loads. */
    private var armed: Placement? = null
    /** The position after the last move that was sent. */
    private var played: Placement? = null
    /** The user wants the motors to put the pieces back at once, except for a move that the page can take. */
    private var asked = false
    private var motion: Motion? = null
    /** The last motion that did not reach its target, as far as the app has seen. */
    private var ended: Motion? = null
    private var attempts = 0
    /** The last motion did not start at all. */
    private var blocked = false
    /** One detour is enough for each problem. */
    private var detourTried = false
    private var driveAnyway = false
    private var piecesAskedAt = 0L
    /** Seen in the last answer. It counts only when a later answer repeats it: a hand may carry the piece. */
    private var suspect: PlaceProblem? = null
    private var suspectSince = 0L
    /** The numbers of the pieces that were on the board, because a spare queen can stay in its box. */
    private val seen = HashSet<Int>()
    /** The numbers of the pieces that have left the board, and when. */
    private val awaySince = HashMap<Int, Long>()

    /** The motors refused, and the board was asked for the reason. Until then no new try starts. */
    private var reasonUntil = 0L
    private var problem: PlaceProblem? = null
    private var pending: Pending? = null
    private var refused: Move? = null
    private var refusedAt = 0L
    private var paused = false

    private var shownStatus: Status? = null
    private var shownLights: Map<Int, Light>? = null
    private var lights: Map<Int, Light> = emptyMap()
    /** These squares blink red, over the [lights]. */
    private var blinking: List<Int> = emptyList()
    private var blinksSince = 0L

    fun onLink(ready: Boolean, now: Long) {
        if (ready == linkReady) return
        linkReady = ready
        forgetBoard(now)
        // After a real failure a person finishes by hand. A new connection must not start the motors again.
        if (!ready) attempts = if (shownStatus?.phase == Phase.STUCK) timing.motionTries else 0
        seen.clear()
        awaySince.clear()
        suspect = null
        problem = null
        light(emptyMap())
        shownLights = null
        checkView = true
        step(now)
    }

    fun onMotorsSent(now: Long) {
        motorsAt = now
        motion?.let {
            it.sent = true
            it.sentAt = now
        }
    }

    fun onBoard(placement: Placement, now: Long) {
        // The connection was lost during a motor command, or the user stopped it: the motors can still start.
        if (raw == null && now - motorsAt < timing.motionStart) return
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
        for ((index, piece) in pieces.withIndex()) {
            if (piece.onBoard) {
                seen += index
                awaySince -= index
            } else if (index in seen) awaySince.putIfAbsent(index, now)
        }
        val away = awaySince.filterValues { now - it >= timing.pieceMissing }.keys.minOrNull()
        val places = Places(pieces)
        val found = if (attempts == 0) places.warning(turned, away)
        else places.reason(want, turned, blocked, named = problem?.pieces.orEmpty())
        // A refusal and a bad place together are sure. Else the same answer must come twice, while no hand carries a piece.
        val sure = found != null && now < reasonUntil
        reasonUntil = 0
        val carried = attempts > 0 && awaySince.values.any { now - it < timing.pieceMissing }
        if (found?.key != suspect?.key || carried) suspectSince = now
        if (sure || found?.key == suspect?.key && now - suspectSince >= timing.placesAgain) {
            if (found?.key != problem?.key) {
                output.journal("places: ${found?.text ?: "good again"}")
                // The user has moved a piece away. Only the board knows whether that is enough.
                if (!sure && reason != null) attempts = 0
            }
            problem = found
        }
        suspect = found
        step(now)
    }

    /** The [problem], if it explains why the motors do not work. */
    private val reason get() = problem?.takeIf { it.trouble != Trouble.AWAY }

    fun onPage(next: Page, now: Long) {
        pageSeenAt = now
        val before = page
        if (next != before) {
            page = next
            output.journal("page: $next")
            val usable = next.mode != Mode.UNKNOWN && next.missing.isEmpty()
            if (next.solved && before?.solved != true) {
                solvedAt = now
                nextAsked = false
            }
            if (shown == null) loadedAt = now
            if (shown == null || before?.flipped != next.flipped) checkView = true
            val previous = shown
            val position = next.fen?.takeIf { usable }?.let(Position::fromFen)
            val oneMove = position?.let { previous?.follow(it) }
            shown = position?.let { oneMove ?: stood?.follow(it) ?: Shown.of(it, raw) }
            if (shown?.placement != want) wantSettle = if (oneMove != null) timing.pageSettle else timing.newPosition
            if (shown?.standIns.orEmpty() != previous?.standIns.orEmpty()) output.journal("pawns for other pieces: ${shown?.let(::standIns) ?: "none"}")
            candidates = findCandidates(next)
            changeWant(shown?.placement, now)
            updateTurn(now)
        }
        step(now)
    }

    fun onPageGone(now: Long) {
        page = null
        shown = null
        candidates = emptyMap()
        changeWant(null, now)
        step(now)
    }

    fun tick(now: Long) = step(now)

    /** The user wants another attempt, or continues after [stop]. */
    fun retry(now: Long) {
        output.journal("user: retry")
        // In all other phases, as after a stop or without a connection, it means "go on", and a hand can be at work.
        asked = shownStatus?.phase in setOf(Phase.WRONG, Phase.REFUSED, Phase.STUCK)
        paused = false
        attempts = 0
        refused = null
        forgetBoard(now)
        step(now)
    }

    fun stop(now: Long) {
        output.journal("user: stop")
        paused = true
        pending = null
        forgetBoard(now)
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
        attempts = 0
        updateBoard(now)
    }

    /** The pieces can stand elsewhere now, or still move. The next report tells. */
    private fun forgetBoard(now: Long) {
        forgottenAt = now
        ended = motion ?: ended
        raw = null
        board = null
        motion = null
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
        wantBefore = before
        wantSince = now
        attempts = 0
        pending = null
        refused = null
        if (next == null) {
            suspect = null
            problem = null
        }
    }

    private fun step(now: Long) {
        // A moving board does not answer, so the answer also means that it stands still.
        if (linkReady && raw == null && now - boardAskedAt >= timing.boardAsk) {
            boardAskedAt = now
            output.askPosition()
        }
        decide(now)
        sendLights(now)
        output.sight(Sight(board, want, turned, fromBlack = page?.flipped ?: false, if (linkReady) lights + redOn(blinking) else emptyMap(), problem))
    }

    private fun decide(now: Long) {
        val page = page
        val want = want
        val board = board
        when {
            paused -> return show(Phase.PAUSED, Text("Stopped", "Parado"))
            page == null -> return show(Phase.NO_PAGE, Text("Open a game on chess.com.", "Abre una partida en chess.com."))
            now - pageSeenAt > timing.pageSilent -> return show(
                Phase.NO_PAGE,
                Text("Reload the page to go on.", "Recarga la página para seguir."),
                headline = Text("chess.com does not answer", "chess.com no responde"),
            )
            page.missing.isNotEmpty() ->
                return show(
                    Phase.PAGE_CHANGED,
                    Text(
                        "The board cannot follow the game until this app is updated. You can play on the screen.",
                        "El tablero no puede seguir la partida hasta que se actualice esta aplicación. Puedes jugar en la pantalla.",
                    ),
                    headline = Text("chess.com has changed", "chess.com ha cambiado"),
                )
            page.mode == Mode.UNKNOWN -> return show(Phase.NO_GAME, Text("The board does not work with this page.", "El tablero no funciona con esta página."))
            want == null -> return show(Phase.NO_GAME, Text("Waiting for a game on this page.", "Esperando una partida en esta página."))
            !linkReady -> return show(Phase.OFFLINE, Text("The board is not connected", "El tablero no está conectado"))
            board == null && now - forgottenAt < timing.motionLimit ->
                return show(Phase.ASKING, Text("Waiting for the board", "Esperando al tablero"))
            board == null -> return show(
                Phase.NO_POSITION,
                Text("Lift a piece and put it back.", "Levanta una pieza y vuelve a ponerla."),
                headline = Text("The board does not answer", "El tablero no responde"),
            )
        }
        if (motionRunning(board, want, now)) return
        if (nextPuzzle && page.solved && !nextAsked && now - solvedAt >= timing.nextPuzzle) {
            nextAsked = true
            output.journal("next puzzle")
            output.nextPuzzle()
        }
        val ended = ended
        if (board != want && ended != null && armed != view(want)) {
            if (userWasFaster(board, want, ended)) {
                this.ended = null
                armed = view(want)
                attempts = 0
            } else if (finished(board, want, ended) in candidates) {
                output.journal("the motors stopped, because the user moves: ${describe(want, finished(board, want, ended)!!)}")
                armed = view(want)
                attempts = 0
            }
        }
        val again = suspect != null || problem != null || attempts > 0
        if (now - piecesAskedAt >= if (again) timing.placesAgain else timing.placesEvery) {
            piecesAskedAt = now
            output.askPieces()
        }
        if (checkView && !matchScreen && standsOtherWay(board, want, now)) {
            output.journal("the board stands the other way round: turning the view, not the pieces")
            turnedByUser = !turnedByUser
            updateTurn(now)
            return decide(now)
        }
        if (board == want && !driveAnyway) return inSync(page, want, now)
        if (armed == view(want) && !driveAnyway && (!asked || board in candidates)) return userMoves(page, board, want, now)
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
        // Such a command must first leave the radio. And with nothing to change, only a later report shows that the motors rest.
        // Else they would still work while the user already moves.
        if (raw == motion.target && motion.sent && (motion.squares > 0 || motion.stillFrom > 0)) {
            output.journal("target reached in ${now - motion.sentAt} ms, try $attempts")
            this.motion = null
            if (motion.isDetour) {
                // The board has made space, so the old reason is gone. The user can already have a piece in the hand.
                ended = motion
                blocked = false
                suspect = null
                problem = null
            }
            return false
        }
        if (now - motion.askedAt >= timing.motionAsk) {
            motion.askedAt = now
            output.askPosition()
        }
        val finished = motion.stillFrom > 0 && motion.stillTo - motion.stillFrom >= timing.motionConfirm
        val limit = timing.motionLimit + timing.motionLimitPerSquare * motion.squares
        if (!finished && now - motion.sentAt < limit) {
            showMotion(motion)
            return true
        }
        val refused = boardSince <= motion.sentAt
        blocked = refused
        if (refused) {
            reasonUntil = now + timing.placesAnswer
            piecesAskedAt = now
            output.askPieces()
        }
        val verdict = if (refused) "nothing moved" else "stopped part way"
        output.journal("target NOT reached: $verdict after ${now - motion.sentAt} ms, try $attempts: ${describe(board, view(motion.target))}")
        // The motors may still start late for an old target. Confirm the new one, even if it looks right.
        if (motion.goal != view(want)) driveAnyway = true
        ended = motion
        this.motion = null
        return false
    }

    /**
     * The motors have finished, but a piece is already in the hand or on its new square.
     * It must come from a square that the motors did not have to change. Else they can have left it like this,
     * for example a captured piece on the last rank, which looks like a promotion while the pawn still stands beside it.
     */
    private fun userWasFaster(board: Placement, want: Placement, ended: Motion): Boolean {
        if (ended.target != view(want)) return false
        val byMotors = view(ended.start).diff(want)
        val wrong = want.diff(board)
        val move = candidates[board]?.move
        val byHand = if (move != null) move.from !in byMotors && wrong.any { it !in byMotors } else wrong.size <= 2 && wrong.all { board[it] == EMPTY && it !in byMotors }
        if (byHand) output.journal("target reached, and the user already moves: ${describe(want, board)}")
        return byHand
    }

    /**
     * The motors stop when a hand moves a piece. This is [board] as if they had finished the reply of the opponent.
     * Only for a single move: in a whole setup it is not clear what the motors have done and what the hand.
     */
    private fun finished(board: Placement, want: Placement, ended: Motion): Placement? {
        val byMotors = view(ended.start).diff(want)
        if (ended.goal != view(want) || byMotors.size > 4) return null
        val cells = board.cells.toCharArray()
        for (square in byMotors + view(ended.start).diff(view(ended.target))) cells[square] = want[square]
        return Placement(String(cells))
    }

    private fun inSync(page: Page, want: Placement, now: Long) {
        armed = view(want)
        stood = shown
        ended = null
        attempts = 0
        asked = false
        refused = null
        if (pending.let { it != null && now >= it.deadline }) pending = null
        light(lastMove.associateWith { Light.GREEN })
        when {
            page.solved -> show(Phase.OVER, Text("Puzzle solved", "Problema resuelto"))
            page.over -> show(Phase.OVER, Text("Game over", "Partida terminada"))
            page.mode == Mode.PEOPLE && page.userIsWhite == null -> ready(Text("Waiting for your game to start", "Esperando a que empiece tu partida"))
            candidates.isEmpty() -> ready(Text("Waiting for the opponent", "Esperando al rival"))
            page.maySend -> ready(Text("Your move", "Te toca"), yourTurn = true)
            else -> ready(Text("Your move. Play it on the screen.", "Te toca. Juega en la pantalla."), yourTurn = true)
        }
    }

    /** The line has space for one more sentence: a hint about a bad place, else which pawn is a rook now. */
    private fun ready(text: Text, yourTurn: Boolean = false) {
        val hint = problem?.hint?.takeIf { placeHints }
        if (hint != null) light(lights, near(problem))
        val more = hint ?: shown?.let(::standIns)
        show(Phase.IN_SYNC, more?.let { Text("${text.en.trimEnd('.')}. ${it.en}", "${text.es.trimEnd('.')}. ${it.es}") } ?: text, yourTurn, hint = hint)
    }

    private fun standIns(shown: Shown) = shown.standIns.takeIf { it.isNotEmpty() }?.sorted()?.map { standsFor(it, shown.position.placement[it]) }
        ?.let { all -> Text(all.joinToString(" ") { it.en }, all.joinToString(" ") { it.es }) }

    private fun userMoves(page: Page, board: Placement, want: Placement, now: Long) {
        val candidate = candidates[board] ?: ended?.let { candidates[finished(board, want, it)] }
        val pending = pending
        if (pending != null) {
            if (now < pending.deadline) return show(Phase.SENDING, Text("Sending your move", "Enviando tu jugada"))
            // The page still shows the old position, so the move was not played.
            this.pending = null
            if (candidate?.move == pending.move && !candidate.choose) {
                if (pending.attempt < 2 && page.maySend && !page.over) return play(pending.move, pending.attempt + 1, now)
                output.journal("page did not accept ${pending.move}")
                refused = pending.move
                refusedAt = now
            }
        }
        if (page.over) return show(Phase.OVER, Text("Game over", "Partida terminada"))
        val still = now - boardSince
        if (candidate != null && candidate.choose) {
            light(want.diff(board).associateWith { Light.BLUE })
            if (!page.maySend) return show(Phase.USER_MOVING, playOnScreen(candidate.move.copy(promotion = null)))
            val square = squareName(candidate.move.to)
            if (still < timing.takeBack) return show(Phase.USER_MOVING, Text("Put the piece you want on $square", "Pon en $square la pieza que quieras"))
            return show(
                Phase.USER_MOVING,
                choosePiece(square, shown?.choices(candidate.move).orEmpty()),
                headline = Text("Choose the new piece", "Elige la pieza nueva"),
            )
        }
        if (candidate != null && candidate.move != refused) {
            if (!page.maySend) {
                light(want.diff(board).associateWith { Light.BLUE })
                return show(Phase.USER_MOVING, playOnScreen(candidate.move))
            }
            if (still < candidate.settle) return show(Phase.USER_MOVING, Text("Reading your move", "Leyendo tu jugada"))
            return play(candidate.move, 1, now)
        }
        val missing = want.pieceCount - board.pieceCount
        if (missing < 0 && still < maxOf(timing.takeBack, timing.putAside) && want.diff(board).all { want[it] == EMPTY }) {
            return show(Phase.USER_MOVING, Text("Captured piece: off the squares.", "Pieza capturada: fuera de las casillas."))
        }
        // After a capture the captured piece is off the squares, and another one stands in its place. So nobody holds a piece, also when it is not allowed.
        val held = missing - want.diff(board).count { want[it] != EMPTY && board[it] != EMPTY }
        if (held > 0 && candidate == null && still < timing.pieceMissing) {
            val text = if (still < timing.takeBack) Text("Reading your move", "Leyendo tu jugada") else Text("Finish your move", "Termina tu jugada")
            return show(Phase.USER_MOVING, text)
        }
        light(want.diff(board).associateWith { Light.RED })
        if (held > 0 && candidate == null) {
            // Somebody may hold the piece, so the motors stay still.
            return show(
                Phase.WRONG,
                describe(want, want.diff(board).filter { board[it] == EMPTY && want[it] != EMPTY }).let {
                    Text(
                        "${it.en.replaceFirstChar(Char::uppercase)}. Finish your move, or press Retry and the board puts the pieces back.",
                        "${it.es.replaceFirstChar(Char::uppercase)}. Termina tu jugada o pulsa Reintentar, y el tablero devuelve las piezas.",
                    )
                },
                headline = Text("A piece is missing", "Falta una pieza"),
            )
        }
        if (now - maxOf(boardSince, wantSince, refusedAt) < timing.takeBack) {
            val back = if (missing > 0) Text("The board puts the pieces back. Try again.", "El tablero devuelve las piezas. Prueba otra vez.")
            else Text("The board puts the piece back. Try again.", "El tablero devuelve la pieza. Prueba otra vez.")
            val check = refused == null && candidates.isNotEmpty() && shown?.position?.inCheck == true
            return show(
                if (refused != null) Phase.REFUSED else Phase.WRONG,
                if (check) Text("You are in check. ${back.en}", "Estás en jaque. ${back.es}") else back,
                headline = Text("Move not allowed", "Jugada no permitida").takeIf { refused == null } ?: Text("Move not accepted", "Jugada no aceptada"),
                boardRepairs = true,
            )
        }
        output.journal("${refused?.let { "chess.com did not accept $it" } ?: "move not allowed"}: taking back ${describe(board, want)}")
        drive(board, want, now)
    }

    private fun play(move: Move, attempt: Int, now: Long) {
        output.journal("play $move, attempt $attempt")
        played = shown?.play(move)?.placement
        pending = Pending(move, now + timing.playTimeout, attempt)
        output.play(move, attempt)
        show(Phase.SENDING, Text("Sending your move", "Enviando tu jugada"))
    }

    private fun drive(board: Placement, want: Placement, now: Long) {
        if (now - wantSince < wantSettle) return show(Phase.MOVING, Text("The position changed", "La posición ha cambiado"))
        // While chess.com loads a game, it first shows the start position.
        if (now - loadedAt < timing.pageLoad) return show(Phase.MOVING, Text("The page is loading", "Cargando la página"))
        val noGameYet = page?.userIsWhite == null && page?.mode in setOf(Mode.BOT, Mode.PEOPLE) && want.toFen() == START_PIECES
        if (noGameYet && now - wantSince < timing.gameStart) {
            return show(Phase.MOVING, Text("Waiting for the game to start", "Esperando a que empiece la partida"))
        }
        // A piece in the hand, or a rook or a queen that still follows.
        val handAtWork = if (attempts > 0) board.pieceCount < want.pieceCount else board != wantBefore && board != played && raw != armed
        if (handAtWork && !asked && now - boardSince < timing.takeBack) {
            return show(Phase.USER_MOVING, Text("Waiting until nobody touches the pieces", "Esperando a que nadie toque las piezas"))
        }
        if (now < reasonUntil) return show(Phase.MOVING, Text("The board is moving", "Moviendo las piezas"))
        if (attempts == 0) detourTried = false
        if (unblock && blocked && attempts in 1 until timing.motionTries && !detourTried && problem?.trouble != Trouble.MISSING) {
            detourTried = true
            detour(board, want)?.let {
                output.journal("detour: ${describe(board, it)}")
                return start(board, it, want, now)
            }
        }
        val reason = reason
        if (attempts >= timing.motionTries || attempts > 0 && reason != null) {
            // The squares beside the piece that the user must move, else those of the move.
            val near = near(reason)
            if (near.isEmpty()) light(want.diff(board).associateWith { Light.RED }) else light(emptyMap(), near)
            return show(
                Phase.STUCK,
                reason?.explain(alertLights)
                    ?: describe(board, want).let { Text("Finish by hand: $it.", "Termina a mano: ${it.es}.") },
                headline = Text("The board is stuck", "El tablero está atascado"),
            )
        }
        attempts++
        output.journal("move board, try $attempts: ${describe(board, want)}")
        start(board, want, want, now)
    }

    private fun start(board: Placement, target: Placement, want: Placement, now: Long) {
        driveAnyway = false
        // From here on the motors change the board, so a new position is no move of the user.
        armed = null
        val next = Motion(view(board), view(target), view(want), frees = target != want || ended?.frees == true && !blocked, now)
        ended = null
        motion = next
        output.moveBoard(view(target))
        light(if (next.frees) ALARM else emptyMap())
        showMotion(next)
    }

    private fun showMotion(motion: Motion) =
        if (!motion.frees) show(Phase.MOVING, Text("The board is moving", "Moviendo las piezas"))
        else show(
            Phase.MOVING,
            if (alertLights) Text("It moves some pieces to make space. Do not touch them until the red lights go out.", "Está recolocando algunas piezas. No las toques hasta que se apaguen las luces rojas.")
            else Text("It moves some pieces to make space. Do not touch them until it has finished.", "Está recolocando algunas piezas. No las toques hasta que termine."),
            headline = Text("The board is freeing itself", "El tablero se está desatascando"),
            boardRepairs = true,
        )

    /**
     * For a legal move the board moves only the pieces of this move, and refuses while others stand too close together.
     * For any other change it first makes space, also in the strips. So the piece goes over a square that no piece reaches from there.
     * Only a piece of the side that has just moved: else the position could look like a move of the user.
     */
    private fun detour(board: Placement, want: Placement): Placement? {
        val whiteToMove = shown?.position?.whiteToMove ?: return null
        val changed = board.diff(want)
        // More than one move: then the board has already tried to make space.
        if (changed.size > 4) return null
        // The king first, because of castling.
        val from = changed.filter { board[it] != EMPTY && board[it].isUpperCase() != whiteToMove }.maxByOrNull { board[it].lowercaseChar() == 'k' } ?: return null
        val to = changed.firstOrNull { want[it] == board[from] } ?: return null
        val over = board.cells.indices
            .filter { board[it] == EMPTY && want[it] == EMPTY && it / 8 in 1..6 && !reachable(from, it) }
            .minByOrNull { Spot.of(it).distance(Spot.of(to)) } ?: return null
        val cells = board.cells.toCharArray()
        cells[over] = cells[from]
        cells[from] = EMPTY
        return Placement(String(cells))
    }

    /** By any piece: along a line, along a diagonal, or like a knight. */
    private fun reachable(from: Int, to: Int): Boolean {
        val columns = abs(from % 8 - to % 8)
        val rows = abs(from / 8 - to / 8)
        return columns == 0 || rows == 0 || columns == rows || columns * rows == 2
    }

    private val Page.maySend get() = mode.maySend || mode == Mode.PEOPLE && playPeople

    /** All board positions that mean "the user made this move". */
    private fun findCandidates(page: Page): Map<Placement, Candidate> {
        val shown = shown ?: return emptyMap()
        val position = shown.position
        // Without a colour it is a game of other people, or none yet.
        if (page.mode == Mode.PEOPLE && page.userIsWhite == null) return emptyMap()
        val bothSides = page.mode == Mode.ANALYSIS || page.mode == Mode.LESSON
        val userIsWhite = page.userIsWhite ?: !page.flipped
        if (page.over || !bothSides && position.whiteToMove != userIsWhite) return emptyMap()
        val moves = position.legalMoves()
        val results = moves.map(shown::play)
        val castlingRooks = moves.filter(position::isCastling).map(position::castlingRook).toSet()
        val found = HashMap<Placement, Candidate>()
        for ((move, result) in moves.zip(results)) {
            // The pawn stays on the last rank, so only the screen can tell the new piece.
            if (move.promotion != null && move.to in result.standIns) continue
            val maybeCastling = move.from to move.to in castlingRooks
            found[result.placement] =
                Candidate(move, if (maybeCastling) maxOf(timing.settleMaybeCastling, timing.moveDelay) else timing.moveDelay)
        }
        // Unfinished by hand, but clear. The motors complete it after the page accepts the move.
        for ((move, result) in moves.zip(results)) {
            val after = result.placement.cells.toCharArray()
            when {
                position.isCastling(move) -> {
                    val (rookFrom, rookTo) = position.castlingRook(move)
                    after[rookFrom] = after[rookTo]
                    after[rookTo] = EMPTY
                }
                position.isEnPassant(move) -> {
                    val captured = position.capturedByEnPassant(move)
                    after[captured] = shown.placement[captured]
                }
                // The new piece is there, and the pawn too.
                move.promotion != null -> after[move.from] = shown.placement[move.from]
                else -> continue
            }
            if (move.to !in result.standIns) found.putIfAbsent(Placement(String(after)), Candidate(move, maxOf(timing.settleUnfinished, timing.moveDelay)))
            if (move.promotion != null) {
                after[move.from] = EMPTY
                after[move.to] = shown.placement[move.from]
                found.putIfAbsent(Placement(String(after)), Candidate(move, 0, choose = true))
            }
        }
        return found
    }

    private fun light(squares: Map<Int, Light>, blinking: List<Int> = emptyList()) {
        lights = squares
        this.blinking = blinking
    }

    private fun near(problem: PlaceProblem?) = problem?.near.orEmpty().map { if (turned) 63 - it else it }

    private fun sendLights(now: Long) {
        // Red means "look here" or "do not touch", so it must not stay when nothing of this is on the screen any more.
        if ((Light.RED in lights.values || blinking.isNotEmpty()) && shownStatus?.phase in setOf(Phase.PAUSED, Phase.NO_PAGE, Phase.NO_GAME, Phase.PAGE_CHANGED)) light(emptyMap())
        if (blinking.isEmpty()) blinksSince = now
        val time = (now - blinksSince) / timing.blink
        val on = (if (time % 2 == 0L) lights + redOn(blinking) else lights).filterValues { alertLights || it != Light.RED }
        val onBoard = if (turned) on.mapKeys { 63 - it.key } else on
        if (!linkReady || onBoard == shownLights) return
        shownLights = onBoard
        output.lights(onBoard, repeats = time > 0)
    }

    private fun show(phase: Phase, text: Text, yourTurn: Boolean = false, headline: Text? = null, boardRepairs: Boolean = false, hint: Text? = null) {
        val status = Status(phase, text, yourTurn, headline, boardRepairs, hint)
        if (status == shownStatus) return
        if (phase != shownStatus?.phase) output.journal("$phase: ${status.full}")
        shownStatus = status
        output.status(status)
    }

    private fun describe(board: Placement, want: Placement) = describe(want, board.diff(want))

    /** What belongs on these [squares]. */
    private fun describe(want: Placement, squares: List<Int>): Text {
        val more = squares.size - 6
        val list = squares.take(6).map { squareName(it) to if (want[it] == EMPTY) null else pieceName(want[it]) }
        return Text(
            list.joinToString { (square, piece) -> if (piece == null) "$square empty" else "$piece on $square" } + if (more > 0) " and $more more" else "",
            list.joinToString { (square, piece) -> if (piece == null) "$square vacía" else "${piece.es} en $square" } + if (more > 0) " y $more más" else "",
        )
    }
}
