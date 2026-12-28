package com.example.a666.logic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.a666.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 查询保活前台服务（在线查询 / 室温查询共用一套）。
 *
 * 两种查询都是长时间网络任务，普通后台进程在息屏后会被系统挂起：
 * CPU 进入休眠 → 请求卡住/超时 → 成片「失败」。这里做三件事：
 *  1. 前台服务 + 常驻通知：把进程提到前台优先级，系统不再随手回收，息屏也活着；
 *  2. PARTIAL_WAKE_LOCK：屏幕关了也保持 CPU 运行，Socket 读写能继续；
 *  3. WifiLock(HIGH_PERF)：阻止息屏后 WiFi 降功耗，避免请求超时。
 *
 * 由 [com.example.a666.A666App] 跟着两个 runner 的 running 状态自动启停，
 * 全部结束即释放，不会常驻后台耗电。通知标题与进度按当前在跑的是哪一个自动切换。
 */
class QueryForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "a666_query_running"
        private const val ALERT_CHANNEL_ID = "a666_query_alert"
        private const val NOTIFICATION_ID = 6601
        private const val ALERT_NOTIFICATION_ID = 6602

        fun start(ctx: Context) {
            val intent = Intent(ctx, QueryForegroundService::class.java)
            runCatching { ContextCompat.startForegroundService(ctx, intent) }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, QueryForegroundService::class.java)) }
        }

        /**
         * 清掉可能残留的常驻通知。
         *
         * 进程被系统直接杀掉或崩溃时 [onDestroy] 不会执行，帖子里的常驻通知会一直挂在
         * 通知栏上（而且是不可滑走的 ongoing），看起来像「查询卡住了没结束」。
         * 所以 App 启动、且确认没有查询在跑时清一次。
         */
        fun clearStale(ctx: Context) {
            runCatching {
                ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
        }

        /**
         * token 失效：单独弹一条通知。
         *
         * 失效那一刻整批就停了，常驻通知跟着前台服务一起消失；如果只靠界面提示，
         * 用户正在别的页面或息屏时就完全看不到，回来只发现进度不动了。
         * 所以这里用独立的高优先级渠道，弹出横幅 + 震动，点一下直接回到 App。
         */
        fun notifyTokenInvalid(ctx: Context, done: Int, total: Int) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        ALERT_CHANNEL_ID, "在线查询提醒", NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "token 失效等需要马上处理的情况"
                        enableVibration(true)
                    }
                )
            }
            val progress = if (total > 0) "已查 $done/$total 户，结果都已保存。" else ""
            val contentIntent = PendingIntent.getActivity(
                ctx, 1,
                Intent(ctx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(ctx, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("在线查询已停止：Token 已失效")
                .setContentText("在微信里选「文件传输助手」发送 → 点开链接 → 右上角「…」复制链接 → 返回本页自动填入")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "在微信里选「文件传输助手」发送 → 点开链接 → 右上角「…」复制链接 → 返回本页自动填入，再点「继续」从断点接着查。\n$progress"
                    )
                )
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .build()
            runCatching { nm.notify(ALERT_NOTIFICATION_ID, notification) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var ticker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** 通知的一条内容：标题 + 正文。两者都变才刷新通知，避免每秒改字耗电 */
    private data class Snapshot(val title: String, val text: String)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        acquireLocks()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 必须立刻 startForeground，否则 Android 8+ 会抛异常
        val first = snapshot()
        startForeground(NOTIFICATION_ID, buildNotification(first))

        if (ticker == null) {
            ticker = scope.launch {
                // 两个 runner 任意一个的状态变化都重算一次通知内容
                combine(
                    OnlineQueryRunner.stats,
                    OnlineQueryRunner.running,
                    RoomTempQueryRunner.state,
                    RoomTempQueryRunner.running
                ) { _, _, _, _ -> snapshot() }
                    .distinctUntilChanged()
                    .collect { snap ->
                        runCatching {
                            getSystemService(NotificationManager::class.java)
                                ?.notify(NOTIFICATION_ID, buildNotification(snap))
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.cancel()
        ticker = null
        releaseLocks()
        scope.cancel()
        // 退前台并撤掉常驻通知：查询结束就该彻底消失，不能留在通知栏假装还在跑
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        super.onDestroy()
    }

    // ───────────────────────── 锁 ─────────────────────────

    private fun acquireLocks() {
        // CPU 不休眠
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "a666:online_query").apply {
                setReferenceCounted(false)
                acquire(6 * 3600_000L)
            }
        }
        // WiFi 不降功耗（HIGH_PERF 在高版本已标记废弃，但仍是唯一能在息屏后保持 WiFi 活跃的模式）
        @Suppress("DEPRECATION")
        runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "a666:online_query_wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wifiLock = null
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    // ───────────────────────── 通知 ─────────────────────────

    /**
     * 当前在跑的是哪个（或哪几个）runner，就显示对应的标题与进度。
     *
     * 同一个服务只有一个常驻通知，两种查询若同时跑就用两行正文并排显示，
     * 不能只显示其中一个——否则另一个会看起来像卡住了。
     */
    private fun snapshot(): Snapshot {
        val rt = RoomTempQueryRunner.state.value
        val roomRunning = rt.running
        val onlineRunning = OnlineQueryRunner.running.value

        val roomLine = if (roomRunning) "室温：" + rt.phase.ifBlank { "正在准备查询…" } else null
        val onlineLine = if (onlineRunning) "在线：" + onlineText(OnlineQueryRunner.stats.value) else null

        val title = when {
            roomRunning && onlineRunning -> "在线查询 + 室温查询进行中"
            roomRunning -> "室温查询进行中"
            else -> "在线查询进行中"
        }
        val text = listOfNotNull(onlineLine, roomLine).joinToString("\n")
            .ifBlank { "正在准备查询…" }
        return Snapshot(title, text)
    }

    /** 在线查询的一行进度 */
    private fun onlineText(s: QueryStats): String = when {
        s.tokenInvalid -> "Token 已失效，请重新授权后点「继续」"
        s.total <= 0 -> "正在准备查询…"
        else -> buildString {
            append("已查 ${s.done}/${s.total} 户")
            append(" · 欠费 ${s.owed}")
            append(" · 已缴 ${s.paid}")
            if (s.blocked > 0) append(" · 禁缴 ${s.blocked}")
            if (s.failed > 0) append(" · 失败 ${s.failed}")
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "查询进行中", NotificationManager.IMPORTANCE_LOW).apply {
                description = "在线查询 / 室温查询进行中的常驻通知，用于保证息屏后继续查询"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun buildNotification(snap: Snapshot): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(snap.title)
            .setContentText(snap.text)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("${snap.text}\n查询在后台运行，点这里返回 App 查看详情")
            )
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
