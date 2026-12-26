package com.example.a666.excel

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一条导入记录（导入中心「上次结果 / 最近记录」用）。
 *
 * 只记结论，不记表内容：时间、成功与否、勾了几个小区、写入了多少、哪一季、读的哪张工作表。
 */
data class ImportRecord(
    val mode: ImportMode,
    val atMillis: Long,
    val ok: Boolean,
    val communities: Int,
    val count: Int,
    val seasonLabel: String,
    val sheetName: String,
    val message: String
)

/**
 * 导入记录的本地留存（SharedPreferences + JSON，最多 20 条，最新在前）。
 *
 * 导入中心不直接读库：库里的数据量和「这次导入了什么」是两回事，只留最近的操作痕迹即可。
 */
object ImportHistoryStore {
    /** 记录变动的信号：导入中心订阅它刷新列表，不必依赖页面生命周期 */
    private val _version = MutableStateFlow(0)
    val version = _version.asStateFlow()

    private const val SP = "import_history_v1"
    private const val KEY = "records"
    private const val MAX = 20

    fun all(ctx: Context): List<ImportRecord> {
        val raw = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).getString(KEY, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val mode = if (o.optString("m") == "OWE") ImportMode.OWE else ImportMode.USERS
                    add(
                        ImportRecord(
                            mode = mode,
                            atMillis = o.optLong("t"),
                            ok = o.optBoolean("ok"),
                            communities = o.optInt("c"),
                            count = o.optInt("n"),
                            seasonLabel = o.optString("s"),
                            sheetName = o.optString("sh"),
                            message = o.optString("msg")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun latest(ctx: Context, mode: ImportMode): ImportRecord? =
        all(ctx).firstOrNull { it.mode == mode }

    fun add(ctx: Context, record: ImportRecord) {
        val list = (listOf(record) + all(ctx)).take(MAX)
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("m", if (r.mode == ImportMode.OWE) "OWE" else "USERS")
                    .put("t", r.atMillis)
                    .put("ok", r.ok)
                    .put("c", r.communities)
                    .put("n", r.count)
                    .put("s", r.seasonLabel)
                    .put("sh", r.sheetName)
                    .put("msg", r.message)
            )
        }
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        _version.value = _version.value + 1
    }
}

