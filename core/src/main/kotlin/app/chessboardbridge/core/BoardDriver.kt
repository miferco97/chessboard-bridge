package app.chessboardbridge.core

/** The Bluetooth layer. It reports back through the `on...` functions of [BoardDriver]. */
interface Radio {
    /** Finds the board, connects and subscribes. Ends in onOpened or onLost. */
    fun open()

    /** Closes everything at once. It must not call onLost. */
    fun close()

    /** Starts one write. Ends in onWritten, or returns false when it could not start. */
    fun write(data: ByteArray, withReply: Boolean): Boolean
}

fun interface Journal {
    fun add(source: String, text: String)
}

enum class Link(val label: Text) {
    OFF(Text("Not connected", "No conectado")),
    WAITING(Text("Reconnecting", "Reconectando")),
    CONNECTING(Text("Searching for the board", "Buscando el tablero")),
    WAKING(Text("Connecting", "Conectando")),
    READY(Text("Connected", "Conectado")),
}

/**
 * Why the board cannot be reached, and what the user can do. The log gets the technical detail.
 * [needsUser]: it does not go away by itself, so the user must know it at once.
 */
enum class Loss(val headline: Text, val text: Text, val needsUser: Boolean = false) {
    NOT_FOUND(
        Text("Board not found", "No se encuentra el tablero"),
        Text("Switch it on and wait until its green light stays on.", "Enciéndelo y espera a que la luz verde quede fija."),
        needsUser = true,
    ),
    BLUETOOTH_OFF(
        Text("Bluetooth is off", "El Bluetooth está apagado"),
        Text("Switch it on in the Android settings.", "Enciéndelo en los ajustes de Android."),
        needsUser = true,
    ),
    LOCATION_OFF(
        Text("Location is off", "La ubicación está desactivada"),
        Text("Switch it on in the Android settings. Android needs it to find the board.", "Actívala en los ajustes de Android, que la necesita para encontrar el tablero."),
        needsUser = true,
    ),
    ANDROID(
        Text("Bluetooth does not work", "El Bluetooth no funciona"),
        Text("Switch it off and on again in the Android settings.", "Apágalo y vuelve a encenderlo en los ajustes de Android."),
    ),
    ENDED(
        Text("Connection lost", "Se ha perdido la conexión"),
        Text("The app tries again by itself. Keep the board near.", "La aplicación vuelve a intentarlo sola. Deja el tablero cerca."),
    ),
    SILENT(
        Text("The board does not answer", "El tablero no responde"),
        Text("Switch it off and on again. Close other apps that use it.", "Apágalo y vuelve a encenderlo. Cierra otras aplicaciones que lo usen."),
    ),
}

/** Times in milliseconds. */
data class LinkTiming(
    val retryDelays: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000),
    /** The longest pause in the first minutes after a loss, a touch or the opening of the app, while the user probably waits for the board. */
    val soonDelay: Long = 5_000,
    val soonTime: Long = 300_000,
    /** Android ends a closed link about 1 s later. A new connection before that gets the old link, which has no services. */
    val linkEnd: Long = 2_000,
    val openTimeout: Long = 45_000,
    val firstReport: Long = 2_500,
    /** New connections to a board that sends no position, before the app stays connected and explains it. */
    val silentLinks: Int = 5,
    val writeGap: Long = 100,
    val writeTimeout: Long = 4_000,
    val heartbeat: Long = 30_000,
    /** The board does not report its battery or a plugged cable by itself. */
    val battery: Long = 5_000,
    /** Just after its start the board does not know its battery yet. */
    val batteryUnknown: Long = 3_000,
)

/**
 * Keeps the board connected for as long as the user wants it.
 * It never gives up: after each failure it waits a little longer, at most 5 s in the first minutes and 30 s later.
 * All functions run on one thread and take the current time.
 */
class BoardDriver(
    private val radio: Radio,
    private val journal: Journal,
    private val listener: Listener,
    private val timing: LinkTiming = LinkTiming(),
) {
    interface Listener {
        /** [link] and [status] are for the user. The status matters while the board is not connected. */
        fun onLink(link: Link, status: Status, now: Long)
        fun onBoardMessage(message: BoardMessage, now: Long)
        /** The board has received this command. */
        fun onSent(name: String, now: Long)
    }

    private class Command(val name: String, val data: ByteArray, val withReply: Boolean, val quiet: Boolean, var failures: Int = 0)

    var link = Link.OFF
        private set
    private var since = 0L
    private var retryAt = 0L
    /** Since when the user probably waits for the board. */
    private var waitsSince = 0L
    private var failures = 0
    /** What the user sees until the board is connected. Null after a short break, which the app repairs by itself. */
    private var loss: Loss? = null
    private var wakeTries = 0
    private var silentLinks = 0
    private var heardReport = false
    /** The board was connected since the user asked for it. */
    private var wasReady = false
    /** Null until the first answer. */
    private var batteryKnown: Boolean? = null
    private var oldLink = false

    private val queue = ArrayDeque<Command>()
    private var writing: Command? = null
    private var writeStarted = 0L
    private var lastWrite = 0L
    private var nextHeartbeat = 0L
    private var nextBattery = 0L
    private var reader = MoveProtocol.Reader()

    fun connect(now: Long) {
        if (link != Link.OFF) return
        failures = 0
        silentLinks = 0
        loss = null
        wasReady = false
        oldLink = false
        waitsSince = now
        open(now)
    }

    fun disconnect(now: Long) {
        if (link == Link.OFF) return
        radio.close()
        reset()
        change(Link.OFF, "you disconnected", now)
    }

    /** Bluetooth came back, or the user is impatient or opens the app: do not wait for the next try. */
    fun hurry(now: Long) {
        waitsSince = now
        if (link == Link.WAITING) retryAt = now
    }

    /**
     * Queues a command. A waiting command with the same name is replaced, because it is out of date.
     * A [quiet] command is not logged: use it for requests that repeat.
     * An [urgent] command goes before all others.
     */
    fun send(name: String, data: ByteArray, withReply: Boolean = true, quiet: Boolean = false, urgent: Boolean = false) {
        if (link != Link.READY && link != Link.WAKING) return
        queue.removeAll { it.name == name }
        val command = Command(name, data, withReply, quiet)
        if (urgent) queue.addFirst(command) else queue.addLast(command)
    }

    fun tick(now: Long) {
        when (link) {
            Link.OFF -> return
            Link.WAITING -> if (now >= retryAt) open(now)
            Link.CONNECTING -> if (now - since > timing.openTimeout) fail(Loss.SILENT, "no answer while connecting", now)
            Link.WAKING -> wake(now)
            Link.READY -> {
                if (now >= nextBattery) {
                    nextBattery = now + if (batteryKnown == true) timing.battery else timing.batteryUnknown
                    send("battery", MoveProtocol.ASK_BATTERY, quiet = true)
                }
                if (now >= nextHeartbeat) {
                    nextHeartbeat = now + timing.heartbeat
                    send("pieces", MoveProtocol.ASK_PIECES, quiet = true)
                }
            }
        }
        pump(now)
    }

    fun onOpened(details: String, now: Long) {
        if (link != Link.CONNECTING) return
        wakeTries = 0
        heardReport = false
        oldLink = false
        reader = MoveProtocol.Reader()
        loss = null
        change(Link.WAKING, details, now)
        wake(now)
        pump(now)
    }

    /** Android handed over a link that it was just ending. This says nothing about the board, so try again soon, but only once in a row. */
    fun onOldLink(detail: String, now: Long) {
        if (link != Link.CONNECTING) return
        if (oldLink) return fail(Loss.SILENT, detail, now)
        oldLink = true
        pause(detail, now)
    }

    /** [detail] is for the log. */
    fun onLost(loss: Loss, detail: String, now: Long) {
        if (link == Link.OFF || link == Link.WAITING) return
        fail(loss, detail, now)
    }

    fun onWritten(ok: Boolean, now: Long) {
        val command = writing ?: return
        writing = null
        lastWrite = now
        if (ok) {
            listener.onSent(command.name, now)
            return pump(now)
        }
        command.failures++
        journal.add("board", "write failed: ${command.name}")
        if (command.failures >= 2) return fail(Loss.SILENT, "the board refused '${command.name}'", now)
        if (queue.none { it.name == command.name }) queue.addFirst(command)
    }

    fun onPositionData(data: ByteArray, now: Long) {
        val message = reader.position(data)
        if (message == null) {
            if (!reader.incomplete) journal.add("board", "<- position data not understood: ${data.hex()}")
            return
        }
        if (!heardReport) {
            heardReport = true
            failures = 0
            silentLinks = 0
            if (link == Link.WAKING) ready("first position received", now)
        }
        listener.onBoardMessage(message, now)
    }

    fun onResponseData(data: ByteArray, now: Long) {
        val message = reader.response(data)
        if (message is BoardMessage.Battery) {
            val first = batteryKnown == null
            batteryKnown = message.percent > 0
            if (message.percent == 0) {
                if (first) journal.add("board", "does not know its battery yet")
                return
            }
        }
        listener.onBoardMessage(message, now)
    }

    private fun open(now: Long) {
        change(Link.CONNECTING, "try ${failures + 1}", now)
        radio.open()
    }

    /** After it was switched on, the board accepts a connection at once, but sends no position for 20 to 35 s. */
    private fun wake(now: Long) {
        if (wakeTries > 0 && now - since < wakeTries * timing.firstReport) return
        if (wakeTries < 3) {
            wakeTries++
            send("reports", MoveProtocol.ENABLE_REPORTS)
            return
        }
        silentLinks++
        if (silentLinks >= timing.silentLinks) {
            return ready("connected, but the board sends no position", now)
        }
        pause("the board sends no position, so it probably starts", now)
    }

    /** Closes the link without calling it a failure. */
    private fun pause(detail: String, now: Long) {
        radio.close()
        reset()
        retryAt = now + timing.linkEnd
        change(Link.WAITING, detail, now)
    }

    private fun ready(detail: String, now: Long) {
        change(Link.READY, detail, now)
        wasReady = true
        batteryKnown = null
        nextBattery = now + timing.batteryUnknown
        // Just after the start the board does not know the batteries of its pieces yet, so ask again soon.
        nextHeartbeat = now + timing.heartbeat / 3
        send("firmware", MoveProtocol.ASK_FIRMWARE)
        send("battery", MoveProtocol.ASK_BATTERY)
        send("pieces", MoveProtocol.ASK_PIECES)
    }

    private fun pump(now: Long) {
        writing?.let {
            if (now - writeStarted > timing.writeTimeout) fail(Loss.SILENT, "no reply to '${it.name}'", now)
            return
        }
        if (now - lastWrite < timing.writeGap) return
        val command = queue.removeFirstOrNull() ?: return
        writing = command
        writeStarted = now
        if (!command.quiet) journal.add("board", "-> ${command.name}: ${command.data.hex()}")
        if (!radio.write(command.data, command.withReply)) onWritten(false, now)
    }

    private fun fail(cause: Loss, detail: String, now: Long) {
        radio.close()
        reset()
        if (link == Link.READY) waitsSince = now
        val longest = if (now - waitsSince < timing.soonTime) timing.soonDelay else Long.MAX_VALUE
        val delay = timing.retryDelays[failures.coerceAtMost(timing.retryDelays.lastIndex)].coerceAtMost(longest)
        failures++
        loss = when {
            cause.needsUser -> cause
            failures == 1 -> null
            // The search for a board that is off can end in several ways.
            else -> loss.takeIf { it == Loss.NOT_FOUND } ?: cause
        }
        retryAt = now + delay
        change(Link.WAITING, "$detail. Next try in ${delay / 1000} s", now)
    }

    private fun reset() {
        queue.clear()
        writing = null
    }

    private fun change(next: Link, detail: String, now: Long) {
        link = next
        since = now
        journal.add("link", "$next: $detail")
        // Until the first connection, a short pause before the next try is still a part of the search.
        val searching = next == Link.WAITING && loss == null && (silentLinks > 0 || !wasReady)
        val shown = if (searching) Link.CONNECTING else next
        val text = loss?.text ?: if (silentLinks > 0) STARTING else shown.label
        listener.onLink(shown, Status(Phase.OFFLINE, text, headline = loss?.headline), now)
    }

    companion object {
        /** The text of every step while the app waits for a board that starts. */
        val STARTING = Text(
            "The board is starting. Wait until its green light stays on.",
            "El tablero se está encendiendo. Espera a que su luz verde quede fija.",
        )
    }
}
