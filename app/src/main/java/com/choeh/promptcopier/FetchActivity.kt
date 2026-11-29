package com.choeh.promptcopier

import android.annotation.SuppressLint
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
        Thread {
            val result = try {
                val html = Extractor.download(url)
                Extractor.fromHtml(html, url, selector)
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
    @SuppressLint("SetJavaScriptEnabled")
    private fun renderWithWebView(url: String, selector: String?, plain: Extracted?) {
        if (finished) return
        val wv = WebView(this)
        webView = wv
        wv.alpha = 0f
        root.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true

        val selJs = if (selector.isNullOrBlank()) "null" else JSONObject.quote(selector)
        val script = """
            (function(){
              var sel = $selJs, t = '';
              if (sel) { try { t = Array.prototype.map.call(document.querySelectorAll(sel), function(e){ return e.innerText; }).join('\n\n'); } catch(e) {} }
              var n = document.getElementById('__NEXT_DATA__');
              return JSON.stringify({ sel: t, next: n ? n.textContent : '', body: document.body ? document.body.innerText : '' });
            })()
        """.trimIndent()

        var scheduled = false
        val grab = Runnable {
            if (finished) return@Runnable
            wv.evaluateJavascript(script) { raw ->
                val r = try {
                    val s = JSONTokener(raw).nextValue() as String
                    Extractor.fromRendered(s)
                } catch (e: Exception) {
                    null
                }
                val best = listOfNotNull(r, plain).maxByOrNull { it.text.length }
                if (best != null && best.text.isNotBlank()) done(url, best)
                else fail("프롬프트를 찾지 못했어요")
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, u: String?) {
                if (scheduled) return
                scheduled = true
                main.postDelayed(grab, 3500)
            }
        }
        // Safety net if the page never finishes loading.
        main.postDelayed({ if (!scheduled) { scheduled = true; grab.run() } }, 20000)
        wv.loadUrl(url)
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
