package com.example.a666.oa

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * 「高代价保活」的载体：常驻 WakeLock + 播放静音音频。
 *
 * 两个开关都在保活向导里，默认关。服务只在任一开关打开时存在：
 * - WakeLock 用 10 分钟超时 + 每 9 分钟续期，不做无限期持锁；
 * - 安全阀：开关打开时火力全开，但满足任一条件就整体暂停（释放锁 + 停音频）——
 *   系统进入省电模式、电量低于用户设定的阈值（5%–25%，可关掉）。
 * 暂停原因写进 KeepAliveConfig，向导页据此显示「已暂停（原因）」。
 */
class OaPersistService : Service() {

    companion object {
        private const val CH = "a666_oa_keepalive"
        private const val NID = 7703
        private const val WAKE_TAG = "a666:keepalive"

        private const val WAKE_HOLD_MS = 10 * 60_000L
        private const val RENEW_MS = 9 * 60_000L
        private const val GUARD_MS = 5 * 60_000L

        /** 当前服务是否活着（向导页状态用；进程被杀会随之归 false） */
        @Volatile
        var running: Boolean = false
            private set

        fun intent(ctx: Context): Intent = Intent(ctx, OaPersistService::class.java)

        fun start(ctx: Context) {
            if (!KeepAliveConfig.persistNeeded(ctx)) return
            runCatching { ContextCompat.startForegroundService(ctx, intent(ctx)) }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(intent(ctx)) }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var wake: PowerManager.WakeLock? = null
    private var paused: String = ""

    private val renew = object : Runnable {
        override fun run() {
            if (!KeepAliveConfig.wakeLock(this@OaPersistService) || !KeepAliveConfig.persistNeeded(this@OaPersistService)) {
                return
            }
            val wl = wake ?: runCatching {
                getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
                    .apply { setReferenceCounted(false) }
            }.getOrNull()?.also { wake = it }
            runCatching { wl?.acquire(WAKE_HOLD_MS) }
            main.postDelayed(this, RENEW_MS)
        }
    }

    private val guard = object : Runnable {
        override fun run() {
            applySafetyValves()
            main.postDelayed(this, GUARD_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        if (!KeepAliveConfig.persistNeeded(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NID, buildNotification())
        running = true
        // 每次 startCommand 先重来一遍定时器，避免重复 post
        main.removeCallbacks(renew)
        main.removeCallbacks(guard)
        applySafetyValves()
        main.postDelayed(guard, GUARD_MS)
        return START_STICKY
    }

    /**
     * 安全阀：省电模式、电量过低时整体暂停；条件解除后自动恢复。
     * 两个开关都关掉时直接收工。
     */
    private fun applySafetyValves() {
        if (!KeepAliveConfig.persistNeeded(this)) {
            stopSelf()
            return
        }
        val reasons = mutableListOf<String>()
        if (KeepAliveConfig.batteryGuard(this)) {
            val pm = getSystemService(PowerManager::class.java)
            if (pm?.isPowerSaveMode == true) reasons += "系统省电模式"
            val level = batteryLevel()
            if (level in 0..KeepAliveConfig.floor(this)) reasons += "电量 ${level}%"
        }
        paused = reasons.joinToString("、")
        KeepAliveConfig.setPausedReason(this, paused)

        if (paused.isNotEmpty()) {
            releaseWake()
            SilentAudioKeeper.stop()
        } else {
            if (KeepAliveConfig.wakeLock(this)) {
                main.removeCallbacks(renew)
                renew.run()
            } else {
                main.removeCallbacks(renew)
                releaseWake()
            }
            if (KeepAliveConfig.silentAudio(this)) SilentAudioKeeper.start(this) else SilentAudioKeeper.stop()
        }
        updateNotification()
    }

    private fun batteryLevel(): Int = runCatching {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return@runCatching -1
        val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        lv * 100 / sc
    }.getOrDefault(-1)

    private fun releaseWake() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "后台保活", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CH)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("后台保活运行中")
        .setContentText(statusText())
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .build()

    private fun statusText(): String {
        val parts = mutableListOf<String>()
        if (KeepAliveConfig.wakeLock(this)) parts += "CPU 保持唤醒"
        if (KeepAliveConfig.silentAudio(this)) parts += "静音音频"
        val base = if (parts.isEmpty()) "已停止" else parts.joinToString(" + ")
        return if (paused.isEmpty()) "$base · 在保活向导里可关" else "$base · 已暂停（$paused）"
    }

    private fun updateNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NID, buildNotification())
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(renew)
        main.removeCallbacks(guard)
        releaseWake()
        SilentAudioKeeper.stop()
        running = false
        KeepAliveConfig.setPausedReason(this, "")
        super.onDestroy()
    }
}
