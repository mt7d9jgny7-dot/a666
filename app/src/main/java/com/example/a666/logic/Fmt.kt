package com.example.a666.logic

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 全站统一的文字格式化。
 *
 * 原来这些格式散在 6 个文件里各自实现一遍（百分比 3 份、时间 3 份、#RRGGBB 2 份、面积/金额 2 份），
 * 而且日期每调一次就 new 一个 SimpleDateFormat（构造 + 时区解析，列表滚动时开销不小）。
 * 这里集中一处：
 *  - 日期用不可变、线程安全的 [DateTimeFormatter]，常量复用，不再每次新建；
 *  - 数字/百分比/十六进制颜色统一风格，改格式只改这里。
 */
object Fmt {

    private val SHORT_TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.CHINA)
    private val FULL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    private val CN_DATE = DateTimeFormatter.ofPattern("yyyy年MM月dd日", Locale.CHINA)

    /** 抓包文件里的本地时间写法（Charles）：`2026-12-12 17:19:03` → 毫秒，解析不了返回 null */
    private val PARSE_LOCAL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** 抓包文件里的 Date 头（RFC 1123，Fiddler）：`Fri, 12 Dec 2026 09:19:03 GMT` */
    private val PARSE_RFC1123 = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)

    /** 38.42% */
    fun percent(v: Double): String = String.format(Locale.US, "%.2f%%", v)

    fun percent(v: Float): String = percent(v.toDouble())

    /** ▲ 1.20% / ▼ 0.80% / 0.00% */
    fun delta(v: Float): String {
        if (v == 0f) return "0.00%"
        val sign = if (v > 0f) "▲" else "▼"
        return String.format(Locale.US, "%s %.2f%%", sign, kotlin.math.abs(v))
    }

    /** 12-12 17:19 */
    fun shortTime(millis: Long): String = SHORT_TIME.format(local(millis))

    /** 17:19:03（日志行前缀） */
    fun clock(millis: Long): String = CLOCK.format(local(millis))

    /** 2026-12-13 17:19:03（违规记录等要存库的时间） */
    fun fullTime(millis: Long): String = FULL_TIME.format(local(millis))


    /** #A1B2C3 */
    fun hex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

    /** 面积 / 金额：两位小数；没查到（≤0）显示「—」 */
    fun amountOrDash(v: Double): String = if (v <= 0.0) "—" else String.format(Locale.CHINA, "%.2f", v)

    /** 室温：`23.4℃`；设备没上报（≤0）显示「—」 */
    fun temp(v: Double): String = if (v <= 0.0) "—" else String.format(Locale.US, "%.1f℃", v)

    /** 库里存的 `2026-12-14 05:05:41` → `12-14 05:05`；解析不了就原样返回 */
    fun shortTimeOf(text: String): String =
        parseLocalDateTime(text)?.let { shortTime(it) } ?: text

    /** `2026-12-12 17:19:03` → 毫秒（按本机时区理解）；解析不了返回 null */
    fun parseLocalDateTime(s: String): Long? = runCatching {
        LocalDateTime.parse(s, PARSE_LOCAL_DT)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrNull()


    private fun local(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
}
