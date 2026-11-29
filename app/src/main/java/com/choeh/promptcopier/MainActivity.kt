package com.choeh.promptcopier

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var historyBox: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(32))
        }

        fun header(t: String) = col.addView(TextView(this).apply {
            text = t
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(6))
        })
        fun note(t: String) = col.addView(TextView(this).apply {
            text = t
            textSize = 14f
            setPadding(0, 0, 0, dp(6))
        })
        fun button(t: String, onClick: () -> Unit): Button {
            val b = Button(this).apply { text = t; setOnClickListener { onClick() } }
            col.addView(b)
            return b
        }

        note("링크를 복사한 뒤 화면 옆 📋 버튼을 누르면, 그 페이지의 프롬프트를 가져와 클립보드에 넣어줘요.\n" +
            "· 📋을 길게 누르면 그 글의 이미지와 상황 코드를 목록으로 보여줘요\n" +
            "· 버튼은 끌어서 옮길 수 있어요 · 다른 앱의 '공유' 메뉴로 보내도 돼요")

        header("시작하기")
        status = TextView(this).apply { textSize = 14f }
        col.addView(status)
        button("① 다른 앱 위에 표시 권한 주기") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            button("② 알림 권한 주기 (실행 중 표시용)") {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
        toggle = button("") { toggleBubble() }

        header("직접 테스트")
        val testUrl = EditText(this).apply { hint = "링크 붙여넣기"; setSingleLine() }
        col.addView(testUrl)
        button("이 링크에서 프롬프트 가져오기") {
            val u = testUrl.text.toString().trim()
            if (u.isNotEmpty()) startActivity(Intent(this, FetchActivity::class.java).putExtra(FetchActivity.EXTRA_URL, u))
        }

        header("이미지 + 상황 코드 목록")
        button("이미지 목록 열기") {
            val u = testUrl.text.toString().trim()
            startActivity(Intent(this, GalleryActivity::class.java).apply { if (u.isNotEmpty()) putExtra("url", u) })
        }

        header("로그인이 필요한 사이트")
        note("여기서 한 번 로그인해 두면, 로그인해야 보이는 페이지도 가져올 수 있어요.")
        button("아카라이브 로그인") {
            startActivity(Intent(this, LoginActivity::class.java).putExtra("url", "https://arca.live/u/login"))
        }
        button("다른 사이트 로그인 (앱 안 브라우저)") {
            startActivity(Intent(this, LoginActivity::class.java))
        }

        header("사이트별 규칙 (선택)")
        note("엉뚱한 부분이 복사되면 '도메인 = CSS 선택자'를 한 줄에 하나씩 적어 주세요.\n예) example.com = .character-prompt")
        val rules = EditText(this).apply {
            setText(Store.rules(this@MainActivity))
            minLines = 3
            gravity = Gravity.TOP
            textSize = 14f
        }
        col.addView(rules)
        button("규칙 저장") {
            Store.setRules(this, rules.text.toString())
            Toast.makeText(this, "저장했어요", Toast.LENGTH_SHORT).show()
        }

        header("최근 가져온 프롬프트 (눌러서 다시 복사)")
        historyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(historyBox)
        button("기록 지우기") { Store.clearHistory(this); refresh() }

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun canOverlay() = Settings.canDrawOverlays(this)

    private fun toggleBubble() {
        if (BubbleService.running) {
            stopService(Intent(this, BubbleService::class.java))
        } else {
            if (!canOverlay()) {
                Toast.makeText(this, "먼저 ① 권한을 켜 주세요", Toast.LENGTH_LONG).show()
                return
            }
            startForegroundService(Intent(this, BubbleService::class.java))
        }
        toggle.postDelayed({ refresh() }, 300)
    }

    private fun refresh() {
        val notifOk = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        status.text = "다른 앱 위에 표시: ${if (canOverlay()) "켜짐 ✅" else "꺼짐 ❌"}\n" +
            "알림: ${if (notifOk) "켜짐 ✅" else "꺼짐 (없어도 동작해요)"}"
        toggle.text = if (BubbleService.running) "플로팅 버튼 끄기" else "▶ 플로팅 버튼 켜기"

        historyBox.removeAllViews()
        val items = Store.history(this)
        if (items.isEmpty()) {
            historyBox.addView(TextView(this).apply { text = "아직 없어요"; setPadding(0, dp(4), 0, dp(4)) })
        }
        for (item in items) {
            val preview = item.text.replace('\n', ' ').take(90)
            val when_ = DateFormat.format("M/d HH:mm", item.time)
            historyBox.addView(TextView(this).apply {
                text = "$when_ · ${item.text.length}자\n$preview…"
                textSize = 13f
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setBackgroundColor(0x115B4BDB)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("prompt", item.text))
                    Toast.makeText(this@MainActivity, "다시 복사했어요", Toast.LENGTH_SHORT).show()
                }
            })
        }
    }
}
