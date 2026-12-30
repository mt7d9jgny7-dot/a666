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
    fun levelBoostIsQuarterPerLevel() {
        val p = Panel(16.0 * 2, 156.0 * 2, 3.0 * 2, 5.0, 1.0, 0.0)
        assertEquals(1.25, Stats.anchor(p, 2, 0, 1.0).levelBoost, 1e-9)
        assertEquals(6.0, Stats.anchor(p, 21, 0, 1.0).levelBoost, 1e-9)
        // 不封顶
        assertEquals(25.75, Stats.anchor(p, 100, 0, 1.0).levelBoost, 1e-9)
    }

    @Test
    fun keyMultiplierDoesNotFeedTheAnchor() {
        // 所有者 ×5：面板整体 ×5，但战力锚应当仍为 1.0
        val p = Panel(atk = 80.0, hp = 780.0, def = 15.0, crit = 5.0, spd = 1.0, setBonus = 0.0)
        val a = Stats.anchor(p, level = 1, prestiges = 0, keyMult = 5.0)
        assertEquals(1.0, a.gearAnchor, 1e-9)
    }

    @Test
    fun gearAnchorMatchesThe7000HouseholdSample() {
        // 实测样本：Lv21 + 所有者 ×5，攻 160284 / 血 1222907 / 防 69355
        val p = Panel(160284.0, 1222907.0, 69355.0, 31.1, 1.17, 0.0)
        val a = Stats.anchor(p, level = 21, prestiges = 0, keyMult = 5.0)
        // 战力比 R = 383 → R^0.25 = 4.42，总锚 = 6.0 × 4.42 = 26.5
        assertEquals(4.42, a.gearAnchor, 0.02)
        assertEquals(26.5, a.total, 0.2)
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
