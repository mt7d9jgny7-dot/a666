package com.example.a666.oa

import android.content.Context

/**
 * 后台保活向导里的开关配置。
 *
 * 全部是「能力开关」，不含任何密钥材料，所以不加密、直接落 SharedPreferences：
 * 丢了最多是回到默认值，不影响登录凭据。
 *
 * 默认口径：
 * - 增强三项（系统闹钟级别唤醒 / 15 分钟核对补跑 / 打卡窗口常驻）默认开；
 * - 高权限两项（无障碍 / 通知监听）默认关，且只允许在保活向导里打开；
 * - 高代价两项（常驻 WakeLock / 静音音频）默认关，同样只在向导里；
 * - 电量安全阀默认开、阈值默认 15%（可 5%–25%、按 5% 步进调整，也可整体关闭）。
 */
object KeepAliveConfig {

    private const val PREFS = "oa_keepalive"

    const val KEY_ALARM_CLOCK = "alarm_clock"
    const val KEY_CHECK_JOB = "check_job"
    const val KEY_HOLD_WINDOW = "hold_window"
    const val KEY_ACC = "acc"
    const val KEY_NOTIFY = "notify_listener"
    const val KEY_WAKELOCK = "wakelock"
    const val KEY_SILENT = "silent_audio"
    const val KEY_GUARD = "battery_guard"
    const val KEY_FLOOR = "battery_floor"
    /** 运行时状态：被安全阀暂停的原因（空串表示正常） */
    const val KEY_PAUSED = "paused_reason"

    const val FLOOR_MIN = 5
    const val FLOOR_MAX = 25
    const val FLOOR_STEP = 5
    const val FLOOR_DEFAULT = 15

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun alarmClock(ctx: Context) = p(ctx).getBoolean(KEY_ALARM_CLOCK, true)
    fun checkJob(ctx: Context) = p(ctx).getBoolean(KEY_CHECK_JOB, true)
    fun holdWindow(ctx: Context) = p(ctx).getBoolean(KEY_HOLD_WINDOW, true)
    fun acc(ctx: Context) = p(ctx).getBoolean(KEY_ACC, false)
    fun notifyListener(ctx: Context) = p(ctx).getBoolean(KEY_NOTIFY, false)
    fun wakeLock(ctx: Context) = p(ctx).getBoolean(KEY_WAKELOCK, false)
    fun silentAudio(ctx: Context) = p(ctx).getBoolean(KEY_SILENT, false)
    fun batteryGuard(ctx: Context) = p(ctx).getBoolean(KEY_GUARD, true)

    fun floor(ctx: Context): Int =
        p(ctx).getInt(KEY_FLOOR, FLOOR_DEFAULT).coerceIn(FLOOR_MIN, FLOOR_MAX)

    fun set(ctx: Context, key: String, value: Boolean) {
        p(ctx).edit().putBoolean(key, value).apply()
    }

    fun setFloor(ctx: Context, value: Int) {
        val v = ((value + FLOOR_STEP / 2) / FLOOR_STEP * FLOOR_STEP).coerceIn(FLOOR_MIN, FLOOR_MAX)
        p(ctx).edit().putInt(KEY_FLOOR, v).apply()
    }

    fun pausedReason(ctx: Context): String = p(ctx).getString(KEY_PAUSED, "").orEmpty()

    fun setPausedReason(ctx: Context, reason: String) {
        p(ctx).edit().putString(KEY_PAUSED, reason).apply()
    }

    /** 两个「高代价」开关任一打开，就需要常驻服务；都关掉时调用方应该把它停掉 */
    fun persistNeeded(ctx: Context) = wakeLock(ctx) || silentAudio(ctx)

    /** 五组开关里已打开的数量，向导页顶部进度用 */
    fun readiness(ctx: Context): Pair<Int, Int> {
        val on = listOf(
            alarmClock(ctx), checkJob(ctx), holdWindow(ctx),
            acc(ctx), notifyListener(ctx), wakeLock(ctx), silentAudio(ctx)
        ).count { it }
        return on to 7
    }
}
