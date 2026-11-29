package com.choeh.promptcopier

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Invisible screen that grabs a link (from the share menu, an extra, or the clipboard),
 * pulls the prompt text out of the page and puts it on the clipboard.
 * Android only lets the app that has focus read the clipboard, which is why the
 * floating button opens this briefly instead of reading it in the background.
 */
class FetchActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var finished = false
    private var webView: WebView? = null
    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)

        val direct = when {
            intent?.action == Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> intent?.getStringExtra(EXTRA_URL)
        }
        if (direct != null) {
            started = true
            val url = Extractor.findUrl(direct)
            if (url == null) fail("링크를 찾지 못했어요") else start(url)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        val url = Extractor.findUrl(text)
        if (url == null) fail("복사된 링크가 없어요. 링크를 먼저 복사해 주세요") else start(url)
    }

    private fun start(url: String) {
        toast("가져오는 중…")
        val selector = Store.selectorFor(this, url)
        val ua = Web.userAgent(this)
        Thread {
            val result = try {
                val html = Extractor.download(url, ua) { Web.cookiesFor(it) }
                Extractor.fromHtml(html, url, selector).takeUnless { Web.looksBlocked(it.text) }
            } catch (e: Exception) {
                null
            }
            main.post {
                if (result != null && result.text.length >= Extractor.MIN_GOOD) done(url, result)
                else renderWithWebView(url, selector, result)
            }
        }.start()
    }

    /** Fallback for pages that build their content with JavaScript (or need the login made in LoginActivity). */
    private fun renderWithWebView(url: String, selector: String?, plain: Extracted?) {
        if (finished) return
        val wv = WebView(this)
        webView = wv
        wv.alpha = 0f
        root.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        Web.setup(wv, this)

        val selJs = if (selector.isNullOrBlank()) "null" else JSONObject.quote(selector)
        val knownJs = org.json.JSONArray(Extractor.CONTENT_SELECTORS).toString()
        val script = """
            (function(){
              var sel = $selJs, t = '';
              if (sel) { try { t = Array.prototype.map.call(document.querySelectorAll(sel), function(e){ return e.innerText; }).join('\n\n'); } catch(e) {} }
              var known = $knownJs, m = '';
              for (var i = 0; i < known.length && !m; i++) {
                try {
                  var best = '';
                  document.querySelectorAll(known[i]).forEach(function(e){ var x = e.innerText || ''; if (x.trim().length >= 30 && x.length > best.length) best = x; });
                  m = best;
                } catch(e) {}
              }
              var n = document.getElementById('__NEXT_DATA__');
              return JSON.stringify({ sel: t, main: m, next: n ? n.textContent : '', body: document.body ? document.body.innerText : '' });
            })()
        """.trimIndent()

        var tries = 0
        var scheduled = false
        lateinit var grab: Runnable
        grab = Runnable {
            if (finished) return@Runnable
            tries++
            wv.evaluateJavascript(script) { raw ->
                val r = try {
                    Extractor.fromRendered(JSONTokener(raw).nextValue() as String)
                } catch (e: Exception) {
                    null
                }
                val blocked = r == null || Web.looksBlocked(r.text)
                when {
                    // Security check pages ("Just a moment…") often clear themselves after a few seconds.
                    blocked && tries < 6 -> main.postDelayed(grab, 2500)
                    blocked -> blockedBySite(url, plain)
                    else -> {
                        val best = listOfNotNull(r, plain).maxByOrNull { it.text.length }
                        if (best != null && best.text.isNotBlank()) done(url, best)
                        else fail("프롬프트를 찾지 못했어요")
                    }
                }
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, u: String?) {
                if (scheduled) return
                scheduled = true
                main.postDelayed(grab, 3000)
            }
        }
        // Safety net if the page never finishes loading.
        main.postDelayed({ if (!scheduled) { scheduled = true; grab.run() } }, 20000)
        wv.loadUrl(url)
    }

    /** The site showed a block/check page. Open it in the in-app browser so the person can get through once. */
    private fun blockedBySite(url: String, plain: Extracted?) {
        if (plain != null && plain.text.length >= 80 && !Web.looksBlocked(plain.text)) {
            done(url, plain)
            return
        }
        toast("사이트가 막았어요. 열리는 화면에서 로그인한 뒤 뒤로 가기 → 📋을 다시 눌러주세요")
        val host = try { java.net.URL(url).host } catch (e: Exception) { "" }
        val target = if (host.endsWith("arca.live")) "https://arca.live/u/login" else url
        startActivity(Intent(this, LoginActivity::class.java).putExtra("url", target))
        close()
    }

    private fun done(url: String, r: Extracted) {
        if (finished) return
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("prompt", r.text))
        Store.addHistory(this, url, r.text)
        toast("복사 완료 · ${r.text.length}자 (${r.method})")
        close()
    }

    private fun fail(msg: String) {
        toast(msg)
        close()
    }

    private fun close() {
        finished = true
        main.removeCallbacksAndMessages(null)
        webView?.let {
            it.stopLoading()
            root.removeView(it)
            it.destroy()
        }
        webView = null
        finish()
        overridePendingTransition(0, 0)
    }

    private fun toast(msg: String) = Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        if (!finished) {
            finished = true
            main.removeCallbacksAndMessages(null)
            webView?.destroy()
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
