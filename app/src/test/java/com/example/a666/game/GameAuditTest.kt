package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 2.0.15 审查补的回归测试（纯函数部分）：
 *  - 装备评分要按「强化后的实际属性」算，强化等级不能被低估；
 *  - 怪物最高级别的排序口径（级别倍率 × 变体倍率）；
 *  - 掉落要用传入的随机源，同一个种子能复现同一件装备。
 */
class GameAuditTest {

    private fun gear(q: Quality, atk: Int, level: Int = 0) =
        Gear(id = "t", slot = Slot.MAIN, quality = q, name = "测试", atk = atk, hp = 0, def = 0, crit = 0.0, spd = 0.0, level = level)

    @Test fun gearScoreCountsUpgradeLevel() {
        val base = gear(Quality.WHITE, atk = 100, level = 0)
        val upgraded = gear(Quality.GRAY, atk = 100, level = 10)
        // 同白值：强化到 +10 的灰装实际攻 = 100 × 1.30 = 130，应高于 +0 的白装
        assertEquals(100 * 3.0, base.score(), 1e-6)
        assertEquals(130 * 3.0, upgraded.score(), 1e-6)
        assertTrue(upgraded.score() > base.score())
        // 强化上限 +15 后是 1.45 倍
        val maxed = gear(Quality.GRAY, atk = 100, level = 15)
        assertEquals(145 * 3.0, maxed.score(), 1e-6)
    }

    @Test fun mobRankOrdersTierThenVariant() {
        assertEquals(-1, MobTable.rankOf(""))
        assertEquals(-1, MobTable.rankOf("乱七八糟"))
        val gray = MobTable.rankOf("灰色·普通")
        val goldPlus2 = MobTable.rankOf("金色·传奇++")
        val orangeSS = MobTable.rankOf("橙色·史诗SS")
        val goldSS = MobTable.rankOf("金色·传奇SS")
        assertTrue(gray >= 0)
        assertTrue(orangeSS > goldPlus2)   // 橙色 SS 高于 金色 ++
        assertTrue(goldSS > orangeSS)      // 金色 SS 最高
        assertEquals(gray, MobTable.rankOf("灰色·普通"))
        // Mob.rank 与标签序一致
        val rnd = Random(7)
        val roll = MobTable.roll(MobKind.BLOCKED, rnd)
        val m = Combat.mobOf(Room("k", "1", "1", "101", 70.0, MobKind.BLOCKED), 10.0, 1, 1.0, 3, 1.0)
        assertEquals(MobTable.rankOf(m.label), m.rank)
        assertTrue(roll.tier == MobTier.ORANGE || roll.tier == MobTier.GOLD)
    }

    @Test fun gearMakeIsDeterministicForSameSeed() {
        val a = GearFactory.make(MobKind.USED, MobTier.ORANGE, MobVariant.BOSS, 120.0, Random(42), Difficulty.NORMAL)
        val b = GearFactory.make(MobKind.USED, MobTier.ORANGE, MobVariant.BOSS, 120.0, Random(42), Difficulty.NORMAL)
        assertEquals(a.name, b.name)
        assertEquals(a.slot, b.slot)
        assertEquals(a.quality, b.quality)
        assertEquals(a.atk, b.atk)
        assertEquals(a.hp, b.hp)
        assertEquals(a.def, b.def)
        assertEquals(a.crit, b.crit, 1e-9)
        assertEquals(a.spd, b.spd, 1e-9)
    }
}
