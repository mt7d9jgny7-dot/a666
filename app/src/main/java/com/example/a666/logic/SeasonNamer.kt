package com.example.a666.logic

import java.util.Calendar

/**
 * 供暖季命名识别（「导入往年欠费表」用）。
 *
 * 供暖季 = 当年 11 月 15 日 → 次年 3 月 15 日，统一写作 `起始年-结束年`，例如 `2024-2025`。
 * 正本文件名为 `欠费明细-2024-2025.xls`，工作表名同为 `2024-2025`；其余写法都算兼容写法：
 * `2024—2025`、`2024~2025`、`2024_2025`、`2024至2025`、`20242025`、
 * `2024-2025年`、`2024-2025年度`、`2024-2025供暖季`、`2024-2025采暖季未缴`、`2024年11月-2025年3月`。
 *
 * 识别顺序：**工作表名优先，文件名兜底**；认不出来（或同一文件里两张表指向不同季）时返回
 * [Source.NONE]，由界面让用户手选季。
 */
object SeasonNamer {

    enum class Source { SHEET, FILE, NONE }

    /** 识别结果：[startYear] = 供暖季起始年，0 表示未识别 */
    data class Result(
        val startYear: Int = 0,
        val source: Source = Source.NONE,
        /** 依据的工作表名（source = SHEET 时有值） */
        val sheetName: String = ""
    ) {
        val label: String get() = if (startYear > 0) labelOf(startYear) else ""
        val ok: Boolean get() = startYear > 0
    }

    /** 这些工作表名是「采暖用户信息」档，不参与欠费季识别 */
    private val USER_SHEETS = setOf("采暖用户信息", "用户信息", "用户基础信息")

    private val YEAR = Regex("(?:19|20)\\d{2}")
    private val MONTH = Regex("(?<![0-9])(1[0-2]|[1-9])(?![0-9])")

    fun labelOf(startYear: Int): String = "$startYear-${startYear + 1}"

    /**
     * 当前供暖季起始年。
     *
     * 11/15 起算当年；1/1–3/15 算上一年；3/16–11/14 这段「法定的非供暖期」里，
     * 最近结束的那一季仍是数据栈顶（换季要用户手动点「开始新的供暖季」，
     * 所以栈顶跟日历可能差一季，界面因此必须把手选季留作兜底），这里按 `y-1` 起算。
     */
    fun currentSeasonStart(now: Calendar = Calendar.getInstance()): Int? {
        val m = now.get(Calendar.MONTH) + 1
        val d = now.get(Calendar.DAY_OF_MONTH)
        val y = now.get(Calendar.YEAR)
        return when {
            m == 11 && d >= 15 -> y
            m == 12 -> y
            m <= 2 -> y - 1
            m == 3 && d <= 15 -> y - 1
            else -> y - 1
        }
    }

    /**
     * 从一段文本里抠出「起始年-结束年」。
     * 两个年份相邻 → 直接用（要求 y2 = y1 + 1）；只有一年时按月份判方向。
     */
    fun parse(raw: String): Pair<Int, Int>? {
        val t = raw
            .replace('—', '-').replace('－', '-').replace('~', '-').replace('～', '-')
            .replace('_', '-').replace("至", "-").replace('年', ' ').replace("度", "")
            .replace("供暖季", "").replace("采暖季", "").replace("未缴", "")
            .replace("欠费", "").replace("明细", "").replace("表", "")

        val years = YEAR.findAll(t).map { it.value.toInt() }.toList()
        if (years.size >= 2) {
            val y1 = years[0]
            val y2 = years[1]
            return if (y2 == y1 + 1) y1 to y2 else null
        }
        if (years.size == 1) {
            val y = years[0]
            val months = MONTH.findAll(t.replace(y.toString(), " "))
                .map { it.value.toInt() }.toList()
            if (months.isEmpty()) return null
            val m = months.first()
            return when {
                m >= 11 -> y to y + 1
                m <= 3 -> y - 1 to y
                else -> null
            }
        }
        return null
    }

    /**
     * 识别一份欠费表属于哪个供暖季。
     *
     * @param fileName 用户选的文件名（含扩展名也行，扩展名会被去掉）
     * @param sheetNames 该文件里的工作表名（[com.example.a666.excel.ImportCache.listSheetNames]）
     * @return 识别失败或歧义时返回 [Result]（source = NONE）
     */
    fun sniff(fileName: String, sheetNames: List<String>): Result {
        // 1) 工作表名优先：只看非「用户信息」档的表
        val hits = ArrayList<Pair<String, Pair<Int, Int>>>(2)
        for (name in sheetNames) {
            if (name.trim() in USER_SHEETS) continue
            val p = parse(name) ?: continue
            hits.add(name to p)
        }
        val starts = hits.map { it.second.first }.toSet()
        if (starts.size > 1) {
            // 同一份文件里两张表指向不同季：宁可让用户手选，也不猜
            return Result()
        }
        hits.firstOrNull()?.let { (name, p) -> return Result(p.first, Source.SHEET, name) }

        // 2) 文件名兜底
        val base = fileName.substringBeforeLast('.')
        parse(base)?.let { p -> return Result(p.first, Source.FILE, base) }
        return Result()
    }

    /**
     * 目标季在 season 栈里的偏移（0 = 本季）。
     * 返回 null 表示不可导入：未来季 / 本季（本季只认在线查询）/ 超出 30 季栈容量。
     */
    fun offsetOf(targetStartYear: Int, currentStartYear: Int?): Int? {
        if (targetStartYear <= 0 || currentStartYear == null) return null
        if (targetStartYear >= currentStartYear) return null
        val off = currentStartYear - targetStartYear
        return if (off in 1 until 30) off else null
    }

}
