package com.choeh.promptcopier

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** List of saved posts. Tap = open, long-press = delete. */
class LibraryActivity : Activity() {
    private lateinit var list: LinearLayout
    private val pool = Executors.newFixedThreadPool(2)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "보관함"
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(24)) }
        setContentView(ScrollView(this).apply { addView(list) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val entries = Archive.list(this)
        if (entries.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "아직 보관한 글이 없어요.\n글을 불러온 화면에서 [보관하기]를 누르면 여기에 저장돼요."
                textSize = 14f
                setPadding(dp(6), dp(12), dp(6), dp(12))
            })
            return
        }
        list.addView(TextView(this).apply {
            text = "${entries.size}개 · 눌러서 열기, 길게 눌러서 삭제"
            textSize = 13f
            setPadding(dp(6), 0, dp(6), dp(8))
        })
        for (e in entries) list.addView(row(e))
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
            text = "${DateFormat.format("yyyy.M.d HH:mm", e.time)} · 이미지 ${saved}개 · 프롬프트 ${e.prompt.length}자"
            textSize = 12f
        })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java).putExtra("saved", e.id))
        }
        row.setOnLongClickListener {
            AlertDialog.Builder(this)
                .setTitle("보관함에서 삭제할까요?")
                .setMessage("'${e.title.ifBlank { e.url }}'의 프롬프트와 이미지 ${saved}개가 지워져요. 되돌릴 수 없어요.")
                .setPositiveButton("삭제") { _, _ ->
                    Archive.delete(this, e.id)
                    Toast.makeText(this, "삭제했어요", Toast.LENGTH_SHORT).show()
                    refresh()
                }
                .setNegativeButton("취소", null)
                .show()
            true
        }

        e.items.firstOrNull { it.src.startsWith("file:") && !it.video }?.let { first ->
            pool.execute {
                val path = Uri.parse(first.src).path ?: return@execute
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val bmp = try { BitmapFactory.decodeFile(File(path).absolutePath, opts) } catch (e: Exception) { null }
                if (bmp != null) runOnUiThread { thumb.setImageBitmap(bmp) }
            }
        }
        return row
    }

    override fun onDestroy() {
        pool.shutdownNow()
        super.onDestroy()
    }
}
