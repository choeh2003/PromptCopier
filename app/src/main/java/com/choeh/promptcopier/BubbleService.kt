package com.choeh.promptcopier

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/** Keeps a small floating tab on the screen edge. Tap = copy prompt from the copied link. Long-press = image list. */
class BubbleService : Service() {
    private lateinit var wm: WindowManager
    private var bubble: View? = null
    private lateinit var lp: WindowManager.LayoutParams

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        startInForeground()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        addBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "플로팅 버튼", NotificationManager.IMPORTANCE_MIN)
        )
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, BubbleService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("프롬프트 복사기 실행 중")
            .setContentText("탭: 프롬프트 복사 · 길게: 이미지 목록")
            .setContentIntent(openApp)
            .addAction(Notification.Action.Builder(null, "끄기", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val w = dp(34)
        val h = dp(64)
        val tv = TextView(this).apply {
            text = "📋"
            textSize = 18f
            gravity = Gravity.CENTER
            alpha = 0.85f
        }
        fun styleFor(left: Boolean) {
            val r = dp(32).toFloat()
            tv.background = GradientDrawable().apply {
                setColor(0xDD5B4BDB.toInt())
                cornerRadii = if (left) floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                else floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
            }
        }

        val left = Store.bubbleLeft(this)
        styleFor(left)
        lp = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (left) 0 else screenWidth() - w
            y = Store.bubbleY(this@BubbleService)
        }

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var downTime = 0L
        var dragging = false

        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = lp.x; startY = lp.y
                    downTime = System.currentTimeMillis()
                    dragging = false
                    tv.alpha = 1f
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        wm.updateViewLayout(tv, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tv.alpha = 0.85f
                    if (dragging) {
                        val toLeft = lp.x + w / 2 < screenWidth() / 2
                        lp.x = if (toLeft) 0 else screenWidth() - w
                        wm.updateViewLayout(tv, lp)
                        styleFor(toLeft)
                        Store.setBubbleLeft(this, toLeft)
                        Store.setBubbleY(this, lp.y)
                    } else if (e.action == MotionEvent.ACTION_UP) {
                        if (System.currentTimeMillis() - downTime > 600) openGallery() else copyFromClipboard()
                    }
                }
            }
            true
        }
        wm.addView(tv, lp)
        bubble = tv
    }

    private fun screenWidth(): Int = resources.displayMetrics.widthPixels

    private fun copyFromClipboard() {
        startActivity(
            Intent(this, FetchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
    }

    private fun openGallery() {
        startActivity(Intent(this, GalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onDestroy() {
        running = false
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "bubble"
        const val NOTIF_ID = 1
        const val ACTION_STOP = "stop"
        @Volatile var running = false
    }
}
