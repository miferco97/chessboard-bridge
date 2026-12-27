package app.chessboardbridge

import android.util.Log
import app.chessboardbridge.core.Journal
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Writes every event to a file, at most about 2 x 1 MB. The file survives a crash.
 * It holds chess positions, board bytes and page types. It holds no account data.
 */
class DiagnosisLog(private val folder: File) : Journal {
    private val writer = Executors.newSingleThreadExecutor()
    private val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val current = File(folder, "2-current.log")
    private val older = File(folder, "1-older.log")
    private val recent = ArrayDeque<String>()

    /** Called on the thread that adds a line. */
    var onLine: ((String) -> Unit)? = null

    init {
        folder.mkdirs()
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            add("crash", Log.getStackTraceString(error))
            writer.shutdown()
            writer.awaitTermination(2, TimeUnit.SECONDS)
            system?.uncaughtException(thread, error)
        }
    }

    override fun add(source: String, text: String) {
        val now = Date()
        Log.i(TAG, "$source $text")
        val line = "$source $text"
        synchronized(recent) {
            recent.addLast(line)
            if (recent.size > 200) recent.removeFirst()
        }
        onLine?.invoke(line)
        if (writer.isShutdown) return
        writer.execute {
            try {
                if (current.length() > MAX_BYTES) current.renameTo(older)
                current.appendText("${clock.format(now)} $line\n")
            } catch (error: IOException) {
                // For example a full storage. The game goes on without a log.
                Log.w(TAG, "no log: $error")
            }
        }
    }

    fun recentLines(): String = synchronized(recent) { recent.joinToString("\n") }

    /** Writes the header and both files into [target], then calls [done] on the writer thread, with false after an error. */
    fun export(header: String, target: File, done: (Boolean) -> Unit) = writer.execute {
        val written = try {
            target.parentFile?.mkdirs()
            target.outputStream().use { out ->
                out.write("$header\n\n".toByteArray())
                listOf(older, current).filter { it.exists() }.forEach { file -> file.inputStream().use { it.copyTo(out) } }
            }
            true
        } catch (error: IOException) {
            Log.w(TAG, "no report: $error")
            false
        }
        done(written)
    }

    private companion object {
        const val TAG = "ChessboardBridge"
        const val MAX_BYTES = 1_000_000L
    }
}
