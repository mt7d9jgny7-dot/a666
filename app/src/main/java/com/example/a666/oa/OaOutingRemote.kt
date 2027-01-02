package com.example.a666.oa

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * OA「今日是否已填报外出单」联网核对。
 *
 * 数据源：`POST /seeyon/rest/coll/sentAffairs`（OA M3「已发事项」列表，oa1.chlz 实测）：
 *  - 提交成功的外出单会立即出现在这里，审批中（节点：新建）也能看到；
 *  - 草稿 / 撤销单只在「待发」列表（waitSentAffairs），不会出现在已发列表，
 *    所以「测试（仅校验，不发送）」生成的草稿不会被误判为已填报；
 *  - 请求按单个模板过滤（templeteIds=OA_TPL_ID，字段名是服务端原样拼写），
 *    返回 [[SentItem]]（templateId / subject / startDateStandard / nodeName）。
 *
 * 判定口径：同模板，且 subject 里的外出时段日期包含今天 → 已填报；
 * subject 解析不到日期时回退看 startDateStandard（提交时刻）是否是今天。
 * 任何异常 / 超时 / 格式变化都返回 reported=null（无法判断），调用方按 fail-open 处理，不拦自动上报。
 */
object OaOutingRemote {
    private const val PATH = "/seeyon/rest/coll/sentAffairs"
    private const val COALESCE_MS = 2_000L

    /** 一张外出报告单里解析出的外出时段（毫秒时间戳，北京时间），闭区间。 */
    data class OutingWindow(val startAt: Long, val endAt: Long, val text: String) {
        fun covers(at: Long): Boolean = at in startAt..endAt
    }

    data class Result(
        /** true 已提交（含审批中）/ false 未查到 / null 无法判断 */
        val reported: Boolean?,
        val submittedAt: String = "",
        val period: String = "",
        val nodeName: String = "",
        val summary: String = "",
        /** 今日所有已提报外出单里可解析的外出时段，供「覆盖内跳过打卡」判断 */
        val windows: List<OutingWindow> = emptyList()
    ) {
        /** 当前时刻落在某张报告单的外出时段内就返回那一段，否则 null。 */
        fun covering(at: Long): OutingWindow? = windows.firstOrNull { it.covers(at) }

        /** 界面上的一句话描述，如「已提交（06:40 · 外出 06:40–22:40 · 节点：新建）」 */
        fun describe(): String {
            if (reported == true) {
                val parts = ArrayList<String>(3)
                if (submittedAt.isNotBlank()) parts += submittedAt
                if (period.isNotBlank()) parts += "外出 $period"
                if (nodeName.isNotBlank()) parts += "节点：$nodeName"
                return if (parts.isEmpty()) "已提交" else "已提交（${parts.joinToString(" · ")}）"
            }
            return summary.ifBlank { if (reported == false) "未填报" else "核对失败" }
        }
    }

    data class SentItem(
        val templateId: String,
        val subject: String,
        val startDateStandard: String,
        val nodeName: String
    )

    private val mutex = Mutex()
    @Volatile
    private var last: Triple<String, Long, Result>? = null

    /**
     * 联网核对今天。
     * @param timeoutMs > 0 时给整个核对加硬超时（自动提交路径用 10 秒），超时返回 reported=null。
     */
    suspend fun check(ctx: Context, timeoutMs: Long = 0L): Result = mutex.withLock {
        val app = ctx.applicationContext
        val dateKey = OaTime.dateKey()
        val now = System.currentTimeMillis()
        val prev = last
        // 界面刷新与后台提交同时触发时，2 秒内复用同一份结果，不叠加请求
        if (prev != null && prev.first == dateKey && now - prev.second in 0..COALESCE_MS) {
            return@withLock prev.third
        }
        val acc = OaAccountStore.current(app)
            ?: return@withLock Result(null, summary = "未配置 OA 账号")
        val block: suspend () -> Result = {
            try {
                val session = OaSessionKeeper.session(acc.account, acc.password)
                val resp = OaClient.postJson(session, PATH, requestBody().toString())
                parse(resp, dateKey)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result(null, summary = (e.message ?: e.javaClass.simpleName).take(100))
            }
        }
        val res = withContext(Dispatchers.IO) {
            if (timeoutMs > 0L) withTimeoutOrNull(timeoutMs) { block() }
                ?: Result(null, summary = "核对超时")
            else block()
        }
        OaOutingRemoteStore.save(app, dateKey, res)
        last = Triple(dateKey, System.currentTimeMillis(), res)
        res
    }

    fun requestBody(): JSONObject = JSONObject().apply {
        put("pageNo", 1)
        put("pageSize", 20)
        put("templeteIds", OaOuting.TEMPLATE_ID)
        put("openFrom", "listSent")
        put("subject", "")
        put("startMemberName", "")
        put("startMemberId", "")
        put("createDate", "")
        put("receiveDate", "")
        put("completeDate", "")
    }

    /** 从接口返回 JSON 里取已发列表并判定。 */
    fun parse(resp: JSONObject, todayKey: String, templateId: String = OaOuting.TEMPLATE_ID): Result {
        val arr = resp.optJSONArray("data") ?: return Result(null, summary = "已发列表返回格式异常")
        val items = ArrayList<SentItem>(arr.length())
        var sawTemplate = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tid = o.optString("templateId").trim()
            if (tid.isNotBlank()) sawTemplate = true
            items += SentItem(
                templateId = tid,
                subject = o.optString("subject").trim(),
                startDateStandard = o.optString("startDateStandard").trim(),
                nodeName = o.optString("nodeName").trim()
            )
        }
        if (arr.length() > 0 && !sawTemplate) return Result(null, summary = "已发列表字段异常")
        return decide(items, todayKey, templateId)
    }

    /** 判定逻辑（纯函数，便于单测）。 */
    fun decide(items: List<SentItem>, todayKey: String, templateId: String): Result {
        var primary: Result? = null
        val windows = ArrayList<OutingWindow>()
        for (it in items) {
            if (it.templateId != templateId) continue
            val p = parsePeriod(it.subject)
            val hit: Boolean? = when {
                p != null -> p.dates.any { d -> d == todayKey }
                it.startDateStandard.length >= 10 -> it.startDateStandard.startsWith(todayKey)
                else -> null
            }
            if (hit == true) {
                val w = p?.window
                if (w != null && windows.none { it.startAt == w.startAt && it.endAt == w.endAt }) {
                    windows += w
                }
                if (primary == null) {
                    primary = Result(
                        reported = true,
                        submittedAt = shortTime(it.startDateStandard, todayKey),
                        period = p?.text.orEmpty(),
                        nodeName = it.nodeName
                    )
                }
            }
        }
        return primary?.copy(windows = windows.toList())
            ?: Result(false, summary = "未填报（已发事项中无今日外出单）")
    }

    private data class Period(
        val dates: List<String>,
        val text: String,
        val window: OutingWindow? = null
    )

    private val DATE_TIME = Regex("""\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}""")
    private val SPACE = Regex("""\s+""")
    private val PERIOD_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    /** 从 subject（`姓名-事由-2026-12-28 06:40-2026-12-28 22:40`）里取外出时段。 */
    private fun parsePeriod(subject: String): Period? {
        val found = DATE_TIME.findAll(subject).map { it.value.replace(SPACE, " ") }.toList()
        if (found.isEmpty()) return null
        val dates = found.map { it.substring(0, 10) }
        val first = found.first()
        val last = found.last()
        val text = when {
            found.size == 1 -> first.substring(11, 16)
            first.substring(0, 10) == last.substring(0, 10) ->
                "${first.substring(11, 16)}–${last.substring(11, 16)}"
            else -> "${first.substring(5, 16)}–${last.substring(5, 16)}"
        }
        val startAt = if (found.size >= 2) parseMillis(first) else null
        val endAt = if (found.size >= 2) parseMillis(last) else null
        val window = if (startAt != null && endAt != null && endAt > startAt) {
            OutingWindow(startAt, endAt, text)
        } else null
        return Period(dates, text, window)
    }

    private fun parseMillis(text: String): Long? = runCatching {
        LocalDateTime.parse(text, PERIOD_FMT).atZone(OaTime.ZONE).toInstant().toEpochMilli()
    }.getOrNull()

    private fun shortTime(raw: String, todayKey: String): String = when {
        raw.isBlank() -> ""
        raw.length >= 16 && raw.startsWith(todayKey) -> raw.substring(11, 16)
        raw.length >= 16 -> raw.substring(5, 16)
        else -> raw
    }
}

/**
 * 联网核对结果缓存（prefs `oa_outing_remote`，只保留当天）：
 *  - 成功结果记 [Cached.goodAt]；失败不清掉上次成功结果，只记 [Cached.error] 与 [Cached.triedAt]。
 */
object OaOutingRemoteStore {
    private const val FILE = "oa_outing_remote"
    /** 缓存新鲜期：页面进入 / 恢复时 60 秒内不重复请求；上次失败则 10 秒后允许重试 */
    const val FRESH_MS = 60_000L
    const val RETRY_FAILED_MS = 10_000L

    data class Cached(
        val reported: Boolean?,
        val submittedAt: String,
        val period: String,
        val nodeName: String,
        val goodAt: Long,
        val triedAt: Long,
        val error: String,
        val windows: List<OaOutingRemote.OutingWindow> = emptyList()
    ) {
        fun describe(): String = OaOutingRemote.Result(
            reported, submittedAt, period, nodeName, error
        ).describe()
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context, dateKey: String): Cached? {
        val p = sp(ctx)
        if (p.getString("date", null) != dateKey) return null
        val triedAt = p.getLong("triedAt", 0L)
        val goodAt = p.getLong("goodAt", 0L)
        if (triedAt <= 0L && goodAt <= 0L) return null
        val rep = when (p.getString("reported", null)) {
            "true" -> true
            "false" -> false
            else -> null
        }
        return Cached(
            reported = rep,
            submittedAt = p.getString("submittedAt", "").orEmpty(),
            period = p.getString("period", "").orEmpty(),
            nodeName = p.getString("nodeName", "").orEmpty(),
            goodAt = goodAt,
            triedAt = triedAt,
            error = p.getString("error", "").orEmpty(),
            windows = decodeWindows(p.getString("windows", null).orEmpty())
        )
    }

    private fun encodeWindows(list: List<OaOutingRemote.OutingWindow>): String =
        list.joinToString("\n") { "${it.startAt}|${it.endAt}|${it.text}" }

    private fun decodeWindows(raw: String): List<OaOutingRemote.OutingWindow> {
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("|", limit = 3)
            if (parts.size != 3) return@mapNotNull null
            val start = parts[0].toLongOrNull() ?: return@mapNotNull null
            val end = parts[1].toLongOrNull() ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            OaOutingRemote.OutingWindow(start, end, parts[2])
        }
    }

    @Synchronized
    fun save(ctx: Context, dateKey: String, r: OaOutingRemote.Result, now: Long = System.currentTimeMillis()) {
        val p = sp(ctx)
        val prev = load(ctx, dateKey)
        val e = p.edit().clear().putString("date", dateKey)
        if (r.reported != null) {
            e.putString("reported", r.reported.toString())
                .putString("submittedAt", r.submittedAt)
                .putString("period", r.period)
                .putString("nodeName", r.nodeName)
                .putLong("goodAt", now)
                .putLong("triedAt", now)
                .putString("windows", encodeWindows(r.windows))
                .putString("error", "")
        } else {
            if (prev != null) {
                if (prev.reported != null) e.putString("reported", prev.reported.toString())
                e.putString("submittedAt", prev.submittedAt)
                    .putString("period", prev.period)
                    .putString("nodeName", prev.nodeName)
                    .putLong("goodAt", prev.goodAt)
                    .putString("windows", encodeWindows(prev.windows))
            }
            e.putLong("triedAt", now)
                .putString("error", r.summary.ifBlank { "核对失败" })
        }
        e.commit()
    }
}