package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 玩家锚定（等级锚 × 战力锚）与升级收益曲线的取值校验，见 Stats.anchor 注释 */
class PlayerAnchorTest {

    @Test
    fun levelOneBarePanelIsExactlyOne() {
        // Lv1 裸装：攻 16 / 血 156 / 防 3
        val p = Panel(atk = 16.0, hp = 156.0, def = 3.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val a = Stats.anchor(p, level = 1, prestiges = 0, keyMult = 1.0)
        assertEquals(1.0, a.levelBoost, 1e-9)
        assertEquals(1.0, a.gearAnchor, 1e-9)
        assertEquals(1.0, a.total, 1e-9)
    }

    @Test
    fun levelAnchorGrowsOnePointThreeFiveThenDecaysByBand() {
        // 每级 ×1.35 起，每 5 级档位因子 ×0.79（衰减 21%）：Lv2=×1.35，Lv5=1.35^4，Lv6 起 ×1.2765
        assertEquals(1.0, Stats.levelAnchor(1), 1e-12)
        assertEquals(1.35, Stats.levelAnchor(2), 1e-12)
        assertEquals(Math.pow(1.35, 4.0), Stats.levelAnchor(5), 1e-9)
        assertEquals(Math.pow(1.35, 4.0) * 1.2765, Stats.levelAnchor(6), 1e-9)
        assertEquals(1.2765, Stats.levelAnchorFactor(6), 1e-12)
    }

    @Test
    fun levelAnchorFloorsAtMinimumFactorAndHasNoCap() {
        // 档位因子最低 ×1.008：Lv86 起进入 0.8% 兜底档
        assertEquals(1.008, Stats.levelAnchorFactor(86), 1e-12)
        assertEquals(1.008, Stats.levelAnchorFactor(500), 1e-12)
        assertEquals(1.008, Stats.levelAnchor(86) / Stats.levelAnchor(85), 1e-9)
        // 不封顶：等级越高等级锚越大，Lv101–200 全是兜底档 → 正好 ×1.008^100
        val a86 = Stats.levelAnchor(86)
        val a100 = Stats.levelAnchor(100)
        val a200 = Stats.levelAnchor(200)
        assertTrue(a100 > a86 && a200 > a100)
        assertEquals(Math.pow(1.008, 100.0), a200 / a100, 1e-6)
        // 固定数值：Lv21 ≈ 76.144，Lv100 ≈ 1484.77
        assertEquals(76.144, Stats.levelAnchor(21), 1e-3)
        assertEquals(1484.77, Stats.levelAnchor(100), 0.05)
    }

    @Test
    fun keyMultiplierDoesNotFeedTheAnchor() {
        // 所有者 ×5：面板整体 ×5，但战力锚应当仍为 1.0
        val p = Panel(atk = 80.0, hp = 780.0, def = 15.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val a = Stats.anchor(p, level = 1, prestiges = 0, keyMult = 5.0)
        assertEquals(1.0, a.gearAnchor, 1e-9)
    }

    @Test
    fun levelGainDecaysEveryFiveLevelsWithOnePercentFloor() {
        // 每级 +40% 起，每 5 级一档 ×0.8（衰减 20%），最低 1%
        assertEquals(0.40, Stats.levelGainRate(5), 1e-12)
        assertEquals(0.32, Stats.levelGainRate(6), 1e-12)
        assertEquals(0.256, Stats.levelGainRate(11), 1e-12)
        assertEquals(0.40 * Math.pow(0.80, 16.0), Stats.levelGainRate(85), 1e-12)
        assertEquals(0.01, Stats.levelGainRate(86), 1e-12)
        assertEquals(0.01, Stats.levelGainRate(1000), 1e-12)
    }

    @Test
    fun baseStatsCompoundByBand() {
        // 按档复利：Lv2–5 每级 +40%，Lv6–10 每级 +32%……
        assertEquals(16.0, Stats.baseAtk(1), 1e-9)
        assertEquals(156.0, Stats.baseHp(1), 1e-9)
        assertEquals(3.0, Stats.baseDef(1), 1e-9)
        assertEquals(22.4, Stats.baseAtk(2), 1e-9)
        assertEquals(218.4, Stats.baseHp(2), 1e-9)
        assertEquals(4.2, Stats.baseDef(2), 1e-9)
        assertEquals(16.0 * Math.pow(1.40, 4.0), Stats.baseAtk(5), 1e-9)
        assertEquals(16.0 * Math.pow(1.40, 4.0) * 1.32, Stats.baseAtk(6), 1e-9)
        assertEquals(2274.668, Stats.baseAtk(21), 1e-3)
        assertEquals(91650.55, Stats.baseAtk(100), 0.01)
    }

    @Test
    fun barePanelKeepsGearAnchorAtOneOnEveryLevel() {
        // 裸装（无装备、无换季、Key×1）在任何等级战力锚都必须正好是 1.0
        listOf(1, 2, 5, 21, 39, 100).forEach { lv ->
            val bare = Stats.panel(lv, emptyList(), 0, 1.0)
            assertEquals(1.0, Stats.anchor(bare, lv, 0, 1.0).gearAnchor, 1e-9)
        }
    }

    @Test
    fun gearAnchorMatchesThe7000HouseholdSample() {
        // 实测样本：Lv21 + 所有者 ×5，攻 160284 / 血 1222907 / 防 69355
        val p = Panel(160284.0, 1222907.0, 69355.0, 31.1, 1.17, 0.0)
        val a = Stats.anchor(p, level = 21, prestiges = 0, keyMult = 5.0)
        // 同级裸装基准：Lv21 基础倍率 ≈ 142.17（攻 2274.7 / 血 22178 / 防 426.5）→ 裸装战力 7350.0；
        // 面板去掉所有者 ×5 后战力 101779.6 → 战力比 R ≈ 13.85 → R^0.15 ≈ 1.483（指数 0.25 时为 1.929）；等级锚 Lv21 ≈ 76.14
        assertEquals(1.483, a.gearAnchor, 0.01)
        assertEquals(76.144, a.levelBoost, 1e-3)
        assertEquals(76.144 * 1.483, a.total, 0.3)
    }

    @Test
    fun mobAppliesAnchorToHpAtkRewardButNotScale() {
        val room = Room(
            roomKey = "k", unit = "1", floor = "1", roomNo = "101",
            area = 100.0, kind = MobKind.UNUSED
        )
        val plain = Combat.mobOf(room, coef = 10.0, season = 1, salt = 7)
        val boosted = Combat.mobOf(room, coef = 10.0, season = 1, salt = 7, playerAnchor = 26.5)
        assertEquals(plain.scale, boosted.scale, 1e-9)
        assertEquals(plain.hpMax * 26.5, boosted.hpMax, 1e-6)
        assertEquals(plain.atk * Math.pow(26.5, 0.67), boosted.atk, 1e-6)
        assertEquals(plain.reward * Math.pow(26.5, 0.65), boosted.reward, 1e-6)
        assertEquals(plain.itemChance, boosted.itemChance, 1e-9)
    }
}
