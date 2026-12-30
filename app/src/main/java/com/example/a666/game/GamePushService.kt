package com.example.a666.game

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * 《供暖大冒险》自动战斗常驻（specialUse 前台服务 + CPU 唤醒锁）。
 *
 * 目的只有一个：锁屏、切后台、锁屏久放时，推图心跳（GameEngine.startLoop）不被系统冻住。
 * 只在「自动战斗」开着时运行；关掉自动战斗或退出游戏页就停，通知栏不常驻。
 */
class GamePushService : Service() {

    companion object {
        private const val CH = "a666_game_push"
        private const val NID = 7710
        private const val WAKE_TAG = "a666:game-push"

        fun intent(ctx: Context): Intent = Intent(ctx, GamePushService::class.java)

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, intent(ctx)) }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(intent(ctx)) }
        }
    }

    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        startForeground(NID, notification())
        // 只持 CPU 锁、不亮屏：锁屏状态下心跳照跑，屏幕熄灭不影响
        if (wake == null) {
            wake = runCatching {
                getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG)
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }.getOrNull()
        }
        // 进程被系统回收后 START_STICKY 把服务拉起来时，引擎单例和心跳可能还没建：
        // 这里补拿一次单例，让自动战斗在用户没打开 App 的情况下也能接着跑（引擎已存在时是空操作）
        runCatching { GameEngine.get(applicationContext) }
        return START_STICKY
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "供暖大冒险推图", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification() = NotificationCompat.Builder(this, CH)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle("供暖大冒险 · 推图中")
        .setContentText("锁屏、切后台也不暂停；关掉自动战斗即停止")
        .setOngoing(true)
        .setSilent(true)
        .setOnlyAlertOnce(true)
        .build()

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        super.onDestroy()
    }
}
