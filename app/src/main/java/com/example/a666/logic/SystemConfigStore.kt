package com.example.a666.logic

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 全网换热系统的**静态配置**：采暖类型 + 温度加权。
 *
 * 来源（8543 平台，两条接口合一）：
 *  - `POST api/stationSystem/systemAll`（换热系统管理 →「查询有权限所有换热系统」）给每个系统的
 *    二次网采暖类型编号 `n2heatingType` 与「温度加权值」`tempWeight`；
 *  - `GET api/stationSystem/queryHeatType?heatNet=&no=0` 给「二次网用户采暖类型」字典，
 *    例如 `2 → 地板采暖二（地暖一+）`、`5 → 暖气二（老旧）`。平台界面上那行「采暖类型」就是拿
 *    编号去字典里查出来的名字（单查 `querySystem` 回的是同一份文字，已实测比对过）。
 *
 * 这两项是配置不是实时点位，不会随点位刷新变化，而 `systemAll` 一次要带回九十来个字段 × 几十个
 * 系统（近 200KB），所以这里按 24 小时缓存：正常刷新只读本地，过期或拿不到才重新拉。
 *
 * 缓存落的是普通 SharedPreferences（不是 [com.example.a666.data.SecretPrefs]）：
 * 采暖类型 / 温度加权是设备工况配置，不含个人信息，用 Keystore 逐条加解密反而拖慢读取。
 */
object SystemConfigStore {

    private const val PREFS = "system_config"
    private const val KEY_AT = "at"
    private const val KEY_VER = "ver"
    private const val KEY_ROWS = "rows"
    private const val KEY_NAMES = "names"
    private const val TTL_MS = 24L * 60 * 60 * 1000

    /** 缓存口径版本：改了字段含义就 +1，老缓存直接作废重拉 */
    private const val VER = 3

    /** 一个系统的两项配置，空串表示平台没给 */
    data class Cfg(val heatType: String = "", val tempWeight: String = "")

    /** 平台返回的一条原始配置：编号 + 名字（名字可能为空，靠字典兜底） */
    data class Row(
        val sysName: String,
        val statCode: String,
        val heatNo: String,
        val heatName: String,
        val tempWeight: String,
    )

    /**
     * 查表索引：
     *  - 系统名（tree 的 code / realdatabysystem 的 name）唯一，优先命中；
     *  - 站号（statCode）有多个系统共用，只在**全表唯一**时才拿来兜底（快照里的卡没有系统名）。
     */
    class Index private constructor(
        private val byName: Map<String, Cfg>,
        private val byCode: Map<String, Cfg>,
        private val byCore: Map<String, Cfg>,
    ) {
        operator fun get(sysName: String, stationCode: String): Cfg? {
            byName[norm(sysName)]?.let { return it }
            return byCode[norm(stationCode)]
        }

        /** 按名字查（卡片上的小区名可能和平台系统名差一个「低区 / 高区」后缀，由调用方补齐后再查） */
        fun byTitle(title: String): Cfg? = byName[norm(title)]

        /** 去掉分区后缀再查：低区 / 高区 / 一区… 这类尾巴平台名字里有、卡片标题里没有 */
        fun byCore(name: String): Cfg? = byCore[core(name)]

        /** 表里有没有这个系统（键是平台系统名；单查过的系统名就是 tree 的 code） */
        fun hasName(name: String): Boolean = byName.containsKey(norm(name))

        companion object {
            /** 分区后缀（按长度从长到短试，避免「一区」把「一区二」啃掉） */
            private val ZONES = listOf("低区", "高区", "中区", "东区", "西区", "南区", "北区", "一区", "二区", "三区", "四区")

            private fun core(s: String): String {
                var t = norm(s)
                // 先去掉结尾的括注：「城堡家园(低区)」「中央悦府(A区)」
                val tail = Regex("""\(\s*([^()]*)\)$""").find(t)
                if (tail != null && (tail.groupValues[1].contains("区") || tail.groupValues[1].contains("期"))) {
                    t = t.substring(0, tail.range.first)
                }
                for (z in ZONES) {
                    if (t.endsWith(z) && t.length > z.length) {
                        t = t.removeSuffix(z)
                        break
                    }
                }
                return t
            }

            fun of(rows: List<Row>, names: Map<String, String>): Index {
                val byName = HashMap<String, Cfg>(rows.size * 2)
                val codeCount = HashMap<String, Int>(rows.size * 2)
                val coreCount = HashMap<String, Int>(rows.size * 2)
                for (r in rows) {
                    val n = norm(r.sysName)
                    if (n.isNotEmpty()) byName[n] = cfg(r, names)
                    val c = norm(r.statCode)
                    if (c.isNotEmpty()) codeCount[c] = (codeCount[c] ?: 0) + 1
                    val k = core(r.sysName)
                    if (k.isNotEmpty()) coreCount[k] = (coreCount[k] ?: 0) + 1
                }
                val byCode = HashMap<String, Cfg>()
                for (r in rows) {
                    val c = norm(r.statCode)
                    if (c.isNotEmpty() && codeCount[c] == 1) byCode[c] = cfg(r, names)
                }
                // 去后缀后仍唯一（例如「城堡家园」只有一个分区）才拿来兜底
                val byCore = HashMap<String, Cfg>()
                for (r in rows) {
                    val k = core(r.sysName)
                    if (k.isNotEmpty() && coreCount[k] == 1) byCore[k] = cfg(r, names)
                }
                return Index(byName, byCode, byCore)
            }

            /** 系统自带的名字优先，没有才拿编号去字典里查（字典的 no 是数字，这里统一按 trim 后的字符串比） */
            private fun cfg(r: Row, names: Map<String, String>): Cfg =
                Cfg(
                    heatType = clean(r.heatName).ifBlank { clean(names[r.heatNo.trim()].orEmpty()) },
                    tempWeight = r.tempWeight,
                )

            /** org.json 的 optString 会把 JSON null 读成 "null"，这里统一当成没值 */
            private fun clean(s: String): String = s.trim().let { if (it == "null") "" else it }

            /** 字典：编号 → 采暖类型名 */
            fun namesOf(raw: String?): Map<String, String> {
                if (raw.isNullOrBlank()) return emptyMap()
                val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
                val out = HashMap<String, String>(obj.length() * 2)
                obj.keys().forEach { k -> out[k.trim()] = obj.optString(k) }
                return out
            }

            fun namesToJson(names: Map<String, String>): String {
                val obj = JSONObject()
                for ((k, v) in names) obj.put(k, v)
                return obj.toString()
            }
        }
    }

    // ───────────────────────── 缓存 ─────────────────────────

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 缓存还在 24 小时内、口径版本一致，且确实有过一次成功同步 */
    fun fresh(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.contains(KEY_ROWS)) return false
        if (p.getInt(KEY_VER, 0) != VER) return false
        return System.currentTimeMillis() - p.getLong(KEY_AT, 0L) < TTL_MS
    }

    /** 读本地缓存；没有（或坏了）返回 null */
    fun load(ctx: Context): Index? {
        val p = prefs(ctx)
        if (p.getInt(KEY_VER, 0) != VER) return null
        val raw = p.getString(KEY_ROWS, null) ?: return null
        val rows = runCatching {
            val arr = JSONArray(raw)
            val out = ArrayList<Row>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.optJSONArray(i) ?: continue
                out.add(
                    Row(
                        sysName = r.optString(0),
                        statCode = r.optString(1),
                        heatNo = r.optString(2),
                        heatName = r.optString(3),
                        tempWeight = r.optString(4),
                    )
                )
            }
            out
        }.getOrNull() ?: return null
        if (rows.isEmpty()) return null
        return Index.of(rows, Index.namesOf(p.getString(KEY_NAMES, null)))
    }

    fun save(ctx: Context, rows: List<Row>, names: Map<String, String>) {
        val arr = JSONArray()
        for (r in rows) {
            arr.put(
                JSONArray()
                    .put(r.sysName)
                    .put(r.statCode)
                    .put(r.heatNo)
                    .put(r.heatName)
                    .put(r.tempWeight)
            )
        }
        prefs(ctx).edit()
            .putString(KEY_ROWS, arr.toString())
            .putString(KEY_NAMES, Index.namesToJson(names))
            .putInt(KEY_VER, VER)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY_ROWS).remove(KEY_NAMES).remove(KEY_VER).remove(KEY_AT).apply()
    }



    // ───────────────────────── 给卡片补值 ─────────────────────────

    /** 用本地缓存给卡片补「采暖类型 / 温度加权」，没配的平台项都不动 */
    fun enrich(ctx: Context, cards: List<QuanwangStationReader.Card>): List<QuanwangStationReader.Card> {
        val idx = load(ctx) ?: return cards
        return enrich(cards, idx)
    }

    /**
     * [enrich] 的 IO 版本：读一遍缓存 JSON、给几百上千张卡片逐个补值，
     * 放在主线程会把刷新和滚动一起顿住，界面上统一走这个。
     */
    suspend fun enrichAsync(
        ctx: Context,
        cards: List<QuanwangStationReader.Card>
    ): List<QuanwangStationReader.Card> = withContext(Dispatchers.IO) { enrich(ctx, cards) }

    fun enrich(cards: List<QuanwangStationReader.Card>, idx: Index?): List<QuanwangStationReader.Card> {
        if (idx == null) return cards
        return cards.map { c -> c.withCfg(idx) }
    }

    private fun QuanwangStationReader.Card.withCfg(idx: Index): QuanwangStationReader.Card {
        // 卡片上的名字三种可能：平台系统名 / 站号（全表唯一才认） / 小区名（可能少了低区、高区后缀）
        val cfg = idx[sysName, stationCode]
            ?: idx.byTitle(title)
            ?: idx.byTitle(title + zone)
            ?: idx.byCore(title)
            ?: idx.byCore(sysName)
            ?: return this
        if (cfg.heatType.isBlank() && cfg.tempWeight.isBlank()) return this
        return copy(
            heatType = cfg.heatType.ifBlank { heatType },
            tempWeight = cfg.tempWeight.ifBlank { tempWeight },
        )
    }

    /** 名称归一化：去空格 / 全角括号转半角 / trim（和泵频率那套匹配口径一致） */
    private fun norm(s: String): String = s
        .replace(" ", "").replace("　", "")
        .replace("（", "(").replace("）", ")")
        .trim()
}
