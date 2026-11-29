package com.choeh.promptcopier

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The 보관함: each saved post is a folder inside the app's private storage with
 * meta.json (link, title, category, prompt, codes) and the image files themselves,
 * so it stays even after the original post is deleted.
 */
object Archive {
    data class Entry(
        val id: String,
        val dir: File,
        val url: String,
        val title: String,
        val category: String,
        val prompt: String,
        val time: Long,
        val items: List<GalleryActivity.Item>,   // images that exist (saved or still to retry)
        val failed: Int,                          // could not be downloaded yet
        val absent: Int                           // combinations the original never had
    )

    data class SaveResult(val ok: Int, val absent: Int, val failed: Int)

    private fun root(c: Context) = File(c.filesDir, "saved").apply { mkdirs() }
    private fun prefs(c: Context) = c.getSharedPreferences("archive", Context.MODE_PRIVATE)

    fun list(c: Context): List<Entry> =
        root(c).listFiles()?.mapNotNull { load(it) }?.sortedByDescending { it.time } ?: emptyList()

    fun get(c: Context, id: String): Entry? = load(File(root(c), id))

    fun delete(c: Context, id: String) = File(root(c), id).deleteRecursively()

    fun findByUrl(c: Context, url: String): Entry? = list(c).firstOrNull { it.url == url }

    private fun readMeta(dir: File): JSONObject? = try {
        JSONObject(File(dir, "meta.json").readText())
    } catch (e: Exception) {
        null
    }

    private fun writeMeta(dir: File, o: JSONObject) {
        val tmp = File(dir, "meta.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(File(dir, "meta.json"))
    }

    private fun load(dir: File): Entry? {
        val o = readMeta(dir) ?: return null
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = ArrayList<GalleryActivity.Item>()
        var failed = 0
        var absent = 0
        for (k in 0 until arr.length()) {
            val x = arr.getJSONObject(k)
            val status = x.optString("status", if (x.optString("file").isNotEmpty()) "ok" else "fail")
            if (status == "none") { absent++; continue }
            val file = x.optString("file")
            val local = if (file.isNotEmpty()) File(dir, file) else null
            val orig = x.optString("orig")
            val has = local != null && local.exists()
            if (!has) failed++
            items.add(
                GalleryActivity.Item(
                    if (has) Uri.fromFile(local).toString() else orig,
                    x.optString("label"), x.optBoolean("video"), orig
                )
            )
        }
        return Entry(
            dir.name, dir, o.optString("url"), o.optString("title"), o.optString("category"),
            o.optString("prompt"), o.optLong("time"), items, failed, absent
        )
    }

    /** Downloads every image and writes the entry. Blocking: call off the main thread. */
    fun save(
        c: Context,
        url: String,
        title: String,
        category: String,
        prompt: String,
        items: List<GalleryActivity.Item>,
        fetch: (String) -> Pair<ByteArray, String?>,
        progress: (Int, Int) -> Unit
    ): SaveResult {
        val old = findByUrl(c, url)
        val dir = File(root(c), System.currentTimeMillis().toString()).apply { mkdirs() }
        val arr = JSONArray()
        var ok = 0
        var absent = 0
        var failed = 0
        val results = downloadAll(dir, items.indices.toList(), items, fetch, progress)
        items.forEachIndexed { i, item ->
            val x = JSONObject().put("label", item.label).put("orig", item.orig).put("video", item.video)
            when (val r = results[i]) {
                null -> { failed++; x.put("file", "").put("status", "fail") }
                "" -> { absent++; x.put("file", "").put("status", "none") }
                else -> { ok++; x.put("file", r).put("status", "ok") }
            }
            arr.put(x)
        }
        val meta = JSONObject()
            .put("url", url).put("title", title).put("category", category).put("prompt", prompt)
            .put("time", System.currentTimeMillis()).put("items", arr)
        writeMeta(dir, meta)
        addCategory(c, category)
        // Replace an older copy of the same post only once the new one is complete.
        old?.dir?.deleteRecursively()
        return SaveResult(ok, absent, failed)
    }

    /** Tries again the images that failed last time. */
    fun retryFailed(
        c: Context,
        id: String,
        fetch: (String) -> Pair<ByteArray, String?>,
        progress: (Int, Int) -> Unit
    ): SaveResult {
        val dir = File(root(c), id)
        val o = readMeta(dir) ?: return SaveResult(0, 0, 0)
        val arr = o.optJSONArray("items") ?: JSONArray()
        val todo = (0 until arr.length()).filter {
            val x = arr.getJSONObject(it)
            x.optString("status", if (x.optString("file").isNotEmpty()) "ok" else "fail") == "fail"
        }
        var ok = 0
        var absent = 0
        var failed = 0
        val all = (0 until arr.length()).map {
            val x = arr.getJSONObject(it)
            GalleryActivity.Item(x.optString("orig"), x.optString("label"), x.optBoolean("video"), x.optString("orig"))
        }
        val results = downloadAll(dir, todo, all, fetch, progress)
        for (k in todo) {
            val x = arr.getJSONObject(k)
            when (val r = results[k]) {
                null -> failed++
                "" -> { absent++; x.put("status", "none") }
                else -> { ok++; x.put("file", r).put("status", "ok") }
            }
        }
        writeMeta(dir, o)
        return SaveResult(ok, absent, failed)
    }

    /** Downloads several images at once. Result per index: file name, "" (not in the original) or null (failed). */
    private fun downloadAll(
        dir: File,
        indices: List<Int>,
        items: List<GalleryActivity.Item>,
        fetch: (String) -> Pair<ByteArray, String?>,
        progress: (Int, Int) -> Unit
    ): Array<String?> {
        val out = arrayOfNulls<String>(items.size)
        if (indices.isEmpty()) return out
        val pool = Executors.newFixedThreadPool(6)
        val done = AtomicInteger()
        for (i in indices) {
            pool.execute {
                out[i] = download(dir, i, items[i], fetch)
                progress(done.incrementAndGet(), indices.size)
            }
        }
        pool.shutdown()
        pool.awaitTermination(6, TimeUnit.HOURS)
        return out
    }

    /** Returns the file name, "" if the original does not have this image, or null on failure. */
    private fun download(dir: File, i: Int, item: GalleryActivity.Item, fetch: (String) -> Pair<ByteArray, String?>): String? =
        try {
            val (bytes, type) = fetch(item.src)
            val name = "%03d.%s".format(i + 1, extFor(type, item.orig, item.video))
            File(dir, name).writeBytes(bytes)
            name
        } catch (e: Web.NotFound) {
            ""
        } catch (e: Exception) {
            null
        }

    fun update(c: Context, id: String, title: String? = null, category: String? = null) {
        val dir = File(root(c), id)
        val o = readMeta(dir) ?: return
        if (title != null) o.put("title", title.trim())
        if (category != null) { o.put("category", category.trim()); addCategory(c, category) }
        writeMeta(dir, o)
    }

    // ---- categories ----

    fun categories(c: Context): List<String> {
        val set = LinkedHashSet<String>()
        try {
            val arr = JSONArray(prefs(c).getString("categories", "[]"))
            for (i in 0 until arr.length()) set.add(arr.getString(i))
        } catch (_: Exception) {
        }
        list(c).forEach { if (it.category.isNotBlank()) set.add(it.category) }
        return set.filter { it.isNotBlank() }
    }

    private fun saveCategories(c: Context, list: Collection<String>) =
        prefs(c).edit().putString("categories", JSONArray(list.filter { it.isNotBlank() }.distinct()).toString()).apply()

    fun addCategory(c: Context, name: String) {
        val n = name.trim()
        if (n.isEmpty()) return
        val cur = categories(c)
        if (n !in cur) saveCategories(c, cur + n)
    }

    fun renameCategory(c: Context, old: String, new: String) {
        val n = new.trim()
        if (n.isEmpty()) return
        list(c).filter { it.category == old }.forEach { update(c, it.id, category = n) }
        saveCategories(c, categories(c).map { if (it == old) n else it })
    }

    /** Posts in the category stay, they just become 미분류. */
    fun deleteCategory(c: Context, name: String) {
        list(c).filter { it.category == name }.forEach { update(c, it.id, category = "") }
        saveCategories(c, categories(c).filter { it != name })
    }

    private fun extFor(type: String?, url: String, video: Boolean): String {
        val m = type?.substringBefore(';')?.trim()?.substringAfter('/', "") ?: ""
        if (m.isNotEmpty() && m.length <= 5 && m.all { it.isLetterOrDigit() }) return m.replace("jpeg", "jpg")
        val e = url.substringBefore('?').substringAfterLast('.', "")
        return if (e.length in 2..5 && e.all { it.isLetterOrDigit() }) e else if (video) "mp4" else "img"
    }
}
