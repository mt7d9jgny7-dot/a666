package com.example.a666.oa

import java.time.LocalDate

/**
 * 中国法定节假日 / 调休补班日（数据源：国务院办公厅年度部分节假日安排通知）。
 *
 * 覆盖已公布年份：2026、2027；其它年份回落为「周一至周五为工作日」。
 * 每年国务院公布次年放假安排后，把新一年追加到下面两张表即可随版本生效。
 */
object OaHoliday {

    private fun d(text: String): LocalDate = LocalDate.parse(text)

    /** 放假区间（含调休放假，闭区间）。 */
    private val HOLIDAY_RANGES: List<Pair<LocalDate, LocalDate>> = listOf(
        // 2026 年（2025-11-04 发布）
        "2026-01-01" to "2026-01-03",   // 元旦（1/4 补班）
        "2026-02-15" to "2026-02-23",   // 春节（2/14、2/28 补班）
        "2026-04-04" to "2026-04-06",   // 清明节
        "2026-05-01" to "2026-05-05",   // 劳动节（5/9 补班）
        "2026-06-19" to "2026-06-21",   // 端午节
        "2026-09-25" to "2026-09-27",   // 中秋节
        "2026-10-01" to "2026-10-07",   // 国庆节（9/20、10/10 补班）
        // 2027 年（2026-11-05 发布）
        "2027-01-01" to "2027-01-03",   // 元旦
        "2027-02-05" to "2027-02-13",   // 春节（1/31、2/14 补班）
        "2027-04-03" to "2027-04-05",   // 清明节
        "2027-05-01" to "2027-05-05",   // 劳动节（5/8 补班）
        "2027-06-09" to "2027-06-09",   // 端午节
        "2027-09-15" to "2027-09-15",   // 中秋节
        "2027-10-01" to "2027-10-07"    // 国庆节（9/26、10/9 补班）
    ).map { d(it.first) to d(it.second) }

    /** 调休补班日（周末上班）。 */
    private val MAKEUP_WORKDAYS: Set<LocalDate> = setOf(
        // 2026
        "2026-01-04", "2026-02-14", "2026-02-28", "2026-05-09", "2026-09-20", "2026-10-10",
        // 2027
        "2027-01-31", "2027-02-14", "2027-05-08", "2027-09-26", "2027-10-09"
    ).map(::d).toSet()

    /** 该日期是否在法定放假区间内（含调休放假）。 */
    fun isHoliday(date: LocalDate): Boolean =
        HOLIDAY_RANGES.any { !date.isBefore(it.first) && !date.isAfter(it.second) }

    /** 该日期是否是调休补班日（周末上班）。 */
    fun isMakeupWorkday(date: LocalDate): Boolean = date in MAKEUP_WORKDAYS

    /** 该日期是否工作日：补班日算上班；放假日不算；其余按周一至周五算。 */
    fun isWorkday(date: LocalDate): Boolean = when {
        isMakeupWorkday(date) -> true
        isHoliday(date) -> false
        else -> date.dayOfWeek.value <= 5
    }

    /** 不考虑模板星期勾选时，这一天不能填外出单的原因；能填返回 null。 */
    fun skipReason(date: LocalDate): String? = when {
        isHoliday(date) -> "法定节假日"
        isMakeupWorkday(date) -> null
        date.dayOfWeek.value > 5 -> "周末"
        else -> null
    }
}