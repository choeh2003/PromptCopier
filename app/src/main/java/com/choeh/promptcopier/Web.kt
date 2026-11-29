package com.choeh.promptcopier

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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

    // ---- image downloads (shared by the gallery screen and the 보관 service) ----

    /** Links the server already said do not exist, so they are never asked for twice. */
    private val absent: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun cacheFile(c: Context, src: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(src.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(c.cacheDir, "img").apply { mkdirs() }, h)
    }

    /**
     * Downloads [src] (or reads it from the app's disk cache, or a saved file:// copy).
     * Waits and retries when the server is busy; throws [NotFound] when the file does not exist.
     */
    fun fetchBytes(c: Context, src: String, referer: String): Pair<ByteArray, String?> {
        if (src.startsWith("file:")) {
            val f = File(Uri.parse(src).path ?: throw IOException("bad path"))
            val type = when (val ext = f.extension.lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"; "mp4" -> "video/mp4"; "img" -> null; else -> "image/$ext"
            }
            return f.readBytes() to type
        }
        if (src in absent) throw NotFound(404)
        val cached = cacheFile(c, src)
        val typeFile = File(cached.path + ".type")
        if (cached.exists() && cached.length() > 0) {
            cached.setLastModified(System.currentTimeMillis())
            return cached.readBytes() to (if (typeFile.exists()) typeFile.readText().ifBlank { null } else null)
        }

        // Some image hosts refuse requests that say they come from another site (hotlink protection).
        // Try as the post page first, then with no Referer (like a chat app), then as the image's own site.
        val origin = try { URL(src).let { "${it.protocol}://${it.host}/" } } catch (e: Exception) { "" }
        val referers = listOf(referer, "", origin).distinct()
        var refIdx = 0
        var wait = 1000L
        var last: Exception = IOException("failed")
        var attempts = 0
        while (attempts < 8) {
            attempts++
            try {
                val conn = URL(src).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", userAgent(c))
                conn.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                val ref = referers[refIdx]
                if (ref.isNotBlank()) conn.setRequestProperty("Referer", ref)
                cookiesFor(src)?.let { if (it.isNotBlank()) conn.setRequestProperty("Cookie", it) }
                val code = conn.responseCode
                when {
                    code == 404 || code == 410 -> { conn.disconnect(); absent.add(src); throw NotFound(code) }
                    code == 401 || code == 403 -> {
                        conn.disconnect()
                        last = IOException("HTTP $code (이미지 서버가 접근을 막음)")
                        if (refIdx + 1 < referers.size) { refIdx++; continue }   // try the next way right away
                        throw last
                    }
                    code == 429 || code >= 500 -> {
                        val ra = conn.getHeaderField("Retry-After")?.toLongOrNull()
                        conn.disconnect()
                        last = IOException("HTTP $code")
                        Thread.sleep(if (ra != null) (ra * 1000).coerceAtMost(30000) else wait)
                        wait = (wait * 2).coerceAtMost(15000)
                        continue
                    }
                    code >= 400 -> { conn.disconnect(); throw IOException("HTTP $code") }
                }
                val type = conn.contentType
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                try {
                    cached.writeBytes(bytes)
                    typeFile.writeText(type ?: "")
                } catch (_: Exception) {
                }
                return bytes to type
            } catch (e: NotFound) {
                throw e
            } catch (e: InterruptedException) {
                throw e
            } catch (e: IOException) {
                if (e === last && e.message?.contains("막음") == true) throw e
                last = e
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(15000)
            }
        }
        throw last
    }

    /** Keeps the download cache under ~300 MB, oldest first. */
    fun trimCache(c: Context) {
        val files = File(c.cacheDir, "img").listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total < 300L * 1024 * 1024) break
            total -= f.length()
            f.delete()
        }
    }
}
