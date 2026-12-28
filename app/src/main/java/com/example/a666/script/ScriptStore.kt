package com.example.a666.script

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ScriptEntry(
    val id: Long,
    val name: String,
    val enabled: Boolean,
    val body: String
)

/**
 * 脚本仓库 + 运行日志。
 *
 * 脚本以 JSON 存在 dev_scripts（name/enabled/body），日志落 files/script_log.txt，
 * 进程被杀后重新打开页面还能看到上次的运行记录。
 */
object ScriptStore {

    private const val PREFS = "dev_scripts"
    private const val KEY = "list"

    val scripts = MutableStateFlow<List<ScriptEntry>>(emptyList())
    val logs = MutableStateFlow<List<String>>(emptyList())

    private const val LOG_MAX = 200

    fun load(ctx: Context) {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val list = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ScriptEntry(
                    id = o.optLong("id"),
                    name = o.optString("name"),
                    enabled = o.optBoolean("enabled", false),
                    body = o.optString("body")
                )
            }
        }.getOrDefault(emptyList())
        scripts.value = list
        logs.value = readLogTail(ctx)
    }

    fun save(ctx: Context, list: List<ScriptEntry>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("enabled", it.enabled)
                    .put("body", it.body)
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
        scripts.value = list
    }

    fun upsert(ctx: Context, entry: ScriptEntry) {
        val list = scripts.value.toMutableList()
        val idx = list.indexOfFirst { it.id == entry.id }
        if (idx >= 0) list[idx] = entry else list.add(entry)
        save(ctx, list)
    }

    fun delete(ctx: Context, id: Long) {
        save(ctx, scripts.value.filterNot { it.id == id })
        ScriptScheduler.cancel(ctx, id)
    }

    fun nextId(): Long = (scripts.value.maxOfOrNull { it.id } ?: 0L) + 1

    // ── 日志 ──────────────────────────────────────────────────
    fun appendLog(ctx: Context, line: String) {
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
            .format(java.util.Date())
        val full = "$stamp  $line"
        runCatching {
            File(ctx.filesDir, "script_log.txt").appendText(full + "\n")
        }
        val cur = logs.value
        val next = (cur + full).takeLast(LOG_MAX)
        logs.value = next
    }

    fun clearLog(ctx: Context) {
        runCatching { File(ctx.filesDir, "script_log.txt").delete() }
        logs.value = emptyList()
    }

    private fun readLogTail(ctx: Context): List<String> = runCatching {
        val f = File(ctx.filesDir, "script_log.txt")
        if (!f.exists()) emptyList()
        else f.readLines(Charsets.UTF_8).takeLast(LOG_MAX)
    }.getOrDefault(emptyList())
}
