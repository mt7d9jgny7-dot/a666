package com.example.a666.game

import com.example.a666.license.LicenseLevel
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 供暖大冒险 —— 游戏静态数据与算法（纯文字冒险 + 放置增量）。
 *
 * 地图、怪物、掉落全部来自本机用户库（heating.db.user_info）：
 *  - 小区 = 大地图；大楼 = 小地图；房间（一户）= 一个关卡；
 *  - 户的缴费状态决定怪物类别与稀有度分布，户的供暖面积决定怪物血量与产出。
 * 这一层只放「表格 + 纯函数」，不碰数据库、不碰界面。
 */

/** 怪物基础级别（颜色档） */
enum class MobTier(val label: String, val short: String, val color: Long, val mult: Double) {
    GRAY("灰色", "普通", 0xFF9AA0A6, 1.0),
    WHITE("白色", "加强", 0xFFE8EAED, 1.5),
    BLUE("蓝色", "精英", 0xFF5B9BF8, 2.0),
    PURPLE("紫色", "稀有", 0xFFA55CF0, 3.0),
    ORANGE("橙色", "史诗", 0xFFF08A24, 5.0),
    GOLD("金色", "传奇", 0xFFE8C34A, 10.0);

    /** 是否允许出现「加强 / 首领 / 远古」变体：灰白只有普通，蓝紫有 +，橙金全套 */
    val hasPlus: Boolean get() = this != GRAY && this != WHITE
    val hasBoss: Boolean get() = this == ORANGE || this == GOLD
}

/**
 * 全局难度：所有大地图都清空后自动升一档，怪物强度与掉落量级一起放大
 * （简单 1.0 / 标准 1.5 / 一般 2.0 / 困难 3.0 / 噩梦 5.0 / 地狱 10.0）。
 */
enum class Difficulty(val label: String, val mult: Double) {
    EASY("简单", 1.0),
    STANDARD("标准", 1.5),
    NORMAL("一般", 2.0),
    HARD("困难", 3.0),
    NIGHTMARE("噩梦", 5.0),
    HELL("地狱", 10.0);

    /**
     * 装备属性随全局难度小幅抬升：简单 1.00 / 标准 1.16 / 一般 1.32 / 困难 1.48 / 噩梦 1.64 / 地狱 1.80。
     * 只做温和加成，装备的主要量级仍由所在小区的难度决定。
     */
    val gearStat: Double get() = 1.0 + 0.16 * ordinal

    /**
     * 极品（史诗 / 传奇 / 套装）权重随全局难度小幅抬升：简单 0.85 → 地狱 1.35。
     * 简单难度下明显更难出极品，地狱难度下略微回补。
     */
    val rareBoost: Double get() = 0.85 + 0.10 * ordinal

    fun next(): Difficulty? = values().getOrNull(ordinal + 1)

    companion object {
        fun of(index: Int): Difficulty = values()[index.coerceIn(0, values().lastIndex)]
        val all: List<Difficulty> get() = values().toList()
    }
}

/** 装备的主属性类型（自动熔炼按它筛选） */
enum class Attr(val label: String) {
    ATK("攻"), HP("血"), DEF("防"), CRIT("暴击"), SPD("攻速"), LEECH("吸血")
}

/** 一条装备词缀：词面固定绑定属性与权重 kw（0.6 弱 → 1.6 极品），玩家能记住哪条词值钱 */
data class Affix(val word: String, val attr: Attr, val kw: Double)

/** 变体等级：普通 1×、加强 2×、加强2 4×、首领 8×、远古 16×（逐级 2 倍） */
enum class MobVariant(val suffix: String, val mult: Double) {
    NORMAL("", 1.0),
    PLUS("+", 2.0),
    PLUS2("++", 4.0),
    BOSS("S", 8.0),
    ANCIENT("SS", 16.0)
}

/** 怪物类别：直接对应户的缴费状态；[NEWBIE] 是新手村内置关卡的专属类别 */
enum class MobKind(val label: String, val iface: String) {
    USED("用暖户", "暖流"),
    UNUSED("未用暖户", "寒魇"),
    LAST_UNUSED("上年用今年未用", "断缴怨灵"),
    BLOCKED("禁止缴费户", "封禁者"),
    NEWBIE("新手村", "试炼怪")
}

/** 一个候选（级别 + 变体 + 权重） */
data class MobRoll(val tier: MobTier, val variant: MobVariant, val w: Double)

object MobTable {
    private fun d(t: MobTier, v: MobVariant, w: Double) = MobRoll(t, v, w)

    /** 用暖户：灰30 白25 蓝20 蓝+15 紫5 紫+5 */
    val USED = listOf(
        d(MobTier.GRAY, MobVariant.NORMAL, 30.0),
        d(MobTier.WHITE, MobVariant.NORMAL, 25.0),
        d(MobTier.BLUE, MobVariant.NORMAL, 20.0),
        d(MobTier.BLUE, MobVariant.PLUS, 15.0),
        d(MobTier.PURPLE, MobVariant.NORMAL, 5.0),
        d(MobTier.PURPLE, MobVariant.PLUS, 5.0)
    )

    /** 未用暖户：紫25 紫+20 橙20 橙+15 橙++10 金5 金+4 金++1 */
    val UNUSED = listOf(
        d(MobTier.PURPLE, MobVariant.NORMAL, 25.0),
        d(MobTier.PURPLE, MobVariant.PLUS, 20.0),
        d(MobTier.ORANGE, MobVariant.NORMAL, 20.0),
        d(MobTier.ORANGE, MobVariant.PLUS, 15.0),
        d(MobTier.ORANGE, MobVariant.PLUS2, 10.0),
        d(MobTier.GOLD, MobVariant.NORMAL, 5.0),
        d(MobTier.GOLD, MobVariant.PLUS, 4.0),
        d(MobTier.GOLD, MobVariant.PLUS2, 1.0)
    )

    /** 上年用今年未用：橙++35 橙S20 金++30 金S10 橙SS4 金SS1 */
    val LAST_UNUSED = listOf(
        d(MobTier.ORANGE, MobVariant.PLUS2, 35.0),
        d(MobTier.ORANGE, MobVariant.BOSS, 20.0),
        d(MobTier.GOLD, MobVariant.PLUS2, 30.0),
        d(MobTier.GOLD, MobVariant.BOSS, 10.0),
        d(MobTier.ORANGE, MobVariant.ANCIENT, 4.0),
        d(MobTier.GOLD, MobVariant.ANCIENT, 1.0)
    )

    /** 禁止缴费户：橙SS55 金SS45 */
    val BLOCKED = listOf(
        d(MobTier.ORANGE, MobVariant.ANCIENT, 55.0),
        d(MobTier.GOLD, MobVariant.ANCIENT, 45.0)
    )

    /** 终极关卡（面积 > 1000㎡）：只有两个级别——橙色·史诗SS 55 / 金色·传奇SS 45 */
    val BOSS = listOf(
        d(MobTier.ORANGE, MobVariant.ANCIENT, 55.0),
        d(MobTier.GOLD, MobVariant.ANCIENT, 45.0)
    )

    /**
     * 新手村：6 个级别全部随机出现（每关进关现抽），与缴费状态无关。
     * 级别占比：灰 25 / 白 20 / 蓝 17 / 紫 15 / 橙 12 / 金 11；
     * 同级变体：蓝紫 普通 60% / + 40%；橙金 普通 50% / + 25% / ++ 15% / S 7% / SS 3%
     * （即每关约 0.33% 金 SS、0.36% 橙 SS）。
     */
    val NEWBIE = listOf(
        d(MobTier.GRAY, MobVariant.NORMAL, 25.0),
        d(MobTier.WHITE, MobVariant.NORMAL, 20.0),
        d(MobTier.BLUE, MobVariant.NORMAL, 10.2),
        d(MobTier.BLUE, MobVariant.PLUS, 6.8),
        d(MobTier.PURPLE, MobVariant.NORMAL, 9.0),
        d(MobTier.PURPLE, MobVariant.PLUS, 6.0),
        d(MobTier.ORANGE, MobVariant.NORMAL, 6.0),
        d(MobTier.ORANGE, MobVariant.PLUS, 3.0),
        d(MobTier.ORANGE, MobVariant.PLUS2, 1.8),
        d(MobTier.ORANGE, MobVariant.BOSS, 0.84),
        d(MobTier.ORANGE, MobVariant.ANCIENT, 0.36),
        d(MobTier.GOLD, MobVariant.NORMAL, 5.5),
        d(MobTier.GOLD, MobVariant.PLUS, 2.75),
        d(MobTier.GOLD, MobVariant.PLUS2, 1.65),
        d(MobTier.GOLD, MobVariant.BOSS, 0.77),
        d(MobTier.GOLD, MobVariant.ANCIENT, 0.33)
    )

    fun rolls(kind: MobKind): List<MobRoll> = when (kind) {
        MobKind.USED -> USED
        MobKind.UNUSED -> UNUSED
        MobKind.LAST_UNUSED -> LAST_UNUSED
        MobKind.BLOCKED -> BLOCKED
        MobKind.NEWBIE -> NEWBIE
    }

    /** 按权重抽一条（终极关卡与普通户共用同一套抽法） */
    fun pick(list: List<MobRoll>, rnd: Random): MobRoll {
        val total = list.sumOf { it.w }
        var x = rnd.nextDouble() * total
        for (r in list) {
            x -= r.w
            if (x <= 0.0) return r
        }
        return list.last()
    }

    fun roll(kind: MobKind, rnd: Random): MobRoll = pick(rolls(kind), rnd)

    /** 终极关卡的怪：只在橙 SS / 金 SS 里抽，与户的缴费状态无关 */
    fun rollBoss(rnd: Random): MobRoll = pick(BOSS, rnd)

    /** 「橙色·史诗++」这类怪物标签 → 强度序（级别倍率 × 变体倍率），越大越强；空串 / 认不出返回 -1 */
    private val labelRanks: Map<String, Int> by lazy {
        val m = HashMap<String, Int>()
        for (t in MobTier.values()) for (v in MobVariant.values()) {
            m["${t.label}·${t.short}${v.suffix}"] = (t.mult * v.mult * 100.0).roundToInt()
        }
        m
    }

    fun rankOf(label: String): Int = labelRanks[label] ?: -1
}

/** 装备槽：全身 18 格（含戒指 4 槽、饰品 2 槽） */
enum class Slot(val label: String) {
    MAIN("主手武器"),
    OFF("副手武器"),
    GLOVES("手套"),
    WRIST("护腕"),
    VEST("背心"),
    SHIRT("衬衣"),
    COAT("外套"),
    WAIST("马甲"),
    PANTS("裤子"),
    SOCKS("袜子"),
    SHOES("鞋"),
    NECKLACE("项链"),
    RING1("戒指·左一"),
    RING2("戒指·左二"),
    RING3("戒指·右一"),
    RING4("戒指·右二"),
    TRINKET1("饰品一"),
    TRINKET2("饰品二");

    val isWeapon: Boolean get() = this == MAIN || this == OFF
    val isArmor: Boolean get() = this in setOf(VEST, SHIRT, COAT, WAIST, PANTS, SOCKS)
}

/** 装备品级：灰/白/蓝/紫/橙/金 + 绿色（套装） */
enum class Quality(val label: String, val color: Long, val mult: Double) {
    GRAY("普通", 0xFF9AA0A6, 1.0),
    WHITE("加强", 0xFFE8EAED, 1.6),
    BLUE("精英", 0xFF5B9BF8, 2.5),
    PURPLE("稀有", 0xFFA55CF0, 4.0),
    ORANGE("史诗", 0xFFF08A24, 6.5),
    GOLD("传奇", 0xFFE8C34A, 10.0),
    GREEN("套装", 0xFF57C57A, 12.0)
}

/**
 * 装备词缀系统（2.0.23 起）。
 *
 * - 命名：`前缀·基础名·后缀`，套装件是 `【史诗·烈焰】前缀·基础名·后缀`（套装件也吃前后缀）；
 * - 词面池见 [GearNamePools]：前缀 50 条只出攻/血/防，后缀 60 条只出暴击/攻速/吸血；
 * - 强度系数 aq：普通 2% / 加强 2.6% / 精英 3.4% / 稀有 4.4% / 史诗 6% / 传奇 8% / 套装 10%；
 * - 相对类（攻/血/防/暴击/攻速）：本件装备强化后的值 × (1 + aq × kw)，前后缀落在同一属性上就各算一份；
 * - 吸血是绝对百分点：aq × 10 × kw（套装件 aq=10% 配 kw=1.0 → +1.0 个百分点），只在 10 个槽位出。
 */
object Affixes {
    val PREFIXES: List<Affix> get() = GearNamePools.PREFIX
    val SUFFIXES: List<Affix> get() = GearNamePools.SUFFIX

    private val prefixMap: Map<String, Affix> by lazy { GearNamePools.PREFIX.associateBy { it.word } }
    private val suffixMap: Map<String, Affix> by lazy { GearNamePools.SUFFIX.associateBy { it.word } }

    fun prefixOf(word: String): Affix? = prefixMap[word]
    fun suffixOf(word: String): Affix? = suffixMap[word]

    /** 吸血后缀只在袜子 / 鞋 / 裤子 / 护腕 / 4 枚戒指 / 2 个饰品 —— 共 10 个槽位出 */
    fun allowsLifesteal(slot: Slot): Boolean = when (slot) {
        Slot.SOCKS, Slot.SHOES, Slot.PANTS, Slot.WRIST,
        Slot.RING1, Slot.RING2, Slot.RING3, Slot.RING4,
        Slot.TRINKET1, Slot.TRINKET2 -> true
        else -> false
    }

    /** 品级强度系数 aq：普通 2% / 加强 2.6% / 精英 3.4% / 稀有 4.4% / 史诗 6% / 传奇 8% / 套装 10% */
    fun aq(q: Quality): Double = when (q) {
        Quality.GRAY -> 0.020
        Quality.WHITE -> 0.026
        Quality.BLUE -> 0.034
        Quality.PURPLE -> 0.044
        Quality.ORANGE -> 0.060
        Quality.GOLD -> 0.080
        Quality.GREEN -> 0.100
    }

    /** 该槽位能抽到的后缀池：不能出吸血的槽位把吸血词滤掉（剩暴击 20 + 攻速 20） */
    fun suffixPool(slot: Slot): List<Affix> =
        if (allowsLifesteal(slot)) SUFFIXES else SUFFIXES.filter { it.attr != Attr.LEECH }

    fun pickPrefix(rnd: Random): Affix = PREFIXES[rnd.nextInt(PREFIXES.size)]

    fun pickSuffix(slot: Slot, rnd: Random): Affix {
        val pool = suffixPool(slot)
        return pool[rnd.nextInt(pool.size)]
    }

    /** 装备在 [attr] 这一项上吃到的词缀乘算；没词缀 / 词缀不在这项 → 1.0 */
    fun mult(prefix: String, suffix: String, q: Quality, attr: Attr): Double {
        val base = aq(q)
        var m = 1.0
        prefixOf(prefix)?.let { if (it.attr == attr) m += base * it.kw }
        suffixOf(suffix)?.let { if (it.attr == attr) m += base * it.kw }
        return m
    }

    /** 后缀带来的吸血（百分点，0.8 = +0.8%）：aq × 10 × kw；不是吸血后缀就是 0 */
    fun lifestealPct(suffix: String, q: Quality): Double {
        val s = suffixOf(suffix) ?: return 0.0
        return if (s.attr == Attr.LEECH) aq(q) * 10.0 * s.kw else 0.0
    }

    /** 这条词缀在 [q] 品级下实际加的幅度（已乘 aq，单位同 aq：比例） */
    fun value(a: Affix, q: Quality): Double = aq(q) * a.kw

    /** 单词缀文案：`零下二十度（攻 +8%）`；吸血用一位小数 `回血（吸血 +0.7%）` */
    fun describe(a: Affix, q: Quality): String {
        val v = value(a, q)
        val num = if (a.attr == Attr.LEECH) {
            val tenth = (v * 100.0).roundToInt()
            "${tenth / 10}.${tenth % 10}"
        } else (v * 100.0).roundToInt().toString()
        return "${a.word}（${a.attr.label} +$num%）"
    }

    /** 一件装备的词缀行：`零下二十度（攻 +8%） · 加班版（暴击 +6%）`；没词缀返回空串 */
    fun line(prefix: String, suffix: String, q: Quality): String {
        val parts = ArrayList<String>(2)
        prefixOf(prefix)?.let { parts += describe(it, q) }
        suffixOf(suffix)?.let { parts += describe(it, q) }
        return parts.joinToString(" · ")
    }

    /** 显示名：`前缀·基础名·后缀`；套装件再套 `【级别·主题】` */
    fun displayName(set: String?, prefix: String, base: String, suffix: String): String {
        var s = base
        if (prefix.isNotBlank()) s = if (s.isBlank()) prefix else "$prefix·$s"
        if (suffix.isNotBlank()) s = if (s.isBlank()) suffix else "$s·$suffix"
        return if (set != null) "【$set】$s" else s
    }

    /** 旧档显示名里拆基础名：`【级别·主题】基础名` 或 `前缀·基础名` */
    fun legacyBaseName(oldName: String): String {
        var n = oldName.trim()
        if (n.startsWith("【")) {
            val i = n.indexOf("】")
            if (i >= 0) n = n.substring(i + 1)
        } else if (n.contains("·")) {
            n = n.substringAfter("·")
        }
        return n
    }

    /** 旧档按 id 确定性重掷前后缀：同一个 id 永远得到同一组词（迁移只发生一次，之后按新字段读） */
    fun rerollForId(id: String, slot: Slot): Pair<String, String> {
        val rnd = Random(id.hashCode() * 31 + 0x5EED)
        return pickPrefix(rnd).word to pickSuffix(slot, rnd).word
    }
}

/** 一件装备 */
data class Gear(
    val id: String,
    val slot: Slot,
    val quality: Quality,
    val name: String,
    val atk: Int,
    val hp: Int,
    val def: Int,
    val crit: Double,
    val spd: Double,
    var level: Int = 0,
    val set: String? = null,
    /** 前缀词面（见 [GearNamePools.PREFIX]）；空串 = 没词缀（旧档未迁移 / 测试构造） */
    val prefix: String = "",
    /** 后缀词面（见 [GearNamePools.SUFFIX]）；空串 = 没词缀 */
    val suffix: String = "",
    /** 基础名（不含前后缀、不含【套装】） */
    val baseName: String = ""
) {
    /** 强化后的实际属性（每 +1 提升 3% 基础，最多 15 级 → 1.45 倍；含词缀乘算） */
    fun atkNow(): Int = (scaled(atk) * affixMult(Attr.ATK)).roundToInt()
    fun hpNow(): Int = (scaled(hp) * affixMult(Attr.HP)).roundToInt()
    fun defNow(): Int = (scaled(def) * affixMult(Attr.DEF)).roundToInt()
    fun critNow(): Double = crit * (1.0 + 0.03 * level) * affixMult(Attr.CRIT)
    fun spdNow(): Double = spd * (1.0 + 0.03 * level) * affixMult(Attr.SPD)

    /** 词缀带来的吸血（百分点，0.8 = +0.8%），只可能来自吸血后缀 */
    fun lifestealNow(): Double = Affixes.lifestealPct(suffix, quality)

    /** 这件装备在 [attr] 上吃到的词缀乘算（没词缀时恒为 1.0） */
    private fun affixMult(attr: Attr): Double =
        if (prefix.isEmpty() && suffix.isEmpty()) 1.0 else Affixes.mult(prefix, suffix, quality, attr)

    private fun scaled(base: Int): Int = (base * (1.0 + 0.03 * level)).roundToInt()

    /** 强化到下一级的费用 */
    fun upgradeCost(): Double = 60.0 * Math.pow(1.62, level.toDouble())

    /** 粗评分：用于比较两件装备（自动换装 / 背包满了熔最差的一件）——按强化后的实际属性（含词缀）算 */
    fun score(): Double = atkNow() * 3.0 + hpNow() * 1.0 + defNow() * 2.0 + critNow() * 30.0 + spdNow() * 20.0 + lifestealNow() * 30.0

    /** 这件装备主要强在哪一项（自动熔炼按属性筛选时用）：带吸血后缀直接归「吸血」，否则按实际值取最大 */
    fun primaryAttr(): Attr {
        if (Affixes.suffixOf(suffix)?.attr == Attr.LEECH) return Attr.LEECH
        val scores = doubleArrayOf(atkNow() * 3.0, hpNow() * 1.0, defNow() * 2.0, critNow() * 30.0, spdNow() * 20.0)
        var best = 0
        for (i in 1 until scores.size) if (scores[i] > scores[best]) best = i
        return Attr.values()[best]
    }
}

object GearFactory {
    /** 基础名池（2.0.23 起按槽位分开，词面与条数见 [GearNamePools]：武器 120，其余 12 池各 80） */
    fun basePool(slot: Slot): List<String> = when (slot) {
        Slot.MAIN, Slot.OFF -> GearNamePools.WEAPONS
        Slot.GLOVES -> GearNamePools.GLOVE
        Slot.WRIST -> GearNamePools.WRIST
        Slot.VEST -> GearNamePools.VEST
        Slot.SHIRT -> GearNamePools.SHIRT
        Slot.COAT -> GearNamePools.COAT
        Slot.WAIST -> GearNamePools.WAIST
        Slot.PANTS -> GearNamePools.PANTS
        Slot.SOCKS -> GearNamePools.SOCKS
        Slot.SHOES -> GearNamePools.SHOES
        Slot.NECKLACE -> GearNamePools.NECKLACE
        Slot.RING1, Slot.RING2, Slot.RING3, Slot.RING4 -> GearNamePools.RING
        Slot.TRINKET1, Slot.TRINKET2 -> GearNamePools.TRINKET
    }

    /** 槽位权重：决定这件装备偏向攻击 / 生命 / 防御 / 暴击 */
    private fun weights(slot: Slot): DoubleArray = when (slot) {
        Slot.MAIN -> doubleArrayOf(1.0, 0.10, 0.0, 0.030, 0.0)
        Slot.OFF -> doubleArrayOf(0.55, 0.10, 0.20, 0.010, 0.0)
        Slot.GLOVES -> doubleArrayOf(0.28, 0.05, 0.05, 0.010, 0.040)
        Slot.WRIST -> doubleArrayOf(0.10, 0.05, 0.50, 0.020, 0.0)
        Slot.VEST -> doubleArrayOf(0.05, 1.60, 0.45, 0.0, 0.0)
        Slot.SHIRT -> doubleArrayOf(0.05, 1.40, 0.40, 0.0, 0.0)
        Slot.COAT -> doubleArrayOf(0.05, 1.80, 0.55, 0.0, 0.0)
        Slot.WAIST -> doubleArrayOf(0.06, 1.20, 0.35, 0.005, 0.0)
        Slot.PANTS -> doubleArrayOf(0.05, 1.30, 0.45, 0.0, 0.010)
        Slot.SOCKS -> doubleArrayOf(0.0, 0.55, 0.10, 0.0, 0.015)
        Slot.SHOES -> doubleArrayOf(0.03, 0.70, 0.20, 0.0, 0.030)
        Slot.NECKLACE -> doubleArrayOf(0.30, 0.20, 0.10, 0.040, 0.0)
        Slot.RING1, Slot.RING2, Slot.RING3, Slot.RING4 -> doubleArrayOf(0.22, 0.10, 0.05, 0.020, 0.0)
        Slot.TRINKET1, Slot.TRINKET2 -> doubleArrayOf(0.20, 0.45, 0.10, 0.030, 0.010)
    }

    /**
     * 品质权重随怪物级别抬档；[rare] 是全局难度带来的极品权重系数（见 [Difficulty.rareBoost]）。
     * 史诗 / 传奇 / 套装这类极品整体压低，避免前期就把面板堆爆。
     */
    fun qualityRoll(kind: MobKind, tier: MobTier, variant: MobVariant, rnd: Random, rare: Double = 1.0): Quality {
        val w = ArrayList<Pair<Quality, Double>>()
        fun add(q: Quality, v: Double) = w.add(q to v)
        when (tier) {
            MobTier.GRAY -> { add(Quality.GRAY, 75.0); add(Quality.WHITE, 25.0) }
            MobTier.WHITE -> { add(Quality.WHITE, 64.0); add(Quality.BLUE, 28.0); add(Quality.GRAY, 8.0) }
            MobTier.BLUE -> { add(Quality.BLUE, 58.0); add(Quality.WHITE, 20.0); add(Quality.PURPLE, 22.0) }
            MobTier.PURPLE -> { add(Quality.PURPLE, 55.0); add(Quality.BLUE, 24.0); add(Quality.ORANGE, 15.0); add(Quality.GREEN, 2.5) }
            MobTier.ORANGE -> { add(Quality.ORANGE, 52.0); add(Quality.PURPLE, 24.0); add(Quality.GOLD, 14.0); add(Quality.GREEN, 4.0) }
            MobTier.GOLD -> { add(Quality.GOLD, 40.0); add(Quality.ORANGE, 32.0); add(Quality.GREEN, 18.0) }
        }
        // 极品（史诗/传奇/套装）权重按全局难度小幅调整：难的时候略容易出，简单难度更稀有
        val rareTargets = setOf(Quality.ORANGE, Quality.GOLD, Quality.GREEN)
        for (i in w.indices) {
            val (q, v) = w[i]
            if (q in rareTargets) w[i] = q to v * rare
        }
        // 变体越高越容易出套装绿（倍率同样随难度走）
        val bump = when (variant) {
            MobVariant.NORMAL -> 0.0
            MobVariant.PLUS -> 2.0
            MobVariant.PLUS2 -> 5.0
            MobVariant.BOSS -> 9.0
            MobVariant.ANCIENT -> 16.0
        } * rare
        val green = w.firstOrNull { it.first == Quality.GREEN }
        if (green != null) {
            val idx = w.indexOf(green)
            w[idx] = Quality.GREEN to (green.second + bump)
        } else if (bump > 0.0) {
            w.add(Quality.GREEN to bump)
        }
        val total = w.sumOf { it.second }
        var x = rnd.nextDouble() * total
        for (p in w) { x -= p.second; if (x <= 0.0) return p.first }
        return w.last().first
    }

    /**
     * 生成一件装备；[scale] = 怪物强度（级别×变体×小区系数×全局难度），决定属性量级。
     * 属性对 scale 做幂次压缩（0.70 次方），并把全局难度单列成温和系数 [Difficulty.gearStat]，
     * 避免「高品级×高变体」把装备属性指数级拉爆。
     */
    fun make(
        kind: MobKind,
        tier: MobTier,
        variant: MobVariant,
        scale: Double,
        rnd: Random,
        diff: Difficulty = Difficulty.EASY
    ): Gear {
        val slot = Slot.values()[rnd.nextInt(Slot.values().size)]
        val q = qualityRoll(kind, tier, variant, rnd, diff.rareBoost)
        val w = weights(slot)

        // 基础强度：怪物强度的压缩幂次，再乘品质倍率与全局难度系数
        val pow = Math.pow(scale.coerceAtLeast(1.0), 0.70)
        val str = (5.0 + 2.2 * pow) * q.mult / 2.5 * diff.gearStat
        val atk = (str * w[0]).roundToInt()
        val hp = (str * 2.5 * w[1]).roundToInt()
        val def = (str * 0.50 * w[2]).roundToInt()
        val crit = w[3] * (22.0 + 10.0 * q.ordinal)
        val spd = w[4] * (46.0 + 18.0 * q.ordinal)

        // 命名：前缀·基础名·后缀（套装件也带前后缀，前面再套【级别·主题】）
        val base = basePool(slot).random(rnd)
        val prefix = Affixes.pickPrefix(rnd).word
        val suffix = Affixes.pickSuffix(slot, rnd).word
        // 套装：级别由怪定，主题在 5 套里等概率（同级别 5 套互不混搭）
        val setName = if (q == Quality.GREEN) {
            val tierName = when (variant) {
                MobVariant.BOSS -> "传奇"
                MobVariant.ANCIENT -> "远古"
                else -> "史诗"
            }
            Sets.roll(tierName, rnd)
        } else null
        val displayName = Affixes.displayName(setName, prefix, base, suffix)
        return Gear(
            id = "g" + System.nanoTime().toString(36) + rnd.nextInt(9999),
            slot = slot,
            quality = q,
            name = displayName,
            atk = atk, hp = hp, def = def,
            crit = crit, spd = spd,
            set = setName,
            prefix = prefix,
            suffix = suffix,
            baseName = base
        )
    }
}

/** 一关（一户）的静态信息 + 怪物数值 */
data class Room(
    val roomKey: String,
    val unit: String,
    val floor: String,
    val roomNo: String,
    val area: Double,
    val kind: MobKind,
    /** 用户卡片里那套「详细地址」：楼栋-单元-房间，直接取卡片口径，界面不再自己拼 */
    val addr: String = ""
) {
    /** 终极关卡：面积超过 1000㎡ 的户，卡片上标「[终]」，怪只有橙 SS / 金 SS 两种 */
    val boss: Boolean get() = Combat.isBoss(area)
}

data class Mob(
    val kind: MobKind,
    val tier: MobTier,
    val variant: MobVariant,
    val hpMax: Double,
    val atk: Double,
    val reward: Double,
    val itemChance: Double,
    val scale: Double,
    /** 玩家锚定（等级锚 × 战力锚），只放大这只怪的血量/攻击/奖励，不影响 [scale] 与掉落装备量级 */
    val anchor: Double = 1.0,
    /** 终极关卡的怪（面积 > 1000㎡ 的户生成）：只有橙 SS / 金 SS，界面标「终极」 */
    val boss: Boolean = false
) {
    val label: String get() = "${tier.label}·${tier.short}${variant.suffix}"
    /** 强度序：级别倍率 × 变体倍率（用于记录历史最高级别） */
    val rank: Int get() = (tier.mult * variant.mult * 100.0).roundToInt()
    fun color(): Long = tier.color
}

/**
 * 自动熔炼的判定规则（纯函数，方便单测）：
 * 品级、属性都勾了＝两者要同时命中；只勾一边＝只看那一边；两边都不勾＝不熔。
 */
object SmeltRule {
    fun hit(g: Gear, qualities: Set<String>, attrs: Set<String>): Boolean {
        if (qualities.isEmpty() && attrs.isEmpty()) return false
        val hitQ = qualities.isEmpty() || g.quality.name in qualities
        val hitA = attrs.isEmpty() || g.primaryAttr().name in attrs
        return hitQ && hitA
    }
}

object Combat {

    /**
     * 户状态 → 怪物类别（缴费状态码 + 上一季季度位 + 本季台账 + 面积金额）。
     * 供暖面积和金额都是 0 的户没有真实用量，按「欠费」算，不当成已缴。
     */
    fun kindOf(
        stateCode: String,
        lastQuarterBit: Char,
        curStatus: String,
        heatArea: Double = 1.0,
        amount: Double = 1.0
    ): MobKind = when {
        stateCode == "10" -> MobKind.BLOCKED
        // 面积与金额都为 0（没有可用计量数据）→ 视为欠费
        heatArea <= 0.0 && amount <= 0.0 -> MobKind.UNUSED
        stateCode == "00" -> MobKind.USED
        stateCode == "01" -> if (lastQuarterBit == '0') MobKind.LAST_UNUSED else MobKind.UNUSED
        else -> when {
            curStatus.contains("缴") && !curStatus.contains("未") -> MobKind.USED
            lastQuarterBit == '0' -> MobKind.LAST_UNUSED
            else -> MobKind.UNUSED
        }
    }

    /** 户数系数：20 户及以下恒为 1.0，超过 20 户后每翻一倍 +0.395 */
    fun sizeCoef(households: Int): Double {
        val h = max(20, households)
        return 1.0 + log2(h.toDouble() / 20.0).coerceAtLeast(0.0) * 0.395
    }

    /** 终极关卡的面积门槛：面积 > 1000㎡ 的户单独成「终极 boss」，且在小区的关卡顺序里排最后 */
    const val BOSS_AREA = 1000.0

    /** 这一户是不是终极关卡（面积大于 1000㎡） */
    fun isBoss(area: Double): Boolean = area > BOSS_AREA

    /** 用暖率系数：100% → 1.0，用暖率每降 1 个百分点 +0.15（60% → 7.0，0% → 16.0） */
    fun warmCoef(warmRate: Double): Double = 1.0 + (1.0 - warmRate.coerceIn(0.0, 1.0)) * 100.0 * 0.15

    /** 禁止缴费户加权：每有 1 户禁缴户，小区难度再 +3.5× */
    fun blockedCoef(blocked: Int): Double = blocked.coerceAtLeast(0) * 3.5

    /**
     * 小区难度 = 户数系数 × 用暖率系数 + 禁缴户加权。
     * 例：1117 户（户数 3.3）× 用暖率 34.9%（10.8）+ 9 户禁缴（31.5）≈ 67×。
     */
    fun communityCoef(households: Int, warmRate: Double = 1.0, blocked: Int = 0): Double =
        sizeCoef(households) * warmCoef(warmRate) + blockedCoef(blocked)

    /**
     * 生成某一户的怪物：只在该户被进入（首次或失败重进）时调用。
     * @param salt 进关次数等随机盐，保证同一户每次重进都能重新随机，而不是固定一只
     * @param playerAnchor 玩家锚定（等级锚 × 战力锚）：血量 ×总锚、攻击 ×总锚^0.67、奖励 ×总锚^0.65；
     *   不进 [scale]，所以掉出来的装备量级仍只跟小区难度挂钩，不会随玩家变强滚雪球
     */
    fun mobOf(
        room: Room,
        coef: Double,
        season: Int,
        difficulty: Double = 1.0,
        salt: Int = 0,
        playerAnchor: Double = 1.0
    ): Mob {
        val seed = (room.roomKey + "#" + season + "#" + salt).hashCode()
        val rnd = Random(seed)
        // 终极关卡（面积 > 1000㎡）只抽橙 SS / 金 SS，普通户按缴费状态的分布表抽
        val boss = room.boss
        val roll = if (boss) MobTable.rollBoss(rnd) else MobTable.roll(room.kind, rnd)
        val area = if (room.area > 0.0) room.area else 70.0
        val scale = roll.tier.mult * roll.variant.mult * coef * difficulty
        val anchor = playerAnchor.coerceAtLeast(1.0)
        val hp = (28.0 + area * 0.55) * scale * anchor
        // 终极关卡的攻单独算：面积系数 0.0015、整体 ×0.2、锚 0.4 次方，避免 22000㎡ 这种脏数据把一击顶到几十万
        val atk = if (boss) (4.0 + area * 0.0015) * scale * 0.2 * Math.pow(anchor, 0.4)
        else (4.2 + area * 0.035) * scale * 0.55 * Math.pow(anchor, 0.67)
        val reward = (6.0 + area * 0.12) * scale * 0.9 * Math.pow(anchor, 0.65)
        val chance = when (roll.tier) {
            MobTier.GRAY -> 0.06
            MobTier.WHITE -> 0.09
            MobTier.BLUE -> 0.13
            MobTier.PURPLE -> 0.18
            MobTier.ORANGE -> 0.24
            MobTier.GOLD -> 0.32
        } + roll.variant.ordinal * 0.03
        return Mob(room.kind, roll.tier, roll.variant, hp, atk, reward, chance.coerceAtMost(0.75), scale, anchor, boss)
    }
}

/**
 * 新手村：内置的新手大地图，不读用户库、固定存在（用户库为空也能开局）。
 *
 * - 10 个小地图：1区 … 10区，区难度 ×1 … ×10（直接顶替小区难度系数）；
 * - 每区 1000 关：第 1 关 … 第 1000 关，每关固定 70㎡ 标准户、不设终极关卡；
 * - 每关进关时按 [MobTable.NEWBIE] 现抽，灰 ~ 金 6 个级别随机出现；
 * - 不参与「全部大地图清空 → 自动升难度」，也不会被自动换图切进去（纯新手练级区）。
 */
object NewbieVillage {
    const val NAME = "新手村"
    const val ZONES = 10
    const val ROOMS = 1000
    const val AREA = 70.0

    fun zoneName(index: Int): String = "${index}区"

    /** 区难度：1区 ×1 → 10区 ×10 */
    fun zoneCoef(zone: Int): Double = zone.coerceIn(1, ZONES).toDouble()

    /** 「3区」→ 3；认不出返回 0 */
    fun zoneOf(building: String): Int =
        building.trim().removeSuffix("区").toIntOrNull()?.takeIf { it in 1..ZONES } ?: 0

    /** 小地图列表：1区 … 10区，每区 1000 关（[BuildingInfo.zone] = 1..10） */
    fun buildings(): List<BuildingInfo> =
        (1..ZONES).map { BuildingInfo(zoneName(it), ROOMS, zone = it) }

    /** 某区的 1000 个关卡：第 1 关 … 第 1000 关，每关 70㎡ 标准户 */
    fun rooms(building: String): List<Room> {
        val zone = zoneOf(building).coerceAtLeast(1)
        return (1..ROOMS).map { n ->
            Room(
                roomKey = "$NAME|$zone|$n",
                unit = "", floor = "", roomNo = n.toString(),
                area = AREA, kind = MobKind.NEWBIE,
                addr = "第 $n 关"
            )
        }
    }

    /** 新手村的大地图条目：10 区 / 10000 关 */
    fun community(): CommunityInfo =
        CommunityInfo(name = NAME, households = ZONES * ROOMS, buildings = ZONES, newbie = true)
}

/**
 * 套装：同一级别 5 套，各有侧重，互相之间不能凑件（计数按完整套名，见 [Stats.setCounts]）。
 *
 * - 级别按掉落怪定：普通 / + / ++ → 史诗，S（首领）→ 传奇，SS（远古）→ 远古；
 * - 主题在 5 套里等概率随机：烈焰（攻）/ 磐石（血）/ 鹰眼（暴击）/ 疾风（攻速）/ 血月（吸血）；
 * - 完整套名 = `级别·主题`，如 `史诗·烈焰`、`远古·血月`，显示成 `【史诗·烈焰】前缀·基础名·后缀`。
 */
object Sets {
    val TIERS = listOf("史诗", "传奇", "远古")
    val THEMES = listOf("烈焰", "磐石", "鹰眼", "疾风", "血月")

    /** 主题主打属性（界面文案用） */
    val FOCUS = linkedMapOf("烈焰" to "攻", "磐石" to "血", "鹰眼" to "暴击", "疾风" to "攻速", "血月" to "吸血")

    fun name(tier: String, theme: String): String = "$tier·$theme"

    /** 15 套全集：按「级别 → 主题」顺序 */
    val ALL: List<String> = TIERS.flatMap { t -> THEMES.map { th -> name(t, th) } }

    /** 套名的级别前缀；不认识的套名返回 null */
    fun tierOf(setName: String?): String? =
        TIERS.firstOrNull { setName == it || (setName != null && setName.startsWith("$it·")) }

    /** 套名的主题；不认识的套名返回 null */
    fun themeOf(setName: String?): String? =
        THEMES.firstOrNull { setName != null && setName.endsWith("·$it") }

    /** 旧档三套名 → 新套名：老套装件不掉档，统一迁到「烈焰」 */
    fun migrate(old: String?): String? = when (old) {
        "史诗套装" -> name("史诗", "烈焰")
        "传奇套装" -> name("传奇", "烈焰")
        "远古套装" -> name("远古", "烈焰")
        else -> old
    }

    /** 排序键：级别序 × 10 + 主题序；不认识的套名排最后 */
    fun orderOf(setName: String): Int {
        val t = tierOf(setName)?.let { TIERS.indexOf(it) } ?: -1
        val h = themeOf(setName)?.let { THEMES.indexOf(it) } ?: -1
        return if (t < 0 || h < 0) Int.MAX_VALUE else t * 10 + h
    }

    /** 掉落：级别由怪定，主题在 5 套里等概率 */
    fun roll(tier: String, rnd: Random): String = name(tier, THEMES[rnd.nextInt(THEMES.size)])
}

/** 一套套装已生效的档位加成汇总：攻/血是乘算比例，暴击是百分点，攻速是百分点，吸血是比例 */
data class SetBonus(
    val atk: Double = 0.0,
    val hp: Double = 0.0,
    val crit: Double = 0.0,
    val spd: Double = 0.0,
    val lifesteal: Double = 0.0
) {
    operator fun plus(o: SetBonus) = SetBonus(atk + o.atk, hp + o.hp, crit + o.crit, spd + o.spd, lifesteal + o.lifesteal)
    val isZero: Boolean get() = atk == 0.0 && hp == 0.0 && crit == 0.0 && spd == 0.0 && lifesteal == 0.0
}

/** 玩家面板 */
data class Panel(
    val atk: Double,
    val hp: Double,
    val def: Double,
    val crit: Double,
    val spd: Double,
    val setBonus: Double,
    val setSpd: Double = 0.0,
    val lifesteal: Double = 0.0
)

/** 技能定义：被动技能，成长页手动学/升级，1 技能点 = 1 级；maxLevel = null 表示不设硬上限 */
data class SkillDef(val name: String, val unlockLevel: Int, val maxLevel: Int? = null)

/**
 * 技能：每升 2 级给 1 个技能点（总点数 = floor(等级 / 2)），1 点升 1 级，手动在成长页点，不自动学。
 *
 * - 基础剑术（Lv5 解锁）：面板攻 ×(1 + 10% × 等级)，计入面板与战力锚；
 * - 攻杀剑术（Lv10 解锁）：主伤害 ×(1 + 10% × 等级)；
 * - 追心刺（Lv15 解锁）：每次出手再打一击 = 主伤害 × 25% × 等级（跟随暴击、计入吸血）；
 * - 护体神盾（Lv20 解锁）：承伤 ×(1 − 5% × 等级)，10 级 50% 封顶。
 * 前三个不设等级上限（只受技能点约束）；交季 / 清档时技能清零重练。
 */
object Skills {
    const val POINT_EVERY = 2

    const val ATK = "基础剑术"
    const val FINAL = "攻杀剑术"
    const val PURSUIT = "追心刺"
    const val SHIELD = "护体神盾"

    const val ATK_STEP = 0.10
    const val FINAL_STEP = 0.10
    const val PURSUIT_STEP = 0.25
    const val SHIELD_STEP = 0.05
    const val SHIELD_CAP = 0.50
    const val SHIELD_MAX_LEVEL = 10

    /** 四个技能（弹窗里的展示顺序） */
    val LIST = listOf(
        SkillDef(ATK, 5),
        SkillDef(FINAL, 10),
        SkillDef(PURSUIT, 15),
        SkillDef(SHIELD, 20, SHIELD_MAX_LEVEL)
    )

    /** 总技能点：每升 2 级 +1（Lv1 = 0、Lv2 = 1、Lv3 = 1、Lv4 = 2 …） */
    fun totalPoints(level: Int): Int = level.coerceAtLeast(0) / POINT_EVERY

    /** 已用点数 = 各技能等级之和 */
    fun spent(skills: Map<String, Int>): Int = skills.values.sum()

    /** 可用点数 */
    fun available(level: Int, skills: Map<String, Int>): Int = (totalPoints(level) - spent(skills)).coerceAtLeast(0)

    fun levelOf(skills: Map<String, Int>, name: String): Int = (skills[name] ?: 0).coerceAtLeast(0)

    fun unlocked(def: SkillDef, level: Int): Boolean = level >= def.unlockLevel

    fun maxed(def: SkillDef, lv: Int): Boolean = def.maxLevel != null && lv >= def.maxLevel

    /** 能不能升一级：已解锁 + 没到上限 + 有可用技能点 */
    fun canUpgrade(def: SkillDef, level: Int, skills: Map<String, Int>): Boolean =
        unlocked(def, level) && !maxed(def, levelOf(skills, def.name)) && available(level, skills) > 0

    /** 基础剑术：面板攻倍率 = 1 + 10% × 等级 */
    fun atkMult(lv: Int): Double = 1.0 + ATK_STEP * lv.coerceAtLeast(0)

    /** 攻杀剑术：最终伤害倍率 = 1 + 10% × 等级 */
    fun finalMult(lv: Int): Double = 1.0 + FINAL_STEP * lv.coerceAtLeast(0)

    /** 追心刺：追击伤害比例 = 主伤害 × 0.25 × 等级 */
    fun pursuitRate(lv: Int): Double = PURSUIT_STEP * lv.coerceAtLeast(0)

    /** 护体神盾：减伤比例 = min(50%, 5% × 等级) */
    fun shieldRate(lv: Int): Double = (SHIELD_STEP * lv.coerceAtLeast(0)).coerceAtMost(SHIELD_CAP)

    private fun pct(step: Double, lv: Int): Int = Math.round(step * lv * 100.0).toInt()

    /** 当前等级的效果文案（等级 0 返回空串） */
    fun effectText(name: String, lv: Int): String {
        if (lv <= 0) return ""
        return when (name) {
            ATK -> "攻击 +${pct(ATK_STEP, lv)}%"
            FINAL -> "最终伤害 +${pct(FINAL_STEP, lv)}%"
            PURSUIT -> "追加 ${pct(PURSUIT_STEP, lv)}% 二次伤害"
            SHIELD -> "减伤 ${pct(SHIELD_STEP, lv)}%"
            else -> ""
        }
    }
}

object Stats {

    /** Lv1 裸装基础属性：攻 16 / 血 156 / 防 3 */
    const val BASE_ATK_1 = 16.0
    const val BASE_HP_1 = 156.0
    const val BASE_DEF_1 = 3.0

    /** 升级收益：每级 +40% 起，每 5 级衰减 20%（×0.8），最低 1% */
    const val LEVEL_GAIN_START = 0.40
    const val LEVEL_GAIN_DECAY = 0.80
    const val LEVEL_GAIN_FLOOR = 0.01

    /** 怪物等级锚：每级 ×1.35 起，每 5 级衰减 21%（×0.79），最低 ×1.008，不设上限 */
    const val ANCHOR_STEP_START = 0.35
    const val ANCHOR_STEP_DECAY = 0.79
    const val ANCHOR_STEP_FLOOR = 0.008

    /** 升到 [level] 这一级时，基础属性在原有值上加的比例（每 5 级一档，最低 1%） */
    fun levelGainRate(level: Int): Double {
        val band = ((level - 1).coerceAtLeast(0)) / 5
        return max(LEVEL_GAIN_FLOOR, LEVEL_GAIN_START * Math.pow(LEVEL_GAIN_DECAY, band.toDouble()))
    }

    /** 等级锚从 [level]-1 升到 [level] 时乘的因子（每 5 级一档，最低 ×1.008） */
    fun levelAnchorFactor(level: Int): Double {
        val band = ((level - 1).coerceAtLeast(0)) / 5
        return 1.0 + max(ANCHOR_STEP_FLOOR, ANCHOR_STEP_START * Math.pow(ANCHOR_STEP_DECAY, band.toDouble()))
    }

    /** 基础属性随等级的累积倍率：Lv1 = 1.0，之后逐级 ×(1 + [levelGainRate])，逐级复利 */
    fun levelMult(level: Int): Double = cumProd(level) { 1.0 + levelGainRate(it) }

    /** 等级锚（怪物随玩家等级的涨幅）：Lv1 = 1.0，之后逐级 ×[levelAnchorFactor]，不封顶 */
    fun levelAnchor(level: Int): Double = cumProd(level) { levelAnchorFactor(it) }

    private inline fun cumProd(level: Int, factor: (Int) -> Double): Double {
        var m = 1.0
        for (lv in 2..level.coerceAtLeast(1)) m *= factor(lv)
        return m
    }

    /**
     * 等级带来的基础属性（未乘任何加成、未含装备）。
     *
     * 规则：每升一级，在「现有基础属性」上加 [levelGainRate]（40% 起、每 5 级 ×0.8、最低 1%），
     * 即 base(L) = base(1) × ∏(i=2..L) (1 + levelGainRate(i))。
     * 这是玩家真正的练级收益：装备、Key 倍率、换季威望都叠加在这之上，不参与这里的复利。
     */
    fun baseAtk(level: Int): Double = BASE_ATK_1 * levelMult(level)

    fun baseHp(level: Int): Double = BASE_HP_1 * levelMult(level)

    fun baseDef(level: Int): Double = BASE_DEF_1 * levelMult(level)

    /** 套装档位：2/3/4/5/6 件各解锁一条，达到就永久生效，后面的档位累加全拿 */
    val SET_THRESHOLDS = listOf(2, 3, 4, 5, 6)

    /**
     * 每档的基数增量：史诗是基数（+0），传奇每档 +5，远古每档 +10。
     * 增量同时加到五档数值上：攻/血是百分点、暴击是点、攻速是百分点、吸血是百分点。
     */
    fun setTierBump(setName: String?): Double = when (Sets.tierOf(setName)) {
        "传奇" -> 5.0
        "远古" -> 10.0
        else -> 0.0
    }

    /** 单档的原始点数（史诗基数，不含传奇/远古加点）：攻/血/攻速/吸血是百分点，暴击是点 */
    private data class TierRaw(
        val atk: Double = 0.0,
        val hp: Double = 0.0,
        val crit: Double = 0.0,
        val spd: Double = 0.0,
        val leech: Double = 0.0
    ) {
        val isZero: Boolean get() = atk == 0.0 && hp == 0.0 && crit == 0.0 && spd == 0.0 && leech == 0.0
    }

    /**
     * 五套的侧重：主打属性占 2 件档、按原基数翻倍；3~6 件档按「攻→血→暴击→攻速→吸血」顺序补其余四条、
     * 各按原基数的一半。原基数 = 攻 10% / 血 12% / 暴击 6 / 攻速 5% / 吸血 5%。
     */
    private fun epicTier(theme: String, need: Int): TierRaw = when (theme) {
        "烈焰" -> when (need) {   // 攻：20% / 血 6% / 暴击 3 / 攻速 2.5% / 吸血 2.5%
            2 -> TierRaw(atk = 20.0)
            3 -> TierRaw(hp = 6.0)
            4 -> TierRaw(crit = 3.0)
            5 -> TierRaw(spd = 2.5)
            6 -> TierRaw(leech = 2.5)
            else -> TierRaw()
        }
        "磐石" -> when (need) {   // 血：24% / 攻 5% / 暴击 3 / 攻速 2.5% / 吸血 2.5%
            2 -> TierRaw(hp = 24.0)
            3 -> TierRaw(atk = 5.0)
            4 -> TierRaw(crit = 3.0)
            5 -> TierRaw(spd = 2.5)
            6 -> TierRaw(leech = 2.5)
            else -> TierRaw()
        }
        "鹰眼" -> when (need) {   // 暴击：12 / 攻 5% / 血 6% / 攻速 2.5% / 吸血 2.5%
            2 -> TierRaw(crit = 12.0)
            3 -> TierRaw(atk = 5.0)
            4 -> TierRaw(hp = 6.0)
            5 -> TierRaw(spd = 2.5)
            6 -> TierRaw(leech = 2.5)
            else -> TierRaw()
        }
        "疾风" -> when (need) {   // 攻速：10% / 攻 5% / 血 6% / 暴击 3 / 吸血 2.5%
            2 -> TierRaw(spd = 10.0)
            3 -> TierRaw(atk = 5.0)
            4 -> TierRaw(hp = 6.0)
            5 -> TierRaw(crit = 3.0)
            6 -> TierRaw(leech = 2.5)
            else -> TierRaw()
        }
        "血月" -> when (need) {   // 吸血：10% / 攻 5% / 血 6% / 暴击 3 / 攻速 2.5%
            2 -> TierRaw(leech = 10.0)
            3 -> TierRaw(atk = 5.0)
            4 -> TierRaw(hp = 6.0)
            5 -> TierRaw(crit = 3.0)
            6 -> TierRaw(spd = 2.5)
            else -> TierRaw()
        }
        else -> TierRaw()
    }

    /** 单档效果：按套名的主题取侧重，数值再叠传奇 +5 / 远古 +10（只加在这一档真正给的那条属性上） */
    fun setTierBonus(setName: String?, need: Int): SetBonus {
        val theme = Sets.themeOf(setName) ?: return SetBonus()
        val r = epicTier(theme, need)
        if (r.isZero) return SetBonus()
        val bump = setTierBump(setName)
        // 加点只落在本档给的那条属性上：其余项保持 0，否则五档累加会把每档都灌一遍
        fun v(raw: Double) = if (raw == 0.0) 0.0 else raw + bump
        return SetBonus(
            atk = v(r.atk) / 100.0,
            hp = v(r.hp) / 100.0,
            crit = v(r.crit),
            spd = v(r.spd),
            lifesteal = v(r.leech) / 100.0
        )
    }

    /** 某套穿 [count] 件的已生效加成：所有「门槛 ≤ count」的档位累加 */
    fun setBonusOf(setName: String?, count: Int): SetBonus {
        var b = SetBonus()
        for (need in SET_THRESHOLDS) if (count >= need) b += setTierBonus(setName, need)
        return b
    }

    /** 已装备里每套的件数（只认带套名的件，同名同套才计数） */
    fun setCounts(equipped: Collection<Gear>): Map<String, Int> {
        val m = LinkedHashMap<String, Int>()
        for (g in equipped) {
            val s = g.set ?: continue
            m[s] = (m[s] ?: 0) + 1
        }
        return m
    }

    /**
     * 自动换装用的综合战力：把「攻」换成期望秒伤（暴击 1.7 倍的期望 × 攻速 × 吸血），
     * 血/防沿用战力指数的权重（1 : 0.20 : 1.5）。按整块面板算，套装凑齐/拆散自然计入。
     */
    fun combatPower(p: Panel): Double =
        powerOf(p.atk * (1.0 + 0.7 * p.crit / 100.0) * p.spd * (1.0 + p.lifesteal), p.hp, p.def)

    /**
     * @param keyMult 授权 Key 级别带来的属性倍率（基础 1.0 / 标准 1.2 / 专业 1.5 / 内测 2.0 / 开发者 3.0 / 所有者 5.0）
     * @param skillAtkMult 基础剑术带来的面板攻倍率（1 + 10% × 技能等级；默认 1.0 = 没学）
     */
    fun panel(level: Int, gear: List<Gear>, prestiges: Int, keyMult: Double = 1.0, skillAtkMult: Double = 1.0): Panel {
        var atk = 0.0; var hp = 0.0; var def = 0.0; var crit = 0.0; var spd = 0.0
        var gearLifesteal = 0.0
        val sets = HashMap<String, Int>()
        for (g in gear) {
            atk += g.atkNow(); hp += g.hpNow(); def += g.defNow(); crit += g.critNow(); spd += g.spdNow()
            // 吸血：后缀词缀（百分点）与套装吸血档（比例）同一条加法汇总，统一换成小数比例
            gearLifesteal += g.lifestealNow() / 100.0
            g.set?.let { sets[it] = (sets[it] ?: 0) + 1 }
        }
        // 套装档位：2 件档主打、3~6 件补其余四条，数值按套装的级别（史诗基数，传奇 +5，远古 +10）
        var setAtk = 0.0; var setHp = 0.0; var setCrit = 0.0; var setSpd = 0.0; var setLifesteal = 0.0
        for ((name, n) in sets) {
            val b = setBonusOf(name, n)
            setAtk += b.atk; setHp += b.hp; setCrit += b.crit; setSpd += b.spd; setLifesteal += b.lifesteal
        }
        val pMult = 1.0 + 0.15 * prestiges
        val baseAtk = baseAtk(level)
        val baseHp = baseHp(level)
        val baseDef = baseDef(level)
        val totalAtk = (baseAtk + atk) * pMult * (1.0 + setAtk) * keyMult * skillAtkMult
        val totalHp = (baseHp + hp) * pMult * (1.0 + setHp) * keyMult
        val totalDef = (baseDef + def) * pMult * keyMult
        val totalCrit = (5.0 + crit + setCrit).coerceAtMost(75.0)
        // 攻速：装备的「速 +x%」和套装的攻速档同一条加法汇总，仍受 3.00/s 封顶
        val totalSpd = (1.0 + (spd + setSpd) / 100.0).coerceAtMost(3.0)
        return Panel(totalAtk, totalHp, totalDef, totalCrit, totalSpd, setAtk + setHp, setSpd, setLifesteal + gearLifesteal)
    }

    fun levelCost(level: Int): Double = 80.0 * Math.pow(1.32, level.toDouble())

    /**
     * 玩家锚定：怪物强度跟着玩家变，等级锚不封顶、战力锚也不封顶。
     *
     * - 等级锚 = ∏(i=2..L) levelAnchorFactor(i)：每级 ×1.35 起、每 5 级衰减 21%（×0.79）、
     *   最低 ×1.008，不设上限（见 [levelAnchor]）。玩家基础属性每级 +40% 起、每 5 级 ×0.8、最低 1%
     *   （见 [baseAtk]），一直比等级锚快一点，所以练级始终是正收益，只是领先幅度逐级收窄。
     * - 战力锚 = (E / E0)^0.15：E 是去掉授权倍率与换季威望后的面板战力，E0 是同级裸装基准
     *   （按基础属性曲线算，所以裸装角色恒为 1.0），只用来管「装备带来的膨胀」。
     *   指数由 0.25 降到 0.15（×0.6，即装备膨胀系数降 40%）。
     * - 两者相乘即总锚，只作用于怪物血量(×总锚)/攻击(×总锚^0.67)/奖励(×总锚^0.65)。
     */
    data class Anchor(val levelBoost: Double, val gearAnchor: Double) {
        val total: Double get() = levelBoost * gearAnchor
    }

    /** 战力指数：攻 + 0.20×血 + 1.5×防 */
    private fun powerOf(atk: Double, hp: Double, def: Double): Double = atk + 0.20 * hp + 1.5 * def

    /** 同级裸装基准战力：直接取该等级的基础属性算，保证裸装角色的战力锚恒为 1.0 */
    private fun powerBase(level: Int): Double = powerOf(baseAtk(level), baseHp(level), baseDef(level))

    fun anchor(panel: Panel, level: Int, prestiges: Int, keyMult: Double = 1.0): Anchor {
        val levelBoost = levelAnchor(level)
        val divide = (1.0 + 0.15 * prestiges) * keyMult.coerceAtLeast(0.01)
        val e = powerOf(panel.atk / divide, panel.hp / divide, panel.def / divide)
        val base = powerBase(level)
        val ratio = (e / base).coerceAtLeast(1.0)
        val gearAnchor = Math.pow(ratio, 0.15)
        return Anchor(levelBoost, gearAnchor)
    }

    /** 换季所需：累计通关户数 */
    fun prestigeNeed(): Int = 1000

    fun prestigeGain(cleared: Int): Int {
        if (cleared < prestigeNeed()) return 0
        return floor(Math.pow(cleared.toDouble() / prestigeNeed().toDouble(), 0.7) * 2.0).toInt().coerceAtLeast(1)
    }
}

/**
 * 角色 Key 加成级别的生效规则。
 *
 * 只有「所有者」这一级可以自选加成档位（基础/标准/专业/内测/开发者/所有者），其它级别固定跟随授权 Key；
 * 自选只改攻/血/防的倍率，暴击、攻速与玩家锚都不吃它。存档里存的是 LicenseLevel.code，空串表示跟随授权级别。
 */
object KeyLevelRule {

    /** 这一级能不能自选加成档位 */
    fun canPick(license: LicenseLevel): Boolean = license == LicenseLevel.OWNER

    /** 当前生效的加成级别：所有者自选优先（认不出就回落所有者），其它级别一律等于授权级别 */
    fun active(license: LicenseLevel, overrideCode: String): LicenseLevel {
        if (!canPick(license)) return license
        return LicenseLevel.of(overrideCode) ?: LicenseLevel.OWNER
    }
}
