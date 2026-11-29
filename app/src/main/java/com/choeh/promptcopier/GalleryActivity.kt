package com.choeh.promptcopier

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Paste a link → shows every image in the post with the text (situation code) written next to it. */
class GalleryActivity : Activity() {
    data class Item(val src: String, val label: String, val video: Boolean, val orig: String = src)

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
    private val saver = Executors.newSingleThreadExecutor()
    private var absentCount = 0
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private lateinit var urlBox: EditText
    private lateinit var info: TextView
    private lateinit var grid: LinearLayout
    private lateinit var loginBtn: Button
    private lateinit var retryBtn: Button
    private lateinit var promptStatus: TextView
    private lateinit var promptText: TextView
    private var prompt = ""
    private lateinit var web: WebView
    private var items: List<Item> = emptyList()
    private var pageUrl = ""
    private var token = 0
    private var scheduled = false
    private var triedClipboard = false
    private var phase = 0            // 0 = the post, 1 = the output-format link found in it
    private var formatUrl = ""
    private var pendingItems: List<Item> = emptyList()
    private var pageTitle = ""
    private var savedMode = false     // showing an entry from the 보관함 (no network needed)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "프롬프트 복사기"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(6), dp(8), 0) }
        urlBox = EditText(this).apply {
            hint = "글 링크 붙여넣기"
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> loadFromBox(); true }
        }
        bar.addView(urlBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply { text = "불러오기"; setOnClickListener { loadFromBox() } })
        bar.addView(Button(this).apply {
            text = "메뉴"
            setOnClickListener { v ->
                val menu = android.widget.PopupMenu(this@GalleryActivity, v)
                menu.menu.add(0, 1, 0, "보관함")
                menu.menu.add(0, 2, 1, "설정")
                menu.setOnMenuItemClickListener {
                    val target = if (it.itemId == 1) LibraryActivity::class.java else MainActivity::class.java
                    startActivity(Intent(this@GalleryActivity, target))
                    true
                }
                menu.show()
            }
        })
        root.addView(bar)

        val promptPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setBackgroundColor(0x0F000000)
        }
        val promptRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        promptStatus = TextView(this).apply { text = "프롬프트: -"; textSize = 14f; setTypeface(typeface, Typeface.BOLD) }
        promptRow.addView(promptStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        promptRow.addView(Button(this).apply {
            text = "다시 복사"; textSize = 12f
            setOnClickListener { if (prompt.isNotBlank()) { Store.copyOwn(this@GalleryActivity, prompt); toast("프롬프트 복사했어요") } }
        })
        promptRow.addView(Button(this).apply {
            text = "펼치기"; textSize = 12f
            setOnClickListener {
                val open = promptText.maxLines != Int.MAX_VALUE
                promptText.maxLines = if (open) Int.MAX_VALUE else 4
                text = if (open) "접기" else "펼치기"
            }
        })
        promptPanel.addView(promptRow)
        promptText = TextView(this).apply { textSize = 13f; maxLines = 4; setTextIsSelectable(true) }
        promptPanel.addView(promptText)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), 0, dp(8), 0) }
        fun action(t: String, f: () -> Unit) = Button(this).apply { text = t; textSize = 13f; setOnClickListener { f() } }
            .also { actions.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        action("코드 전체 복사") { copyAll(false) }
        action("코드+주소 복사") { copyAll(true) }
        action("사진첩 저장") { saveAll() }
        action("보관하기") { archive() }
        root.addView(actions)

        info = TextView(this).apply { setPadding(dp(12), dp(4), dp(12), dp(4)); textSize = 13f }
        root.addView(info)
        loginBtn = Button(this).apply {
            text = "이 사이트에 로그인하기"
            visibility = View.GONE
            setOnClickListener {
                startActivity(Intent(this@GalleryActivity, LoginActivity::class.java).putExtra("url", loginUrlFor(pageUrl)))
            }
        }
        root.addView(loginBtn)
        retryBtn = Button(this).apply { text = "못 받은 이미지 다시 받기"; visibility = View.GONE }
        root.addView(retryBtn)

        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6), 0, dp(6), dp(24)) }
        val scrollContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scrollContent.addView(promptPanel)
        scrollContent.addView(grid)
        root.addView(ScrollView(this).apply { addView(scrollContent) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        web = WebView(this)
        Web.setup(web, this)
        web.alpha = 0f
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url == null || url == "about:blank" || scheduled) return
                scheduled = true
                val t = token
                main.postDelayed({ if (phase == 0) extract(t, 1) else extractFormat(t, 1) }, 2500)
            }
        }
        root.addView(web, LinearLayout.LayoutParams(dp(2), dp(2)))
        setContentView(root)

        val shared = if (intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else intent?.getStringExtra("url")
        val savedId = intent?.getStringExtra("saved")
        if (savedId != null) { triedClipboard = true; openSaved(savedId) }
        else Extractor.findUrl(shared)?.let { triedClipboard = true; urlBox.setText(it); load(it) }
        if (pageUrl.isEmpty()) info.text = "링크를 복사해 두고 앱을 열면 프롬프트 복사 + 이미지 목록을 한 번에 보여줘요.\n처음이면 [설정]에서 권한부터 켜 주세요."
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || savedMode) return
        if (triedClipboard && pageUrl.isNotEmpty() && items.isEmpty() && prompt.isEmpty()) return
        triedClipboard = true
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        if (Store.isOwnCopy(this, text)) return
        val url = Extractor.findUrl(text) ?: return
        if (url == pageUrl) return
        urlBox.setText(url)
        load(url)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.getStringExtra("saved")?.let { openSaved(it); return }
        val shared = if (intent?.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else intent?.getStringExtra("url")
        Extractor.findUrl(shared)?.let { if (it != pageUrl) { urlBox.setText(it); load(it) } }
    }

    override fun onRestart() {
        super.onRestart()
        // Coming back from the login screen: try again.
        if (pageUrl.isNotEmpty() && items.isEmpty() && prompt.isEmpty()) load(pageUrl)
    }

    private fun loadFromBox() {
        val u = Extractor.findUrl(urlBox.text.toString()) ?: urlBox.text.toString().trim().let {
            if (it.isEmpty()) return else "https://$it"
        }
        load(u)
    }

    private fun load(url: String) {
        pageUrl = url
        savedMode = false
        pageTitle = ""
        retryBtn.visibility = View.GONE
        phase = 0
        pendingItems = emptyList()
        token++
        scheduled = false
        items = emptyList()
        prompt = ""
        promptStatus.text = "프롬프트: 가져오는 중…"
        promptText.text = ""
        grid.removeAllViews()
        loginBtn.visibility = View.GONE
        info.text = "불러오는 중…"
        web.stopLoading()
        web.loadUrl(url)
        val t = token
        main.postDelayed({ if (t == token && phase == 0 && !scheduled) { scheduled = true; extract(t, 1) } }, 20000)
    }

    private fun loginUrlFor(url: String): String {
        val host = try { URL(url).host } catch (e: Exception) { "" }
        return if (host.endsWith("arca.live")) "https://arca.live/u/login" else url
    }

    /** Reads the post text first: copies the prompt and builds the image list from its output format. */
    private fun extract(t: Int, tries: Int) {
        if (t != token || isFinishing) return
        web.evaluateJavascript(Extractor.renderScript(Store.selectorFor(this, pageUrl))) { raw ->
            if (t != token) return@evaluateJavascript
            val o = try { JSONObject(JSONTokener(raw).nextValue() as String) } catch (e: Exception) { null }
            val r = try { o?.let { Extractor.fromRendered(it.toString()) } } catch (e: Exception) { null }
            val blocked = o != null && o.optString("main").isBlank() && Web.looksBlocked(o.optString("body"))
            if (o != null && pageTitle.isEmpty()) pageTitle = o.optString("title")
            when {
                o == null -> { info.text = "페이지를 읽지 못했어요" }
                blocked && tries < 5 -> main.postDelayed({ extract(t, tries + 1) }, 2500)
                blocked -> {
                    info.text = "사이트가 막았어요. 로그인이 필요할 수 있어요. 로그인 후 돌아오면 다시 불러와요."
                    promptStatus.text = "프롬프트: 사이트가 막음"
                    loginBtn.visibility = View.VISIBLE
                }
                (r == null || r.text.length < 30) && tries < 3 -> main.postDelayed({ extract(t, tries + 1) }, 2500)
                r == null || r.text.isBlank() -> {
                    promptStatus.text = "프롬프트: 찾지 못했어요"
                    pageImages(t, null)
                }
                else -> {
                    usePrompt(r!!.text)
                    val found = ImageCodes.parse(r!!.text)
                    when {
                        found.formatLinks.isNotEmpty() -> {
                            pendingItems = found.items
                            followFormat(t, found.formatLinks.first())
                        }
                        found.items.isNotEmpty() -> show(found.items, "출력 형식")
                        found.missing.isNotEmpty() -> {
                            info.text = "출력 양식 주소는 찾았는데 코드 목록을 못 찾았어요"
                            askCodes(found.missing.first())
                        }
                        else -> pageImages(t, null)
                    }
                }
            }
            Unit
        }
    }

    /** The output format is kept behind a link: open it and collect the images and codes there. */
    private fun followFormat(t: Int, link: String) {
        if (t != token) return
        phase = 1
        formatUrl = link
        scheduled = false
        info.text = "출력 양식 링크 여는 중…\n$link"
        web.loadUrl(link)
        main.postDelayed({ if (t == token && phase == 1 && !scheduled) { scheduled = true; extractFormat(t, 1) } }, 20000)
    }

    private fun extractFormat(t: Int, tries: Int) {
        if (t != token || isFinishing) return
        web.evaluateJavascript(Extractor.renderScript(null)) { raw ->
            if (t != token) return@evaluateJavascript
            val o = try { JSONObject(JSONTokener(raw).nextValue() as String) } catch (e: Exception) { null }
            val text = o?.optString("main").orEmpty().ifBlank { o?.optString("body").orEmpty() }
            val parsed = ImageCodes.parse(text)
            when {
                parsed.items.isNotEmpty() -> show(parsed.items, "출력 양식 링크")
                tries < 3 -> main.postDelayed({ extractFormat(t, tries + 1) }, 2500)
                else -> formatPageImages(t, parsed.missing.firstOrNull())
            }
            Unit
        }
    }

    private fun formatPageImages(t: Int, template: ImageCodes.Template?) {
        web.evaluateJavascript(JS) { raw ->
            if (t != token) return@evaluateJavascript
            val o = try { JSONObject(JSONTokener(raw).nextValue() as String) } catch (e: Exception) { null }
            val list = o?.optJSONArray("items")
            val found = (0 until (list?.length() ?: 0)).map {
                val x = list!!.getJSONObject(it)
                Item(x.optString("src"), x.optString("label"), x.optBoolean("video"))
            }
            when {
                found.isNotEmpty() -> show(found, "출력 양식 링크")
                pendingItems.isNotEmpty() -> show(pendingItems, "출력 형식")
                else -> { info.text = "출력 양식 링크에서도 이미지를 찾지 못했어요\n$formatUrl" }
            }
            if (found.isEmpty() && template != null) askCodes(template)
        }
    }

    private fun usePrompt(full: String) {
        val text = PromptTrim.apply(this, full)
        prompt = text
        Store.copyOwn(this, text)
        Store.addHistory(this, pageUrl, text)
        promptStatus.text = "프롬프트 ${text.length}자 복사됨 ✅"
        promptText.text = text
    }

    /** Fallback when the output format has no image links: images placed in the post itself. */
    private fun pageImages(t: Int, template: ImageCodes.Template?) {
        web.evaluateJavascript(JS) { raw ->
            if (t != token) return@evaluateJavascript
            val o = try { JSONObject(JSONTokener(raw).nextValue() as String) } catch (e: Exception) { null }
            val list = o?.optJSONArray("items")
            val found = (0 until (list?.length() ?: 0)).map {
                val x = list!!.getJSONObject(it)
                Item(x.optString("src"), x.optString("label"), x.optBoolean("video"))
            }
            if (found.isNotEmpty()) show(found, "글 속") else info.text = "출력 형식에서 이미지 링크를 찾지 못했어요"
            if (template != null) askCodes(template)
        }
    }

    /** A link template was found but not its code lists: let the person type the codes for each slot. */
    private fun askCodes(tpl: ImageCodes.Template) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val boxes = tpl.names.map { name ->
            col.addView(TextView(this).apply { text = name.trim('{', '}', '[', ']', '<', '>'); setTypeface(typeface, Typeface.BOLD) })
            EditText(this).apply { hint = "쉼표로 구분 (예: 웃음, 슬픔)"; minLines = 1 }.also { col.addView(it) }
        }
        AlertDialog.Builder(this)
            .setTitle("코드 목록을 적어 주세요")
            .setMessage("이미지 주소 틀:\n${tpl.url}")
            .setView(col)
            .setPositiveButton("불러오기") { _, _ ->
                val lists = boxes.map { b ->
                    b.text.split(Regex("[,\\n/|]")).map { it.trim() }.filter { it.isNotEmpty() }.map { ImageCodes.Code(it, "") }
                }
                if (lists.all { it.isNotEmpty() }) show(ImageCodes.expand(tpl, lists), "출력 형식")
                else toast("모든 칸에 코드를 적어 주세요")
            }
            .setNegativeButton("닫기", null)
            .show()
    }

    private fun show(list: List<Item>, source: String) {
        items = list
        absentCount = 0
        val labeled = list.count { it.label.isNotBlank() }
        info.text = "$source 이미지 ${list.size}개 · 코드 있는 것 ${labeled}개   (눌러서 복사/저장)"
        grid.removeAllViews()
        var row: LinearLayout? = null
        list.forEachIndexed { i, item ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row)
            }
            row!!.addView(cell(i, item), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        if (list.size % 2 == 1) row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
    }

    private fun cell(i: Int, item: Item): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x115B4BDB)
            setPadding(dp(4), dp(4), dp(4), dp(6))
        }
        val img = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            minimumHeight = dp(120)
            setBackgroundColor(0x11000000)
        }
        box.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val label = TextView(this).apply {
            text = "#${i + 1}  " + item.label.ifBlank { "(코드 없음)" } + if (item.video) "  ▶영상" else ""
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.START
            setPadding(dp(2), dp(4), dp(2), 0)
        }
        box.addView(label)
        box.setOnClickListener { options(i, item) }
        loadThumb(item, img, label, box)
        return box
    }

    private fun loadThumb(item: Item, iv: ImageView, label: TextView, box: View) {
        cache.get(item.src)?.let { iv.setImageBitmap(it); return }
        if (item.video) return
        val t = token
        pool.execute {
            var absent = false
            val bmp = try {
                val bytes = fetchBytes(item.src).first
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 480) sample *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            } catch (e: Web.NotFound) {
                absent = true
                null
            } catch (e: Exception) {
                null
            }
            if (bmp != null) cache.put(item.src, bmp)
            main.post {
                if (t != token) return@post
                if (bmp != null) iv.setImageBitmap(bmp)
                else if (absent) {
                    // The original never had this combination: hide it.
                    box.visibility = View.GONE
                    absentCount++
                    info.text = info.text.toString().substringBefore("\n") + "\n원본에 없는 조합 ${absentCount}개는 숨겼어요"
                } else label.text = label.text.toString() + "\n⚠ 이미지를 못 불러왔어요 (눌러서 주소 복사)"
            }
        }
    }

    private fun fetchBytes(src: String): Pair<ByteArray, String?> {
        if (src.startsWith("file:")) {
            val f = java.io.File(Uri.parse(src).path ?: throw Exception("bad path"))
            val ext = f.extension.lowercase()
            val type = when (ext) { "jpg", "jpeg" -> "image/jpeg"; "mp4" -> "video/mp4"; "img" -> null; else -> "image/$ext" }
            return f.readBytes() to type
        }
        // Image servers (r2.dev etc.) refuse bursts of requests: wait and retry instead of giving up.
        var wait = 1500L
        var last: Exception = Exception("failed")
        repeat(6) {
            try {
                val conn = URL(src).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", Web.userAgent(this))
                conn.setRequestProperty("Referer", pageUrl)
                Web.cookiesFor(src)?.let { if (it.isNotBlank()) conn.setRequestProperty("Cookie", it) }
                val code = conn.responseCode
                when {
                    code == 404 || code == 410 -> { conn.disconnect(); throw Web.NotFound(code) }
                    code == 429 || code >= 500 || code == 403 -> {
                        val ra = conn.getHeaderField("Retry-After")?.toLongOrNull()
                        conn.disconnect()
                        last = Exception("HTTP $code")
                        Thread.sleep(if (ra != null) (ra * 1000).coerceAtMost(30000) else wait)
                        wait = (wait * 2).coerceAtMost(20000)
                        return@repeat
                    }
                    code >= 400 -> { conn.disconnect(); throw Exception("HTTP $code") }
                }
                val type = conn.contentType
                val bytes = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                return bytes to type
            } catch (e: Web.NotFound) {
                throw e
            } catch (e: InterruptedException) {
                throw e
            } catch (e: java.io.IOException) {
                last = e
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(20000)
            }
        }
        throw last
    }

    private fun options(i: Int, item: Item) {
        val choices = arrayOf("코드 복사", "이미지 주소 복사", "코드+주소 복사", "갤러리에 저장")
        AlertDialog.Builder(this)
            .setTitle("#${i + 1}  ${item.label.ifBlank { "(코드 없음)" }}")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> copy(item.label.ifBlank { "" }, "코드")
                    1 -> copy(item.orig, "주소")
                    2 -> copy("${item.label}: ${item.orig}", "코드+주소")
                    3 -> save(listOf(i to item))
                }
            }
            .show()
    }

    private fun copy(text: String, what: String) {
        if (text.isBlank()) { toast("복사할 $what 가 없어요"); return }
        Store.copyOwn(this, text)
        toast("$what 복사했어요")
    }

    private fun copyAll(withUrl: Boolean) {
        if (items.isEmpty()) { toast("먼저 링크를 불러와 주세요"); return }
        val text = items.mapIndexed { i, it ->
            val code = it.label.ifBlank { "#${i + 1}" }
            if (withUrl) "$code: ${it.orig}" else code
        }.joinToString("\n")
        copy(text, if (withUrl) "코드+주소 목록" else "코드 목록")
    }

    private fun saveAll() {
        if (items.isEmpty()) { toast("먼저 링크를 불러와 주세요"); return }
        save(items.mapIndexed { i, it -> i to it })
    }

    private fun save(list: List<Pair<Int, Item>>) {
        if (Build.VERSION.SDK_INT < 29) { toast("안드로이드 10 이상에서만 저장할 수 있어요"); return }
        toast("저장 중… (${list.size}개)")
        pool.execute {
            var ok = 0
            for ((i, item) in list) {
                try {
                    val (bytes, type) = fetchBytes(item.src)
                    val mime = type?.substringBefore(';')?.trim()?.takeIf { it.contains('/') }
                        ?: if (item.video) "video/mp4" else "image/png"
                    val isVideo = mime.startsWith("video")
                    val ext = mime.substringAfter('/').replace("jpeg", "jpg").take(4)
                    val base = item.label.ifBlank { "image" }.replace(Regex("""[\\/:*?"<>|\s]+"""), "_").take(40)
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "%03d_%s.%s".format(i + 1, base, ext))
                        put(MediaStore.MediaColumns.MIME_TYPE, mime)
                        put(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/PromptCopier"
                        )
                    }
                    val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    val uri = contentResolver.insert(collection, values) ?: continue
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    ok++
                } catch (_: Exception) {
                }
            }
            main.post { toast("${ok}개 저장했어요 (사진첩 › PromptCopier)") }
        }
    }

    private fun openSaved(id: String) {
        val e = Archive.get(this, id)
        if (e == null) { toast("보관함에서 찾을 수 없어요"); return }
        token++
        main.removeCallbacksAndMessages(null)
        web.stopLoading()
        savedMode = true
        pageUrl = e.url
        pageTitle = e.title
        urlBox.setText(e.url)
        loginBtn.visibility = View.GONE
        prompt = e.prompt
        promptText.text = e.prompt
        promptStatus.text = "📦 보관함 · ${e.title.ifBlank { "프롬프트" }} (${e.prompt.length}자)"
        if (e.items.isEmpty()) { items = emptyList(); grid.removeAllViews(); info.text = "📦 보관함 · 이미지 없음" }
        else show(e.items, "📦 보관함")
        if (e.failed > 0) {
            retryBtn.text = "못 받은 이미지 ${e.failed}개 다시 받기"
            retryBtn.setOnClickListener { retryArchive(e.id) }
            retryBtn.visibility = View.VISIBLE
        } else retryBtn.visibility = View.GONE
    }

    private fun archiveTitle(): String {
        Regex("""(?m)^\s*(이름|캐릭터\s*이름|name)\s*[:：]\s*(.+)$""", RegexOption.IGNORE_CASE).find(prompt)
            ?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.take(40) }
        return pageTitle.ifBlank { pageUrl }.take(60)
    }

    private fun archive() {
        if (savedMode) { toast("이미 보관함에 있는 글이에요. 제목/카테고리는 보관함에서 바꿀 수 있어요"); return }
        if (prompt.isBlank() && items.isEmpty()) { toast("먼저 링크를 불러와 주세요"); return }
        val old = Archive.findByUrl(this, pageUrl)
        val titleBox = EditText(this).apply { hint = "제목"; setSingleLine(); setText(old?.title ?: archiveTitle()) }
        val catBox = LibraryActivity.categoryField(this, old?.category ?: "")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(this@GalleryActivity).apply { text = "제목" })
            addView(titleBox)
            addView(TextView(this@GalleryActivity).apply { text = "카테고리"; setPadding(0, dp(10), 0, 0) })
            addView(catBox)
        }
        AlertDialog.Builder(this)
            .setTitle(if (old != null) "보관함에 다시 저장 (덮어쓰기)" else "보관하기")
            .setMessage("프롬프트와 이미지 ${items.size}개를 폰에 저장해요")
            .setView(col)
            .setPositiveButton("저장") { _, _ ->
                doArchive(titleBox.text.toString().trim().ifBlank { archiveTitle() }, catBox.text.toString().trim())
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun doArchive(title: String, category: String) {
        val list = items
        val url = pageUrl
        val text = prompt
        toast("보관 중… 이미지 ${list.size}개 (화면을 나가도 계속돼요)")
        saver.execute {
            val r = Archive.save(this, url, title, category, text, list, { fetchBytes(it) }) { done, n ->
                if (done % 5 == 0 || done == n) main.post { if (!savedMode && url == pageUrl) info.text = "보관 중… $done/$n" }
            }
            main.post {
                val msg = buildString {
                    append("📦 보관함에 저장했어요 · 이미지 ${r.ok}개")
                    if (r.absent > 0) append(" · 원본에 없는 조합 ${r.absent}개 제외")
                    if (r.failed > 0) append(" · ⚠ 못 받음 ${r.failed}개 (보관함에서 다시 받기)")
                }
                if (url == pageUrl) info.text = msg
                toast(msg)
            }
        }
    }

    private fun retryArchive(id: String) {
        retryBtn.visibility = View.GONE
        toast("못 받은 이미지 다시 받는 중…")
        saver.execute {
            val r = Archive.retryFailed(this, id, { fetchBytes(it) }) { done, n ->
                if (done % 5 == 0 || done == n) main.post { info.text = "다시 받는 중… $done/$n" }
            }
            main.post {
                toast("새로 받음 ${r.ok}개" + (if (r.failed > 0) " · 아직 못 받음 ${r.failed}개" else ""))
                openSaved(id)
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(applicationContext, m, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        token++
        main.removeCallbacksAndMessages(null)
        pool.shutdownNow()
        saver.shutdown()   // let a running 보관 finish
        web.destroy()
        super.onDestroy()
    }

    companion object {
        /** Collects every image/video in the post body, with the text written right before (or next to) it. */
        private val JS = """
(function(){
  var bodyText = document.body ? (document.body.innerText || '') : '';
  var blocked = bodyText.length < 1500 && /Error HTTP \d{3}|Unavailable For Legal Reasons|Just a moment|Checking your browser|Access denied|Attention Required/i.test(bodyText);
  var root = document.querySelector('.article-content') || document.querySelector('.article-body') ||
             document.querySelector('.fr-view') || document.querySelector('article') || document.querySelector('main') || document.body;
  if (!root) return JSON.stringify({blocked: blocked, items: []});
  function clean(t){ return (t || '').replace(/\s+/g, ' ').trim(); }
  function hasMedia(n){ return n.nodeType === 1 && (/^(IMG|VIDEO)$/.test(n.tagName) || (n.querySelector && n.querySelector('img,video'))); }
  function textOf(n){
    if (n.nodeType === 3) return n.textContent;
    if (n.nodeType !== 1) return '';
    var c = n.cloneNode(true);
    c.querySelectorAll('img,video,script,style').forEach(function(x){ x.remove(); });
    return c.innerText || c.textContent || '';
  }
  function prevInline(el){
    var t = '', n = el.previousSibling;
    while (n) {
      if (hasMedia(n)) break;
      if (n.nodeType === 1 && n.tagName === 'BR') { if (clean(t)) break; n = n.previousSibling; continue; }
      t = textOf(n) + ' ' + t;
      n = n.previousSibling;
    }
    return clean(t);
  }
  function nextInline(el){
    var t = '', n = el.nextSibling;
    while (n) {
      if (hasMedia(n)) break;
      if (n.nodeType === 1 && n.tagName === 'BR') { if (clean(t)) break; n = n.nextSibling; continue; }
      t = t + ' ' + textOf(n);
      n = n.nextSibling;
    }
    return clean(t);
  }
  function sibBlock(b, dir){
    var n = dir < 0 ? b.previousElementSibling : b.nextElementSibling, k = 0;
    while (n && k < 3) {
      if (hasMedia(n)) return '';
      var t = clean(textOf(n));
      if (t) return t;
      n = dir < 0 ? n.previousElementSibling : n.nextElementSibling; k++;
    }
    return '';
  }
  var out = [], seen = {};
  root.querySelectorAll('img, video').forEach(function(el){
    var cls = (el.className || '') + '';
    if (/emoticon|profile|avatar|icon/i.test(cls)) return;
    var isVideo = el.tagName === 'VIDEO';
    var src = el.getAttribute('data-src') || el.getAttribute('data-original') || el.currentSrc || el.getAttribute('src') || '';
    if (isVideo && !src) { var s = el.querySelector('source'); src = s ? s.getAttribute('src') : (el.getAttribute('poster') || ''); }
    if (!src || src.indexOf('data:') === 0) return;
    try { src = new URL(src, location.href).href; } catch(e) { return; }
    if (seen[src]) return; seen[src] = 1;
    if (!isVideo && el.naturalWidth && el.naturalWidth < 40) return;

    var target = el;
    while (target.parentElement && target.parentElement !== root &&
           /^(A|SPAN|PICTURE|STRONG|EM|B|I|U)$/.test(target.parentElement.tagName) &&
           target.parentElement.querySelectorAll('img,video').length === 1) target = target.parentElement;

    var lab = clean(el.getAttribute('alt') || el.getAttribute('title') || '');
    if (/\.(png|jpe?g|gif|webp|mp4|webm)$/i.test(lab) || /^(image|img|이미지)$/i.test(lab)) lab = '';
    if (!lab) lab = prevInline(target);
    var block = target;
    while (block.parentElement && block.parentElement !== root) block = block.parentElement;
    if (!lab && block !== target && block.querySelectorAll('img,video').length === 1) lab = clean(textOf(block));
    if (!lab) lab = sibBlock(block, -1);
    if (!lab) lab = nextInline(target);
    if (!lab) lab = sibBlock(block, 1);
    out.push({ src: src, label: lab.slice(0, 120), video: isVideo });
  });
  return JSON.stringify({ blocked: blocked && out.length === 0, items: out });
})()
"""
    }
}
