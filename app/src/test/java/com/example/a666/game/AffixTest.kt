package com.example.a666.game

import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 装备词缀系统（2.0.23）：
 *  - 前缀 50（攻/血/防）、后缀 60（暴击/攻速/吸血），基础名武器 120、其余 12 池各 80；
 *  - aq 强度表：普通 2% / 加强 2.6% / 精英 3.4% / 稀有 4.4% / 史诗 6% / 传奇 8% / 套装 10%；
 *  - 相对类 = 强化后数值 × (1 + aq × kw)；吸血 = aq × 10 × kw 个百分点，只在 10 个槽位出；
 *  - 套装件也带前后缀；旧档按 id 确定性重掷；自动熔炼主属性认吸血。
 */
class AffixTest {

    private val leechSlots = setOf(
        Slot.SOCKS, Slot.SHOES, Slot.PANTS, Slot.WRIST,
        Slot.RING1, Slot.RING2, Slot.RING3, Slot.RING4,
        Slot.TRINKET1, Slot.TRINKET2
    )

    // ── 池子规模 ────────────────────────────────────────────────

    @Test
    fun poolSizesMatchSpec() {
        val nonWeaponPools = listOf(
            "GLOVE" to GearNamePools.GLOVE, "WRIST" to GearNamePools.WRIST, "VEST" to GearNamePools.VEST,
            "SHIRT" to GearNamePools.SHIRT, "COAT" to GearNamePools.COAT, "WAIST" to GearNamePools.WAIST,
            "PANTS" to GearNamePools.PANTS, "SOCKS" to GearNamePools.SOCKS, "SHOES" to GearNamePools.SHOES,
            "NECKLACE" to GearNamePools.NECKLACE, "RING" to GearNamePools.RING, "TRINKET" to GearNamePools.TRINKET
        )
        assertEquals("武器池 120", 120, GearNamePools.WEAPONS.size)
        assertEquals("武器池无重名", 120, GearNamePools.WEAPONS.toSet().size)
        for ((name, pool) in nonWeaponPools) {
            assertTrue("$name 至少 80 个（实际 ${pool.size}）", pool.size >= 80)
            assertEquals("$name 无重名", pool.size, pool.toSet().size)
        }
        // 基础名里不能混进「·」，否则 前缀·基础名·后缀 的拆分就乱了
        val allBase = GearNamePools.WEAPONS + nonWeaponPools.flatMap { it.second }
        assertTrue(allBase.none { it.contains("·") })
        // 每个槽位都落在 80（武器 120）以上的池子里
        for (s in Slot.values()) {
            val pool = GearFactory.basePool(s)
            if (s.isWeapon) assertEquals(120, pool.size) else assertTrue(pool.size >= 80)
        }
        assertEquals(50, GearNamePools.PREFIX.size)
        assertEquals(60, GearNamePools.SUFFIX.size)
        assertEquals("前缀词面不重复", 50, GearNamePools.PREFIX.map { it.word }.toSet().size)
        assertEquals("后缀词面不重复", 60, GearNamePools.SUFFIX.map { it.word }.toSet().size)
        // 前缀只出攻/血/防，后缀只出暴击/攻速/吸血
        assertTrue(GearNamePools.PREFIX.all { it.attr in setOf(Attr.ATK, Attr.HP, Attr.DEF) })
        assertTrue(GearNamePools.SUFFIX.all { it.attr in setOf(Attr.CRIT, Attr.SPD, Attr.LEECH) })
        assertEquals(18, GearNamePools.PREFIX.count { it.attr == Attr.ATK })
        assertEquals(16, GearNamePools.PREFIX.count { it.attr == Attr.HP })
        assertEquals(16, GearNamePools.PREFIX.count { it.attr == Attr.DEF })
        assertEquals(20, GearNamePools.SUFFIX.count { it.attr == Attr.CRIT })
        assertEquals(20, GearNamePools.SUFFIX.count { it.attr == Attr.SPD })
        assertEquals(20, GearNamePools.SUFFIX.count { it.attr == Attr.LEECH })
        // 权重区间 0.6–1.6
        assertTrue((GearNamePools.PREFIX + GearNamePools.SUFFIX).all { it.kw in 0.6..1.6 })
    }

    // ── aq 强度表 ────────────────────────────────────────────────

    @Test
    fun aqTableMatchesConfirmedValues() {
        assertEquals(0.020, Affixes.aq(Quality.GRAY), 1e-12)
        assertEquals(0.026, Affixes.aq(Quality.WHITE), 1e-12)
        assertEquals(0.034, Affixes.aq(Quality.BLUE), 1e-12)
        assertEquals(0.044, Affixes.aq(Quality.PURPLE), 1e-12)
        assertEquals(0.060, Affixes.aq(Quality.ORANGE), 1e-12)
        assertEquals(0.080, Affixes.aq(Quality.GOLD), 1e-12)
        assertEquals(0.100, Affixes.aq(Quality.GREEN), 1e-12)
    }

    // ── 吸血槽位限制 ─────────────────────────────────────────────

    @Test
    fun lifestealSuffixOnlyOnTenSlots() {
        val allowed = Slot.values().filter { Affixes.allowsLifesteal(it) }.toSet()
        assertEquals(leechSlots, allowed)
        assertEquals(10, allowed.size)
        for (s in Slot.values()) {
            val pool = Affixes.suffixPool(s)
            if (Affixes.allowsLifesteal(s)) {
                assertEquals(60, pool.size)
                assertTrue(pool.any { it.attr == Attr.LEECH })
            } else {
                assertEquals("$s 的后缀池只剩暴击+攻速 40 条", 40, pool.size)
                assertTrue(pool.none { it.attr == Attr.LEECH })
            }
        }
        // 随机抽 300 轮：不能出吸血的槽位永远抽不到吸血词
        val rnd = Random(7)
        repeat(300) {
            for (s in Slot.values()) {
                val sf = Affixes.pickSuffix(s, rnd)
                if (!Affixes.allowsLifesteal(s)) assertNotEquals(Attr.LEECH, sf.attr)
            }
        }
    }

    // ── 相对类：强化后的值 × (1 + aq × kw) ───────────────────────

    @Test
    fun relativeAffixMultipliesEffectiveStat() {
        // 套装件（aq 10%）：前缀「零下二十度」攻 kw 1.4 → ×1.14；后缀「杠上开花」暴击 kw 1.6 → ×1.16
        assertEquals(1.14, Affixes.mult("零下二十度", "杠上开花", Quality.GREEN, Attr.ATK), 1e-12)
        assertEquals(1.16, Affixes.mult("零下二十度", "杠上开花", Quality.GREEN, Attr.CRIT), 1e-12)
        assertEquals(1.0, Affixes.mult("零下二十度", "杠上开花", Quality.GREEN, Attr.HP), 1e-12)

        val g = Gear(
            id = "t1", slot = Slot.MAIN, quality = Quality.GREEN, name = "x",
            atk = 1000, hp = 500, def = 100, crit = 5.0, spd = 2.0,
            prefix = "零下二十度", suffix = "杠上开花"
        )
        assertEquals((1000 * 1.14).roundToInt(), g.atkNow())
        assertEquals((500 * 1.0).roundToInt(), g.hpNow())
        assertEquals((100 * 1.0).roundToInt(), g.defNow())
        assertEquals(5.0 * 1.16, g.critNow(), 1e-9)
        assertEquals(2.0 * 1.0, g.spdNow(), 1e-9)

        // 强化等级先算、再吃词缀：atk 1000 强化 5 级 = 1150，再 ×1.14
        val up = g.copy(level = 5)
        assertEquals((1150 * 1.14).roundToInt(), up.atkNow())
    }

    // ── 吸血：绝对百分点 aq × 10 × kw ────────────────────────────

    @Test
    fun lifestealAffixIsAbsolutePoints() {
        // 后缀「回血」kw 1.2：套装（10%）→ 1.2 个百分点；传奇（8%）→ 0.96 个百分点；普通（2%）→ 0.24
        assertEquals(1.2, Affixes.lifestealPct("回血", Quality.GREEN), 1e-9)
        assertEquals(0.96, Affixes.lifestealPct("回血", Quality.GOLD), 1e-9)
        assertEquals(0.24, Affixes.lifestealPct("回血", Quality.GRAY), 1e-9)
        // 不是吸血后缀 → 0
        assertEquals(0.0, Affixes.lifestealPct("杠上开花", Quality.GREEN), 1e-12)
        assertEquals(0.0, Affixes.lifestealPct("", Quality.GREEN), 1e-12)

        val gear = Gear(
            id = "t2", slot = Slot.SOCKS, quality = Quality.GREEN, name = "x",
            atk = 10, hp = 100, def = 0, crit = 0.0, spd = 0.0,
            prefix = "加厚", suffix = "回血"
        )
        assertEquals(1.2, gear.lifestealNow(), 1e-9)
        // 面板：吸血换算成小数比例（1.2pp → 0.012）
        val p = Stats.panel(1, listOf(gear), 0)
        assertEquals(0.012, p.lifesteal, 1e-9)
    }

    // ── 没词缀的装备行为与旧版一致（旧单测靠这条不变） ───────────

    @Test
    fun gearWithoutAffixBehavesLikeBefore() {
        val g = Gear(
            id = "t3", slot = Slot.MAIN, quality = Quality.WHITE, name = "测试",
            atk = 100, hp = 40, def = 20, crit = 2.0, spd = 1.5, level = 3
        )
        assertEquals((100 * 1.09).roundToInt(), g.atkNow())
        assertEquals((40 * 1.09).roundToInt(), g.hpNow())
        assertEquals((20 * 1.09).roundToInt(), g.defNow())
        assertEquals(2.0 * 1.09, g.critNow(), 1e-9)
        assertEquals(1.5 * 1.09, g.spdNow(), 1e-9)
        assertEquals(0.0, g.lifestealNow(), 1e-12)
        assertEquals(1.0, Affixes.mult("", "", Quality.GREEN, Attr.ATK), 1e-12)
        // 旧评分公式：攻×3 + 血 + 防×2 + 暴击×30 + 攻速×20
        val expect = g.atkNow() * 3.0 + g.hpNow() * 1.0 + g.defNow() * 2.0 + g.critNow() * 30.0 + g.spdNow() * 20.0
        assertEquals(expect, g.score(), 1e-9)
    }

    @Test
    fun scoreAndPrimaryAttrFollowAffix() {
        val plain = Gear("a", Slot.MAIN, Quality.ORANGE, "x", atk = 200, hp = 100, def = 10, crit = 3.0, spd = 2.0)
        assertEquals(850.0, plain.score(), 1e-9) // 600 + 100 + 20 + 90 + 40
        val affixed = plain.copy(prefix = "天下无双", suffix = "杠上开花")
        assertTrue(affixed.score() > plain.score())

        // 吸血后缀 → 主属性直接算吸血，哪怕攻很高
        val leechGear = Gear(
            "b", Slot.RING1, Quality.GREEN, "x", atk = 5000, hp = 5000, def = 100, crit = 20.0, spd = 5.0,
            prefix = "天下无双", suffix = "回血"
        )
        assertEquals(Attr.LEECH, leechGear.primaryAttr())
        assertTrue(SmeltRule.hit(leechGear, setOf("GREEN"), setOf("LEECH")))
        assertFalse(SmeltRule.hit(leechGear, setOf("GREEN"), setOf("ATK")))
        // 不带吸血后缀的照旧按最大项
        assertEquals(Attr.ATK, plain.primaryAttr())
    }

    // ── 强化 / 生成：套装件也带前后缀 ────────────────────────────

    @Test
    fun makeAssignsAffixNamesForAllQualitiesIncludingSetPieces() {
        val rnd = Random(20261231)
        val tiers = MobTier.values()
        val variants = MobVariant.values()
        var green = 0
        var leech = 0
        repeat(600) { i ->
            val tier = tiers[i % tiers.size]
            val variant = if (tier.mult < 2.0) MobVariant.NORMAL else variants[i % variants.size]
            val g = GearFactory.make(MobKind.USED, tier, variant, 10.0 + (i % 40), rnd, Difficulty.EASY)
            val pf = Affixes.prefixOf(g.prefix)
            val sf = Affixes.suffixOf(g.suffix)
            assertTrue("前缀必须在池子里：${g.prefix}", pf != null)
            assertTrue("后缀必须在池子里：${g.suffix}", sf != null)
            assertTrue(g.baseName in GearFactory.basePool(g.slot))
            assertEquals(Affixes.displayName(g.set, g.prefix, g.baseName, g.suffix), g.name)
            // 名字 = 前缀·基础名·后缀（套装件再套【xx套装】）
            val core = g.name.removePrefix(if (g.set != null) "【${g.set}】" else "")
            assertEquals("${g.prefix}·${g.baseName}·${g.suffix}", core)
            if (g.set != null) {
                green++
                assertTrue("套装件也得有前缀", g.prefix.isNotEmpty())
                assertTrue("套装件也得有后缀", g.suffix.isNotEmpty())
            }
            if (sf!!.attr == Attr.LEECH) {
                leech++
                assertTrue("吸血后缀只在 10 个槽位出：${g.slot}", Affixes.allowsLifesteal(g.slot))
            }
            if (!Affixes.allowsLifesteal(g.slot)) assertNotEquals(Attr.LEECH, sf.attr)
        }
        assertTrue("600 次里应刷出过套装件", green > 0)
        assertTrue("600 次里应刷出过吸血后缀", leech > 0)
    }

    @Test
    fun makeIsDeterministicForSameSeedWithAffixes() {
        val a = GearFactory.make(MobKind.USED, MobTier.PURPLE, MobVariant.PLUS2, 30.0, Random(99), Difficulty.NORMAL)
        val b = GearFactory.make(MobKind.USED, MobTier.PURPLE, MobVariant.PLUS2, 30.0, Random(99), Difficulty.NORMAL)
        assertEquals(a.prefix, b.prefix)
        assertEquals(a.suffix, b.suffix)
        assertEquals(a.baseName, b.baseName)
        assertEquals(a.name, b.name)
        assertEquals(a.slot, b.slot)
    }

    // ── 旧档：拆基础名 + 按 id 确定性重掷 ─────────────────────────

    @Test
    fun legacyBaseNameParsesOldDisplayNames() {
        assertEquals("管钳", Affixes.legacyBaseName("抢修·管钳"))
        assertEquals("原装C型锁闭阀钥匙", Affixes.legacyBaseName("老班长·原装C型锁闭阀钥匙"))
        assertEquals("原装智能卡锁闭阀钥匙", Affixes.legacyBaseName("【史诗套装】原装智能卡锁闭阀钥匙"))
        assertEquals("恒源祥羊毛袜", Affixes.legacyBaseName("【远古套装】恒源祥羊毛袜"))
        assertEquals("无前缀名", Affixes.legacyBaseName("无前缀名"))
        assertEquals("", Affixes.legacyBaseName(""))
    }

    @Test
    fun rerollForIdIsStableAndSlotAware() {
        val a = Affixes.rerollForId("g-legacy-0001", Slot.MAIN)
        val b = Affixes.rerollForId("g-legacy-0001", Slot.MAIN)
        assertEquals(a, b)
        assertTrue(Affixes.prefixOf(a.first) != null)
        assertTrue(Affixes.suffixOf(a.second) != null)
        assertNotEquals(Attr.LEECH, Affixes.suffixOf(a.second)!!.attr) // 主手武器不出吸血

        var leech = false
        for (i in 0 until 300) {
            val r = Affixes.rerollForId("id-$i", Slot.SOCKS)
            val sf = Affixes.suffixOf(r.second)!!
            if (Affixes.allowsLifesteal(Slot.SOCKS)) {
                if (sf.attr == Attr.LEECH) leech = true
            } else {
                assertNotEquals(Attr.LEECH, sf.attr)
            }
        }
        assertTrue("袜子槽位应能重掷到吸血后缀", leech)

        // 旧档重算后的显示名：基础名保留、前后缀按 id 来
        val (pf, sf) = Affixes.rerollForId("g-legacy-0002", Slot.SOCKS)
        val base = Affixes.legacyBaseName("老班长·恒源祥羊毛袜")
        assertEquals("恒源祥羊毛袜", base)
        assertEquals("【史诗·烈焰】$pf·恒源祥羊毛袜·$sf", Affixes.displayName("史诗·烈焰", pf, base, sf))
        assertEquals("$pf·恒源祥羊毛袜·$sf", Affixes.displayName(null, pf, base, sf))
        // 没词缀时名字与旧格式一致
        assertEquals("【史诗·烈焰】管钳", Affixes.displayName("史诗·烈焰", "", "管钳", ""))
        assertEquals("加固·管钳", Affixes.displayName(null, "加固", "管钳", ""))
    }

    // ── 面板：词缀吸血与套装吸血同一条加法汇总 ───────────────────

    @Test
    fun panelAddsGearLifestealOnTopOfSetLifesteal() {
        val pieces = Slot.values().take(10).mapIndexed { i, s ->
            Gear(
                id = "p$i", slot = s, quality = Quality.GREEN, name = "x",
                atk = 10, hp = 10, def = 0, crit = 0.0, spd = 0.0,
                set = "史诗·烈焰", prefix = "加固", suffix = "回血", baseName = "管钳"
            )
        }
        val p = Stats.panel(1, pieces, 0)
        // 史诗·烈焰 6 件档吸血 2.5% + 10 件各 1.2pp（= 0.012）
        assertEquals(0.025 + 10 * 0.012, p.lifesteal, 1e-9)

        // 同面板下，带吸血词缀的战力更高（自动换装会算进去）
        val noLeech = pieces.map { it.copy(suffix = "准星") }
        assertTrue(Stats.combatPower(p) > Stats.combatPower(Stats.panel(1, noLeech, 0)))
    }

    // ── 文案 ─────────────────────────────────────────────────────

    @Test
    fun describeTextShowsRoundedPercent() {
        assertEquals("零下二十度（攻 +14%）", Affixes.describe(Affixes.prefixOf("零下二十度")!!, Quality.GREEN))
        assertEquals("零下二十度（攻 +8%）", Affixes.describe(Affixes.prefixOf("零下二十度")!!, Quality.ORANGE))
        assertEquals("回血（吸血 +1.2%）", Affixes.describe(Affixes.suffixOf("回血")!!, Quality.GREEN))
        assertEquals("回血（吸血 +1.0%）", Affixes.describe(Affixes.suffixOf("回血")!!, Quality.GOLD))
        assertEquals("碰运气（暴击 +1%）", Affixes.describe(Affixes.suffixOf("碰运气")!!, Quality.GRAY))
        assertEquals("麻溜（攻速 +1%）", Affixes.describe(Affixes.suffixOf("麻溜")!!, Quality.GRAY))
        assertEquals(
            "零下二十度（攻 +14%） · 回血（吸血 +1.2%）",
            Affixes.line("零下二十度", "回血", Quality.GREEN)
        )
        assertEquals("", Affixes.line("", "", Quality.GREEN))
    }
}
