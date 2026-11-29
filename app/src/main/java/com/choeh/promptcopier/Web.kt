package com.choeh.promptcopier

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/** Makes the app's requests look like the phone's normal Chrome, so sites that block "in-app" browsers let us in. */
object Web {
    /** The server says this file does not exist (404/410): not worth retrying. */
    class NotFound(code: Int) : Exception("HTTP $code")

    private var cachedUa: String? = null

    fun userAgent(c: Context): String {
        cachedUa?.let { return it }
        val ua = try {
            WebSettings.getDefaultUserAgent(c)
                .replace("; wv", "")
                .replace(Regex("""Version/\d+(\.\d+)* """), "")
        } catch (e: Exception) {
            Extractor.UA
        }
        cachedUa = ua
        return ua
    }

    fun cookiesFor(url: String): String? = try {
        CookieManager.getInstance().getCookie(url)
    } catch (e: Exception) {
        null
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun setup(wv: WebView, c: Context) {
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.userAgentString = userAgent(c)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        // Stop sending the "X-Requested-With: <app id>" header that marks the request as coming from an app.
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
            }
        } catch (_: Throwable) {
        }
    }

    private val BLOCK_RE = Regex(
        "(?i)(Error HTTP \\d{3}|Unavailable For Legal Reasons|Access denied|Attention Required|" +
            "Just a moment|Checking your browser|Verify you are human|Ray ?ID|cf-error|403 Forbidden|Too Many Requests)"
    )

    /** True when the text looks like a block / challenge page rather than real content. */
    fun looksBlocked(text: String): Boolean = text.length < 1500 && BLOCK_RE.containsMatchIn(text)
}
