package app.chessboardbridge.core

/** Decides how long a problem stays in large letters over the page. */
class Notice {
    var shown: Status? = null
        private set

    /** The problem that the user has closed. It stays closed until it is solved, or until the motors tried again in vain. */
    private var closed: Status? = null
    private var seen: Text? = null
    private var seenAt = 0L
    private var openedAt = 0L
    /** The hint that was open last, and until when. */
    private var hinted: Any? = null
    private var hintUntil: Long? = null

    /** True while the user has closed the notice about this [status]. */
    fun isClosed(status: Status) = status.headline != null && status.headline == closed?.headline

    /** [problem]: with a hint in the [status], the place that it is about. [lit]: the board shows this place with its lights. */
    fun update(status: Status, problem: PlaceProblem?, lit: Boolean, now: Long): Status? {
        val headline = status.headline
        if (headline != seen) {
            seen = headline
            seenAt = now
        }
        // After Stop the board repairs nothing.
        val repairing = shown?.boardRepairs == true && status.phase != Phase.PAUSED && (status.phase == Phase.MOVING || now - openedAt < READING)
        when {
            headline == null -> {
                if (!repairing) shown = null
                val triesAgain = status.phase == Phase.MOVING && closed?.phase == Phase.STUCK
                val connected = status.phase != Phase.OFFLINE && closed?.phase == Phase.OFFLINE
                if (status.phase == Phase.IN_SYNC || status.phase == Phase.OVER || triesAgain || connected) closed = null
            }
            isClosed(status) -> shown = null
            // While the board frees itself, nothing can look wrong by accident.
            status.phase == Phase.MOVING || now - seenAt >= SETTLE -> {
                if (headline != shown?.headline) openedAt = now
                shown = status
            }
        }
        return shown ?: hint(status, problem, lit, now)
    }

    /** A hint opens once and closes by itself, because the user may think about a move. The line at the top keeps it. */
    private fun hint(status: Status, problem: PlaceProblem?, lit: Boolean, now: Long): Status? {
        if (problem?.key != hinted) {
            hinted = problem?.key
            hintUntil = null
        }
        if (problem == null || status.hint == null) return null
        val until = hintUntil ?: (now + HINT).also { hintUntil = it }
        val headline = if (problem.trouble == Trouble.AWAY) Text("A piece is missing", "Falta una pieza") else Text("Badly placed piece", "Pieza mal colocada")
        return Status(status.phase, problem.explain(lit), headline = headline, hint = status.hint).takeIf { now < until }
    }

    fun close() {
        if (shown == null) hintUntil = 0
        closed = shown ?: closed
        shown = null
    }

    fun open() { closed = null }

    private companion object {
        /** During a normal move the board can look wrong for a moment. In a real capture it was 0.7 s. */
        const val SETTLE = 1_200L
        /** For the longest text of a problem that the board repairs itself. */
        const val READING = 6_500L
        const val HINT = 10_000L
    }
}

enum class Alert { HINT, PROBLEM }

/** Decides when a sound is due: once when a problem opens over the page, and once for each hint. While the board frees itself, the soft one is enough. */
class Alerts {
    private var playing = false
    private var problem: Text? = null
    private var hint: Any? = null

    fun next(screen: Screen): Alert? {
        val status = screen.status
        if (screen.link == Link.READY) playing = screen.sight.want != null && status.phase != Phase.OVER
        if (screen.link == Link.OFF) playing = false
        // The window of a hint is no problem.
        val notice = screen.notice?.takeIf { it.hint == null }
        if (status.headline == null && notice == null) problem = null
        val place = screen.sight.problem?.key
        if (place == null) hint = null

        // The reason of a lost connection can change while the app searches. It is still one problem.
        val opened = notice?.run { if (phase == Phase.OFFLINE) LOST else headline }
        if (opened != null && opened != problem) {
            problem = opened
            // Nobody needs a sound while the board connects for the first time. A connection that is lost in a game is different.
            return (if (notice.phase == Phase.MOVING) Alert.HINT else Alert.PROBLEM).takeIf { screen.link == Link.READY || playing }
        }
        if (status.hint != null && place != hint) {
            hint = place
            return Alert.HINT
        }
        return null
    }

    private companion object {
        val LOST = Text("", "")
    }
}
