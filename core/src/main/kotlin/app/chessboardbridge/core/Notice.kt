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

    /** True while the user has closed the notice about this [status]. */
    fun isClosed(status: Status) = status.headline != null && status.headline == closed?.headline

    fun update(status: Status, now: Long): Status? {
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
            now - seenAt >= SETTLE -> {
                if (headline != shown?.headline) openedAt = now
                shown = status
            }
        }
        return shown
    }

    fun close() {
        closed = shown ?: closed
        shown = null
    }

    fun open() { closed = null }

    private companion object {
        /** During a normal move the board can look wrong for a moment. In a real capture it was 0.7 s. */
        const val SETTLE = 1_200L
        /** For the longest text of a problem that the board repairs itself. */
        const val READING = 6_500L
    }
}
