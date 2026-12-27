package app.chessboardbridge

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import java.util.Locale

/** The language of the app. [choice] is "en", "es" or "" for the language of the device. */
class Language(private val app: App) {
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var choice: String
        get() = settings.getString("language", "").orEmpty()
        set(value) = settings.edit().putString("language", value).apply()

    /** "en" or "es", for the texts of the core. */
    val code: String
        get() = choice.ifEmpty { if (app.resources.configuration.locales[0].language == "es") "es" else "en" }

    /** The same context, but its resources speak the chosen language. */
    fun wrap(base: Context): Context = ContextThemeWrapper(base, R.style.AppTheme).apply {
        applyOverrideConfiguration(Configuration().apply { setLocale(Locale.forLanguageTag(if (code == "es") "es-ES" else "en-GB")) })
    }

    /** The same page of chess.com in the present language. */
    fun translate(address: String) = address.replace(Regex("^https://www\\.chess\\.com(/es(?=[/?#]|$))?/?"), this.address(""))

    fun address(path: String) = "https://www.chess.com/" + (if (code == "es") "es/" else "") + path
}
