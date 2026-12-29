package com.example.a666.game

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 游戏存档（全部落在 SharedPreferences 的一个 JSON 字符串里）。
 *
 * 只存「玩家自己的进度」，不写用户库：地图与怪物每次都从 heating.db 现算，
 * 换一批数据导入后地图自然跟着变，进度仍按「小区|楼」记录到第几户。
 */
data class GameSave(
    var points: Double = 0.0,
    var level: Int = 1,
    var season: Int = 1,
    var prestiges: Int = 0,
    var killed: Int = 0,
    var lastSeen: Long = 0L,
    /** 已装备：槽位名 → 装备 */
    var equipped: MutableMap<String, Gear> = HashMap(),
    /** 背包（上限 60 件） */
    var bag: MutableList<Gear> = ArrayList(),
    /** 每栋楼打到第几户："小区|楼" → 已清户数 */
    var cleared: MutableMap<String, Int> = HashMap(),
    /** 历史最高怪物级别（图鉴用） */
    var bestLabel: String = "",
    var battles: Int = 0
) {
    fun clearedOf(key: String): Int = cleared[key] ?: 0
    fun totalCleared(): Int = cleared.values.sum()

    fun toJson(): String = JSONObject().apply {
        put("points", points); put("level", level); put("season", season)
        put("prestiges", prestiges); put("killed", killed); put("lastSeen", lastSeen)
        put("best", bestLabel); put("battles", battles)
        put("equipped", JSONObject().apply {
            for ((k, v) in equipped) put(k, gearToJson(v))
        })
        put("bag", JSONArray().apply { for (g in bag) put(gearToJson(g)) })
        put("cleared", JSONObject().apply {
            for ((k, v) in cleared) put(k, v)
        })
    }.toString()
    companion object {
        private const val PREF_BASE = "a666_game_v1"
        private const val KEY = "save"

        /**
         * 存档槽位 = 授权 Key 里的姓名摘要。
         * 换 Key 但姓名没变 → 同一个槽，进度接着走；姓名变了 → 新槽，等于换号重新开局。
         */
        fun slotOf(name: String): String {
            val raw = name.trim().ifBlank { "值班员" }
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { String.format("%02x", it) }.take(16)
        }

        private fun prefs(ctx: Context, slot: String) =
            ctx.getSharedPreferences("${PREF_BASE}_$slot", Context.MODE_PRIVATE)

        fun load(ctx: Context, slot: String): GameSave {
            val raw = runCatching { prefs(ctx, slot).getString(KEY, null) }.getOrNull()
                ?: return GameSave()
            return runCatching {
                val o = JSONObject(raw)
                val s = GameSave(
                    points = o.optDouble("points", 0.0),
                    level = o.optInt("level", 1).coerceAtLeast(1),
                    season = o.optInt("season", 1).coerceAtLeast(1),
                    prestiges = o.optInt("prestiges", 0),
                    killed = o.optInt("killed", 0),
                    lastSeen = o.optLong("lastSeen", 0L),
                    bestLabel = o.optString("best"),
                    battles = o.optInt("battles", 0)
                )
                o.optJSONObject("equipped")?.let { eq ->
                    for (k in eq.keys()) {
                        val g = eq.optJSONObject(k)?.let { gearFromJson(it) }
                        if (g != null) s.equipped[k] = g
                    }
                }
                o.optJSONArray("bag")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val g = arr.optJSONObject(i)?.let { gearFromJson(it) }
                        if (g != null) s.bag.add(g)
                    }
                }
                o.optJSONObject("cleared")?.let { c ->
                    for (k in c.keys()) s.cleared[k] = c.optInt(k)
                }
                s
            }.getOrDefault(GameSave())
        }

        fun save(ctx: Context, s: GameSave, slot: String) {
            runCatching {
                s.lastSeen = System.currentTimeMillis()
                prefs(ctx, slot).edit().putString(KEY, s.toJson()).apply()
            }
        }

        fun reset(ctx: Context, slot: String) {
            runCatching {
                prefs(ctx, slot).edit().clear().apply()
            }
        }
    }
}

/** 单件装备 ↔ JSON（存档里只存必要字段，不存任何用户信息） */
private fun gearToJson(g: Gear): JSONObject = JSONObject().apply {
    put("i", g.id); put("s", g.slot.name); put("q", g.quality.name); put("n", g.name)
    put("a", g.atk); put("h", g.hp); put("d", g.def); put("c", g.crit); put("p", g.spd)
    put("l", g.level); g.set?.let { put("set", it) }
}

private fun gearFromJson(o: JSONObject): Gear? = runCatching {
    Gear(
        id = o.optString("i"),
        slot = Slot.valueOf(o.getString("s")),
        quality = Quality.valueOf(o.getString("q")),
        name = o.optString("n"),
        atk = o.optInt("a"), hp = o.optInt("h"), def = o.optInt("d"),
        crit = o.optDouble("c"), spd = o.optDouble("p"),
        level = o.optInt("l"), set = o.optString("set").ifBlank { null }
    )
}.getOrNull()
