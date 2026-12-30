package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 终极关卡（面积 > 1000㎡）判定、品级分布与独立算攻，见 Combat.BOSS_AREA / MobTable.BOSS */
class BossRoomTest {

    private fun room(key: String, area: Double) = Room(
        roomKey = key, unit = "0", floor = "0", roomNo = "00",
        area = area, kind = MobKind.UNUSED
    )

    @Test
    fun bossThresholdIsStrictlyAbove1000() {
        assertTrue(Combat.isBoss(1000.0001))
        assertTrue(Combat.isBoss(22000.0))
        assertTrue(!Combat.isBoss(1000.0))
        assertTrue(!Combat.isBoss(999.0))
        assertTrue(!Combat.isBoss(0.0))
    }

    @Test
    fun bossRollsOnlyOrangeSsAndGoldSs() {
        val seen = mutableSetOf<String>()
        for (i in 0 until 400) {
            val m = Combat.mobOf(room("boss-$i", 1200.0 + i), coef = 16.0, season = 1, salt = i)
            assertTrue("${m.tier}" in setOf("ORANGE", "GOLD"))
            assertEquals(MobVariant.ANCIENT, m.variant)
            assertTrue(m.boss)
            seen += "${m.tier}"
        }
        // 两档都要抽到（55 : 45 的权重，400 次必然覆盖）
        assertEquals(setOf("ORANGE", "GOLD"), seen)
    }

    @Test
    fun bossAttackUsesItsOwnFormula() {
        val r = room("boss-atk", 22000.0)
        val m = Combat.mobOf(r, coef = 16.0, season = 1, salt = 5, playerAnchor = 3.9)
        val area = 22000.0
        val want = (4.0 + area * 0.0025) * m.scale * 0.5 * Math.pow(3.9, 0.7)
        assertEquals(want, m.atk, 1e-6)
        // 血与奖励沿用普通关卡公式
        assertEquals((28.0 + area * 0.55) * m.scale * 3.9, m.hpMax, 1e-6)
        assertEquals((6.0 + area * 0.12) * m.scale * 0.9 * Math.pow(3.9, 0.65), m.reward, 1e-6)
    }

    @Test
    fun nonBossKeepsTheOldAttackFormula() {
        val r = room("plain-atk", 100.0)
        val m = Combat.mobOf(r, coef = 16.0, season = 1, salt = 5, playerAnchor = 3.9)
        val want = (4.2 + 100.0 * 0.035) * m.scale * 0.55 * Math.pow(3.9, 0.67)
        assertEquals(want, m.atk, 1e-6)
        assertTrue(!m.boss)
    }
}
