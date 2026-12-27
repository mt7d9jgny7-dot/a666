package com.example.a666.dev

import android.content.Context

/**
 * 参数台账（开发者页的数据源）。
 *
 * 三层：
 *  1. 可改参数（[editable]）：类型化的开关 / 数值 / 文本 / 枚举，写回各自原来的存储位置
 *     （app_settings / app_lock / dev_settings），保存后提示重启生效；
 *  2. 状态配色 96 项：不在此列表里逐行展示，由配色页承担（总页只放一张大卡）；
 *  3. 源码常量 197 项 + 视觉常量 154 项 + 旧版兼容色 12 项：打包进 assets/dev_params.csv，
 *     逐行只读展示（名字、当前值、出处文件），保证「所有参数」都能被看到。
 */

enum class PType { BOOL, INT, FLOAT, TEXT, ENUM, READONLY }

enum class PStore { DEV, SETTINGS, LOCK }

data class DevParam(
    val id: String,
    val group: String,
    val name: String,
    val desc: String,
    val type: PType,
    val store: PStore = PStore.DEV,
    val key: String = "",
    val def: String = "",
    val min: Double = 0.0,
    val max: Double = 0.0,
    val unit: String = "",
    val options: List<String> = emptyList(),
    val source: String = ""
)

object DevCatalog {

    const val G_COMMON = "常用"
    const val G_ADV = "进阶"
    const val G_EXPERT = "专家"

    /** 源码常量 / 视觉常量在 CSV 里的分组名 */
    const val CSV_CONST = "源码常量"
    const val CSV_VISUAL = "视觉常量"
    const val CSV_LEGACY = "旧版兼容色"

    /** 固定分组顺序（总页从上到下） */
    val groups = listOf(G_COMMON, G_ADV, G_EXPERT, "状态配色", CSV_CONST, CSV_VISUAL, CSV_LEGACY)

    private fun p(
        group: String, name: String, desc: String, type: PType,
        store: PStore = PStore.DEV, key: String = "", def: String = "",
        min: Double = 0.0, max: Double = 0.0, unit: String = "",
        options: List<String> = emptyList(), source: String = ""
    ) = DevParam("${store.name.lowercase()}:$key:$name", group, name, desc, type, store, key, def, min, max, unit, options, source)

    /** 可改参数：约 30 项高频项 */
    val editable: List<DevParam> = listOf(
        // ── 常用：户号与角标显隐（app_settings，与显示设置同源）──────────
        p(G_COMMON, "当年已缴：显示户号", "大楼矩阵里当年已缴费的格子上是否写户号", PType.BOOL, PStore.SETTINGS, "show_card_paid_26", "true", source = "PrefsManager.kt"),
        p(G_COMMON, "当年欠费：显示户号", "当年欠费格子是否写户号", PType.BOOL, PStore.SETTINGS, "show_card_owed_26", "true"),
        p(G_COMMON, "去年缴今年欠：显示户号", "去年已缴、今年未缴格子是否写户号", PType.BOOL, PStore.SETTINGS, "show_card_owed_26_paid_25", "true"),
        p(G_COMMON, "新用户：显示户号", "新用户格子是否写户号", PType.BOOL, PStore.SETTINGS, "show_card_new_user", "true"),
        p(G_COMMON, "新用户：显示角标", "格子上是否显示 [新] 后缀", PType.BOOL, PStore.SETTINGS, "show_new_tag", "true"),
        p(G_COMMON, "违规：显示户号", "违规格子是否写户号", PType.BOOL, PStore.SETTINGS, "show_card_violation", "true"),
        p(G_COMMON, "违规：显示角标", "格子上是否显示 [违] 后缀", PType.BOOL, PStore.SETTINGS, "show_violation_tag", "true"),
        p(G_COMMON, "显示设置总开关", "关掉后全站使用内置默认配色，自定义配色一律不生效", PType.BOOL, PStore.SETTINGS, "display_master_enabled", "true"),
        p(G_COMMON, "矩阵字号", "大楼矩阵格子里的字号（sp）", PType.FLOAT, PStore.SETTINGS, "matrix_font_size", "11", 8.0, 24.0, "sp"),
        p(G_COMMON, "背景图不透明度", "自定义背景图的透明度，1 = 不透明", PType.FLOAT, PStore.SETTINGS, "bg_alpha", "1", 0.0, 1.0),
        p(G_COMMON, "在线查询并发", "只影响下一次开始的批量查询", PType.INT, PStore.SETTINGS, "query_concurrency", "32", 8.0, 256.0, "路"),
        p(G_COMMON, "排名最小户数", "总户数不超过该值的楼栋不参与暖率排名，0 = 全部参与", PType.INT, PStore.SETTINGS, "rank_min_total", "3", 0.0, 50.0, "户"),
        p(G_COMMON, "触感反馈", "全站点击 / 长按的震动反馈总开关（力度与时长跟随系统）", PType.BOOL, PStore.LOCK, "haptic", "true", source = "Haptics.kt"),
        p(G_COMMON, "回桌面加锁策略", "切到后台多久后重新要求解锁", PType.ENUM, PStore.LOCK, "policy", "delay", options = listOf("delay", "immediate", "off"), source = "AppLock.kt"),

        // ── 进阶：查询 / 导入 / 网络的后备值（dev_settings）────────────
        p(G_ADV, "热源卡刷新周期", "首页热源指标几秒刷新一次", PType.INT, key = "heat.cycle_sec", def = "5", min = 1.0, max = 60.0, unit = "秒", source = "HeatCard.kt"),
        p(G_ADV, "在线查询写库批次", "每查完多少户批量写一次库", PType.INT, key = "oq.db_batch", def = "300", min = 50.0, max = 2000.0, unit = "户", source = "OnlineQueryRunner.kt"),
        p(G_ADV, "在线查询最大重试", "单户最多重试几次", PType.INT, key = "oq.max_retry", def = "3", min = 0.0, max = 10.0, unit = "次"),
        p(G_ADV, "在线查询超时", "单户请求超时时间", PType.INT, key = "oq.timeout_ms", def = "15000", min = 3000.0, max = 120000.0, unit = "毫秒"),
        p(G_ADV, "运行日志窗口", "日志页一次显示最近多少行", PType.INT, key = "oq.log_window", def = "200", min = 20.0, max = 2000.0, unit = "行", source = "LogBuffer.kt"),
        p(G_ADV, "运行日志上限", "日志缓冲最多保留多少行", PType.INT, key = "oq.max_log", def = "3000", min = 100.0, max = 20000.0, unit = "行"),
        p(G_ADV, "初始导入批次", "Excel 初始导入每批处理多少行", PType.INT, key = "import.batch", def = "2000", min = 100.0, max = 20000.0, unit = "行", source = "ImportCache.kt"),
        p(G_ADV, "室温导入批次", "室温表导入每批处理多少行", PType.INT, key = "room_import.batch", def = "300", min = 50.0, max = 5000.0, unit = "行", source = "RoomTempImporter.kt"),
        p(G_ADV, "全网连接超时", "全网平台接口建立连接的超时", PType.INT, key = "quanwang.connect_ms", def = "15000", min = 3000.0, max = 60000.0, unit = "毫秒", source = "QuanwangHttp.kt"),
        p(G_ADV, "全网读取超时", "全网平台接口读数据的超时", PType.INT, key = "quanwang.read_ms", def = "30000", min = 5000.0, max = 180000.0, unit = "毫秒"),
        p(G_ADV, "全网站点批次", "全网小区站点数据每批取多少个", PType.INT, key = "station.batch", def = "48", min = 8.0, max = 500.0, unit = "个", source = "QuanwangStationReader.kt"),
        p(G_ADV, "泵站并发", "泵频率数据并发请求数", PType.INT, key = "station.pump_concurrency", def = "10", min = 1.0, max = 64.0, unit = "路"),
        p(G_ADV, "泵频率上限", "泵频率钳制的最大 Hz（超过按此值处理）", PType.FLOAT, key = "station.pump_max_hz", def = "50", min = 10.0, max = 120.0, unit = "Hz"),
        p(G_ADV, "平台每页条数", "登录平台按小区查时的分页大小", PType.INT, key = "opengis.page_size", def = "1000", min = 100.0, max = 5000.0, unit = "条", source = "OpengisClient.kt"),
        p(G_ADV, "平台最大页数", "单次最多翻多少页，防止无限翻页", PType.INT, key = "opengis.max_pages", def = "20", min = 1.0, max = 200.0, unit = "页"),
        p(G_ADV, "验证码尝试次数", "平台登录验证码最多识别几次", PType.INT, key = "opengis.captcha_tries", def = "3", min = 1.0, max = 10.0, unit = "次"),

        // ── 专家：手势 / 动画 / 缓冲 / 锁 ────────────────────────────
        p(G_EXPERT, "矩阵滑动起效速度", "小于该速度当作点按，不触发惯性滑动", PType.FLOAT, key = "matrix.fling_min", def = "380", min = 100.0, max = 2000.0, unit = "px/s", source = "MatrixTable.kt"),
        p(G_EXPERT, "矩阵滑动最大速度", "惯性滑动的速度上限", PType.FLOAT, key = "matrix.fling_max", def = "3600", min = 500.0, max = 12000.0, unit = "px/s"),
        p(G_EXPERT, "矩阵滑动衰减", "每秒衰减系数，越大停得越快", PType.FLOAT, key = "matrix.fling_decay", def = "2.9", min = 0.5, max = 10.0, unit = "/秒"),
        p(G_EXPERT, "矩阵滑动停止速度", "低于该速度直接停下", PType.FLOAT, key = "matrix.fling_stop", def = "70", min = 10.0, max = 500.0, unit = "px/s"),
        p(G_EXPERT, "矩阵滑动最长时长", "一次惯性滑动最多持续多久", PType.INT, key = "matrix.fling_ms", def = "900", min = 200.0, max = 3000.0, unit = "毫秒"),
        p(G_EXPERT, "格子点按动画", "点一下格子的高亮动画时长", PType.INT, key = "cell.tap_anim_ms", def = "360", min = 0.0, max = 1500.0, unit = "毫秒", source = "MatrixCell.kt"),
        p(G_EXPERT, "日志缓冲容量", "内存里最多保留的日志条数", PType.INT, key = "log.capacity", def = "3000", min = 100.0, max = 20000.0, unit = "条"),
        p(G_EXPERT, "动态并发上限", "查询并发动态调节的硬上限", PType.INT, key = "permits.max", def = "256", min = 8.0, max = 512.0, unit = "路", source = "DynamicPermits.kt"),
        p(G_EXPERT, "回桌面加锁延迟", "策略为「延迟」时，后台超过多久才锁", PType.INT, key = "lock.delay_ms", def = "30000", min = 1000.0, max = 300000.0, unit = "毫秒", source = "AppLock.kt"),

        // ── 专家：只读运行状态 ─────────────────────────────────────
        p(G_EXPERT, "当前在线查询 Token", "只读；输入框在「在线查询」页，这里不显示明文", PType.READONLY, PStore.SETTINGS, "token", ""),
        p(G_EXPERT, "查询断点快照", "只读；total,done,owed,paid,blocked,failed", PType.READONLY, PStore.SETTINGS, "query_snapshot", ""),
        p(G_EXPERT, "显示配置存档", "只读；JSON 存档列表，管理入口在显示设置", PType.READONLY, PStore.SETTINGS, "display_profiles", "[]"),
        p(G_EXPERT, "背景图资源名", "只读；内置 drawable 名或 content:// URI", PType.READONLY, PStore.SETTINGS, "bg_image_name", "")
    )

    fun ofGroup(group: String): List<DevParam> = editable.filter { it.group == group }

    // ── CSV 只读行 ────────────────────────────────────────────────

    data class CsvRow(val group: String, val name: String, val type: String, val value: String, val source: String, val editable: String)

    private var csvCache: List<CsvRow>? = null

    /** 读取 assets/dev_params.csv（源码常量 / 视觉常量 / 旧版兼容色） */
    fun readOnlyRows(ctx: Context): List<CsvRow> {
        csvCache?.let { return it }
        val rows = ArrayList<CsvRow>()
        runCatching {
            ctx.assets.open("dev_params.csv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.drop(1).forEach { line ->
                    if (line.isBlank()) return@forEach
                    val parts = splitCsv(line)
                    if (parts.size < 6) return@forEach
                    val g = normGroup(parts[0].trim())
                    if (g != CSV_CONST && g != CSV_VISUAL && g != CSV_LEGACY) return@forEach
                    rows.add(CsvRow(g, parts[1], parts[2], parts[3], parts[4], parts[5]))
                }
            }
        }
        csvCache = rows
        return rows
    }

    /** CSV 里视觉常量按单位拆成了三组（dp / sp / 颜色），这里归并到「视觉常量」 */
    private fun normGroup(g: String): String = when {
        g == CSV_CONST -> CSV_CONST
        g.startsWith(CSV_VISUAL) -> CSV_VISUAL
        g == CSV_LEGACY -> CSV_LEGACY
        else -> g
    }

    /** 极简 CSV 拆分：字段里可能有逗号（视觉常量的「出现 N 处」），按 6 段切 */
    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>(6)
        val sb = StringBuilder()
        var inQuote = false
        for (ch in line) {
            when {
                ch == '"' -> inQuote = !inQuote
                ch == ',' && !inQuote && out.size < 5 -> { out.add(sb.toString()); sb.clear() }
                else -> sb.append(ch)
            }
        }
        out.add(sb.toString())
        return out
    }


    /** 总项数 = 可改 + 96 配色 + CSV 只读行 */
    fun total(ctx: Context): Int = editable.size + 96 + readOnlyRows(ctx).size
}
