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
     * 关键闹钟：优先「系统闹钟级别」（`setAlarmClock`，Doze 下也准点、不受每 9 分钟一次配额限制），
     * 精确闹钟权限没有、或保活向导里把这一档关掉时，退回 [setExact]。
     *
     * 打卡一路早就这么做了，外出单原来只用 `setExactAndAllowWhileIdle`：同样的 10 分钟窗口，
     * 深度空闲里被合并推迟几分钟就落到窗口外，当天直接作废（2026-12-31 06:23 那次就是这样）。
     */
    fun setCritical(ctx: Context, am: AlarmManager, at: Long, pi: PendingIntent, showIntent: PendingIntent?) {
        val exactOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exactOk && showIntent != null && KeepAliveConfig.alarmClock(ctx)) {
            val info = AlarmManager.AlarmClockInfo(at, showIntent)
            if (runCatching { am.setAlarmClock(info, pi) }.isSuccess) return
        }
        setExact(am, at, pi)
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