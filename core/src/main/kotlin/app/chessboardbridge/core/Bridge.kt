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
    private var gameStatus = Screen().status
    /** Null while the board is connected, or while the user does not want it. */
    private var linkStatus: Status? = null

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
        showNotice(nextNotice(now))
    }

    fun closeNotice() {
        notice.close()
        showNotice(null)
    }

    /** The user wants to read a closed notice again. */
    fun openNotice(now: Long) {
        notice.open()
        showNotice(nextNotice(now))
    }

    private fun nextNotice(now: Long) = notice.update(screen.status, screen.sight.problem, alertLights, now)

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
    var placeHints by core::placeHints
    var unblock by core::unblock
    var alertLights by core::alertLights

    val matchScreen get() = core.matchScreen
    val otherSide get() = core.turnedByUser

    fun orient(matchScreen: Boolean, otherSide: Boolean, now: Long) = core.orient(matchScreen, otherSide, now)

    override fun onLink(link: Link, status: Status, now: Long) {
        linkStatus = status.takeIf { link != Link.OFF && link != Link.READY }
        core.onLink(link == Link.READY, now)
        screen = screen.copy(link = link, status = shownStatus(), battery = screen.battery.takeIf { link == Link.READY })
    }

    /** Why there is no connection says more than "not connected", also while no game is open. */
    private fun shownStatus(): Status {
        val nothingElse = gameStatus.headline == null && gameStatus.phase in setOf(Phase.OFFLINE, Phase.NO_PAGE, Phase.NO_GAME)
        return linkStatus.takeIf { nothingElse } ?: gameStatus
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

    override fun lights(squares: Map<Int, Light>, repeats: Boolean) =
        driver.send("lights", MoveProtocol.lights(squares), withReply = false, quiet = repeats)

    override fun play(move: Move, attempt: Int) = pagePort.play(move, attempt, core.playPeople)

    override fun nextPuzzle() = pagePort.nextPuzzle()

    override fun status(status: Status) {
        // The log must hold the batteries and the places at this moment.
        if (status.phase == Phase.STUCK) logPiecesAt = 0
        gameStatus = status
        screen = screen.copy(status = shownStatus())
    }

    override fun sight(sight: Sight) {
        if (sight != screen.sight) screen = screen.copy(sight = sight)
    }

    override fun journal(text: String) = journal.add("game", text)
}
