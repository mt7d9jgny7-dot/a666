package com.example.a666.game

import com.example.a666.license.LicenseLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全局加速的档位规则：每级多放两档（基础 3× / 标准 5× / 专业 7× / 内测 9× / 开发者 11× / 所有者 13×），
 * 且上限只看「当前生效级别」——所有者自调到低档时，加速也一起降到低档。
 */
class SpeedRuleTest {

    @Test
    fun tiersAddTwoEach() {
        assertEquals(3, LicenseLevel.BASIC.maxSpeed())
        assertEquals(5, LicenseLevel.STANDARD.maxSpeed())
        assertEquals(7, LicenseLevel.PRO.maxSpeed())
        assertEquals(9, LicenseLevel.INSIDER.maxSpeed())
        assertEquals(11, LicenseLevel.DEVELOPER.maxSpeed())
        assertEquals(13, LicenseLevel.OWNER.maxSpeed())
    }

    @Test
    fun ownerCapsAtThirteen() {
        assertEquals((1..13).toList(), LicenseLevel.OWNER.speeds())
        assertEquals(13, LicenseLevel.OWNER.speeds().max())
        // 每级都从 1× 起，且是连续整数档
        LicenseLevel.entries.forEach { lv ->
            val list = lv.speeds()
            assertEquals(1, list.first())
            assertEquals(lv.maxSpeed(), list.last())
            assertEquals((1..lv.maxSpeed()).toList(), list)
        }
    }

    @Test
    fun clampFallsBackInThisLevel() {
        // 低级 Key 拿到的存档里有高倍率，读出来就回落到本级上限
        assertEquals(3, LicenseLevel.BASIC.clampSpeed(13))
        assertEquals(5, LicenseLevel.STANDARD.clampSpeed(9))
        assertEquals(13, LicenseLevel.OWNER.clampSpeed(13))
        // 非法值（0 / 负数）统一夹到 1×
        assertEquals(1, LicenseLevel.OWNER.clampSpeed(0))
        assertEquals(1, LicenseLevel.BASIC.clampSpeed(-7))
        // 不超上限时原样保留
        assertEquals(4, LicenseLevel.PRO.clampSpeed(4))
    }

    @Test
    fun capFollowsActiveLevelWhenOwnerPicksLower() {
        // 所有者自调到「基础」：生效级别是基础，加速上限同步降到 3×
        val active = KeyLevelRule.active(LicenseLevel.OWNER, LicenseLevel.BASIC.code)
        assertEquals(LicenseLevel.BASIC, active)
        assertEquals(3, active.maxSpeed())
        assertEquals(3, active.clampSpeed(13))

        // 自调到「专业」：上限 7×
        val pro = KeyLevelRule.active(LicenseLevel.OWNER, LicenseLevel.PRO.code)
        assertEquals(7, pro.maxSpeed())

        // 清掉自选（回「所有者」）：上限恢复 13×
        assertEquals(13, KeyLevelRule.active(LicenseLevel.OWNER, "").maxSpeed())
    }

    @Test
    fun nonOwnerNeverExceedsItsOwnTier() {
        // 非所有者忽略自调，上限只按授权级别
        LicenseLevel.entries.filter { it != LicenseLevel.OWNER }.forEach { lv ->
            val active = KeyLevelRule.active(lv, LicenseLevel.OWNER.code)
            assertEquals(lv, active)
            assertEquals(lv.maxSpeed(), active.maxSpeed())
            assertTrue(active.maxSpeed() <= 11)
        }
    }

    @Test
    fun speedScalesIdleGainLinearly() {
        // 加速只乘时间：同样的挂机速率，3× 下 10 秒拿到 30 秒的量（与模型口径一致）
        val rate = 2.5
        fun gain(seconds: Double, speed: Int) = rate * seconds * speed
        assertEquals(rate * 10.0, gain(10.0, 1), 1e-9)
        assertEquals(rate * 30.0, gain(10.0, 3), 1e-9)
        assertEquals(gain(10.0, 1) * 13, gain(10.0, 13), 1e-9)
    }
}
