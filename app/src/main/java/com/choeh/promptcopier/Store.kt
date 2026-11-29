package com.choeh.promptcopier

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(val url: String, val text: String, val time: Long)

object Store {
    private const val MAX_HISTORY = 30

    private fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("prompt_copier", Context.MODE_PRIVATE)

    fun addHistory(c: Context, url: String, text: String) {
        val old = history(c).filter { it.url != url }
        val list = (listOf(HistoryItem(url, text, System.currentTimeMillis())) + old).take(MAX_HISTORY)
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("url", it.url).put("text", it.text).put("time", it.time))
        }
        prefs(c).edit().putString("history", arr.toString()).apply()
    }

    fun history(c: Context): List<HistoryItem> {
        val raw = prefs(c).getString("history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                HistoryItem(o.optString("url"), o.optString("text"), o.optLong("time"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun clearHistory(c: Context) = prefs(c).edit().remove("history").apply()

    /** Lines like:  example.com = .prompt-box  */
    fun rules(c: Context): String = prefs(c).getString("rules", "") ?: ""

    fun setRules(c: Context, rules: String) = prefs(c).edit().putString("rules", rules).apply()

    fun selectorFor(c: Context, url: String): String? {
        val host = try {
            java.net.URI(url).host?.lowercase() ?: return null
        } catch (e: Exception) {
            return null
        }
        for (line in rules(c).lines()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val domain = line.substring(0, idx).trim().lowercase().removePrefix("www.")
            val selector = line.substring(idx + 1).trim()
            if (domain.isEmpty() || selector.isEmpty()) continue
            if (host == domain || host.endsWith(".$domain")) return selector
        }
        return null
    }

    fun bubbleY(c: Context): Int = prefs(c).getInt("bubble_y", 400)
    fun setBubbleY(c: Context, v: Int) = prefs(c).edit().putInt("bubble_y", v).apply()
    fun bubbleLeft(c: Context): Boolean = prefs(c).getBoolean("bubble_left", false)
    fun setBubbleLeft(c: Context, v: Boolean) = prefs(c).edit().putBoolean("bubble_left", v).apply()

    /** Puts text on the clipboard and remembers it, so our own copy is never mistaken for a new link. */
    fun copyOwn(c: Context, text: String) {
        val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("prompt", text))
        prefs(c).edit().putInt("own_copy", text.trim().hashCode()).apply()
    }

    fun isOwnCopy(c: Context, text: String?): Boolean =
        text != null && prefs(c).contains("own_copy") && prefs(c).getInt("own_copy", 0) == text.trim().hashCode()

    fun trimOn(c: Context): Boolean = prefs(c).getBoolean("trim_on", true)
    fun setTrimOn(c: Context, v: Boolean) = prefs(c).edit().putBoolean("trim_on", v).apply()
    fun startMark(c: Context): String = prefs(c).getString("start_mark", "") ?: ""
    fun endMark(c: Context): String = prefs(c).getString("end_mark", "") ?: ""
    fun setMarks(c: Context, start: String, end: String) =
        prefs(c).edit().putString("start_mark", start.trim()).putString("end_mark", end.trim()).apply()
}
