package com.example.a666.oa

import android.content.Context
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 打卡时间段：默认值写死一套，用户可在「OA 自动打卡」页改成自己的时段。 */
data class OaWindow(
    val index: Int,
    val label: String,
    val startHour: Int,
    val startMinute: Int,
    val endHour: Int,
    val endMinute: Int
)

/**
 * 四个时段的**硬边界**（不可越过）：自定义只能在各自的这条线内收窄，
 * 不能提前到更早，也不能延到更晚。
 * 上午上班 06:00–08:29、上午下班 12:01–12:59、下午上班 13:01–13:59、下午下班 20:30–22:30。
 */
val OA_WINDOW_BOUNDS: List<OaWindow> = listOf(
    OaWindow(0, "上午上班", 6, 0, 8, 29),
    OaWindow(1, "上午下班", 12, 1, 12, 59),
    OaWindow(2, "下午上班", 13, 1, 13, 59),
    OaWindow(3, "下午下班", 20, 30, 22, 30)
)

/** 出厂默认 = 用满整条边界（没自定义过的窗口就是边界本身） */
val OA_WINDOWS: List<OaWindow> = OA_WINDOW_BOUNDS

/**
 * 自定义时段：四个窗口的起止时间存 prefs（HH:mm），调度、页面、日志统一从这里取，
 * 没自定义过的窗口回落 [OA_WINDOWS] 的出厂时段。
 */
object OaWindows {
    private const val FILE = "oa_windows"
    private const val K_VER = "ver"

    /** 出厂时段版本：1.9.31 把四个窗口改宽了，老安装要一次性切到新默认值 */
    private const val VER_NOW = 2

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * 出厂时段换版时把旧的自定义值清掉一次，之后用户再改照旧保留。
     * 放在 [all] 的入口，任何读时段的地方都会先过这一步，不会出现「升级了还在用老时段」。
     */
    private fun ensureDefaultsOnce(ctx: Context) {
        val p = sp(ctx)
        if (p.getInt(K_VER, 0) >= VER_NOW) return
        p.edit().clear().putInt(K_VER, VER_NOW).commit()
        OaPlanStore.clearPlans(ctx)
    }

    fun all(ctx: Context): List<OaWindow> {
        ensureDefaultsOnce(ctx)
        val p = sp(ctx)
        return OA_WINDOW_BOUNDS.map { def ->
            val rawStart = hm(p.getString("start:${def.index}", null), def.startHour, def.startMinute)
            val rawEnd = hm(p.getString("end:${def.index}", null), def.endHour, def.endMinute)
            val lo = def.startHour * 60 + def.startMinute
            val hi = def.endHour * 60 + def.endMinute
            // 历史值或异常值一律夹回硬边界内：外面那部分时间永远不用来打卡
            var s = (rawStart.first * 60 + rawStart.second).coerceIn(lo, hi - 1)
            var e = (rawEnd.first * 60 + rawEnd.second).coerceIn(lo + 1, hi)
            if (e <= s) {
                s = lo
                e = hi
            }
            OaWindow(def.index, def.label, s / 60, s % 60, e / 60, e % 60)
        }
    }

    /** 第 index 个时段的硬边界（界面上要显示「只能在这条线内」） */
    fun boundOf(index: Int): OaWindow? = OA_WINDOW_BOUNDS.getOrNull(index)

    /**
     * 存自定义时段。两条硬规则：起止都必须落在本时段的边界内、结束要晚于开始；
     * 任何一条不满足就不落盘，返回 false（界面据此提示，不会悄悄改成别的值）。
     */
    fun save(ctx: Context, windows: List<OaWindow>): Boolean {
        if (windows.size != OA_WINDOW_BOUNDS.size) return false
        windows.forEachIndexed { i, w ->
            val b = OA_WINDOW_BOUNDS[i]
            val lo = b.startHour * 60 + b.startMinute
            val hi = b.endHour * 60 + b.endMinute
            val s = w.startHour * 60 + w.startMinute
            val e = w.endHour * 60 + w.endMinute
            if (s < lo || e > hi || e <= s) return false
        }
        val e = sp(ctx).edit()
        windows.forEach { w ->
            e.putString("start:${w.index}", hhmm(w.startHour, w.startMinute))
            e.putString("end:${w.index}", hhmm(w.endHour, w.endMinute))
        }
        e.commit()
        return true
    }

    fun reset(ctx: Context) {
        // 清自定义值，但把「已切到新出厂时段」的版本号写回去，避免下次读时段又被判成老库
        sp(ctx).edit().clear().putInt(K_VER, VER_NOW).commit()
    }

    /** 是否已经改成自定义时段 */
    fun isCustom(ctx: Context): Boolean {
        val p = sp(ctx)
        return OA_WINDOWS.any { def ->
            p.getString("start:${def.index}", null) != null || p.getString("end:${def.index}", null) != null
        }
    }

    /** "07:00" → (7, 0)；空或格式不对返回默认值 */
    fun hm(text: String?, defHour: Int, defMinute: Int): Pair<Int, Int> {
        val v = text?.trim().orEmpty()
        if (v.length != 5 || v[2] != ':') return defHour to defMinute
        val h = v.substring(0, 2).toIntOrNull() ?: return defHour to defMinute
        val m = v.substring(3, 5).toIntOrNull() ?: return defHour to defMinute
        if (h !in 0..23 || m !in 0..59) return defHour to defMinute
        return h to m
    }

    fun hhmm(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)
}

data class OaPoint(val lat: Double, val lon: Double)

data class OaAccount(
    val id: Long,
    val account: String,
    val password: String,
    val deviceName: String,
    val deviceNo: String
)

data class OaAccountItem(
    val id: Long,
    val account: String,
    val deviceName: String,
    val deviceNo: String,
    val updatedAt: Long
)

data class OaFence(
    val id: Long,
    val name: String,
    val address: String,
    val points: List<OaPoint>,
    val enabled: Boolean,
    val updatedAt: Long
)

data class OaLog(
    val id: Long,
    val accountId: Long,
    val date: String,
    val windowIndex: Int,
    val plannedAt: Long,
    val firedAt: Long,
    val fenceId: Long,
    val latitude: Double,
    val longitude: Double,
    val success: Boolean,
    val errcode: String,
    val errmsg: String,
    /** 首次真正把请求发给 OA 的时刻（同一次执行重试多次也只记第一次） */
    val submittedAt: Long = 0L,
    /** OA 上查到本时段记录、确认成功的时刻（就这一次，成功即锁定） */
    val successAt: Long = 0L,
    /** 打卡地点（所用围栏的地址） */
    val address: String = "",
    /** OA 侧记录的打卡时间 HH:mm:ss */
    val oaTime: String = ""
) {
    val plannedText: String get() = OaTime.format(plannedAt)
    val firedText: String get() = if (firedAt > 0) OaTime.format(firedAt) else "—"
    val submittedText: String get() = if (submittedAt > 0) OaTime.format(submittedAt) else "—"
    val successText: String get() = if (successAt > 0) OaTime.format(successAt) else "—"
}

object OaTime {
    val ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val HMS: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun today(): LocalDate = LocalDate.now(ZONE)
    fun dateKey(date: LocalDate = today()): String = DATE.format(date)
    fun format(epoch: Long): String =
        if (epoch <= 0) "—" else HMS.format(ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(epoch), ZONE))
    fun date(epoch: Long): LocalDate =
        ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(epoch), ZONE).toLocalDate()

    fun at(date: LocalDate, hour: Int, minute: Int): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), ZONE).toInstant().toEpochMilli()

    fun start(date: LocalDate, w: OaWindow): Long = at(date, w.startHour, w.startMinute)
    fun end(date: LocalDate, w: OaWindow): Long = at(date, w.endHour, w.endMinute)

    /** 当天分钟数：用来比较起止先后 */
    fun minutes(w: OaWindow): Int = w.startHour * 60 + w.startMinute
    fun endMinutes(w: OaWindow): Int = w.endHour * 60 + w.endMinute

    fun startText(w: OaWindow): String = OaWindows.hhmm(w.startHour, w.startMinute)
    fun endText(w: OaWindow): String = OaWindows.hhmm(w.endHour, w.endMinute)

    fun windowText(w: OaWindow): String = "%02d:%02d–%02d:%02d".format(
        w.startHour, w.startMinute, w.endHour, w.endMinute
    )
}

/** 当天四个窗口的随机打卡时刻；由 [OaPlanStore] 持久化，重启不重抽。 */
data class OaDayPlan(val date: String, val times: LongArray)
