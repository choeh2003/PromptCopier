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

        note("· 📋 탭: 복사한 링크에서 프롬프트만 클립보드로\n" +
            "· 앱 열기: 프롬프트 복사 + 이미지 목록 한 번에\n" +
            "· 📋 길게: 앱 열기와 같아요\n" +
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

        header("보관함")
        note("불러온 글을 [보관하기]로 저장하면 원본 글이 지워져도 프롬프트와 이미지가 남아요.")
        button("보관함 열기") { startActivity(Intent(this, LibraryActivity::class.java)) }

        header("내 이미지 저장소 (Cloudflare R2)")
        note("설정해 두면 보관할 때 이미지를 내 R2에도 올리고, 복사되는 프롬프트의 이미지 주소를 내 주소로 바꿔줘요. 원본이 지워져도 채팅에서 이미지가 계속 보여요.\n키는 이 폰의 앱 안에만 저장돼요.")
        fun field(hint: String, key: String, secret: Boolean = false) = EditText(this).apply {
            this.hint = hint
            setSingleLine()
            setText(R2.raw(this@MainActivity, key))
            textSize = 14f
            if (secret) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }.also { col.addView(it) }
        val accBox = field("계정 ID 또는 S3 엔드포인트 주소", "host")
        val bucketBox = field("버킷 이름", "bucket")
        val akBox = field("Access Key ID", "ak")
        val skBox = field("Secret Access Key", "sk", secret = true)
        val pubBox = field("공개 주소 (https://pub-….r2.dev)", "public")
        // Keep what was typed even if the person leaves to copy the next key.
        val r2Boxes = listOf(accBox, bucketBox, akBox, skBox, pubBox)
        val autosave = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                R2.saveConfig(this@MainActivity, accBox.text.toString(), akBox.text.toString(), skBox.text.toString(),
                    bucketBox.text.toString(), pubBox.text.toString())
            }
        }
        r2Boxes.forEach { it.addTextChangedListener(autosave) }
        val autoBox = android.widget.CheckBox(this).apply {
            text = "보관할 때 자동으로 올리기"
            isChecked = getSharedPreferences("r2", MODE_PRIVATE).getBoolean("auto", true)
            setOnCheckedChangeListener { _, on -> R2.setAutoUpload(this@MainActivity, on) }
        }
        col.addView(autoBox)
        button("저장 + 연결 테스트") {
            R2.saveConfig(this, accBox.text.toString(), akBox.text.toString(), skBox.text.toString(),
                bucketBox.text.toString(), pubBox.text.toString())
            Toast.makeText(this, "테스트 중…", Toast.LENGTH_SHORT).show()
            Thread {
                val err = R2.test(this)
                runOnUiThread {
                    android.app.AlertDialog.Builder(this)
                        .setTitle(if (err == null) "✅ 연결 성공" else "연결 실패")
                        .setMessage(err ?: "이제 보관하기를 누르면 내 R2에도 올라가요.\n이미 보관한 글은 보관함에서 열고 [내 R2에 올리기]를 누르세요.")
                        .setPositiveButton("확인", null)
                        .show()
                }
            }.start()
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

        header("프롬프트만 잘라내기")
        note("글 전체 대신 '캐릭터 이름' 줄부터 '출력 양식' 코드(링크)까지만 복사해요.\n" +
            "잘못 잘리면 시작/끝 단어를 직접 적어 주세요. 비워 두면 자동이에요.")
        val trimBox = android.widget.CheckBox(this).apply {
            text = "프롬프트만 복사 (켜짐 권장)"
            isChecked = Store.trimOn(this@MainActivity)
            setOnCheckedChangeListener { _, on -> Store.setTrimOn(this@MainActivity, on) }
        }
        col.addView(trimBox)
        val startBox = EditText(this).apply { hint = "시작 단어 (예: 이름:)"; setSingleLine(); setText(Store.startMark(this@MainActivity)) }
        val endBox = EditText(this).apply { hint = "끝 단어 (예: 출력 양식)"; setSingleLine(); setText(Store.endMark(this@MainActivity)) }
        col.addView(startBox)
        col.addView(endBox)
        val markSave = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                Store.setMarks(this@MainActivity, startBox.text.toString(), endBox.text.toString())
            }
        }
        startBox.addTextChangedListener(markSave)
        endBox.addTextChangedListener(markSave)
        button("시작/끝 단어 저장") {
            Store.setMarks(this, startBox.text.toString(), endBox.text.toString())
            Toast.makeText(this, "저장했어요", Toast.LENGTH_SHORT).show()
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
