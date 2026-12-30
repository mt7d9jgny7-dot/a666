package com.example.a666.game

import com.example.a666.license.LicenseLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 角色 Key 加成的生效规则：只有所有者能自选，其它级别固定跟随授权 Key */
class KeyLevelRuleTest {

    @Test
    fun onlyOwnerCanPick() {
        LicenseLevel.entries.forEach {
            assertEquals(it == LicenseLevel.OWNER, KeyLevelRule.canPick(it))
        }
        assertTrue(KeyLevelRule.canPick(LicenseLevel.OWNER))
        assertFalse(KeyLevelRule.canPick(LicenseLevel.DEVELOPER))
    }

    @Test
    fun ownerFollowsLicenseWhenNoOverride() {
        assertEquals(LicenseLevel.OWNER, KeyLevelRule.active(LicenseLevel.OWNER, ""))
    }

    @Test
    fun ownerCanSwitchToAnyLevel() {
        LicenseLevel.entries.forEach {
            assertEquals(it, KeyLevelRule.active(LicenseLevel.OWNER, it.code))
        }
        // 选「基础」后倍率回到 1.0，面板只吃装备/换季
        assertEquals(1.0, KeyLevelRule.active(LicenseLevel.OWNER, "basic").statMultiplier(), 1e-9)
        assertEquals(5.0, KeyLevelRule.active(LicenseLevel.OWNER, "owner").statMultiplier(), 1e-9)
    }

    @Test
    fun unknownOverrideFallsBackToOwner() {
        assertEquals(LicenseLevel.OWNER, KeyLevelRule.active(LicenseLevel.OWNER, "no-such-level"))
    }

    @Test
    fun nonOwnerIgnoresOverride() {
        LicenseLevel.entries.filter { it != LicenseLevel.OWNER }.forEach { lv ->
            LicenseLevel.entries.forEach { pick ->
                assertEquals(lv, KeyLevelRule.active(lv, pick.code))
            }
        }
        assertEquals(3.0, KeyLevelRule.active(LicenseLevel.DEVELOPER, "basic").statMultiplier(), 1e-9)
    }
}
