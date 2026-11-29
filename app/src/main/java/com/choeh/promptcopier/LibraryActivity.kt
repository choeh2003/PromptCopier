package com.choeh.promptcopier

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** Saved posts, grouped by category. Tap = open, long-press = rename / move / delete. */
class LibraryActivity : Activity() {
    private lateinit var chips: LinearLayout
    private lateinit var list: LinearLayout
    private val pool = Executors.newFixedThreadPool(2)

    /** null = 전체, "" = 미분류, otherwise a category name. */
    private var filter: String? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "보관함"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6), dp(6), dp(6), dp(2)) }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(4), dp(10), dp(24)) }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val all = Archive.list(this)
        val cats = Archive.categories(this)
        if (filter != null && filter != "" && filter !in cats) filter = null

        chips.removeAllViews()
        fun chip(label: String, value: String?, editable: Boolean) {
            val selected = filter == value
            chips.addView(Button(this).apply {
                text = label
                textSize = 13f
                isAllCaps = false
                alpha = if (selected) 1f else 0.6f
                setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setOnClickListener { filter = value; refresh() }
                if (editable && value != null) setOnLongClickListener { categoryMenu(value); true }
            })
        }
        chip("전체 ${all.size}", null, false)
        for (cname in cats) chip("$cname ${all.count { it.category == cname }}", cname, true)
        val uncategorized = all.count { it.category.isBlank() }
        if (uncategorized > 0 || filter == "") chip("미분류 $uncategorized", "", false)
        chips.addView(Button(this).apply {
            text = "+ 카테고리"
            textSize = 13f
            isAllCaps = false
            setOnClickListener {
                askText("새 카테고리", "", "카테고리 이름") { n -> Archive.addCategory(this@LibraryActivity, n); filter = n.trim(); refresh() }
            }
        })

        list.removeAllViews()
        val shown = when (filter) {
            null -> all
            "" -> all.filter { it.category.isBlank() }
            else -> all.filter { it.category == filter }
        }
        if (shown.isEmpty()) {
            list.addView(TextView(this).apply {
                text = if (all.isEmpty()) "아직 보관한 글이 없어요.\n글을 불러온 화면에서 [보관하기]를 누르면 여기에 저장돼요."
                else "이 카테고리에는 아직 글이 없어요."
                textSize = 14f
                setPadding(dp(6), dp(12), dp(6), dp(12))
            })
            return
        }
        val mb = Archive.totalBytes(this) / (1024.0 * 1024.0)
        list.addView(TextView(this).apply {
            text = "보관함 용량 %.1f MB".format(mb) +
                (if (R2.config(this@LibraryActivity) != null) " · R2 무료 10GB 중 %.1f%%".format(mb / 10240.0 * 100) else "") +
                "\n눌러서 열기 · 길게 눌러서 제목/카테고리 바꾸기, 삭제 · 카테고리 버튼을 길게 누르면 이름 바꾸기"
            textSize = 12f
            setPadding(dp(6), 0, dp(6), dp(8))
        })
        for (e in shown) list.addView(row(e))
    }

    private fun row(e: Archive.Entry): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setBackgroundColor(0x115B4BDB)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(6) }
        }
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0x11000000)
        }
        row.addView(thumb, LinearLayout.LayoutParams(dp(64), dp(64)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        texts.addView(TextView(this).apply {
            text = e.title.ifBlank { e.url }
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 2
        })
        val saved = e.items.count { it.src.startsWith("file:") }
        texts.addView(TextView(this).apply {
            val cat = if (e.category.isBlank()) "" else "[${e.category}] "
            val fail = if (e.failed > 0) " · ⚠ 못 받음 ${e.failed}" else ""
            val cloud = when {
                e.uploaded > 0 && e.toUpload == 0 -> " · ☁ R2"
                e.uploaded > 0 -> " · ☁ 일부"
                else -> ""
            }
            text = "$cat${DateFormat.format("yyyy.M.d HH:mm", e.time)} · 이미지 ${saved}개$fail$cloud"
            textSize = 12f
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java).putExtra("saved", e.id))
        }
        row.setOnLongClickListener { entryMenu(e, saved); true }

        e.items.firstOrNull { it.src.startsWith("file:") && !it.video }?.let { first ->
            pool.execute {
                val path = Uri.parse(first.src).path ?: return@execute
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = try { BitmapFactory.decodeFile(File(path).absolutePath, opts) } catch (ex: Exception) { null }
                if (bmp != null) runOnUiThread { thumb.setImageBitmap(bmp) }
            }
        }
        return row
    }

    private fun entryMenu(e: Archive.Entry, saved: Int) {
        val name = e.title.ifBlank { e.url }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("제목 바꾸기", "카테고리 바꾸기", "삭제")) { _, which ->
                when (which) {
                    0 -> askText("제목 바꾸기", e.title, "제목") { t -> Archive.update(this, e.id, title = t); refresh() }
                    1 -> pickCategory(this, e.category) { cat -> Archive.update(this, e.id, category = cat); refresh() }
                    2 -> AlertDialog.Builder(this)
                        .setTitle("보관함에서 삭제할까요?")
                        .setMessage("'$name'의 프롬프트와 이미지 ${saved}개가 지워져요. 되돌릴 수 없어요.")
                        .setPositiveButton("삭제") { _, _ ->
                            Archive.delete(this, e.id)
                            Toast.makeText(this, "삭제했어요", Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                        .setNegativeButton("취소", null)
                        .show()
                }
            }
            .show()
    }

    private fun categoryMenu(name: String) {
        AlertDialog.Builder(this)
            .setTitle("카테고리: $name")
            .setItems(arrayOf("이름 바꾸기", "카테고리 삭제 (글은 미분류로 이동)")) { _, which ->
                when (which) {
                    0 -> askText("카테고리 이름 바꾸기", name, "카테고리 이름") { n ->
                        Archive.renameCategory(this, name, n); filter = n.trim(); refresh()
                    }
                    1 -> { Archive.deleteCategory(this, name); filter = null; refresh() }
                }
            }
            .show()
    }

    private fun askText(title: String, current: String, hint: String, done: (String) -> Unit) {
        val box = EditText(this).apply { setText(current); this.hint = hint; setSingleLine(); setSelection(current.length) }
        val wrap = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("확인") { _, _ -> val t = box.text.toString().trim(); if (t.isNotEmpty()) done(t) }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }

    companion object {
        /** Category chooser shared with the gallery's 보관하기 dialog: pick an existing one or type a new one. */
        fun categoryField(c: Context, current: String): AutoCompleteTextView {
            val cats = Archive.categories(c)
            return AutoCompleteTextView(c).apply {
                hint = "카테고리 (비우면 미분류)"
                setSingleLine()
                setText(current)
                threshold = 0
                setAdapter(ArrayAdapter(c, android.R.layout.simple_dropdown_item_1line, cats))
                setOnFocusChangeListener { v, has -> if (has && cats.isNotEmpty()) (v as AutoCompleteTextView).showDropDown() }
                setOnClickListener { if (cats.isNotEmpty()) showDropDown() }
            }
        }

        fun pickCategory(a: Activity, current: String, done: (String) -> Unit) {
            val field = categoryField(a, current)
            val d = a.resources.displayMetrics.density
            val wrap = LinearLayout(a).apply {
                setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
                addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            AlertDialog.Builder(a)
                .setTitle("카테고리 고르기")
                .setMessage("목록에서 고르거나 새 이름을 적으세요")
                .setView(wrap)
                .setPositiveButton("확인") { _, _ -> done(field.text.toString().trim()) }
                .setNegativeButton("취소", null)
                .show()
        }
    }
}
