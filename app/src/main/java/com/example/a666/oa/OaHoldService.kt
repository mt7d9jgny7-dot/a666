package com.example.a666.oa

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 打卡窗口内常驻（specialUse 前台服务）。
 *
 * 不是 7×24 常驻：时段开始前 30 分钟被闹钟拉起，到时段结束就 stopSelf。
 * 作用是把「窗口内进程被 ROM 清掉」的概率压到最低，配合 OaCheckinRunner 的
 * 每 5 秒换点重试，窗口内基本不会出现「重试到一半进程没了」。
 */
class OaHoldService : Service() {

    companion object {
        private const val CH = "a666_oa_hold"
        private const val NID = 7704
        private const val WAKE_TAG = "a666:oa-hold"

        /** 窗口开始前多久进入常驻 */
        const val LEAD_MS = 30 * 60_000L

        fun intent(ctx: Context, index: Int): Intent =
            Intent(ctx, OaHoldService::class.java).putExtra("window_index", index)

        fun start(ctx: Context, index: Int) {
            runCatching { ContextCompat.startForegroundService(ctx, intent(ctx, index)) }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(intent(ctx, 0)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val raw = intent?.getIntExtra("window_index", -1)
        val index = if (raw == null) -1 else raw
        val windows = OaWindows.all(this)
        val w = windows.firstOrNull { it.index == index }
        val guarded = KeepAliveConfig.holdWindow(this) && OaPrefs.enabled(this) && OaDeviceCode.allowed(this) &&
            com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
        if (w == null || !guarded) {
            stopSelf()
            return START_NOT_STICKY
        }
        val now = System.currentTimeMillis()
        val startAt = OaTime.start(OaTime.today(), w)
        val endAt = OaTime.end(OaTime.today(), w)
        if (now > endAt || now < startAt - LEAD_MS - 5 * 60_000L) {
            // 已经过窗，或提前太多（闹钟重排残留）：不占着通知栏
            stopSelf()
            return START_NOT_STICKY
        }

        createChannel()
        startForeground(NID, notification(w))
        // 服务活着期间一直持锁：到窗口结束 + 2 分钟
        wake = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
                .apply {
                    setReferenceCounted(false)
                    acquire((endAt - now + 120_000L).coerceAtLeast(60_000L))
                }
        }.getOrNull()

        scope.launch {
            delay((endAt - System.currentTimeMillis() + 60_000L).coerceAtLeast(1_000L))
            stopSelf()
        }
        return START_STICKY
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "打卡窗口保活", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(w: OaWindow) = NotificationCompat.Builder(this, CH)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("打卡窗口保活中")
        .setContentText("${w.label} ${OaTime.windowText(w)} · 窗口结束自动释放")
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .build()

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        super.onDestroy()
    }
}
