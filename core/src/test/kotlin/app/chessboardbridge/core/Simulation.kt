package app.chessboardbridge.core

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/** Virtual time. Nothing here waits for real. */
class World {
    private class Event(val at: Long, val order: Int, val action: () -> Unit)

    private val events = PriorityQueue<Event>(compareBy({ it.at }, { it.order }))
    private var order = 0
    var now = 1_000L
        private set

    fun after(delay: Long, action: () -> Unit) { events.add(Event(now + delay, order++, action)) }

    fun run(duration: Long, eachStep: () -> Unit) {
        val end = now + duration
        while (now < end) {
            now += 20
            while (events.isNotEmpty() && events.peek().at <= now) events.poll().action()
            eachStep()
        }
    }
}

/** The pieces in the order of the board's list. Only the queens have a spare. */
const val SET = "PPPPPPPPRRNNBBQQKpppppppprrnnbbqqk"

/** A Chessnut Move as documented: it speaks bytes, is silent while moving, and can misbehave. */
class SimBoard(private val world: World, private val streams: Boolean, reversed: Boolean = false, start: String = START) : Radio {
    lateinit var driver: BoardDriver
    var pieces = Placement.fromFen(start.substringBefore(' '))!!.let { if (reversed) it.rotated() else it }
        private set
    var reachable = true
    /** Android sometimes refuses the first try (code 133). */
    var refusedOpens = 0
    /** Just after its start the board does not know its battery and answers 0. */
    var battery = 80
    var charging = false
    var ignoreTargets = 0
    var stickTargets = 0
    var neverReports = false
    var problem: String? = null
    /** Extra time of the next motions. A real promotion with a capture took about 10 s. */
    var extraTime = 0L
    /** The board still reports the old position until its motors start. The real board needed about 0.1 s. */
    var startDelay = 0L
    /** Pieces that are not on a square: number in the board's list to raw x and y. The others stand in a strip. */
    val beside = mutableMapOf<Int, Pair<Int, Int>>()
    /** The least distance in a strip. The reports are rounded, so the same report can be good or bad. */
    var closeBeside = 0.6
    /** What a person does to the pieces before the first report after the next motion. */
    var handAtTheEnd: ((Placement) -> Placement)? = null
    /** Squares of the last motion. */
    var placed = emptyList<Int>()
        private set
    var targets = 0
        private set
    var opens = 0
        private set
    val lights = mutableListOf<String>()

    /** The real set: nobody can put a third rook on the board. */
    private fun real(next: Placement) = next.also {
        for (piece in "PRNBQKprnbqk") if (it.cells.count { cell -> cell == piece } > SET.count { own -> own == piece }) {
            problem = "the set has no further ${pieceName(piece)} for ${it.toFen()}"
        }
    }

    private var connection = 0
    private var open = false
    /** Android ends a closed link about 1 s later. Until then it hands over the old link, which has no services. */
    private var oldLinkUntil = 0L
    /** How often this happened. */
    var oldLinks = 0
        private set
    private var reports = false
    private var moving = false
    private var busy = false
    private var motion = 0
    var target: Placement? = null
        private set

    override fun open() {
        opens++
        val mine = ++connection
        if (world.now < oldLinkUntil) return world.after(30) {
            if (mine != connection) return@after
            oldLinks++
            driver.onOldLink("no services", world.now)
        }
        world.after(if (reachable) 400 else 6_000) {
            if (mine != connection) return@after
            if (!reachable) return@after driver.onLost(Loss.NOT_FOUND, "board not found", world.now)
            if (refusedOpens > 0) { refusedOpens--; return@after driver.onLost(Loss.ENDED, "the Bluetooth link ended (code 133)", world.now) }
            open = true
            reports = false
            driver.onOpened("simulated", world.now)
        }
    }

    override fun close() {
        if (open) oldLinkUntil = world.now + 1_020
        connection++
        open = false
    }

    fun drop() {
        if (!open) return
        close()
        oldLinkUntil = 0
        driver.onLost(Loss.ENDED, "link lost", world.now)
    }

    override fun write(data: ByteArray, withReply: Boolean): Boolean {
        if (!open) return false
        val mine = connection
        world.after(30) {
            if (mine != connection) return@after
            driver.onWritten(true, world.now)
            handle(data)
        }
        return true
    }

    private fun handle(data: ByteArray) = when {
        data.contentEquals(MoveProtocol.ENABLE_REPORTS) -> { reports = !neverReports; report() }
        data.contentEquals(MoveProtocol.ASK_BATTERY) -> driver.onResponseData(byteArrayOf(0x41, 3, 0x0C, if (charging) 1 else 0, battery.toByte()), world.now)
        data.contentEquals(MoveProtocol.ASK_PIECES) -> {
            driver.onResponseData(byteArrayOf(0x41, 0x89.toByte(), 0x0B) + places().flatMapIndexed { i, (x, y) -> listOf(i, x, y, 90) }.map(Int::toByte), world.now)
        }
        data[0] == 0x42.toByte() && !data.contentEquals(MoveProtocol.STOP) -> move(MoveProtocol.decodePlacement(data, 2))
        data[0] == 0x43.toByte() -> { lights += data.hex(); Unit }
        else -> Unit
    }

    private fun move(target: Placement) {
        targets++
        real(target)
        val mine = ++motion
        if (ignoreTargets > 0) { ignoreTargets--; return }
        val single = isSingleMove(target)
        if (refuses(target, single)) return
        // For any other change the real board also spreads the pieces in the strips.
        if (!single && pieces != target) beside.values.removeAll { it != AWAY }
        if (busy) problem = "a new target arrived while the pieces were moving"
        val squares = pieces.diff(target)
        placed = squares
        busy = true
        this.target = target
        world.after(startDelay) { if (mine == motion) moving = true }
        val stuck = stickTargets > 0 && squares.isNotEmpty()
        if (stuck) stickTargets--
        world.after(startDelay + 900 + 100L * squares.size + extraTime) {
            if (mine != motion) return@after
            moving = false
            busy = false
            pieces = if (stuck) Placement(pieces.cells.replaceRange(squares[0], squares[0] + 1, EMPTY.toString())) else target
            handAtTheEnd?.let { pieces = real(it(pieces)) }
            handAtTheEnd = null
            report()
        }
    }

    private fun places(): List<Pair<Int, Int>> {
        val squares = pieces.cells.indices.filter { pieces[it] != EMPTY }.toMutableList()
        val free = ArrayDeque(PARKED)
        return SET.mapIndexed { index, piece ->
            val square = squares.firstOrNull { pieces[it] == piece }
            if (square != null) squares.remove(square)
            if (square != null) (217 - 25.4 * (square % 8)).toInt() to (239 - 31.9 * (square / 8)).toInt()
            else beside[index] ?: free.removeFirstOrNull() ?: (0 to 0)
        }
    }

    /** The real board knows the rules of chess. Here it is enough that each piece can go there on an empty board. */
    private fun isSingleMove(target: Placement): Boolean {
        val changed = pieces.diff(target)
        val arrived = changed.filter { target[it] != EMPTY }
        return changed.size in 2..4 && arrived.all { to ->
            changed.any { from ->
                val columns = abs(from % 8 - to % 8)
                val rows = abs(from / 8 - to / 8)
                from != to && pieces[from] != EMPTY && (columns == 0 || rows == 0 || columns == rows || columns * rows == 2)
            }
        }
    }

    /**
     * As the real board: a piece over the edge stops everything, two close pieces stop a [single] move, and two that touch stop everything.
     * A piece that has left the board matters only when it is needed.
     */
    private fun refuses(target: Placement, single: Boolean): Boolean {
        val places = places()
        fun isBeside(place: Pair<Int, Int>) = place.first < 26 || place.first > 229
        fun tooNear(a: Pair<Int, Int>, b: Pair<Int, Int>) = hypot((a.first - b.first) / 25.4, (a.second - b.second) / 31.9) <
            if (!single) 0.57 else if (isBeside(a) && isBeside(b)) closeBeside else 0.655
        return beside.any { (index, place) ->
            if (places[index] != place) return@any false
            if (place == AWAY) return@any target.cells.count { it == SET[index] } > places.indices.count { SET[it] == SET[index] && places[it] != AWAY }
            place.second == 0 || places.any { it != place && it != AWAY && tooNear(it, place) }
        }
    }

    private companion object {
        val AWAY = 0 to 0
        /** Where the real board parks captured pieces: beside the squares in two columns on each side. */
        val PARKED = listOf(254, 1).flatMap { x -> listOf(14, 46, 79, 111, 143, 172, 201, 229).map { x to it } } +
            listOf(240, 16).flatMap { x -> listOf(29, 61, 95, 128, 158, 187, 215, 242).map { x to it } }
    }

    /** A person changes the pieces. */
    fun hand(next: Placement) { pieces = real(next); report() }

    /**
     * A person changes the pieces while the motors work. Then the motors stop at once.
     * [done]: a square of the command that is already finished. The others still hold the old piece, or none.
     * Returns false when the motors do not work now.
     */
    fun handDuringMotion(change: (Placement) -> Placement, done: (Int) -> Boolean, empty: (Int) -> Boolean): Boolean {
        val target = target.takeIf { busy } ?: return false
        motion++
        moving = false
        busy = false
        val cells = pieces.cells.toCharArray()
        val (ready, open) = pieces.diff(target).partition(done)
        for (square in ready) cells[square] = target[square]
        for (square in open) if (empty(square) || cells.count { it == cells[square] } > SET.count { it == cells[square] }) cells[square] = EMPTY
        pieces = real(change(Placement(String(cells))))
        report()
        return true
    }

    fun step() { if (streams && world.now % 100 == 0L) report() }

    private fun report() {
        if (!open || !reports || moving) return
        val target = MoveProtocol.target(pieces)
        driver.onPositionData(byteArrayOf(1, 0x24) + target.copyOfRange(2, 34) + ByteArray(4), world.now)
    }
}

/** A bot game on a page. The user plays white or black. */
class SimPage(private val world: World, private val random: Random, private val userIsWhite: Boolean, val mode: Mode = Mode.BOT, start: String = START) : PagePort {
    lateinit var bridge: Bridge
    var position = Position.fromFen(start)!!
        private set
    val userMoves = mutableListOf<Move>()
    var refuse = 0
    var calls = 0
        private set
    /** In puzzles: the last move of the user was the solution. */
    var solved = false
        private set
    var puzzles = 0
        private set
    private val rights = "KQkq"

    val placement get() = position.placement
    val usersTurn get() = position.whiteToMove == userIsWhite

    override fun play(move: Move, attempt: Int, people: Boolean) {
        check(mode != Mode.PEOPLE || people) { "a move to a person without permission" }
        calls++
        world.after(80) {
            if (refuse > 0) { refuse--; return@after }
            if (!usersTurn || move !in position.legalMoves()) return@after
            userMoves += move
            solved = mode == Mode.PUZZLE && random.nextBoolean()
            advance(move)
        }
    }

    /** A new puzzle first shows the position before the last move of the opponent. */
    override fun nextPuzzle() {
        check(solved) { "the next puzzle was not wanted" }
        solved = false
        puzzles++
        do {
            position = Position.fromFen(START)!!
            repeat(random.nextInt(4, 40)) { position.legalMoves().randomOrNull(random)?.let { move -> position = position.play(move) } }
        } while (usersTurn || position.legalMoves().none { position.play(it).legalMoves().isNotEmpty() })
        publish()
        val last = position.legalMoves().filter { position.play(it).legalMoves().isNotEmpty() }.random(random)
        world.after(500) { advance(last) }
    }

    /** The user plays with a finger on the screen. */
    fun touch(move: Move) = advance(move)

    private fun advance(move: Move) {
        position = position.play(move)
        if (mode == Mode.PUZZLE && position.legalMoves().isEmpty()) solved = true
        publish()
        if (!usersTurn && !solved) world.after(random.nextLong(20, 3_000)) { reply() }
    }

    fun reply() {
        val moves = position.legalMoves()
        if (!usersTurn && moves.isNotEmpty()) advance(moves.random(random))
    }

    fun publish() {
        val side = if (position.whiteToMove) "w" else "b"
        bridge.onPage(Page(mode, fen(side), userIsWhite, flipped = !userIsWhite, over = position.legalMoves().isEmpty(), solved = solved), world.now)
    }

    private fun fen(side: String): String {
        // Castling and en passant are read back from the position's own legal moves.
        val castling = rights.filter { right -> canCastle(right) }.ifEmpty { "-" }
        val passing = position.legalMoves().firstOrNull(position::isEnPassant)?.let { squareName(it.to) } ?: "-"
        return "${placement.toFen()} $side $castling $passing 0 1"
    }

    private fun canCastle(right: Char): Boolean {
        if (right.isUpperCase() != position.whiteToMove) return false
        return position.legalMoves().any { position.isCastling(it) && (it.to > it.from) == (right.lowercaseChar() == 'k') }
    }
}

/** [reversed]: the white pieces stand on the far side of the physical board. */
class Table(
    seed: Int,
    userIsWhite: Boolean = true,
    streams: Boolean = true,
    mode: Mode = Mode.BOT,
    val reversed: Boolean = false,
    start: String = START,
) {
    val world = World()
    val random = Random(seed)
    val board = SimBoard(world, streams, reversed, start)
    val page = SimPage(world, random, userIsWhite, mode, start)
    val journal = mutableListOf<String>()
    val bridge = Bridge(board, page, { source, text -> journal += "${world.now} $source $text" }, onScreen = {})
    val alerts = Alerts()
    private var beat = 0L

    val status get() = bridge.screen.status
    /** A position as it stands on the physical board. */
    fun view(placement: Placement) = if (reversed) placement.rotated() else placement

    init {
        board.driver = bridge.driver
        page.bridge = bridge
    }

    fun run(ms: Long, until: () -> Boolean = { false }): Boolean {
        val end = world.now + ms
        while (world.now < end) {
            board.problem?.let { error("$it\n${journal.takeLast(30).joinToString("\n")}") }
            if (until()) return true
            world.run(20) {
                board.step()
                if (world.now - beat >= 5_000) { beat = world.now; page.publish() }
                if (world.now % 100 == 0L) bridge.tick(world.now)
            }
        }
        return until()
    }

    fun start() {
        bridge.driver.connect(world.now)
        page.publish()
    }

    fun waitFor(phase: Phase, ms: Long = 60_000) =
        check(run(ms) { status.phase == phase }) { "expected $phase, got $status\n${journal.takeLast(25).joinToString("\n")}" }

    /** Moves pieces step by step, as a hand does. */
    fun byHand(vararg steps: Placement, pause: Long = 250) = steps.forEach { board.hand(view(it)); run(pause) }

    fun without(placement: Placement, square: Int) = Placement(placement.cells.replaceRange(square, square + 1, "."))

    fun move(text: String) = page.position.legalMoves().first { it.toString() == text }

    /** The board shows [position]. A pawn may stand there for a queen, rook, bishop or knight, but only when all of these stand on squares. */
    fun shows(position: Placement, pieces: Placement) = position.cells.zip(pieces.cells).all { (page, piece) ->
        page == piece || page.lowercaseChar() in "qrbn" && piece == (if (page.isUpperCase()) 'P' else 'p') &&
            pieces.cells.count { it == page } == SET.count { it == page }
    }

    /** [here] after the hand has played [move]. After a promotion the pawn stays when the set has no further piece of that kind. */
    fun played(here: Placement, before: Position, move: Move): Placement {
        val after = before.play(move).placement
        val cells = here.cells.toCharArray()
        for (square in before.placement.diff(after)) cells[square] = after[square]
        val new = after[move.to]
        val lacking = move.promotion != null && cells.count { it == new } > SET.count { it == new }
        if (move.promotion == null || lacking) cells[move.to] = here[move.from]
        return Placement(String(cells))
    }

    /** Moves that a hand makes at once. For a promotion there must be a queen beside the squares. */
    fun quickMoves(here: Placement) = page.position.legalMoves().filter {
        it.promotion == null || it.promotion == 'q' && played(here, page.position, it)[it.to].lowercaseChar() == 'q'
    }

    /** The steps of a hand that captures a piece against the rules, or null. */
    fun illegalCapture(): Array<Placement>? {
        val here = view(board.pieces)
        fun mine(square: Int) = here[square] != EMPTY && here[square].isUpperCase() == page.position.whiteToMove
        val from = here.cells.indices.filter { mine(it) }.random(random)
        val to = here.cells.indices.filter { here[it] != EMPTY && !mine(it) && here[it].lowercaseChar() != 'k' }.randomOrNull(random) ?: return null
        if (page.position.legalMoves().any { it.from == from && it.to == to }) return null
        val lifted = without(here, from)
        return arrayOf(lifted, without(lifted, to), Placement(lifted.cells.replaceRange(to, to + 1, here[from].toString())))
    }

    /** Lifts the piece, removes a captured piece, and puts the piece down. */
    fun userPlays(move: Move, complete: Boolean = true) {
        val before = page.position
        val here = view(board.pieces)
        val lifted = without(here, move.from)
        var after = played(here, before, move)
        if (move.promotion != null && after[move.to] == here[move.from]) {
            // The set has no such piece. The pawn stays, and the user chooses on the screen.
            byHand(lifted, without(lifted, move.to), after)
            run(random.nextLong(0, 6_000))
            page.userMoves += move
            return page.touch(move)
        }
        if (!complete) after = when {
            before.isCastling(move) -> {
                val (rookFrom, rookTo) = before.castlingRook(move)
                Placement(after.cells.toCharArray().also { it[rookFrom] = it[rookTo]; it[rookTo] = EMPTY }.concatToString())
            }
            move.promotion != null && random.nextBoolean() -> {
                // The pawn first, and then the new piece in its place.
                val pawn = Placement(after.cells.replaceRange(move.to, move.to + 1, here[move.from].toString()))
                byHand(lifted, without(lifted, move.to), pawn)
                run(random.nextLong(0, 2_500))
                return byHand(without(pawn, move.to), after)
            }
            move.promotion != null -> {
                // The new piece first. The pawn stays.
                val both = Placement(after.cells.replaceRange(move.from, move.from + 1, here[move.from].toString()))
                return byHand(without(here, move.to), both)
            }
            else -> after
        }
        byHand(lifted, without(lifted, move.to), after)
    }
}
