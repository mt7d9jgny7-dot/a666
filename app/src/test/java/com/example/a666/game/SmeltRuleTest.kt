package com.example.a666.game

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动熔炼筛选规则回归测试（2.0.5 修的就是「只勾品级、属性不勾时一件都不熔」）。
 */
class SmeltRuleTest {

    private fun gear(q: Quality, atk: Int = 0, hp: Int = 0, def: Int = 0, crit: Double = 0.0, spd: Double = 0.0) =
        Gear(id = "t", slot = Slot.GLOVES, quality = q, name = "测试", atk = atk, hp = hp, def = def, crit = crit, spd = spd)

    private val epicAtk = gear(Quality.ORANGE, atk = 100)
    private val grayAtk = gear(Quality.GRAY, atk = 100)
    private val goldHp = gear(Quality.GOLD, hp = 100)

    @Test fun onlyQualities_hitsMatchingQuality() {
        // 只勾品级、属性一个不勾：品级命中就熔，主属性不参与判定
        assertTrue(SmeltRule.hit(epicAtk, setOf("ORANGE"), emptySet()))
        assertFalse(SmeltRule.hit(grayAtk, setOf("ORANGE"), emptySet()))
        assertFalse(SmeltRule.hit(goldHp, setOf("ORANGE"), emptySet()))
    }

    @Test fun onlyAttrs_hitsMatchingAttr() {
        // 只勾属性：主属性命中就熔，品级不参与判定
        assertTrue(SmeltRule.hit(goldHp, emptySet(), setOf("HP")))
        assertFalse(SmeltRule.hit(epicAtk, emptySet(), setOf("HP")))
    }

    @Test fun both_chosenNeedsBoth() {
        // 两边都勾：要同时命中（取交集）
        assertTrue(SmeltRule.hit(epicAtk, setOf("ORANGE"), setOf("ATK")))
        assertFalse(SmeltRule.hit(epicAtk, setOf("ORANGE"), setOf("HP")))
        assertFalse(SmeltRule.hit(grayAtk, setOf("ORANGE"), setOf("ATK")))
    }

    @Test fun nothingChosen_neverHits() {
        assertFalse(SmeltRule.hit(epicAtk, emptySet(), emptySet()))
    }

    @Test fun qualityOnly_stillCatchesHigherQualityNotSelected() {
        // 用户勾了史诗，但掉的是传奇：不该熔
        assertFalse(SmeltRule.hit(goldHp, setOf("ORANGE"), emptySet()))
        // 勾了史诗后掉史诗：必须熔
        assertTrue(SmeltRule.hit(gear(Quality.ORANGE, hp = 100), setOf("ORANGE"), emptySet()))
    }

    @Test fun primaryAttrIsStrongestField() {
        // 主属性按最强一项判定：血远大于攻时判 HP
        val hpHeavy = gear(Quality.BLUE, atk = 1, hp = 500)
        assertTrue(SmeltRule.hit(hpHeavy, emptySet(), setOf("HP")))
        assertFalse(SmeltRule.hit(hpHeavy, emptySet(), setOf("ATK")))
    }
}
