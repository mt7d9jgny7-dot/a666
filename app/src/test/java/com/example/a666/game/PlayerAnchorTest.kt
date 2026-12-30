package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Test

/** 玩家锚定（等级锚 × 战力锚）的取值校验，见 Stats.anchor 注释 */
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
    fun levelBoostIsPointTwoFourPerLevel() {
        val p = Panel(16.0 * 2, 156.0 * 2, 3.0 * 2, 5.0, 1.0, 0.0)
        assertEquals(1.24, Stats.anchor(p, 2, 0, 1.0).levelBoost, 1e-9)
        assertEquals(5.8, Stats.anchor(p, 21, 0, 1.0).levelBoost, 1e-9)
    }

    @Test
    fun levelBoostCapsAtTen() {
        val p = Panel(16.0 * 2, 156.0 * 2, 3.0 * 2, 5.0, 1.0, 0.0)
        // 1 + 0.24 × (Lv - 1)：Lv38 = 9.88 未到顶，Lv39 起封顶 10.0
        assertEquals(9.88, Stats.anchor(p, 38, 0, 1.0).levelBoost, 1e-9)
        assertEquals(10.0, Stats.anchor(p, 39, 0, 1.0).levelBoost, 1e-9)
        assertEquals(10.0, Stats.anchor(p, 100, 0, 1.0).levelBoost, 1e-9)
        assertEquals(10.0, Stats.anchor(p, 900, 0, 1.0).levelBoost, 1e-9)
    }

    @Test
    fun keyMultiplierDoesNotFeedTheAnchor() {
        // 所有者 ×5：面板整体 ×5，但战力锚应当仍为 1.0
        val p = Panel(atk = 80.0, hp = 780.0, def = 15.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val a = Stats.anchor(p, level = 1, prestiges = 0, keyMult = 5.0)
        assertEquals(1.0, a.gearAnchor, 1e-9)
    }

    @Test
    fun baseStatsCompoundThirtyFivePercentPerLevel() {
        // 每级在现有基础属性上加 35%，即 base(L) = base(1) × 1.35^(L-1)
        assertEquals(16.0, Stats.baseAtk(1), 1e-9)
        assertEquals(156.0, Stats.baseHp(1), 1e-9)
        assertEquals(3.0, Stats.baseDef(1), 1e-9)
        assertEquals(21.6, Stats.baseAtk(2), 1e-9)
        assertEquals(210.6, Stats.baseHp(2), 1e-9)
        assertEquals(4.05, Stats.baseDef(2), 1e-9)
        assertEquals(16.0 * Math.pow(1.35, 20.0), Stats.baseAtk(21), 1e-9)
        assertEquals(16.0 * Math.pow(1.35, 99.0), Stats.baseAtk(100), 1e3)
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
        // 同级裸装基准按每级 +35% 的基础属性曲线（Lv21 攻 6468 / 血 63067 / 防 1213）；
        // 面板去掉所有者 ×5 后战力 101779.6 vs 基准 20900.9 → 战力比 R ≈ 4.87 → R^0.25 ≈ 1.49
        assertEquals(1.49, a.gearAnchor, 0.03)
        assertEquals(5.8 * 1.49, a.total, 0.3)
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
