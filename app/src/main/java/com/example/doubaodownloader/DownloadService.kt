package com.example.doubaodownloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.example.doubaodownloader.data.DownloadBus
import com.example.doubaodownloader.data.DownloadPayload
import com.example.doubaodownloader.data.ImageDownloader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 前台下载服务。放在前台 + 持有 WakeLock，切后台/锁屏后系统不会回收进程，
 * 下载可稳定跑完；通知栏实时显示进度并可取消。
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelDownload()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                // 必须在进入后台前尽快调用 startForeground（系统要求 5 秒内）
                enterForeground()
                val payloadPath = intent.getStringExtra(EXTRA_PAYLOAD_PATH)
                if (payloadPath.isNullOrBlank()) {
                    finish(false, "下载任务数据丢失，请重试")
                    return START_NOT_STICKY
                }
                val payload = try {
                    DownloadPayload.fromFile(java.io.File(payloadPath))
                } catch (e: Exception) {
                    finish(false, "读取下载任务失败：${e.message}")
                    return START_NOT_STICKY
                }
                startDownload(payload)
                // 进程若被杀，系统重投同一 Intent，可从头重跑（下载器按时间戳建新目录，重复执行安全）
                return START_REDELIVER_INTENT
            }
            else -> {
                // 无 action（例如被系统重建）：没有任务可做，直接退出
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private fun startDownload(payload: DownloadPayload) {
        job?.cancel()
        DownloadBus.start(payload.images.size)
        notifyProgress(0, payload.images.size, "准备下载…")
        job = scope.launch {
            val downloader = ImageDownloader(applicationContext)
            val result = downloader.downloadAndZip(payload.conversationName, payload.images) { p ->
                DownloadBus.progress(p)
                notifyProgress(p.done, p.total, p.currentName)
            }
            // 取消时 ensureActive 抛出的 CancellationException 被 runCatching 吞掉，
            // 这里用 isActive 判断，避免覆盖 cancelDownload 已写入的状态
            if (!isActive) return@launch
            result.fold(
                onSuccess = { uri ->
                    DownloadBus.success(uri)
                    finish(true, "已保存到 Download/DoubaoDownloader")
                },
                onFailure = { e ->
                    val msg = e.message ?: "打包下载失败"
                    DownloadBus.fail(msg)
                    finish(false, msg)
                },
            )
        }
    }

    fun cancelDownload() {
        job?.cancel()
        job = null
        DownloadBus.fail("下载已取消")
        finish(false, "下载已取消")
    }

    private fun enterForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildProgressNotification(0, 0, "准备下载…"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildProgressNotification(0, 0, "准备下载…"))
        }
    }

    private fun notifyProgress(done: Int, total: Int, name: String) {
        notificationManager.notify(NOTIFICATION_ID, buildProgressNotification(done, total, name))
    }

    /** 下载结束：更新为完成/失败通知，然后脱离前台但保留通知 */
    private fun finish(success: Boolean, text: String) {
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(
                if (success) android.R.drawable.stat_sys_download_done
                else android.R.drawable.stat_notify_error,
            )
            .setContentTitle(if (success) "下载完成" else "下载失败")
            .setContentText(text)
            .setContentIntent(openAppPendingIntent())
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        stopForeground(STOP_FOREGROUND_DETACH)
        releaseWakeLock()
        stopSelf()
    }

    private fun buildProgressNotification(done: Int, total: Int, name: String): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("豆包图片下载")
            .setContentText(if (total > 0) "$done/$total  $name" else name)
            .setContentIntent(openAppPendingIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "取消", cancelPendingIntent())
        if (total > 0) {
            builder.setProgress(total, done, false).setSubText("$done / $total")
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelPendingIntent(): PendingIntent {
        val intent = Intent(this, DownloadActionReceiver::class.java).apply { action = ACTION_CANCEL }
        return PendingIntent.getBroadcast(
            this, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "图片下载",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "后台批量下载原图进度" }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:download").apply {
            setReferenceCounted(false)
            acquire(15 * 60 * 1000L) // 上限 15 分钟，避免异常时永久持有
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        releaseWakeLock()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private val notificationManager: NotificationManager
        get() = getSystemService(NotificationManager::class.java)

    companion object {
        const val ACTION_START = "com.example.doubaodownloader.action.START"
        const val ACTION_CANCEL = "com.example.doubaodownloader.action.CANCEL"
        const val EXTRA_PAYLOAD_PATH = "payload_path"

        private const val CHANNEL_ID = "doubao_download"
        private const val NOTIFICATION_ID = 1001

        /** 供取消广播调用（同一进程） */
        @Volatile
        var instance: DownloadService? = null

        fun start(context: Context, payloadPath: String) {
            val intent = Intent(context, DownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PAYLOAD_PATH, payloadPath)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    init {
        instance = this
    }
}

/** 通知栏“取消”按钮：转给正在运行的服务实例 */
class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DownloadService.ACTION_CANCEL) {
            DownloadService.instance?.cancelDownload()
        }
    }
}
