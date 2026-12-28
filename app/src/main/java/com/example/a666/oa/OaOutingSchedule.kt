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
 * 每个时段都有各自的填报窗口和外出 / 回归时间；勾几个时段就各报几张单。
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

    fun on(date: LocalDate): Boolean =
        weekdays and (1 shl (date.dayOfWeek.value - 1)) != 0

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

/** 当天每个填报时段的随机上报时刻：生成一次后落盘，页面与闹钟共用同一个值。 */
object OaOutingPlanStore {
    private const val FILE = "oa_outing_plan"
    private const val SAFETY_MS = 90_000L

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

            // 随机落在填报窗口内，并给登录、提交留出 60 秒。
            val latest = (end - SAFETY_MS).coerceAtLeast(start)
            val span = latest - start
            val at = start + if (span > 0) Random.nextLong(span + 1) else 0L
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

/** 每个模板的每个时段每天各执行一次。 */
object OaOutingRunStore {
    private const val FILE = "oa_outing_run"
    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun key(date: String, slot: Int, period: Int) = "fired:$date:$slot:$period"
    private fun legacyKey(date: String, slot: Int) = "fired:$date:$slot"
    private fun atKey(date: String, slot: Int, period: Int) = "at:$date:$slot:$period"
    private fun okKey(date: String, slot: Int, period: Int) = "ok:$date:$slot:$period"
    private fun msgKey(date: String, slot: Int, period: Int) = "msg:$date:$slot:$period"

    data class State(
        val fired: Boolean,
        val at: Long,
        val ok: Boolean?,
        val msg: String
    )

    fun isFired(ctx: Context, date: String, slot: Int, period: Int): Boolean {
        val p = sp(ctx)
        if (p.getBoolean(key(date, slot, period), false)) return true
        // 1.8.9 及以前只按模板记录一次；升级当天不要把第 1 段又跑一遍。
        return period == 0 && p.getBoolean(legacyKey(date, slot), false)
    }

    fun state(ctx: Context, date: String, slot: Int, period: Int): State {
        val p = sp(ctx)
        val fired = isFired(ctx, date, slot, period)
        val at = if (p.contains(atKey(date, slot, period))) p.getLong(atKey(date, slot, period), 0L) else 0L
        val ok = if (p.contains(okKey(date, slot, period))) p.getBoolean(okKey(date, slot, period), false) else null
        val msg = p.getString(msgKey(date, slot, period), "").orEmpty()
        return State(fired, at, ok, msg)
    }

    fun markFired(ctx: Context, date: String, slot: Int, period: Int) {
        sp(ctx).edit().apply {
            putBoolean(key(date, slot, period), true)
            putLong(atKey(date, slot, period), System.currentTimeMillis())
            if (period == 0) putBoolean(legacyKey(date, slot), true)
        }.commit()
    }

    /** 抢触发标记：预热与主闹钟可能同时到点，只有抢到的那一次真正提交 */
    fun markFiredOnce(ctx: Context, date: String, slot: Int, period: Int): Boolean = synchronized(this) {
        if (isFired(ctx, date, slot, period)) false
        else {
            markFired(ctx, date, slot, period)
            true
        }
    }

    fun recordResult(ctx: Context, date: String, slot: Int, period: Int, ok: Boolean, msg: String) {
        sp(ctx).edit().apply {
            putBoolean(okKey(date, slot, period), ok)
            putString(msgKey(date, slot, period), msg)
        }.commit()
    }
}

/**
 * 每个模板的每个时段各一套闹钟，做法和自动打卡一致：
 * 计划时刻前 [OaAlarmScheduler.WARM_LEAD_MS] 先起一个预热闹钟（握 wakelock、热会话、等到点再提交），
 * 计划时刻再排一个主闹钟兜底，填报窗口结束前 2 分钟再排一个确认闹钟；
 * 三边抢 [OaOutingRunStore.markFiredOnce]，同一段只提交一次。
 * 排闹钟时如果已经在窗口内且今天还没执行，则 5 秒后补一次。
 */
object OaOutingScheduler {
    private const val ACTION = "com.example.a666.oa.OUTING_ALARM"
    const val ACTION_WARM = "com.example.a666.oa.OUTING_WARM"
    const val ACTION_CHECK = "com.example.a666.oa.OUTING_CHECK"
    private const val BASE_REQUEST = 7600
    private const val WARM_REQUEST = 7900
    private const val CHECK_REQUEST = 7950

    fun scheduleAll(ctx: Context) {
        runCatching {
            if (!OaOutingPrefs.enabled(ctx) || !OaDeviceCode.allowed(ctx) ||
                !AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)
            ) {
                cancelAll(ctx)
                return
            }
            val now = System.currentTimeMillis()
            val lead = if (OaAlarmScheduler.exactAllowed(ctx)) OaAlarmScheduler.WARM_LEAD_MS
            else OaAlarmScheduler.WARM_LEAD_INEXACT_MS
            OaOutingTemplateStore.all(ctx).forEach { t ->
                for (index in 0..1) {
                    val p = if (t.active) t.period(index) else null
                    val at = if (p != null) nextRun(ctx, t, p, now) else null
                    if (at == null || p == null) {
                        cancelSlot(ctx, t.slot, index)
                        cancelWarm(ctx, t.slot, index)
                        cancelCheck(ctx, t.slot, index, false)
                        cancelCheck(ctx, t.slot, index, true)
                        continue
                    }
                    schedule(ctx, t.slot, index, at)
                    val warmAt = at - lead
                    if (warmAt > now + 20_000L) scheduleWarm(ctx, t.slot, index, at, warmAt)
                    else cancelWarm(ctx, t.slot, index)
                    // 第二道保险：填报窗口结束前 2 分钟核对，还没上报就当场补一次
                    val end = parseHm(p.fillEnd)?.let { OaTime.at(OaTime.today(), it.hour, it.minute) }
                    val checkAt = end?.minus(OaAlarmScheduler.CHECK_LEAD_MS)
                    if (checkAt != null &&
                        checkAt > now + 20_000L && checkAt < end
                    ) {
                        scheduleCheck(ctx, t.slot, index, checkAt, false)
                    } else cancelCheck(ctx, t.slot, index, false)
                    // 明天的兜底也提前排好，免得第二天早上没人再核一次
                    val next = OaTime.today().plusDays(1)
                    val nextEnd = parseHm(p.fillEnd)?.let { OaTime.at(next, it.hour, it.minute) }
                    val nextCheck = nextEnd?.minus(OaAlarmScheduler.CHECK_LEAD_MS)
                    if (t.on(next) && nextEnd != null && nextCheck != null &&
                        nextCheck > now + 20_000L && nextCheck < nextEnd
                    ) {
                        scheduleCheck(ctx, t.slot, index, nextCheck, true)
                    } else cancelCheck(ctx, t.slot, index, true)
                }
            }
        }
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

    fun nextRun(ctx: Context, t: OaOutingTemplate, p: OaOutingTemplate.Period, now: Long): Long? {
        val fillStart = parseHm(p.fillStart) ?: return null
        val fillEnd = parseHm(p.fillEnd) ?: return null
        val today = OaTime.date(now)
        for (offset in 0..7L) {
            val date = today.plusDays(offset)
            if (!t.on(date)) continue
            val start = OaTime.at(date, fillStart.hour, fillStart.minute)
            val end = OaTime.at(date, fillEnd.hour, fillEnd.minute)
            val planned = OaOutingPlanStore.plannedFillAt(ctx, t, p, date)
            if (planned > now) return planned
            // 只有已经进了填报窗口才补一次；还没到窗口开始就补，会提前于计划上报（旧版就是这么早报的）
            if (now in start..end && !OaOutingRunStore.isFired(ctx, OaTime.dateKey(date), t.slot, p.index)) {
                return now + 5_000L
            }
        }
        return null
    }

    private fun schedule(ctx: Context, slot: Int, index: Int, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        setAlarm(am, at, pending(ctx, slot, index, at, false, false))
    }

    private fun scheduleWarm(ctx: Context, slot: Int, index: Int, plannedAt: Long, warmAt: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        setAlarm(am, warmAt, pending(ctx, slot, index, plannedAt, true, false))
    }

    /** 填报窗口结束前的确认闹钟：只用来核对这一天这一段有没有报上去 */
    private fun scheduleCheck(ctx: Context, slot: Int, index: Int, at: Long, next: Boolean) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        setAlarm(am, at, pending(ctx, slot, index, at, false, true, next))
    }

    private fun setAlarm(am: AlarmManager, at: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                .onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        }
    }

    private fun cancelSlot(ctx: Context, slot: Int, index: Int) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pending(ctx, slot, index, 0L, false, false))
    }

    private fun cancelWarm(ctx: Context, slot: Int, index: Int) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)
                ?.cancel(pending(ctx, slot, index, 0L, true, false))
        }
    }

    private fun cancelCheck(ctx: Context, slot: Int, index: Int, next: Boolean) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)
                ?.cancel(pending(ctx, slot, index, 0L, false, true, next))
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
        if (!t.active || p == null || !t.on(OaTime.today())) {
            runCatching { OaOutingScheduler.scheduleAll(ctx) }
            return
        }
        val plannedAt = intent.getLongExtra("planned_at", 0L)
        val warm = intent.action == OaOutingScheduler.ACTION_WARM
        val check = intent.action == OaOutingScheduler.ACTION_CHECK
        runCatching {
            ContextCompat.startForegroundService(
                ctx, OaOutingService.intent(ctx, slot, index, plannedAt, warm, check)
            )
        }
    }
}

/** 到点后重新登录 OA，按模板生成并正式提交外出单，结果落通知栏。 */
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

                // ① 预热与等待不占写锁：不同模板段各自热会话、各自等计划时刻，互不拖慢
                if (warm && !check) {
                    runCatching {
                        val acc = OaAccountStore.current(this@OaOutingService)
                        if (acc != null) OaSessionKeeper.session(acc.account, acc.password)
                    }
                    val waitMs = plannedAt - System.currentTimeMillis()
                    if (waitMs in 1..OaAlarmScheduler.WARM_MAX_LEAD_MS) delay(waitMs)
                }

                // ② 查重、标记与写单在写锁内串行执行：预热/主闹钟/兜底同到不并发写两份；不同段排队依次提交
                runMutex.withLock {
                    if (!OaOutingPrefs.enabled(this@OaOutingService) ||
                        !AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.LAB_OA)
                    ) return@withLock

                    if (check) {
                        val st = runCatching {
                            OaOutingRunStore.state(this@OaOutingService, OaTime.dateKey(), slot, index)
                        }.getOrNull()
                        if (st?.ok == true) {
                            runCatching { OaOutingScheduler.scheduleAll(this@OaOutingService) }
                            return@withLock
                        }
                        OaOutingRunStore.markFired(this@OaOutingService, OaTime.dateKey(), slot, index)
                    } else if (!OaOutingRunStore.markFiredOnce(this@OaOutingService, OaTime.dateKey(), slot, index)) {
                        return@withLock
                    }

                    // 排队后若锁超时释放，进入真正提交前重新确保 CPU 唤醒
                    if (localWake != null && !localWake.isHeld) {
                        runCatching { localWake.acquire(300_000L) }
                    }
                    val result = try {
                        run(t, p)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        OutingRun(false, "第${p.index + 1}段：" + (e.message ?: e.javaClass.simpleName))
                    }
                    OaOutingRunStore.recordResult(
                        this@OaOutingService,
                        OaTime.dateKey(),
                        slot,
                        index,
                        result.success,
                        result.message
                    )
                    notifyResult(t, p, result)
                    runCatching { OaOutingScheduler.scheduleAll(this@OaOutingService) }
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

    private fun acquireWake(warm: Boolean, plannedAt: Long): PowerManager.WakeLock? = runCatching {
        val hold = if (warm && plannedAt > 0) {
            (plannedAt - System.currentTimeMillis()) + 120_000L
        } else 600_000L
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "a666:oa-outing")
            .apply {
                setReferenceCounted(false)
                acquire(hold.coerceIn(60_000L, 1_200_000L))
            }
    }.getOrNull()

    private suspend fun run(t: OaOutingTemplate, p: OaOutingTemplate.Period): OutingRun {
        val acc = OaAccountStore.current(this)
            ?: return OutingRun(false, "未配置 OA 账号，请先到「OA → OA 账号管理」添加")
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
            "第${p.index + 1}段 ${p.outStart}–${p.outEnd}：${out.message}"
        )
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
            val n = NotificationCompat.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(
                    if (result.success)
                        "OA 外出单已上报 · ${t.name} · 第${p.index + 1}段"
                    else
                        "OA 外出单上报失败 · ${t.name} · 第${p.index + 1}段"
                )
                .setContentText(result.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(result.message))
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

private data class OutingRun(val success: Boolean, val message: String)
