package app.chessboardbridge.core

/** Acts on the chess.com page. The result is seen in the next [Page], not returned here. */
interface PagePort {
    /** [people]: the move may also go to a game against a person. */
    fun play(move: Move, attempt: Int, people: Boolean)
    fun nextPuzzle()
}

/** Everything the screen shows. */
data class Screen(
    val link: Link = Link.OFF,
    val linkReason: Text? = null,
    val battery: BoardMessage.Battery? = null,
    val firmware: String? = null,
    val pieces: List<PieceBattery> = emptyList(),
    val mode: Mode? = null,
    val status: Status = Status(Phase.NO_PAGE, Text("Open a game on chess.com.", "Abre una partida en chess.com.")),
    val sight: Sight = Sight(),
    /** The problem to show in large letters over the page. */
    val notice: Status? = null,
    /** The present problem was shown, and the user has closed it. */
    val noticeClosed: Boolean = false,
) {
    val weakPieces get() = pieces.filter { it.percent != null && it.percent < 20 }
}

/** Connects the board, the game logic and the page. All calls come from one thread. */
class Bridge(
    radio: Radio,
    private val pagePort: PagePort,
    private val journal: Journal,
    linkTiming: LinkTiming = LinkTiming(),
    timing: Timing = Timing(),
    private val onScreen: (Screen) -> Unit,
) : BoardDriver.Listener, GameCore.Output {
    val driver = BoardDriver(radio, journal, this, linkTiming)
    private val core = GameCore(this, timing)
    private val notice = Notice()
    private var logPiecesAt = 0L

    var screen = Screen()
        private set(value) {
            if (field == value) return
            field = value
            onScreen(value)
        }

    var timing by core::timing

    /** Asks for the battery of each piece. The answer arrives in [Screen.pieces]. */
    override fun askPieces() = driver.send("pieces", MoveProtocol.ASK_PIECES, quiet = true)

    fun tick(now: Long) {
        driver.tick(now)
        core.tick(now)
        showNotice(notice.update(screen.status, now))
    }

    fun closeNotice() {
        notice.close()
        showNotice(null)
    }

    private fun showNotice(next: Status?) {
        val closed = notice.isClosed(screen.status)
        if (next != screen.notice || closed != screen.noticeClosed) screen = screen.copy(notice = next, noticeClosed = closed)
    }

    fun onPage(page: Page, now: Long) {
        screen = screen.copy(mode = page.mode)
        core.onPage(page, now)
    }

    fun onPageGone(now: Long) {
        screen = screen.copy(mode = null)
        core.onPageGone(now)
    }

    fun retry(now: Long) {
        driver.hurry(now)
        core.retry(now)
    }

    fun stop(now: Long) = core.stop(now)

    fun turnBoard(now: Long) = core.turnBoard(now)

    var playPeople by core::playPeople
    var nextPuzzle by core::nextPuzzle

    val matchScreen get() = core.matchScreen
    val otherSide get() = core.turnedByUser

    fun orient(matchScreen: Boolean, otherSide: Boolean, now: Long) = core.orient(matchScreen, otherSide, now)

    override fun onLink(link: Link, reason: Text, now: Long) {
        screen = screen.copy(link = link, linkReason = reason)
        core.onLink(link == Link.READY, now)
    }

    override fun onBoardMessage(message: BoardMessage, now: Long) {
        when (message) {
            is BoardMessage.Pieces -> core.onBoard(message.placement, now)
            is BoardMessage.Battery -> {
                if (message != screen.battery) journal.add("board", "battery ${message.percent} %, charging=${message.charging}")
                screen = screen.copy(battery = message)
            }
            is BoardMessage.Firmware -> {
                journal.add("board", "firmware ${message.version}")
                screen = screen.copy(firmware = message.version)
            }
            is BoardMessage.PieceBatteries -> {
                if (message.pieces != screen.pieces && now >= logPiecesAt) {
                    logPiecesAt = now + 30_000
                    journal.add("board", "pieces " + message.pieces.joinToString(" ") { "${it.name}:${it.percent ?: "?"}${if (it.onBoard) "@${it.x},${it.y}" else "-"}" })
                }
                screen = screen.copy(pieces = message.pieces)
                core.onPieces(message.pieces, now)
            }
            BoardMessage.Receipt -> Unit
            is BoardMessage.Other -> journal.add("board", "<- unknown: ${message.hex}")
        }
    }

    override fun onSent(name: String, now: Long) {
        if (name == "motors") core.onMotorsSent(now)
    }

    override fun moveBoard(target: Placement) = driver.send("motors", MoveProtocol.target(target), urgent = true)

    override fun askPosition() = driver.send("reports", MoveProtocol.ENABLE_REPORTS, quiet = true)

    override fun stopBoard() = driver.send("motors", MoveProtocol.STOP, urgent = true)

    override fun lights(squares: Map<Int, Light>) = driver.send("lights", MoveProtocol.lights(squares), withReply = false)

    override fun play(move: Move, attempt: Int) = pagePort.play(move, attempt, core.playPeople)

    override fun nextPuzzle() = pagePort.nextPuzzle()

    override fun status(status: Status) {
        // The log must hold the batteries and the places at this moment.
        if (status.phase == Phase.STUCK) logPiecesAt = 0
        screen = screen.copy(status = status)
    }

    override fun sight(sight: Sight) {
        if (sight != screen.sight) screen = screen.copy(sight = sight)
    }

    override fun journal(text: String) = journal.add("game", text)
}
