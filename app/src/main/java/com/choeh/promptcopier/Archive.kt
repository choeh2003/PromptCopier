package com.choeh.promptcopier

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The 보관함: each saved post is a folder inside the app's private storage with
 * meta.json (link, title, prompt, codes) and the image files themselves,
 * so it stays even after the original post is deleted.
 */
object Archive {
    data class Entry(
        val id: String,
        val dir: File,
        val url: String,
        val title: String,
        val prompt: String,
        val time: Long,
        val items: List<GalleryActivity.Item>
    )

    private fun root(c: Context) = File(c.filesDir, "saved").apply { mkdirs() }

    fun list(c: Context): List<Entry> =
        root(c).listFiles()?.mapNotNull { load(it) }?.sortedByDescending { it.time } ?: emptyList()

    fun get(c: Context, id: String): Entry? = load(File(root(c), id))

    fun delete(c: Context, id: String) = File(root(c), id).deleteRecursively()

    fun findByUrl(c: Context, url: String): Entry? = list(c).firstOrNull { it.url == url }

    private fun load(dir: File): Entry? {
        val f = File(dir, "meta.json")
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("items")
            val items = (0 until (arr?.length() ?: 0)).map {
                val x = arr!!.getJSONObject(it)
                val file = x.optString("file")
                val local = if (file.isNotEmpty()) File(dir, file) else null
                val orig = x.optString("orig")
                GalleryActivity.Item(
                    if (local != null && local.exists()) Uri.fromFile(local).toString() else orig,
                    x.optString("label"),
                    x.optBoolean("video"),
                    orig
                )
            }
            Entry(dir.name, dir, o.optString("url"), o.optString("title"), o.optString("prompt"), o.optLong("time"), items)
        } catch (e: Exception) {
            null
        }
    }

    /** Downloads every image and writes the entry. Blocking: call off the main thread. Returns (saved, total). */
    fun save(
        c: Context,
        url: String,
        title: String,
        prompt: String,
        items: List<GalleryActivity.Item>,
        fetch: (String) -> Pair<ByteArray, String?>,
        progress: (Int, Int) -> Unit
    ): Pair<Int, Int> {
        val old = findByUrl(c, url)
        val dir = File(root(c), System.currentTimeMillis().toString()).apply { mkdirs() }
        val arr = JSONArray()
        var ok = 0
        items.forEachIndexed { i, item ->
            var fileName = ""
            try {
                val (bytes, type) = fetch(item.src)
                fileName = "%03d.%s".format(i + 1, extFor(type, item.orig, item.video))
                File(dir, fileName).writeBytes(bytes)
                ok++
            } catch (_: Exception) {
                fileName = ""
            }
            arr.put(
                JSONObject().put("label", item.label).put("orig", item.orig)
                    .put("video", item.video).put("file", fileName)
            )
            progress(i + 1, items.size)
        }
        val meta = JSONObject()
            .put("url", url).put("title", title).put("prompt", prompt)
            .put("time", System.currentTimeMillis()).put("items", arr)
        File(dir, "meta.json").writeText(meta.toString())
        // Replace an older copy of the same post only once the new one is complete.
        old?.dir?.deleteRecursively()
        return ok to items.size
    }

    private fun extFor(type: String?, url: String, video: Boolean): String {
        val m = type?.substringBefore(';')?.trim()?.substringAfter('/', "") ?: ""
        if (m.isNotEmpty() && m.length <= 5 && m.all { it.isLetterOrDigit() }) return m.replace("jpeg", "jpg")
        val e = url.substringBefore('?').substringAfterLast('.', "")
        return if (e.length in 2..5 && e.all { it.isLetterOrDigit() }) e else if (video) "mp4" else "img"
    }
}
