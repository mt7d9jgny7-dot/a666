package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 套装规则：同级别 5 套（烈焰·攻 / 磐石·血 / 鹰眼·暴击 / 疾风·攻速 / 血月·吸血），互相不能混搭；
 * 档位 2/3/4/5/6 件，主打属性在 2 件档翻倍、3~6 件档按「攻→血→暴击→攻速→吸血」补其余四条各一半；
 * 史诗是基数，传奇每档 +5、远古每档 +10；攻速仍吃 3.00/s 封顶，吸血按实际伤害回血。
 */
class SetBonusTest {

    private fun gear(slot: Slot, set: String?, atk: Int = 10, spd: Double = 0.0) = Gear(
        id = "t-${slot.name}-${set ?: "none"}",
        slot = slot,
        quality = if (set != null) Quality.GREEN else Quality.GRAY,
        name = "测试",
        atk = atk,
        hp = 10,
        def = 0,
        crit = 0.0,
        spd = spd,
        set = set
    )

    private fun setPieces(set: String, n: Int, atk: Int = 10, spd: Double = 0.0): List<Gear> =
        Slot.values().take(n).map { gear(it, set, atk, spd) }

    @Test
    fun thresholdsUnlockCumulatively() {
        val set = "史诗·烈焰"
        // 1 件还差档：没有加成
        assertEquals(SetBonus(), Stats.setBonusOf(set, 0))
        assertEquals(SetBonus(), Stats.setBonusOf(set, 1))

        // 2 件：主打攻 +20%
        assertEquals(SetBonus(atk = 0.20), Stats.setBonusOf(set, 2))
        // 3 件：再加血 +6%
        assertEquals(SetBonus(atk = 0.20, hp = 0.06), Stats.setBonusOf(set, 3))
        // 4 件：再加暴击 +3
        assertEquals(SetBonus(atk = 0.20, hp = 0.06, crit = 3.0), Stats.setBonusOf(set, 4))
        // 5 件：再加攻速 +2.5%
        assertEquals(SetBonus(atk = 0.20, hp = 0.06, crit = 3.0, spd = 2.5), Stats.setBonusOf(set, 5))
        // 6 件：五档全拿（吸血 +2.5%）
        val full = SetBonus(atk = 0.20, hp = 0.06, crit = 3.0, spd = 2.5, lifesteal = 0.025)
        assertEquals(full, Stats.setBonusOf(set, 6))
        // 7 件起不再有新档
        assertEquals(full, Stats.setBonusOf(set, 7))
        assertEquals(full, Stats.setBonusOf(set, 18))
        // 档位表只剩 5 档
        assertEquals(listOf(2, 3, 4, 5, 6), Stats.SET_THRESHOLDS)
    }

    @Test
    fun eachThemePutsItsFocusOnTheTwoPieceTier() {
        // 2 件档 = 各自的侧重翻倍：烈焰攻 20% / 磐石血 24% / 鹰眼暴击 12 / 疾风攻速 10% / 血月吸血 10%
        assertEquals(SetBonus(atk = 0.20), Stats.setBonusOf("史诗·烈焰", 2))
        assertEquals(SetBonus(hp = 0.24), Stats.setBonusOf("史诗·磐石", 2))
        assertEquals(SetBonus(crit = 12.0), Stats.setBonusOf("史诗·鹰眼", 2))
        assertEquals(SetBonus(spd = 10.0), Stats.setBonusOf("史诗·疾风", 2))
        assertEquals(SetBonus(lifesteal = 0.10), Stats.setBonusOf("史诗·血月", 2))
    }

    @Test
    fun tierBumpsEscalateByFive() {
        // 传奇每档 +5：烈焰 6 件 = 攻 25% / 血 11% / 暴击 8 / 攻速 7.5% / 吸血 7.5%
        assertEquals(
            SetBonus(atk = 0.25, hp = 0.11, crit = 8.0, spd = 7.5, lifesteal = 0.075),
            Stats.setBonusOf("传奇·烈焰", 6)
        )
        // 远古每档 +10：血月 6 件 = 吸血 20% / 攻 15% / 血 16% / 暴击 13 / 攻速 12.5%
        assertEquals(
            SetBonus(atk = 0.15, hp = 0.16, crit = 13.0, spd = 12.5, lifesteal = 0.20),
            Stats.setBonusOf("远古·血月", 6)
        )
        // 单档同样吃档位差：传奇·烈焰 2 件 = 攻 25%
        assertEquals(SetBonus(atk = 0.25), Stats.setBonusOf("传奇·烈焰", 2))
        // 非套装件 / 不认识的套名都不产生档位
        assertEquals(SetBonus(), Stats.setBonusOf(null, 18))
        assertEquals(SetBonus(), Stats.setBonusOf("野套装", 18))
    }

    @Test
    fun differentSetsDoNotMix() {
        // 同级别不同主题凑不到一起：烈焰 1 件 + 磐石 1 件 = 各 1 件，都没有档位
        val mixed = listOf(gear(Slot.MAIN, "史诗·烈焰"), gear(Slot.OFF, "史诗·磐石"))
        val mc = Stats.setCounts(mixed)
        assertEquals(1, mc["史诗·烈焰"])
        assertEquals(1, mc["史诗·磐石"])
        assertEquals(SetBonus(), Stats.setBonusOf("史诗·烈焰", mc["史诗·烈焰"]!!))

        // 不同级别的同名主题也各算各的
        val counts = Stats.setCounts(
            listOf(gear(Slot.MAIN, "史诗·烈焰"), gear(Slot.OFF, "传奇·烈焰"), gear(Slot.GLOVES, "史诗·烈焰"))
        )
        assertEquals(2, counts["史诗·烈焰"])
        assertEquals(1, counts["传奇·烈焰"])
        assertEquals(2, counts.size)
        assertTrue(Stats.setCounts(Slot.values().take(3).map { gear(it, null) }).isEmpty())
    }

    @Test
    fun legacySetNamesMigrateToFlame() {
        assertEquals("史诗·烈焰", Sets.migrate("史诗套装"))
        assertEquals("传奇·烈焰", Sets.migrate("传奇套装"))
        assertEquals("远古·烈焰", Sets.migrate("远古套装"))
        // 新套名原样保留，null 也不报错
        assertEquals("史诗·血月", Sets.migrate("史诗·血月"))
        assertNull(Sets.migrate(null))
        // 迁移后照样吃新阈值：老 6 件套从原来两档直接满档
        assertEquals(
            SetBonus(atk = 0.20, hp = 0.06, crit = 3.0, spd = 2.5, lifesteal = 0.025),
            Stats.setBonusOf(Sets.migrate("史诗套装"), 6)
        )
        assertEquals(15, Sets.ALL.size)
    }

    @Test
    fun panelAppliesSetSpdAndLifesteal() {
        // 疾风 2 件：攻速 1.0 → 1.10，还没吸血
        val gale2 = Stats.panel(1, setPieces("史诗·疾风", 2), 0)
        assertEquals(1.10, gale2.spd, 1e-9)
        assertEquals(0.0, gale2.lifesteal, 1e-9)

        // 血月 2 件：吸血 10%，攻速不变
        val moon2 = Stats.panel(1, setPieces("史诗·血月", 2), 0)
        assertEquals(1.0, moon2.spd, 1e-9)
        assertEquals(0.10, moon2.lifesteal, 1e-9)

        // 烈焰 6 件：攻速 +2.5%、吸血 +2.5%
        val flame6 = Stats.panel(1, setPieces("史诗·烈焰", 6), 0)
        assertEquals(1.025, flame6.spd, 1e-9)
        assertEquals(0.025, flame6.lifesteal, 1e-9)

        // 级别差：传奇·疾风 2 件 = 攻速 +15%，远古·血月 2 件 = 吸血 20%
        assertEquals(1.15, Stats.panel(1, setPieces("传奇·疾风", 2), 0).spd, 1e-9)
        assertEquals(0.20, Stats.panel(1, setPieces("远古·血月", 2), 0).lifesteal, 1e-9)
    }

    @Test
    fun setSpdStillCappedAtThree() {
        // 装备攻速 250% + 远古·疾风 2 件 20% = 3.70，封顶 3.00/s 不变
        val list = setPieces("远古·疾风", 2) + gear(Slot.SOCKS, null, spd = 250.0)
        val p = Stats.panel(1, list, 0)
        assertEquals(3.0, p.spd, 1e-9)
    }

    @Test
    fun combatPowerRejectsSwapThatBreaksTwoPieceSet() {
        // 身上 2 件史诗·烈焰（各攻 100）：有攻 +20% 的 2 件档
        val equipped = listOf(gear(Slot.MAIN, "史诗·烈焰", atk = 100), gear(Slot.OFF, "史诗·烈焰", atk = 100))
        val now = Stats.panel(1, equipped, 0)
        // 候选：单件攻 110（单件评分 330 > 300，旧规则会换），但会把 2 件套拆掉
        val candidate = gear(Slot.OFF, null, atk = 110)
        val after = Stats.panel(1, listOf(equipped[0], candidate), 0)
        assertTrue(candidate.score() > equipped[1].score())
        assertTrue(Stats.combatPower(after) < Stats.combatPower(now))

        // 候选足够强（攻 150 → 拆套后仍更强）时照常换
        val strong = gear(Slot.OFF, null, atk = 150)
        val afterStrong = Stats.panel(1, listOf(equipped[0], strong), 0)
        assertTrue(Stats.combatPower(afterStrong) > Stats.combatPower(now))
    }

    @Test
    fun combatPowerValuesSpdCritAndLifesteal() {
        val base = Panel(atk = 100.0, hp = 1000.0, def = 10.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val faster = base.copy(spd = 1.5)
        val critter = base.copy(crit = 30.0)
        val leech = base.copy(lifesteal = 0.05)
        assertTrue(Stats.combatPower(faster) > Stats.combatPower(base))
        assertTrue(Stats.combatPower(critter) > Stats.combatPower(base))
        assertTrue(Stats.combatPower(leech) > Stats.combatPower(base))
        // 同面板与旧战力指数（1 : 0.20 : 1.5）对齐：无暴击/攻速/吸血加成时相等
        val plain = base.copy(crit = 0.0)
        assertEquals(100.0 + 0.20 * 1000.0 + 1.5 * 10.0, Stats.combatPower(plain), 1e-9)
    }

    @Test
    fun factoryDropsFiveThemesPerTier() {
        val rnd = Random(20261231)
        val ancient = HashSet<String>()
        val epic = HashSet<String>()
        repeat(2000) {
            val a = GearFactory.make(MobKind.USED, MobTier.GOLD, MobVariant.ANCIENT, 30.0, rnd, Difficulty.EASY)
            a.set?.let {
                ancient += it
                assertTrue("远古怪只出「远古·xx」：$it", it.startsWith("远古·"))
                assertTrue(it in Sets.ALL)
            }
            val e = GearFactory.make(MobKind.USED, MobTier.PURPLE, MobVariant.NORMAL, 30.0, rnd, Difficulty.EASY)
            e.set?.let {
                epic += it
                assertTrue("普通怪只出「史诗·xx」：$it", it.startsWith("史诗·"))
            }
        }
        assertEquals("远古 5 套都应刷到", Sets.THEMES.map { "远古·$it" }.toSet(), ancient)
        assertEquals("史诗 5 套都应刷到", Sets.THEMES.map { "史诗·$it" }.toSet(), epic)
    }
}
