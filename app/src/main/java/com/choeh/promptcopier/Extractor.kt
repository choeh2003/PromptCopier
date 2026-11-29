package com.choeh.promptcopier

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.HttpURLConnection
import java.net.URL

data class Extracted(val text: String, val method: String)

object Extractor {
    const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    /** Text shorter than this from a plain download triggers the WebView (JavaScript) fallback. */
    const val MIN_GOOD = 150

    /** Post-body containers of common boards/blogs (Arca Live first). Comments and post lists live outside these. */
    val CONTENT_SELECTORS = listOf(
        ".article-body .article-content", ".article-content", ".fr-view",
        ".se-main-container", "#postViewArea", ".post-content", ".entry-content", ".post-body",
        ".article_view", ".write_div", ".xe_content", ".view_content", "#article_content", ".tt_article_useless_p_margin"
    )

    private val URL_RE = Regex("""https?://[^\s<>"'`]+""")

    // Keys that usually hold a character's prompt, in priority order.
    private val KEY_PRIORITY = listOf(
        "prompt", "system", "persona", "personality", "description", "desc",
        "scenario", "setting", "world", "lore", "instruction", "profile",
        "greeting", "first_mes", "firstmessage", "first_message", "intro",
        "example", "detail"
    )
    private val SKIP_KEYS = Regex("(?i)(url|image|img|avatar|thumbnail|token|id$|hash|css|class|style|href|src)")

    fun findUrl(text: String?): String? {
        if (text == null) return null
        return URL_RE.find(text)?.value?.trimEnd('.', ',', ')', ']', '}', '>', '"', '\'')
    }

    fun download(url: String, ua: String = UA, cookies: ((String) -> String?)? = null): String {
        var current = url
        repeat(5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", ua)
            cookies?.invoke(current)?.let { if (it.isNotBlank()) conn.setRequestProperty("Cookie", it) }
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
            conn.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.8")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw Exception("redirect without location")
                current = URL(URL(current), loc).toString()
                conn.disconnect()
                return@repeat
            }
            if (code >= 400) throw Exception("HTTP $code")
            val ct = conn.contentType ?: ""
            val cs = Regex("(?i)charset=([\\w-]+)").find(ct)?.groupValues?.get(1) ?: "UTF-8"
            val body = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            return try {
                String(body, java.nio.charset.Charset.forName(cs))
            } catch (e: Exception) {
                String(body, Charsets.UTF_8)
            }
        }
        throw Exception("too many redirects")
    }

    fun fromHtml(html: String, url: String, selector: String?): Extracted {
        val trimmed = html.trimStart()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            fromJson(trimmed)?.let { return Extracted(it, "JSON") }
        }

        val doc = Jsoup.parse(html, url)

        if (!selector.isNullOrBlank()) {
            try {
                val els = doc.select(selector)
                if (els.isNotEmpty()) {
                    val t = clean(els.joinToString("\n\n") { htmlToText(it) })
                    if (t.isNotBlank()) return Extracted(t, "사이트 규칙")
                }
            } catch (_: Exception) {
            }
        }

        for (sel in CONTENT_SELECTORS) {
            val el = try { doc.select(sel).toList() } catch (e: Exception) { null }
                ?.filter { it.text().length >= 30 }?.maxByOrNull { it.text().length } ?: continue
            val t = clean(htmlToText(el))
            if (t.isNotBlank()) return Extracted(t, "본문")
        }

        var bestJson: String? = null
        for (s in doc.select("script#__NEXT_DATA__, script[type=application/json], script[type=application/ld+json]")) {
            val found = fromJson(s.data()) ?: continue
            if (bestJson == null || found.length > bestJson.length) bestJson = found
        }
        if (bestJson != null && bestJson.length >= 80) return Extracted(bestJson, "페이지 데이터")

        val meta = doc.select("meta[property=og:description], meta[name=description]")
            .map { it.attr("content") }.maxByOrNull { it.length } ?: ""

        doc.select("script, style, noscript, nav, header, footer, aside, form, svg, button, iframe").remove()
        val candidates = doc.select("article, main, [role=main]")
        val root: Element? = candidates.maxByOrNull { it.text().length } ?: doc.body()
        val body = if (root != null) clean(htmlToText(root)) else ""

        return when {
            body.length >= MIN_GOOD -> Extracted(body, "본문")
            meta.length > body.length -> Extracted(clean(meta), "요약")
            else -> Extracted(body, "본문")
        }
    }

    fun renderScript(selector: String?): String {
        val selJs = if (selector.isNullOrBlank()) "null" else JSONObject.quote(selector)
        val knownJs = JSONArray(CONTENT_SELECTORS).toString()
        return """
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
              return JSON.stringify({ sel: t, main: m, next: n ? n.textContent : '', body: document.body ? document.body.innerText : '', title: document.title || '' });
            })()
        """.trimIndent()
    }

    /** Result of the WebView script: {"sel": "...", "next": "...", "body": "..."} */
    fun fromRendered(raw: String): Extracted {
        val o = JSONObject(raw)
        val sel = clean(o.optString("sel"))
        if (sel.isNotBlank()) return Extracted(sel, "사이트 규칙")
        val main = clean(o.optString("main"))
        if (main.length >= 30) return Extracted(main, "본문")
        val next = o.optString("next")
        if (next.isNotBlank()) {
            fromJson(next)?.let { if (it.length >= 80) return Extracted(it, "페이지 데이터") }
        }
        return Extracted(clean(o.optString("body")), "화면 텍스트")
    }

    /** Walks any JSON and pulls out the long text fields whose keys look prompt-related. */
    fun fromJson(raw: String): String? {
        val root = try {
            JSONTokener(raw).nextValue()
        } catch (e: Exception) {
            return null
        }
        val found = mutableListOf<Pair<String, String>>()
        walk(root, "", found, 0)
        if (found.isEmpty()) return null

        val seen = HashSet<String>()
        val unique = found.filter { seen.add(it.second.trim()) }
        val ranked = unique.sortedWith(
            compareBy<Pair<String, String>> { priority(it.first) }.thenByDescending { it.second.length }
        ).take(8)

        if (ranked.size == 1) return clean(ranked[0].second)
        return clean(ranked.joinToString("\n\n") { "[${it.first}]\n${it.second.trim()}" })
    }

    private fun priority(key: String): Int {
        val k = key.lowercase().replace("-", "_")
        val i = KEY_PRIORITY.indexOfFirst { k.contains(it) }
        return if (i < 0) 999 else i
    }

    private fun walk(node: Any?, key: String, out: MutableList<Pair<String, String>>, depth: Int) {
        if (depth > 40 || out.size > 200) return
        when (node) {
            is JSONObject -> {
                val it = node.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    walk(node.opt(k), k, out, depth + 1)
                }
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), key, out, depth + 1)
            is String -> {
                if (key.isEmpty() || priority(key) == 999 || SKIP_KEYS.containsMatchIn(key)) return
                val v = node.trim()
                if (v.length < 30) return
                if (v.startsWith("http")) return
                if (!v.contains(' ') && !v.contains('\n')) return
                out.add(key to v)
            }
        }
    }

    private fun htmlToText(el: Element): String {
        val c = el.clone()
        c.select("br").append("\\n")
        c.select("p, div, li, h1, h2, h3, h4, h5, h6, pre, blockquote, tr, section").prepend("\\n")
        return c.text().replace("\\n", "\n")
    }

    fun clean(s: String): String =
        s.replace("\r", "")
            .lines().joinToString("\n") { it.trim() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
}
