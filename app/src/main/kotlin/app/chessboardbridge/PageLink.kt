package app.chessboardbridge

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.chessboardbridge.core.Journal
import app.chessboardbridge.core.Mode
import app.chessboardbridge.core.Move
import app.chessboardbridge.core.Page
import app.chessboardbridge.core.PagePort
import app.chessboardbridge.core.squareName
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Carries messages between the app and `adapter.js` on the chess.com page. */
class PageLink(
    context: Context,
    private val journal: Journal,
    private val onPage: (Page) -> Unit,
    private val onGone: () -> Unit,
) : PagePort {
    private val script = context.assets.open("adapter.js").bufferedReader().use { it.readText() }.replace("%VERSION%", BuildConfig.VERSION_NAME)
    private var reply: JavaScriptReplyProxy? = null

    /**
     * Returns false when the WebView of this device is too old. [onCrash] must build a new WebView.
     * [onOtherSite] must open the address outside the app.
     */
    fun attach(web: WebView, onOtherSite: (Uri) -> Unit, onCrash: () -> Unit): Boolean {
        val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        web.webViewClient = Client(early, onOtherSite, onCrash)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return false
        journal.add("page", "adapter loads ${if (early) "before" else "after"} the page")
        WebViewCompat.addWebMessageListener(web, "chessboardBridge", ORIGINS) { _, message, _, mainFrame, proxy ->
            if (mainFrame) message.data?.let { receive(it, proxy) }
        }
        if (early) WebViewCompat.addDocumentStartJavaScript(web, script, ORIGINS)
        return true
    }

    override fun play(move: Move, attempt: Int, people: Boolean) {
        val order = JSONObject().put("type", "play").put("from", squareName(move.from)).put("to", squareName(move.to))
            .put("promotion", move.promotion?.toString() ?: "").put("attempt", attempt).put("people", people)
        reply?.postMessage(order.toString()) ?: journal.add("page", "cannot play $move: the page is not ready")
    }

    override fun nextPuzzle() {
        reply?.postMessage(JSONObject().put("type", "next").toString())
    }

    private fun receive(text: String, proxy: JavaScriptReplyProxy) {
        reply = proxy
        val message = try {
            JSONObject(text)
        } catch (error: JSONException) {
            return journal.add("page", "unreadable message: ${error.message}")
        }
        when (message.optString("type")) {
            "page" -> onPage(
                Page(
                    mode = Mode.entries.firstOrNull { it.name == message.optString("mode") } ?: Mode.UNKNOWN,
                    fen = if (message.isNull("fen")) null else message.optString("fen"),
                    userIsWhite = when (message.optInt("side")) { 1 -> true; 2 -> false; else -> null },
                    flipped = message.optBoolean("flipped"),
                    over = message.optBoolean("over"),
                    missing = message.optJSONArray("missing").strings(),
                    solved = message.optBoolean("solved"),
                ),
            )
            "played" -> journal.add("page", "played by ${message.optString("how")} ${message.optString("error")}")
            "next" -> if (!message.optBoolean("found")) journal.add("page", "no button for the next puzzle")
            "probe" -> journal.add("page", "${message.optString("mode")} offers: ${message.optJSONArray("names").strings().joinToString(" ")}")
        }
    }

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { optString(it) }

    private inner class Client(
        private val early: Boolean,
        private val onOtherSite: (Uri) -> Unit,
        private val onCrash: () -> Unit,
    ) : WebViewClient() {
        /** The app shows no address, so only chess.com may fill the screen. Another site could copy its login. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val address = request.url
            if (address.scheme != "https" && address.scheme != "http") return true
            val host = address.host.orEmpty().lowercase()
            if (!request.isForMainFrame || host == "chess.com" || host.endsWith(".chess.com")) return false
            journal.add("page", "a link to another site opens in the browser")
            onOtherSite(address)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
            // Only the first part: an address can hold a user name.
            journal.add("page", "open ${Uri.parse(url).run { "$host/${pathSegments.firstOrNull().orEmpty()}" }}")
            reply = null
            onGone()
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!early) view.evaluateJavascript(script, null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) journal.add("page", "load error ${error.errorCode}: ${error.description}")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame) journal.add("page", "the server answered ${response.statusCode}")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            journal.add("page", if (detail.didCrash()) "the page crashed" else "Android closed the page to free memory")
            reply = null
            onGone()
            onCrash()
            return true
        }
    }

    private companion object {
        val ORIGINS = setOf("https://www.chess.com")
    }
}
