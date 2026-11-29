package com.choeh.promptcopier

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Runs 보관 (saving posts and their images) with a progress notification,
 * so it keeps going after the person leaves the app.
 */
class ArchiveService : Service() {

    sealed class Job {
        data class Save(
            val url: String, val title: String, val category: String,
            val prompt: String, val items: List<GalleryActivity.Item>
        ) : Job()

        data class Retry(val id: String, val title: String, val referer: String) : Job()

        data class Upload(val id: String, val title: String) : Job()
    }

    /** Lets an open screen show progress. Called on a background thread. */
    interface Listener {
        fun progress(key: String, done: Int, total: Int)
        fun finished(key: String, result: Archive.SaveResult)
    }

    private lateinit var nm: NotificationManager
    @Volatile private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "보관 진행", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "보관 완료", NotificationManager.IMPORTANCE_DEFAULT))
        goForeground()
    }

    private fun goForeground() {
        val n = progressNotif("보관 준비 중…", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID_PROGRESS, n)
    }

    @Volatile private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        synchronized(queue) {
            lastStartId = startId
            if (worker == null) {
                goForeground()
                worker = Thread {
                    while (true) {
                        val job = synchronized(queue) {
                            queue.poll() ?: run {
                                // Nothing left: finish while still holding the lock, so a new job can't slip past.
                                worker = null
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf(lastStartId)
                                null
                            }
                        } ?: break
                        try { process(job) } catch (_: Exception) { }
                    }
                }.apply { start() }
            }
        }
        return START_NOT_STICKY
    }

    private fun process(job: Job) {
        when (job) {
            is Job.Save -> {
                val title = job.title.ifBlank { "글" }
                val r = Archive.save(
                    this, job.url, job.title, job.category, job.prompt, job.items,
                    { Web.fetchBytes(this, it, job.url) }
                ) { d, n -> tick(job.url, "보관 중 · $title", d, n) }
                val id = Archive.findByUrl(this, job.url)?.id
                val up = if (id != null && R2.autoUpload(this)) uploadNow(id, job.url, title) else null
                finished(job.url, title, r, up)
            }
            is Job.Retry -> {
                val r = Archive.retryFailed(this, job.id, { Web.fetchBytes(this, it, job.referer) }) { d, n ->
                    tick(job.id, "다시 받는 중 · ${job.title}", d, n)
                }
                val up = if (R2.autoUpload(this)) uploadNow(job.id, job.id, job.title) else null
                finished(job.id, job.title, r, up)
            }
            is Job.Upload -> {
                val up = uploadNow(job.id, job.id, job.title)
                finished(job.id, job.title, null, up)
            }
        }
    }

    private fun uploadNow(id: String, key: String, title: String): Archive.SaveResult =
        Archive.upload(this, id) { d, n -> tick(key, "내 R2에 올리는 중 · $title", d, n) }

    private var lastTick = 0L

    private fun tick(key: String, text: String, done: Int, total: Int) {
        val now = System.currentTimeMillis()
        if (done == total || now - lastTick > 500) {
            lastTick = now
            nm.notify(ID_PROGRESS, progressNotif("$text ($done/$total)", done, total))
        }
        listener?.progress(key, done, total)
    }

    private fun finished(key: String, title: String, r: Archive.SaveResult?, up: Archive.SaveResult?) {
        val text = buildString {
            if (r != null) {
                append("이미지 ${r.ok}개 저장")
                if (r.absent > 0) append(" · 원본에 없는 조합 ${r.absent}개 제외")
                if (r.failed > 0) append(" · 못 받음 ${r.failed}개 (보관함에서 다시 받기)")
            }
            if (up != null) {
                if (isNotEmpty()) append(" · ")
                append("R2 업로드 ${up.ok}개")
                if (up.failed > 0) append(" (실패 ${up.failed}개)")
            }
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, LibraryActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            ID_DONE_BASE + (doneCounter++ % 50),
            Notification.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("📦 보관 완료 · $title")
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
        listener?.finished(key, r ?: up ?: Archive.SaveResult(0, 0, 0))
    }

    private fun progressNotif(text: String, done: Int, total: Int): Notification =
        Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("프롬프트 복사기")
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    companion object {
        private const val CH_PROGRESS = "archive_progress"
        private const val CH_DONE = "archive_done"
        private const val ID_PROGRESS = 2
        private const val ID_DONE_BASE = 100
        private var doneCounter = 0

        private val queue = ConcurrentLinkedQueue<Job>()
        @Volatile var listener: Listener? = null

        fun enqueue(c: Context, job: Job) {
            queue.add(job)
            c.startForegroundService(Intent(c, ArchiveService::class.java))
        }
    }
}
