package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 技能：技能点（每升 2 级 +1）、解锁等级、四技能的数值与封顶、基础剑术进面板 → 战力锚。
 * 只依赖 GameCore.kt 纯 Kotlin，不碰 Android。
 */
class SkillsTest {

    private fun def(name: String) = Skills.LIST.first { it.name == name }

    @Test
    fun pointEveryTwoLevels() {
        assertEquals(0, Skills.totalPoints(1))
        assertEquals(1, Skills.totalPoints(2))
        assertEquals(1, Skills.totalPoints(3))
        assertEquals(2, Skills.totalPoints(4))
        assertEquals(2, Skills.totalPoints(5))
        assertEquals(5, Skills.totalPoints(10))
        assertEquals(7, Skills.totalPoints(15))
        assertEquals(10, Skills.totalPoints(20))
        assertEquals(15, Skills.totalPoints(30))
        assertEquals(0, Skills.totalPoints(0))
        assertEquals(0, Skills.totalPoints(-3))

        val used = mapOf(Skills.ATK to 2, Skills.FINAL to 1)
        assertEquals(3, Skills.spent(used))
        assertEquals(2, Skills.available(10, used))
        assertEquals(0, Skills.available(5, used))
        assertEquals(0, Skills.available(1, used))
    }

    @Test
    fun unlockLevelsGateUpgrades() {
        val empty = emptyMap<String, Int>()
        // 基础剑术 Lv5 解锁：4 级不能学、5 级能学（此时有 2 点）
        assertFalse(Skills.unlocked(def(Skills.ATK), 4))
        assertFalse(Skills.canUpgrade(def(Skills.ATK), 4, empty))
        assertTrue(Skills.unlocked(def(Skills.ATK), 5))
        assertTrue(Skills.canUpgrade(def(Skills.ATK), 5, empty))
        // 攻杀 Lv10、追心 Lv15、护体 Lv20
        assertFalse(Skills.canUpgrade(def(Skills.FINAL), 9, empty))
        assertTrue(Skills.canUpgrade(def(Skills.FINAL), 10, empty))
        assertFalse(Skills.canUpgrade(def(Skills.PURSUIT), 14, empty))
        assertTrue(Skills.canUpgrade(def(Skills.PURSUIT), 15, empty))
        assertFalse(Skills.canUpgrade(def(Skills.SHIELD), 19, empty))
        assertTrue(Skills.canUpgrade(def(Skills.SHIELD), 20, empty))
        // 没点数不能升
        val broke = mapOf(Skills.ATK to 1, Skills.FINAL to 1)   // Lv4 共 2 点，已用光
        assertFalse(Skills.canUpgrade(def(Skills.ATK), 5, mapOf(Skills.ATK to 2, Skills.FINAL to 1)))
        assertFalse(Skills.canUpgrade(def(Skills.ATK), 4, broke))
    }

    @Test
    fun shieldCapsAtTenAndFiftyPercent() {
        val d = def(Skills.SHIELD)
        assertFalse(Skills.maxed(d, 9))
        assertTrue(Skills.maxed(d, 10))
        assertFalse(Skills.canUpgrade(d, 100, mapOf(Skills.SHIELD to 10)))
        // 其余三个不设硬上限
        for (n in listOf(Skills.ATK, Skills.FINAL, Skills.PURSUIT)) {
            assertFalse(Skills.maxed(def(n), 999))
            assertTrue(Skills.canUpgrade(def(n), 999, mapOf(n to 100)))
        }
    }

    @Test
    fun skillNumbers() {
        assertEquals(1.0, Skills.atkMult(0), 1e-12)
        assertEquals(1.10, Skills.atkMult(1), 1e-12)
        assertEquals(1.20, Skills.atkMult(2), 1e-12)
        assertEquals(1.0, Skills.finalMult(0), 1e-12)
        assertEquals(1.10, Skills.finalMult(1), 1e-12)
        assertEquals(1.30, Skills.finalMult(3), 1e-12)
        assertEquals(0.0, Skills.pursuitRate(0), 1e-12)
        assertEquals(0.25, Skills.pursuitRate(1), 1e-12)
        assertEquals(0.50, Skills.pursuitRate(2), 1e-12)
        assertEquals(0.05, Skills.shieldRate(1), 1e-12)
        assertEquals(0.45, Skills.shieldRate(9), 1e-12)
        assertEquals(0.50, Skills.shieldRate(10), 1e-12)
        assertEquals(0.50, Skills.shieldRate(15), 1e-12)   // 封顶 50%
    }

    @Test
    fun effectTexts() {
        assertEquals("", Skills.effectText(Skills.ATK, 0))
        assertEquals("攻击 +10%", Skills.effectText(Skills.ATK, 1))
        assertEquals("攻击 +20%", Skills.effectText(Skills.ATK, 2))
        assertEquals("最终伤害 +10%", Skills.effectText(Skills.FINAL, 1))
        assertEquals("追加 25% 二次伤害", Skills.effectText(Skills.PURSUIT, 1))
        assertEquals("追加 50% 二次伤害", Skills.effectText(Skills.PURSUIT, 2))
        assertEquals("减伤 5%", Skills.effectText(Skills.SHIELD, 1))
        assertEquals("减伤 50%", Skills.effectText(Skills.SHIELD, 10))
    }

    @Test
    fun basicSwordEntersPanelAndAnchor() {
        val plain = Stats.panel(1, emptyList(), 0, 1.0, Skills.atkMult(0))
        val lv2 = Stats.panel(1, emptyList(), 0, 1.0, Skills.atkMult(2))
        assertEquals(plain.atk * 1.20, lv2.atk, 1e-9)
        assertEquals(plain.hp, lv2.hp, 1e-9)
        assertEquals(plain.def, lv2.def, 1e-9)
        // 基础剑术计入面板 → 战力锚跟着涨一点（(E/E0)^0.15）
        val a0 = Stats.anchor(plain, 1, 0, 1.0)
        val a2 = Stats.anchor(lv2, 1, 0, 1.0)
        assertEquals(1.0, a0.gearAnchor, 1e-12)
        assertTrue(a2.gearAnchor > 1.0)
        val ratio = (lv2.atk + 0.20 * lv2.hp + 1.5 * lv2.def) / (plain.atk + 0.20 * plain.hp + 1.5 * plain.def)
        assertEquals(Math.pow(ratio, 0.15), a2.gearAnchor, 1e-9)
        // 等级锚不受技能影响
        assertEquals(a0.levelBoost, a2.levelBoost, 1e-12)
    }
}
