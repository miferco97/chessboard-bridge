package app.chessboardbridge

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import app.chessboardbridge.core.Alert

/** Two short sounds. They use the volume of the media, as chess.com does, and do not interrupt its sounds. */
class Sounds(context: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val ready = mutableSetOf<Int>()
    private var waiting = 0
    private val hint: Int
    private val problem: Int

    init {
        // Loading takes a moment, and the first sound can be due before it ends.
        pool.setOnLoadCompleteListener { _, sound, _ ->
            ready += sound
            if (sound == waiting) start(sound)
        }
        hint = pool.load(context, R.raw.hint, 1)
        problem = pool.load(context, R.raw.problem, 1)
    }

    fun play(alert: Alert) {
        val sound = if (alert == Alert.HINT) hint else problem
        if (sound in ready) start(sound) else waiting = sound
    }

    private fun start(sound: Int) {
        waiting = 0
        pool.play(sound, 1f, 1f, 1, 0, 1f)
    }
}
