package com.choeh.promptcopier

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout

/** In-app browser. Logging in here lets the copier read pages that need an account. */
class LoginActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val address = EditText(this).apply {
            hint = "사이트 주소"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
        }
        val go = Button(this).apply { text = "이동" }
        bar.addView(address, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(go)

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) address.setText(url)
            }
        }

        fun load() {
            var u = address.text.toString().trim()
            if (u.isEmpty()) return
            if (!u.startsWith("http")) u = "https://$u"
            web.loadUrl(u)
        }
        go.setOnClickListener { load() }
        address.setOnEditorActionListener { _, _, _ -> load(); true }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bar)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        intent.getStringExtra("url")?.let { address.setText(it); load() }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
