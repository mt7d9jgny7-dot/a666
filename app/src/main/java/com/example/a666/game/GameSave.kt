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
    /** 每栋楼打到第几户："小区|楼" → 已清户数（只记当前全局难度这一轮，升档/交季后归零重清） */
    var cleared: MutableMap<String, Int> = HashMap(),
    /** 累计通关户数：跨难度、跨季度都累加，只有清空存档才归零 */
    var life: Int = 0,
    /** 本季通关户数：交季时归零，换季标尺按它算 */
    var seasonClear: Int = 0,
    /** 历史最高怪物级别（图鉴用） */
    var bestLabel: String = "",
    var battles: Int = 0,
    /** 全局难度档（Difficulty.ordinal）：简单 → 地狱 */
    var difficulty: Int = 0,
    /** 自动战斗开关：关掉＝整场暂停（跨进程重启也记住） */
    var autoBattle: Boolean = true,
    /** 自动换图：小地图（楼）清空换下一栋；大地图（小区）清空按难度从低到高换下一小区 */
    var autoSwitch: Boolean = true,
    /** 全部大地图清空后自动升难度 */
    var autoDifficulty: Boolean = true,
    /** 自动熔炼开关 */
    var autoSmelt: Boolean = true,
    /** 全局加速倍率（1 = 原速）：只压缩时间流速，上限由当前生效的 Key 级别决定 */
    var speed: Int = 1,
    /** 参与自动熔炼的品级（Quality.name） */
    var smeltQualities: MutableSet<String> = HashSet(listOf("GRAY", "WHITE", "BLUE")),
    /** 参与自动熔炼的属性（Attr.name） */
    var smeltAttrs: MutableSet<String> = HashSet(Attr.values().map { it.name }),
    /** 背包扩容次数：每买一次 +10 格，上限 400 格 */
    var bagUp: Int = 0,
    /** 上次正在打的小区 / 楼：进程被系统回收后再进来，战斗能接着打 */
    var lastComm: String = "",
    var lastBld: String = "",
    /** 所有者自选的角色加成级别（LicenseLevel.code；空 = 跟随授权级别，等于「所有者」） */
    var keyLevelCode: String = "",
    /** 技能等级：技能名 → 已学等级（每级花 1 技能点；交季 / 清档清零，技能点按等级现算不存） */
    var skills: MutableMap<String, Int> = HashMap()
) {
    /** 背包容量：60 格起步，每扩容一次 +10，最多 400 格 */
    val bagCap: Int get() = (BAG_BASE + BAG_STEP * bagUp).coerceAtMost(BAG_MAX)

    /** 下一次扩容价：20、40、80、160… 每次翻倍 */
    val bagExpandCost: Double get() = BAG_FIRST_COST * Math.pow(2.0, bagUp.toDouble())

    fun canExpandBag(): Boolean = bagCap < BAG_MAX

    fun clearedOf(key: String): Int = cleared[key] ?: 0

    /** 累计通关（跨难度、跨季度） */
    fun totalCleared(): Int = life

    /** 本季通关（换季标尺） */
    fun seasonCleared(): Int = seasonClear

    /** 已交季次数 */
    fun seasonsDone(): Int = (season - 1).coerceAtLeast(0)

    /** 把内存里这份存档恢复成全新开局（清空存档时用，免得旧开关 / 旧战位 / 旧筛选又被写回存档） */
    fun resetToDefaults() {
        points = 0.0; level = 1; season = 1; prestiges = 0; killed = 0; lastSeen = 0L
        equipped = HashMap(); bag = ArrayList(); cleared = HashMap()
        life = 0; seasonClear = 0; bestLabel = ""; battles = 0; difficulty = 0
        autoBattle = true; autoSwitch = true; autoDifficulty = true; autoSmelt = true
        smeltQualities = HashSet(listOf("GRAY", "WHITE", "BLUE"))
        smeltAttrs = HashSet(Attr.values().map { it.name })
        bagUp = 0; lastComm = ""; lastBld = ""; keyLevelCode = ""; speed = 1
        skills = HashMap()
    }

    fun toJson(): String = JSONObject().apply {
        put("points", points); put("level", level); put("season", season)
        put("prestiges", prestiges); put("killed", killed); put("lastSeen", lastSeen)
        put("life", life); put("sc", seasonClear)
        put("best", bestLabel); put("battles", battles)
        put("diff", difficulty); put("autoB", autoBattle); put("autoSwitch", autoSwitch); put("autoDiff", autoDifficulty)
        put("autoSmelt", autoSmelt); put("bagUp", bagUp); put("speed", speed)
        put("lc", lastComm); put("lb", lastBld)
        put("kl", keyLevelCode)
        put("sv", SAVE_VERSION)
        put("smeltQ", smeltQualities.joinToString(","))
        put("smeltA", smeltAttrs.joinToString(","))
        put("equipped", JSONObject().apply {
            for ((k, v) in equipped) put(k, gearToJson(v))
        })
        put("bag", JSONArray().apply { for (g in bag) put(gearToJson(g)) })
        put("cleared", JSONObject().apply {
            for ((k, v) in cleared) put(k, v)
        })
        put("skills", JSONObject().apply {
            for ((k, v) in skills) put(k, v)
        })
    }.toString()
    companion object {
        private const val PREF_BASE = "a666_game_v1"
        private const val KEY = "save"

        /**
         * 存档版本：1 = 2.0.22 及更早（无词缀）；2 = 2.0.23 起（词缀字段 + 自动熔炼「吸血」属性）。
         */
        const val SAVE_VERSION = 2

        /** 背包基础格数 / 每次扩容格数 / 上限 / 首次扩容价 */
        const val BAG_BASE = 60
        const val BAG_STEP = 10
        const val BAG_MAX = 400
        const val BAG_FIRST_COST = 20.0

        /**
         * 存档槽位 = 授权 Key 里的姓名摘要。
         * 换 Key 但姓名没变 → 同一个槽，进度接着走；姓名变了 → 新槽，等于换号重新开局。
         */
        fun slotOf(name: String): String {
            val raw = name.trim().ifBlank { "无名氏" }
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
                    life = o.optInt("life", 0),
                    seasonClear = o.optInt("sc", 0),
                    lastSeen = o.optLong("lastSeen", 0L),
                    bestLabel = o.optString("best"),
                    battles = o.optInt("battles", 0),
                    difficulty = o.optInt("diff", 0),
                    autoBattle = o.optBoolean("autoB", true),
                    autoSwitch = o.optBoolean("autoSwitch", true),
                    autoDifficulty = o.optBoolean("autoDiff", true),
                    autoSmelt = o.optBoolean("autoSmelt", true),
                    speed = o.optInt("speed", 1),
                    bagUp = o.optInt("bagUp", 0),
                    lastComm = o.optString("lc"),
                    lastBld = o.optString("lb"),
                    keyLevelCode = o.optString("kl")
                )
                // 旧存档没有这两个键 → 保留默认勾选；有键但值为空 = 用户把这一边全取消了，要如实读回空集合
                if (o.has("smeltQ")) {
                    s.smeltQualities.clear()
                    o.optString("smeltQ").split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { s.smeltQualities.add(it) }
                }
                if (o.has("smeltA")) {
                    s.smeltAttrs.clear()
                    o.optString("smeltA").split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { s.smeltAttrs.add(it) }
                }
                // 2.0.23 新加「吸血」熔炼属性：旧存档（sv=1）里不会有它，补勾上；新版存档按用户自己的勾选读
                if (o.optInt("sv", 1) < SAVE_VERSION && o.has("smeltA")) s.smeltAttrs.add(Attr.LEECH.name)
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
                // 2.0.27 技能：旧存档没有 skills 键 → 空表，技能点按当前等级现算（floor(level/2)）
                o.optJSONObject("skills")?.let { sk ->
                    for (k in sk.keys()) {
                        val v = sk.optInt(k, 0)
                        if (v > 0) s.skills[k] = v
                    }
                }
                // 老存档没有 life / sc：用当前这一轮的地图进度补一个下限，别把累计数清成 0
                if (!o.has("life")) s.life = s.cleared.values.sum()
                if (!o.has("sc")) s.seasonClear = s.cleared.values.sum()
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
    // 2.0.23 词缀：基础名 + 前后缀词面；读档按这三项重算显示名，n 只做兜底
    put("bn", g.baseName); put("pf", g.prefix); put("sf", g.suffix)
}

private fun gearFromJson(o: JSONObject): Gear? = runCatching {
    val slot = Slot.valueOf(o.getString("s"))
    val quality = Quality.valueOf(o.getString("q"))
    // 2.0.24 起同级别拆成 5 套：旧的三套名（史诗/传奇/远古套装）迁到同名级别下的「烈焰」，已穿件数不掉档
    val set = Sets.migrate(o.optString("set").ifBlank { null })
    val id = o.optString("i")
    val oldName = o.optString("n")
    // 2.0.22 及更早的存档没有 pf/sf：从旧显示名拆基础名，再按 id 确定性重掷一组前后缀
    val legacy = !o.has("pf") && !o.has("sf")
    val base: String
    val prefix: String
    val suffix: String
    if (legacy) {
        base = Affixes.legacyBaseName(oldName)
        val rolled = Affixes.rerollForId(id, slot)
        prefix = rolled.first
        suffix = rolled.second
    } else {
        base = o.optString("bn").ifBlank { Affixes.legacyBaseName(oldName) }
        prefix = o.optString("pf")
        suffix = o.optString("sf")
    }
    Gear(
        id = id,
        slot = slot,
        quality = quality,
        name = Affixes.displayName(set, prefix, base, suffix),
        atk = o.optInt("a"), hp = o.optInt("h"), def = o.optInt("d"),
        crit = o.optDouble("c"), spd = o.optDouble("p"),
        level = o.optInt("l"), set = set,
        prefix = prefix, suffix = suffix, baseName = base
    )
}.getOrNull()
