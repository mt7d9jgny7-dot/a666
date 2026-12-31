package com.example.a666.oa

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.a666.MainActivity
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random

/** 自动报外出单总开关 + 当前选中的模板槽位。 */
object OaOutingPrefs {
    private const val FILE = "oa_outing"
    private const val K_ENABLED = "enabled"
    private const val K_SLOT = "slot"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean(K_ENABLED, false)
    fun setEnabled(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ENABLED, on).commit()

    fun slot(ctx: Context): Int = sp(ctx).getInt(K_SLOT, 1).coerceIn(1, OaOutingTemplateStore.SLOTS)
    fun setSlot(ctx: Context, slot: Int) {
        sp(ctx).edit().putInt(K_SLOT, slot.coerceIn(1, OaOutingTemplateStore.SLOTS)).commit()
    }
}

/**
 * 一个外出单模板。
 *
 * weekdays 是位掩码：bit0=周一 … bit4=周五。只支持工作日。
 * 每个模板可勾 1–2 个填报时段；**一天最多只成功提报一张**（见 [OaOutingRunStore]），
 * 当天先到的一段成功之后，其余时段/模板自动跳过。
 */
data class OaOutingTemplate(
    val slot: Int,
    val name: String = "模板 $slot",
    val weekdays: Int = 0b0011111,
    val out1Enabled: Boolean = true,
    val fill1Start: String = "08:00",
    val fill1End: String = "08:30",
    val out1Start: String = "08:30",
    val out1End: String = "17:30",
    val out2Enabled: Boolean = false,
    val fill2Start: String = "17:50",
    val fill2End: String = "18:00",
    val out2Start: String = "18:00",
    val out2End: String = "22:30",
    val reason: String = ""
) {
    data class Period(
        val index: Int,
        val fillStart: String,
        val fillEnd: String,
        val outStart: String,
        val outEnd: String
    )

    fun period(index: Int): Period? = when (index) {
        0 -> if (out1Enabled) Period(0, fill1Start, fill1End, out1Start, out1End) else null
        1 -> if (out2Enabled) Period(1, fill2Start, fill2End, out2Start, out2End) else null
        else -> null
    }

    /** 只返回勾选了的时段；一条都没勾就返回空列表。 */
    fun periods(): List<Period> = listOfNotNull(period(0), period(1))

    val validTimes: Boolean
        get() {
            val ps = periods()
            if (ps.isEmpty()) return false
            return ps.all { p ->
                val fs = parseHm(p.fillStart) ?: return@all false
                val fe = parseHm(p.fillEnd) ?: return@all false
                val os = parseHm(p.outStart) ?: return@all false
                val oe = parseHm(p.outEnd) ?: return@all false
                fe > fs && oe > os
            }
        }

    /** 四个模板里只有选过星期、填了事由、至少勾一个时段且时间合法的才会被排进闹钟。 */
    val active: Boolean
        get() = weekdays and 0x1F != 0 && reason.trim().isNotEmpty() &&
            reason.length <= 255 && validTimes

    /**
     * 这一天是否执行本模板：
     * - 法定节假日一律不执行（内置国务院放假安排，见 [OaHoliday]）；
     * - 调休补班日（周末上班）按工作日执行，只要模板勾了任意星期；
     * - 其余按模板勾选的星期位判断。
     */
    fun on(date: LocalDate): Boolean {
        if (OaHoliday.isMakeupWorkday(date)) return (weekdays and 0x1F) != 0
        if (OaHoliday.isHoliday(date)) return false
        return (weekdays and (1 shl (date.dayOfWeek.value - 1))) != 0
    }

    /**
     * 影响闹钟排布的字段快照。只有这些字段变化才需要重排闹钟；
     * 事由的具体文字不影响触发时间，输入时不必每次按键都重排 8 个闹钟。
     */
    fun scheduleSignature(): String = listOf(
        weekdays, out1Enabled, fill1Start, fill1End, out1Start, out1End,
        out2Enabled, fill2Start, fill2End, out2Start, out2End,
        reason.trim().isNotEmpty()
    ).joinToString("|")
}

private fun parseHm(text: String): LocalTime? =
    runCatching { LocalTime.parse(text) }.getOrNull()

/**
 * 「明日填报计划」的判定与文案（「今日计划」卡最下方那一行）。
 *
 * 判定口径与排闹钟、执行端完全同源：总开关开 && 模板已启用 && [OaOutingTemplate.on]（含节假日 / 调休补班），
 * 不会出现「页面说明天有、闹钟不排」。
 */
object OaOutingTomorrow {
    private const val WEEK = "一二三四五六日"

    /** 该日期不执行本模板的原因；会执行返回 null。顺序：模板未启用 → 法定节假日 → 周末 → 星期未勾选。 */
    fun skipReason(t: OaOutingTemplate, date: LocalDate): String? = when {
        !t.active -> "当前模板未启用"
        OaHoliday.isHoliday(date) -> "法定节假日"
        !OaHoliday.isMakeupWorkday(date) && date.dayOfWeek.value > 5 -> "周末"
        !t.on(date) -> "模板未勾选周${WEEK[date.dayOfWeek.value - 1]}"
        else -> null
    }

    fun dateText(date: LocalDate): String =
        "${OaTime.dateKey(date)} 周${WEEK[date.dayOfWeek.value - 1]}"

    /**
     * 有：`明日填报计划（2026-12-31 周四）：有 · 第1段 06:10–06:30 · 预计 06:22:41`
     * 无：`明日填报计划（2027-01-01 周五）：无 · 法定节假日`
     * [planned] 与闹钟共用 [OaOutingPlanStore.plannedFillAt] 落盘的同一份随机时刻。
     */
    fun line(
        t: OaOutingTemplate,
        date: LocalDate,
        enabled: Boolean,
        planned: List<Pair<OaOutingTemplate.Period, Long>>
    ): String {
        val head = "明日填报计划（${dateText(date)}）："
        val reason = if (!enabled) "自动报外出单未开启" else skipReason(t, date)
        if (reason != null) return head + "无 · $reason"
        val segs = planned.joinToString(" · ") { (p, at) ->
            "第${p.index + 1}段 ${p.fillStart}–${p.fillEnd} · 预计 ${OaTime.format(at)}"
        }
        return head + "有 · " + segs
    }
}

/** 「7分52秒」这类人话时长，用在「超窗多少」的痕迹里 */
private fun spanText(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return if (total >= 60L) "${total / 60}分${total % 60}秒" else "${total}秒"
}

/** 当天每个填报时段的随机上报时刻：生成一次后落盘，页面与闹钟共用同一个值。 */
object OaOutingPlanStore {
    private const val FILE = "oa_outing_plan"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun plannedFillAt(ctx: Context, t: OaOutingTemplate, p: OaOutingTemplate.Period, date: LocalDate): Long =
        synchronized(this) {
            val fs = parseHm(p.fillStart) ?: return 0L
            val fe = parseHm(p.fillEnd) ?: return 0L
            val start = OaTime.at(date, fs.hour, fs.minute)
            val end = OaTime.at(date, fe.hour, fe.minute)
            if (end <= start) return 0L

            val key = "fill:${OaTime.dateKey(date)}:${t.slot}:${p.index}"
            val prefs = sp(ctx)
            val saved = prefs.getLong(key, 0L)
            if (saved in start..end) return saved

            // 随机点只落在窗口「前 2/3」：原来一直贴着「结束前 90 秒」抽，
            // 系统把闹钟推迟几分钟就落到窗口外，10 分钟的窗口当天直接报废（2026-12-31 06:23:27 那次）。
            val span = end - start
            val latest = start + (span * 2L) / 3L
            val at = if (latest > start) start + Random.nextLong(latest - start + 1) else start
            val edit = prefs.edit().putLong(key, at)
            // 新生成时顺手清掉历史日期的计划，避免 prefs 随天数无限增长
            val todayKey = OaTime.dateKey()
            prefs.all.keys.forEach { k ->
                if (k.startsWith("fill:") && k.removePrefix("fill:").substringBefore(':') < todayKey) {
                    edit.remove(k)
                }
            }
            edit.commit()
            at
        }
}

/** 四个模板槽位，逐项落盘，改一项不影响其它项。 */
object OaOutingTemplateStore {
    const val SLOTS = 4
    private const val FILE = "oa_outing_tpl"
    private const val DEFAULT_WEEKDAYS = 0b0011111

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<OaOutingTemplate> = (1..SLOTS).map { load(ctx, it) }

    fun load(ctx: Context, slot: Int): OaOutingTemplate {
        val p = sp(ctx)
        return OaOutingTemplate(
            slot = slot,
            name = p.getString("name:$slot", null)?.takeIf { it.isNotBlank() }
                ?: "模板 $slot",
            weekdays = p.getInt("weekdays:$slot", DEFAULT_WEEKDAYS) and 0x1F,
            out1Enabled = p.getBoolean("out1Enabled:$slot", true),
            fill1Start = p.getString("fillStart:$slot", null) ?: "08:00",
            fill1End = p.getString("fillEnd:$slot", null) ?: "08:30",
            out1Start = p.getString("outStart:$slot", null) ?: "08:30",
            out1End = p.getString("outEnd:$slot", null) ?: "17:30",
            out2Enabled = p.getBoolean("out2Enabled:$slot", false),
            fill2Start = p.getString("fill2Start:$slot", null) ?: "17:50",
            fill2End = p.getString("fill2End:$slot", null) ?: "18:00",
            out2Start = p.getString("out2Start:$slot", null) ?: "18:00",
            out2End = p.getString("out2End:$slot", null) ?: "22:30",
            reason = p.getString("reason:$slot", null).orEmpty()
        )
    }

    fun save(ctx: Context, t: OaOutingTemplate) {
        sp(ctx).edit()
            .putString("name:${t.slot}", t.name.trim().take(20))
            .putInt("weekdays:${t.slot}", t.weekdays and 0x1F)
            .putBoolean("out1Enabled:${t.slot}", t.out1Enabled)
            .putString("fillStart:${t.slot}", t.fill1Start)
            .putString("fillEnd:${t.slot}", t.fill1End)
            .putString("outStart:${t.slot}", t.out1Start)
            .putString("outEnd:${t.slot}", t.out1End)
            .putBoolean("out2Enabled:${t.slot}", t.out2Enabled)
            .putString("fill2Start:${t.slot}", t.fill2Start)
            .putString("fill2End:${t.slot}", t.fill2End)
            .putString("out2Start:${t.slot}", t.out2Start)
            .putString("out2End:${t.slot}", t.out2End)
            .putString("reason:${t.slot}", t.reason.take(255))
            .apply()
    }
}

/**
 * 自动报外出单的执行记录（1.9.44 起重构为「按自然日唯一」）。
 *
 * - 天级状态 `day:*`：`NONE / SENDING / OK / FAILED / UNCERTAIN / REMOTE`，**唯一决定今天还能不能再报**：
 *   今天只要成功过一次（OK）、上一次提交结果未知（UNCERTAIN）或联网核对到 OA 今日已提交外出单（REMOTE），
 *   其余模板/时段全部跳过；
 * - 时段级明细 `fired/at/ok/msg/tries:$date:$slot:$period`：只用于「今日计划」显示与单段重试计数。
 */
object OaOutingRunStore {
    private const val FILE = "oa_outing_run"
    private const val STALE_SENDING_MS = 10 * 60_000L

    enum class DayStatus { NONE, SENDING, OK, FAILED, UNCERTAIN, REMOTE }

    data class DayState(
        val status: DayStatus,
        val slot: Int,
        val period: Int,
        val at: Long,
        val okAt: Long,
        val msg: String
    ) {
        val done: Boolean get() = status == DayStatus.OK || status == DayStatus.UNCERTAIN || status == DayStatus.REMOTE
    }

    data class State(
        val fired: Boolean,
        val at: Long,
        val ok: Boolean?,
        val msg: String,
        /** 最近一次闹钟在系统里响的时刻（0 = 今天这个时段一次都没响过） */
        val alarmAt: Long = 0L,
        /** 闹钟来源：主 / 预热 / 兜底核对 */
        val alarmKind: String = "",
        /** 最近一次执行端真正进场（跨过窗口判断）的时刻 */
        val wakeAt: Long = 0L,
        /** 进场判定：正常 / 早于窗口 xx / 超出窗口 xx（超窗就是漏报的直接证据） */
        val wakeNote: String = ""
    )

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun firedKey(date: String, slot: Int, period: Int) = "fired:$date:$slot:$period"
    private fun atKey(date: String, slot: Int, period: Int) = "at:$date:$slot:$period"
    private fun okKey(date: String, slot: Int, period: Int) = "ok:$date:$slot:$period"
    private fun msgKey(date: String, slot: Int, period: Int) = "msg:$date:$slot:$period"
    private fun triesKey(date: String, slot: Int, period: Int) = "tries:$date:$slot:$period"
    private fun alarmKey(date: String, slot: Int, period: Int) = "alarm:$date:$slot:$period"
    private fun wakeKey(date: String, slot: Int, period: Int) = "wake:$date:$slot:$period"

    /**
     * 闹钟到点先落痕：区分「闹钟根本没响」和「响了但执行端没进场」。
     * 没有这两笔记录时，页面只能显示一个空的「未执行」，2026-12-31 那天就是这么查不出原因的。
     */
    fun markAlarm(ctx: Context, date: String, slot: Int, period: Int, kind: String, at: Long = System.currentTimeMillis()) {
        runCatching {
            val p = sp(ctx)
            val e = p.edit().putString(alarmKey(date, slot, period), "$at|$kind")
            // 痕迹只留当天：顺手清掉更早的 alarm:/wake: 键，别让 prefs 随天数无限长
            p.all.keys.forEach { k ->
                if ((k.startsWith("alarm:") || k.startsWith("wake:")) &&
                    k.substringAfter(':').substringBefore(':') < date
                ) e.remove(k)
            }
            e.apply()
        }
    }

    /** 执行端进场（跨过窗口判断那一行）之前先记一笔，超窗也留证据 */
    fun markWake(ctx: Context, date: String, slot: Int, period: Int, note: String, at: Long = System.currentTimeMillis()) {
        runCatching {
            sp(ctx).edit().putString(wakeKey(date, slot, period), "$at|$note").apply()
        }
    }

    private fun parseStamp(raw: String?): Pair<Long, String> {
        if (raw.isNullOrBlank()) return 0L to ""
        val i = raw.indexOf('|')
        if (i <= 0) return 0L to ""
        return (raw.substring(0, i).toLongOrNull() ?: 0L) to raw.substring(i + 1)
    }

    private const val K_STATUS = "day:status"
    private const val K_SLOT = "day:slot"
    private const val K_PERIOD = "day:period"
    private const val K_AT = "day:at"
    private const val K_OK_AT = "day:okAt"
    private const val K_MSG = "day:msg"

    fun dayState(ctx: Context, date: String): DayState {
        val p = sp(ctx)
        val raw = p.getString("$K_STATUS:$date", null)
        if (raw != null) {
            val status = runCatching { DayStatus.valueOf(raw) }.getOrDefault(DayStatus.NONE)
            return DayState(
                status = status,
                slot = p.getInt("$K_SLOT:$date", -1),
                period = p.getInt("$K_PERIOD:$date", -1),
                at = p.getLong("$K_AT:$date", 0L),
                okAt = p.getLong("$K_OK_AT:$date", 0L),
                msg = p.getString("$K_MSG:$date", "").orEmpty()
            )
        }
        // 1.9.43 及以前按「模板:时段」记 ok；升级当天延续「已成功」的事实，避免当天再报第二张
        for (s in 1..OaOutingTemplateStore.SLOTS) {
            for (i in 0..1) {
                if (p.getBoolean(okKey(date, s, i), false)) {
                    val st = DayState(
                        DayStatus.OK, s, i,
                        p.getLong(atKey(date, s, i), 0L),
                        p.getLong(atKey(date, s, i), 0L),
                        p.getString(msgKey(date, s, i), "").orEmpty()
                    )
                    writeDay(ctx, date, st)
                    return st
                }
            }
        }
        return DayState(DayStatus.NONE, -1, -1, 0L, 0L, "")
    }

    private fun writeDay(ctx: Context, date: String, st: DayState) {
        sp(ctx).edit()
            .putString("$K_STATUS:$date", st.status.name)
            .putInt("$K_SLOT:$date", st.slot)
            .putInt("$K_PERIOD:$date", st.period)
            .putLong("$K_AT:$date", st.at)
            .putLong("$K_OK_AT:$date", st.okAt)
            .putString("$K_MSG:$date", st.msg)
            .commit()
    }

    /** 今天是否已经不能再自动提交：已成功，或上一次结果未知。 */
    fun isDayBlocked(ctx: Context, date: String): Boolean = dayState(ctx, date).done

    /** 进程中断留下的 SENDING：超过 10 分钟还原为「结果未知」，当天不再自动重报。 */
    fun settleStale(ctx: Context, date: String, now: Long = System.currentTimeMillis()) {
        synchronized(this) {
            val st = dayState(ctx, date)
            if (st.status == DayStatus.SENDING && now - st.at >= STALE_SENDING_MS) {
                writeDay(
                    ctx, date,
                    st.copy(status = DayStatus.UNCERTAIN, msg = "上次提报进程中断，结果未知，今日不再自动重报")
                )
            }
        }
    }

    /** 原子抢占今天的唯一提交权：返回 true 才允许真正发请求。 */
    fun beginDay(
        ctx: Context, date: String, slot: Int, period: Int,
        now: Long = System.currentTimeMillis()
    ): Boolean = synchronized(this) {
        val st = dayState(ctx, date)
        if (st.done || st.status == DayStatus.SENDING) return@synchronized false
        writeDay(ctx, date, DayState(DayStatus.SENDING, slot, period, now, 0L, ""))
        true
    }

    /**
     * 联网核对确认 OA 今日已有外出单（已提交，含审批中）：当天自动上报直接跳过。
     * 已有成功（OK）或正在提交（SENDING）不覆盖；返回 true 表示状态有变化（调用方据此重排闹钟）。
     */
    fun markRemote(
        ctx: Context, date: String, msg: String,
        now: Long = System.currentTimeMillis()
    ): Boolean = synchronized(this) {
        val st = dayState(ctx, date)
        if (st.status == DayStatus.OK || st.status == DayStatus.SENDING) return@synchronized false
        if (st.status == DayStatus.REMOTE && st.msg == msg) return@synchronized false
        writeDay(ctx, date, DayState(DayStatus.REMOTE, -1, -1, now, 0L, msg))
        true
    }

    fun finishOk(ctx: Context, date: String, slot: Int, period: Int, msg: String, at: Long) {
        synchronized(this) {
            writeDay(ctx, date, DayState(DayStatus.OK, slot, period, at, at, msg))
            sp(ctx).edit()
                .putBoolean(okKey(date, slot, period), true)
                .putLong(atKey(date, slot, period), at)
                .putString(msgKey(date, slot, period), msg)
                .commit()
        }
    }

    fun finishFailed(ctx: Context, date: String, slot: Int, period: Int, msg: String, at: Long) {
        synchronized(this) {
            writeDay(ctx, date, DayState(DayStatus.FAILED, slot, period, at, 0L, msg))
            sp(ctx).edit()
                .putBoolean(okKey(date, slot, period), false)
                .putString(msgKey(date, slot, period), msg)
                .commit()
        }
    }

    fun finishUncertain(ctx: Context, date: String, slot: Int, period: Int, msg: String, at: Long) {
        synchronized(this) {
            writeDay(ctx, date, DayState(DayStatus.UNCERTAIN, slot, period, at, 0L, msg))
            sp(ctx).edit()
                .putBoolean(okKey(date, slot, period), false)
                .putString(msgKey(date, slot, period), msg)
                .commit()
        }
    }

    fun state(ctx: Context, date: String, slot: Int, period: Int): State {
        val p = sp(ctx)
        val fired = p.getBoolean(firedKey(date, slot, period), false)
        val at = if (p.contains(atKey(date, slot, period))) p.getLong(atKey(date, slot, period), 0L) else 0L
        val ok = if (p.contains(okKey(date, slot, period))) p.getBoolean(okKey(date, slot, period), false) else null
        val msg = p.getString(msgKey(date, slot, period), "").orEmpty()
        val (alarmAt, alarmKind) = parseStamp(p.getString(alarmKey(date, slot, period), null))
        val (wakeAt, wakeNote) = parseStamp(p.getString(wakeKey(date, slot, period), null))
        return State(fired, at, ok, msg, alarmAt, alarmKind, wakeAt, wakeNote)
    }

    fun markFired(ctx: Context, date: String, slot: Int, period: Int) {
        sp(ctx).edit()
            .putBoolean(firedKey(date, slot, period), true)
            .putLong(atKey(date, slot, period), System.currentTimeMillis())
            .commit()
    }

    /** 抢这一段今天的触发权：预热与主闹钟可能同时到点，只有抢到的那一次真正提交 */
    fun markFiredOnce(ctx: Context, date: String, slot: Int, period: Int): Boolean = synchronized(this) {
        val p = sp(ctx)
        if (p.getBoolean(firedKey(date, slot, period), false)) false
        else {
            p.edit()
                .putBoolean(firedKey(date, slot, period), true)
                .putLong(atKey(date, slot, period), System.currentTimeMillis())
                .commit()
        }
    }

    fun attempts(ctx: Context, date: String, slot: Int, period: Int): Int =
        sp(ctx).getInt(triesKey(date, slot, period), 0)

    fun bumpAttempt(ctx: Context, date: String, slot: Int, period: Int) {
        val p = sp(ctx)
        p.edit().putInt(triesKey(date, slot, period), p.getInt(triesKey(date, slot, period), 0) + 1).commit()
    }
}

/**
 * 每天只排「最近的一个候选」（按计划时刻最早）的一套闹钟：
 * 计划时刻前 [OaAlarmScheduler.WARM_LEAD_MS] 预热闹钟，计划时刻主闹钟，填报窗口结束前 2 分钟核对闹钟；
 * 三路在 [OaOutingService] 里抢 [OaOutingRunStore.markFiredOnce] 与天级 [OaOutingRunStore.beginDay]，
 * 一天最多成功提报一次（跨模板、跨时段全局生效，节假日不排）。
 */
object OaOutingScheduler {
    private const val ACTION = "com.example.a666.oa.OUTING_ALARM"
    const val ACTION_WARM = "com.example.a666.oa.OUTING_WARM"
    const val ACTION_CHECK = "com.example.a666.oa.OUTING_CHECK"
    private const val BASE_REQUEST = 7600
    private const val WARM_REQUEST = 7900
    private const val CHECK_REQUEST = 7950
    /** setAlarmClock 的「点图标去哪」：单独号段，别和打卡的 7900 / 常驻的 7570 撞号 */
    private const val SHOW_REQUEST = 8900

    private data class Candidate(
        val t: OaOutingTemplate,
        val p: OaOutingTemplate.Period,
        val date: LocalDate,
        val at: Long
    )

    fun scheduleAll(ctx: Context) {
        runCatching {
            val levelOk = AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)
            if (!OaOutingPrefs.enabled(ctx) || !OaDeviceCode.allowed(ctx) || !levelOk) {
                cancelAll(ctx)
                return
            }
            val now = System.currentTimeMillis()
            val today = OaTime.date(now)
            val todayKey = OaTime.dateKey(today)
            OaOutingRunStore.settleStale(ctx, todayKey, now)
            // 让 15 分钟那一层把外出单也纳入自愈（原来它只管打卡，外出单闹钟一丢就整天空白）
            runCatching { OaCheckJob.schedule(ctx) }

            // 一天只报一张：先清掉全部旧闹钟，再只给「最近的一个候选」排一套
            cancelAll(ctx)
            if (OaOutingRunStore.isDayBlocked(ctx, todayKey)) return

            var best: Candidate? = null
            OaOutingTemplateStore.all(ctx).forEach { t ->
                if (!t.active) return@forEach
                for (index in 0..1) {
                    val p = t.period(index) ?: continue
                    val at = nextRun(ctx, t, p, now) ?: continue
                    val cur = best
                    if (cur == null || at < cur.at) best = Candidate(t, p, OaTime.date(at), at)
                }
            }
            val chosen = best ?: return
            schedule(ctx, chosen, now)
        }
    }

    /**
     * 15 分钟兜底那一路用的「补跑」：窗口内、已经过了计划时刻、还没触发过的时段，直接起执行端。
     *
     * 原来 15 分钟 Job 只管打卡（`OaCheckJob.fillFirstMissing` 只调 `OaCheckinRunner`），
     * 外出单一旦闹钟丢了就整天空白——只有进页面才会重排，而进页面时窗口早过了。
     * 返回 true 表示这一轮已经补起一个时段，本轮不用再补第二个。
     */
    fun fillMissedToday(ctx: Context): Boolean {
        return runCatching {
            if (!OaOutingPrefs.enabled(ctx) || !OaDeviceCode.allowed(ctx)) return@runCatching false
            if (!AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)) return@runCatching false
            val now = System.currentTimeMillis()
            val today = OaTime.date(now)
            val todayKey = OaTime.dateKey(today)
            OaOutingRunStore.settleStale(ctx, todayKey, now)
            if (OaOutingRunStore.isDayBlocked(ctx, todayKey)) return@runCatching false

            for (t in OaOutingTemplateStore.all(ctx)) {
                if (!t.active || !t.on(today)) continue
                for (index in 0..1) {
                    val p = t.period(index) ?: continue
                    val fs = parseHm(p.fillStart) ?: continue
                    val fe = parseHm(p.fillEnd) ?: continue
                    val start = OaTime.at(today, fs.hour, fs.minute)
                    val end = OaTime.at(today, fe.hour, fe.minute)
                    if (now !in start..end) continue
                    if (OaOutingRunStore.state(ctx, todayKey, t.slot, index).fired) continue
                    // 没到计划时刻就交给主闹钟，别把随机时刻拉回到窗口起点
                    val planned = OaOutingPlanStore.plannedFillAt(ctx, t, p, today)
                    if (planned > now) continue
                    runCatching {
                        ContextCompat.startForegroundService(
                            ctx, OaOutingService.intent(ctx, t.slot, index, 0L, false, false)
                        )
                    }
                    return@runCatching true
                }
            }
            false
        }.getOrDefault(false)
    }

    fun cancelAll(ctx: Context) {
        runCatching {
            (1..OaOutingTemplateStore.SLOTS).forEach { slot ->
                for (index in 0..1) {
                    cancelSlot(ctx, slot, index)
                    cancelWarm(ctx, slot, index)
                    cancelCheck(ctx, slot, index, false)
                    cancelCheck(ctx, slot, index, true)
                }
            }
        }
    }

    /**
     * 下一个该给 (模板, 时段) 触发的时刻：
     * - 今天：没触发过 → 计划时刻；已进窗口还没触发 → 5 秒后补；已触发但失败 → 窗口末核对再给一次（最多 2 次）；
     * - 今天不行就顺延到 1..7 天内的下一个执行日（跳过节假日/周末/模板没勾的星期）。
     */
    fun nextRun(ctx: Context, t: OaOutingTemplate, p: OaOutingTemplate.Period, now: Long): Long? {
        val fillStart = parseHm(p.fillStart) ?: return null
        val fillEnd = parseHm(p.fillEnd) ?: return null
        val today = OaTime.date(now)
        val todayKey = OaTime.dateKey(today)

        if (t.on(today)) {
            val start = OaTime.at(today, fillStart.hour, fillStart.minute)
            val end = OaTime.at(today, fillEnd.hour, fillEnd.minute)
            if (now <= end) {
                val day = OaOutingRunStore.dayState(ctx, todayKey)
                if (day.status != OaOutingRunStore.DayStatus.SENDING) {
                    val st = OaOutingRunStore.state(ctx, todayKey, t.slot, p.index)
                    val checkAt = end - OaAlarmScheduler.CHECK_LEAD_MS
                    if (!st.fired) {
                        val planned = OaOutingPlanStore.plannedFillAt(ctx, t, p, today)
                        if (planned > now) return planned
                        if (now in start..end) return now + 5_000L
                    } else if (st.ok == false && OaOutingRunStore.attempts(ctx, todayKey, t.slot, p.index) < 2) {
                        if (now < checkAt && checkAt < end) return checkAt
                        if (now in checkAt..end) return now + 5_000L
                    }
                }
            }
        }
        for (offset in 1..7L) {
            val date = today.plusDays(offset)
            if (!t.on(date)) continue
            val planned = OaOutingPlanStore.plannedFillAt(ctx, t, p, date)
            if (planned > now) return planned
        }
        return null
    }

    private fun schedule(ctx: Context, c: Candidate, now: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val lead = if (OaAlarmScheduler.exactAllowed(ctx)) OaAlarmScheduler.WARM_LEAD_MS
        else OaAlarmScheduler.WARM_LEAD_INEXACT_MS
        val slot = c.t.slot
        val index = c.p.index
        // 主闹钟走「系统闹钟级别」（和打卡同档）：Doze 下也准点，不再被 9 分钟配额推迟到窗口外
        OaAlarmUtil.setCritical(
            ctx, am, c.at, pending(ctx, slot, index, c.at, false, false), showIntent(ctx, slot, index)
        )
        val warmAt = c.at - lead
        if (warmAt > now + 20_000L) setAlarm(am, warmAt, pending(ctx, slot, index, c.at, true, false))

        val fillEnd = parseHm(c.p.fillEnd) ?: return
        val end = OaTime.at(c.date, fillEnd.hour, fillEnd.minute)
        val checkAt = end - OaAlarmScheduler.CHECK_LEAD_MS
        val next = OaTime.date(now).plusDays(1)
        val isTomorrow = c.date == next
        // 候选当天的窗口末核对：候选是明天就用「明天」的核对槽，否则用当天的核对槽
        if (checkAt > now + 20_000L && checkAt < end) {
            setAlarm(am, checkAt, pending(ctx, slot, index, checkAt, false, true, isTomorrow))
        }
        // 明天也执行这个模板时，把明天的窗口末兜底也提前排好
        if (!isTomorrow && c.t.on(next)) {
            val nextEnd = parseHm(c.p.fillEnd)?.let { OaTime.at(next, it.hour, it.minute) }
            val nextCheck = nextEnd?.minus(OaAlarmScheduler.CHECK_LEAD_MS)
            if (nextEnd != null && nextCheck != null &&
                nextCheck > now + 20_000L && nextCheck < nextEnd
            ) {
                setAlarm(am, nextCheck, pending(ctx, slot, index, nextCheck, false, true, true))
            }
        }
    }

    /** setAlarmClock 要求带一个「点闹钟图标去哪」的界面；单独起号段，别和打卡的 7900 撞 */
    private fun showIntent(ctx: Context, slot: Int, index: Int): PendingIntent =
        PendingIntent.getActivity(
            ctx, SHOW_REQUEST + slot * 10 + index,
            Intent(ctx, com.example.a666.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun setAlarm(am: AlarmManager, at: Long, pi: PendingIntent) {
        OaAlarmUtil.setExact(am, at, pi)
    }

    private fun cancelSlot(ctx: Context, slot: Int, index: Int) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx, slot, index, 0L, false, false))
        }
    }

    private fun cancelWarm(ctx: Context, slot: Int, index: Int) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx, slot, index, 0L, true, false))
        }
    }

    private fun cancelCheck(ctx: Context, slot: Int, index: Int, next: Boolean) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.cancel(pending(ctx, slot, index, 0L, false, true, next))
        }
    }

    private fun pending(
        ctx: Context, slot: Int, index: Int, plannedAt: Long,
        warm: Boolean, check: Boolean, nextCheck: Boolean = false
    ): PendingIntent {
        val i = Intent(ctx, OaOutingAlarmReceiver::class.java).apply {
            action = when {
                warm -> ACTION_WARM
                check -> ACTION_CHECK
                else -> ACTION
            }
            putExtra("outing_slot", slot)
            putExtra("outing_period", index)
            putExtra("planned_at", plannedAt)
        }
        val base = when {
            warm -> WARM_REQUEST
            check -> CHECK_REQUEST + (if (nextCheck) 100 else 0)
            else -> BASE_REQUEST
        }
        return PendingIntent.getBroadcast(
            ctx, base + slot * 10 + index, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

class OaOutingAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)) {
            runCatching { OaOutingScheduler.cancelAll(ctx) }
            return
        }
        if (!OaOutingPrefs.enabled(ctx) || !OaDeviceCode.allowed(ctx)) return
        val slot = intent.getIntExtra("outing_slot", -1)
        val index = intent.getIntExtra("outing_period", -1)
        if (slot !in 1..OaOutingTemplateStore.SLOTS || index !in 0..1) return
        val t = OaOutingTemplateStore.load(ctx, slot)
        val p = t.period(index)
        val plannedAt = intent.getLongExtra("planned_at", 0L)
        val warm = intent.action == OaOutingScheduler.ACTION_WARM
        val check = intent.action == OaOutingScheduler.ACTION_CHECK
        val kind = when {
            check -> "兜底核对"
            warm -> "预热"
            else -> "主闹钟"
        }
        if (!t.active || p == null || !t.on(OaTime.today())) {
            // 闹钟确实响了，但模板/星期判定说不该报：也要落一笔，别让它看起来像「闹钟从没响」
            runCatching { OaOutingRunStore.markAlarm(ctx, OaTime.dateKey(), slot, index, "$kind·模板今日不执行") }
            runCatching { OaOutingScheduler.scheduleAll(ctx) }
            return
        }
        // 系统真的把这个闹钟送来了：先落痕，页面据此区分「没响」与「响了没进场」
        runCatching { OaOutingRunStore.markAlarm(ctx, OaTime.dateKey(), slot, index, kind) }
        runCatching {
            ContextCompat.startForegroundService(
                ctx, OaOutingService.intent(ctx, slot, index, plannedAt, warm, check)
            )
        }
    }
}

/** 到点后重新登录 OA，按模板生成并正式提交外出单，结果落通知栏；一天最多成功一张。 */
class OaOutingService : Service() {

    companion object {
        private const val CH = "a666_oa_outing"
        private val runMutex = kotlinx.coroutines.sync.Mutex()
        private const val NID = 7800
        fun intent(
            ctx: Context, slot: Int, index: Int, plannedAt: Long = 0L,
            warm: Boolean = false, check: Boolean = false
        ): Intent =
            Intent(ctx, OaOutingService::class.java)
                .putExtra("outing_slot", slot)
                .putExtra("outing_period", index)
                .putExtra("planned_at", plannedAt)
                .putExtra("warm", warm)
                .putExtra("check", check)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** 本实例当前在执行（含排队等待写锁）的外出单任务数；归零才统一退前台并 stopSelf */
    private val activeCount = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val slot = intent?.getIntExtra("outing_slot", -1) ?: -1
        val index = intent?.getIntExtra("outing_period", -1) ?: -1
        val plannedAt = intent?.getLongExtra("planned_at", 0L) ?: 0L
        val warm = intent?.getBooleanExtra("warm", false) ?: false
        val check = intent?.getBooleanExtra("check", false) ?: false
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "OA 自动报外出单", NotificationManager.IMPORTANCE_LOW)
            )
        }
        // 统一使用固定前台通知 ID，配合 activeCount 归零统一收尾；多任务并发不再互相误删通知或丢单
        runCatching {
            startForeground(
                NID,
                NotificationCompat.Builder(this, CH)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("OA 自动报外出单")
                    .setContentText(
                        when {
                            check -> "兜底核对，未上报就当场补"
                            warm -> "预热中，到点立即提交"
                            else -> "准备执行…"
                        }
                    )
                    .setOngoing(true)
                    .setSilent(true)
                    .build()
            )
        }
        activeCount.incrementAndGet()

        scope.launch {
            val localWake = acquireWake(warm, plannedAt)
            try {
                val allowed = slot in 1..OaOutingTemplateStore.SLOTS && index in 0..1 &&
                    OaOutingPrefs.enabled(this@OaOutingService) && OaDeviceCode.allowed(this@OaOutingService) &&
                    AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)
                if (!allowed) {
                    runCatching { OaOutingScheduler.scheduleAll(this@OaOutingService) }
                    return@launch
                }
                val t = OaOutingTemplateStore.load(this@OaOutingService, slot)
                val p = t.period(index)
                if (p == null || !t.active) {
                    runCatching { OaOutingScheduler.scheduleAll(this@OaOutingService) }
                    return@launch
                }

                // ① 预热与等待不占写锁：热会话、等到计划时刻再进场
                if (warm && !check) {
                    runCatching {
                        val acc = OaAccountStore.current(this@OaOutingService)
                        if (acc != null) OaSessionKeeper.session(acc.account, acc.password)
                    }
                    val waitMs = plannedAt - System.currentTimeMillis()
                    if (waitMs in 1..OaAlarmScheduler.WARM_MAX_LEAD_MS) delay(waitMs)
                }

                // ② 判重、抢占、写单在写锁内串行执行：一天最多成功提交一张
                runMutex.withLock {
                    val ctx = this@OaOutingService
                    if (!OaOutingPrefs.enabled(ctx) ||
                        !AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)
                    ) return@withLock

                    val now = System.currentTimeMillis()
                    val today = OaTime.date(now)
                    val todayKey = OaTime.dateKey(today)
                    if (!t.on(today)) {
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }
                    val fs = parseHm(p.fillStart) ?: return@withLock
                    val fe = parseHm(p.fillEnd) ?: return@withLock
                    val start = OaTime.at(today, fs.hour, fs.minute)
                    val end = OaTime.at(today, fe.hour, fe.minute)

                    // 执行端真的进场了：先落一笔「进场时刻 + 窗口判定」。
                    // 超窗就写清超了多少——这正是 2026-12-31 06:23 那天查不出来的那条信息。
                    val wakeNote = when {
                        now < start -> "早于窗口 " + spanText(start - now)
                        now > end -> "超出窗口 " + spanText(now - end)
                        else -> "正常"
                    }
                    OaOutingRunStore.markWake(ctx, todayKey, slot, index, wakeNote, now)

                    OaOutingRunStore.settleStale(ctx, todayKey, now)
                    val day = OaOutingRunStore.dayState(ctx, todayKey)
                    // 今日已成功 / 上一次结果未知 / 正在提交：其余闹钟一律不再提交
                    if (day.done || day.status == OaOutingRunStore.DayStatus.SENDING) {
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }
                    // 闹钟被系统压到填报窗口外：不提交，重排下一次
                    if (now < start || now > end) {
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }

                    // 联网核对 OA「已发事项」：今日已提交外出单（含审批中）→ 当天自动上报直接跳过；
                    // 核对失败 / 超时（reported=null）按 fail-open 继续走原流程，避免网络问题导致漏报。
                    val remote = OaOutingRemote.check(ctx, timeoutMs = 10_000L)
                    if (remote.reported == true) {
                        val detail = remote.describe()
                        if (OaOutingRunStore.markRemote(ctx, todayKey, "联网核对：$detail", System.currentTimeMillis())) {
                            notifyRemoteSkip(t, p, detail)
                        }
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }

                    val st = OaOutingRunStore.state(ctx, todayKey, slot, index)
                    // 核对闹钟，或该段已经试过一次但明确失败（如主闹钟那次失败，窗口末核对补一次）：
                    // 这两类都算「补一次」，每段最多试 2 次；已成功或试满 2 次就不再进场。
                    val isRetry = check || (st.fired && st.ok == false)
                    if (isRetry) {
                        if (st.ok == true ||
                            OaOutingRunStore.attempts(ctx, todayKey, slot, index) >= 2
                        ) {
                            runCatching { OaOutingScheduler.scheduleAll(ctx) }
                            return@withLock
                        }
                        OaOutingRunStore.markFired(ctx, todayKey, slot, index)
                    } else if (!OaOutingRunStore.markFiredOnce(ctx, todayKey, slot, index)) {
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }

                    // 天级唯一提交权：一天最多一次成功（跨模板、跨时段全局生效）
                    if (!OaOutingRunStore.beginDay(ctx, todayKey, slot, index, now)) {
                        runCatching { OaOutingScheduler.scheduleAll(ctx) }
                        return@withLock
                    }
                    OaOutingRunStore.bumpAttempt(ctx, todayKey, slot, index)

                    // 排队后若锁超时释放，进入真正提交前重新确保 CPU 唤醒
                    if (localWake != null && !localWake.isHeld) {
                        runCatching { localWake.acquire(300_000L) }
                    }
                    val result = try {
                        run(t, p)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        OutingRun(
                            false,
                            "第${p.index + 1}段：" + (e.message ?: e.javaClass.simpleName),
                            OaOuting.Outcome.NOT_SENT
                        )
                    }
                    val at = System.currentTimeMillis()
                    when (result.outcome) {
                        OaOuting.Outcome.OK ->
                            OaOutingRunStore.finishOk(ctx, todayKey, slot, index, result.message, at)
                        OaOuting.Outcome.UNKNOWN ->
                            OaOutingRunStore.finishUncertain(ctx, todayKey, slot, index, result.message, at)
                        OaOuting.Outcome.NOT_SENT ->
                            OaOutingRunStore.finishFailed(ctx, todayKey, slot, index, result.message, at)
                    }
                    notifyResult(t, p, result)
                    runCatching { OaOutingScheduler.scheduleAll(ctx) }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { OaOutingScheduler.scheduleAll(this@OaOutingService) }
            } finally {
                runCatching { localWake?.takeIf { it.isHeld }?.release() }
                val left = activeCount.decrementAndGet()
                if (left <= 0) {
                    activeCount.set(0)
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireWake(warm: Boolean, plannedAt: Long): PowerManager.WakeLock? =
        OaAlarmUtil.acquireWake(this, "a666:oa-outing", warm, plannedAt, capMs = 600_000L)

    private suspend fun run(t: OaOutingTemplate, p: OaOutingTemplate.Period): OutingRun {
        val acc = OaAccountStore.current(this)
            ?: return OutingRun(false, "未配置 OA 账号，请先到「OA → OA 账号管理」添加", OaOuting.Outcome.NOT_SENT)
        val date = OaTime.dateKey()
        // 与「自动打卡」共用同一份会话，避免两条自动化重叠时互相把对方挤下线
        val session = OaSessionKeeper.session(acc.account, acc.password)
        val out = OaOuting.submit(
            session,
            OaOuting.Request(
                start = "$date ${p.outStart}",
                end = "$date ${p.outEnd}",
                reason = t.reason.trim(),
                send = true
            )
        )
        return OutingRun(
            out.success,
            "第${p.index + 1}段 ${p.outStart}–${p.outEnd}：${out.message}",
            out.outcome
        )
    }

    /** 联网核对到 OA 今日已有外出单：通知一次「已跳过」，不再提交 */
    private fun notifyRemoteSkip(t: OaOutingTemplate, p: OaOutingTemplate.Period, detail: String) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val pi = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = "联网核对今日 OA 已有外出单：$detail（自动上报已跳过）"
            val n = NotificationCompat.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("OA 外出单已跳过 · ${t.name} · 第${p.index + 1}段")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NID + 200 + t.slot * 10 + p.index, n)
        }
    }

    private fun notifyResult(t: OaOutingTemplate, p: OaOutingTemplate.Period, result: OutingRun) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val pi = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = when (result.outcome) {
                OaOuting.Outcome.OK -> "OA 外出单已上报 · ${t.name} · 第${p.index + 1}段"
                OaOuting.Outcome.UNKNOWN -> "OA 外出单结果未知 · ${t.name} · 第${p.index + 1}段"
                OaOuting.Outcome.NOT_SENT -> "OA 外出单上报失败 · ${t.name} · 第${p.index + 1}段"
            }
            val extra = if (result.outcome == OaOuting.Outcome.UNKNOWN) "（今日不再自动重报，请到 OA 确认）" else ""
            val n = NotificationCompat.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(result.message + extra)
                .setStyle(NotificationCompat.BigTextStyle().bigText(result.message + extra))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            // 结果通知与前台通知分开 ID，避免 stopForeground 把结果一起移除
            nm.notify(NID + 100 + t.slot * 10 + p.index, n)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        activeCount.set(0)
        super.onDestroy()
    }
}

private data class OutingRun(
    val success: Boolean,
    val message: String,
    val outcome: OaOuting.Outcome
)