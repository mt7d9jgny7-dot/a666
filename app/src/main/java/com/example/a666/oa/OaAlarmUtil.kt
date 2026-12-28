package com.example.a666.oa

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.PowerManager

/** 打卡与外出单共用的闹钟 / wakelock 小工具，避免两套调度各写一份。 */
object OaAlarmUtil {

    /** 系统是否允许精确闹钟（Android 12 起需要授权，被关掉就只能用不精确闹钟） */
    fun exactAllowed(ctx: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@runCatching true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return@runCatching true
        am.canScheduleExactAlarms()
    }.getOrDefault(false)

    /** 精确闹钟优先，无权限或失败时退回 Doze 下也能响的普通闹钟 */
    fun setExact(am: AlarmManager, at: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        }
    }

    /**
     * 申请一段非引用计数的 PARTIAL_WAKE_LOCK：
     * 预热要握到计划时刻之后；普通触发可能重试到窗口结束，握到 [capMs]。
     */
    fun acquireWake(
        ctx: Context,
        tag: String,
        warm: Boolean,
        plannedAt: Long,
        capMs: Long = 1_200_000L
    ): PowerManager.WakeLock? = runCatching {
        val hold = if (warm && plannedAt > 0) {
            (plannedAt - System.currentTimeMillis()) + 120_000L
        } else capMs
        ctx.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
            .apply {
                setReferenceCounted(false)
                acquire(hold.coerceIn(60_000L, capMs))
            }
    }.getOrNull()
}