package com.example.a666.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新手村：内置大地图 10 区 × 1000 关、区难度 ×1~×10、怪物全级别随机表，见 NewbieVillage / MobTable.NEWBIE。
 * 只依赖 GameCore.kt 纯 Kotlin 与地图数据结构，不碰 Android。
 */
class NewbieVillageTest {

    @Test
    fun tenZonesOfThousandRooms() {
        assertEquals(10, NewbieVillage.ZONES)
        assertEquals(1000, NewbieVillage.ROOMS)

        val zones = NewbieVillage.buildings()
        assertEquals(10, zones.size)
        for ((i, z) in zones.withIndex()) {
            assertEquals("${i + 1}区", z.name)
            assertEquals(i + 1, z.zone)
            assertEquals(1000, z.households)
            assertEquals((i + 1).toDouble(), z.zoneCoef, 1e-9)
            assertTrue(!z.boss)
        }
        assertEquals(1.0, zones.first().zoneCoef, 1e-9)
        assertEquals(10.0, zones.last().zoneCoef, 1e-9)

        val rooms = NewbieVillage.rooms("3区")
        assertEquals(1000, rooms.size)
        assertEquals("第 1 关", rooms.first().addr)
        assertEquals("第 500 关", rooms[499].addr)
        assertEquals("第 1000 关", rooms.last().addr)
        assertTrue(rooms.all { it.kind == MobKind.NEWBIE })
        assertTrue(rooms.all { it.area == 70.0 })
        assertTrue(rooms.none { it.boss })
        assertEquals(1000, rooms.map { it.roomKey }.toSet().size)
    }

    @Test
    fun zoneNamesAndCoefParse() {
        assertEquals(1, NewbieVillage.zoneOf("1区"))
        assertEquals(7, NewbieVillage.zoneOf("7区"))
        assertEquals(10, NewbieVillage.zoneOf("10区"))
        assertEquals(0, NewbieVillage.zoneOf("11区"))
        assertEquals(0, NewbieVillage.zoneOf("3号楼"))
        assertEquals(0, NewbieVillage.zoneOf(""))
        assertEquals(1.0, NewbieVillage.zoneCoef(0), 1e-9)
        assertEquals(10.0, NewbieVillage.zoneCoef(99), 1e-9)
    }

    @Test
    fun roomsOfDifferentZonesNeverShareAKey() {
        val all = (1..NewbieVillage.ZONES).flatMap { NewbieVillage.rooms(NewbieVillage.zoneName(it)) }
        assertEquals(10000, all.size)
        assertEquals(10000, all.map { it.roomKey }.toSet().size)
        assertEquals(10000, all.map { "${it.roomKey}#${it.addr}" }.toSet().size)
    }

    @Test
    fun communityIsNewbieAndStaysOutOfCoefFormula() {
        val c = NewbieVillage.community()
        assertEquals("新手村", NewbieVillage.NAME)
        assertEquals("新手村", c.name)
        assertTrue(c.newbie)
        assertEquals(10000, c.households)
        assertEquals(10, c.buildings)
        assertEquals(1.0, c.warmRate, 1e-9)
        assertEquals(1.0, c.coef, 1e-9)
        assertTrue(!c.bossOnly)
        assertTrue(!c.boss)
    }

    @Test
    fun newbieTableWeightsAndVariants() {
        val rolls = MobTable.rolls(MobKind.NEWBIE)
        assertEquals(100.0, rolls.sumOf { it.w }, 1e-9)
        for (t in MobTier.values()) {
            assertTrue("级别 $t 没出现在新手村表里", rolls.any { it.tier == t })
        }
        // 灰白只有普通；蓝紫只有普通 / +；橙金五档齐全
        for (r in rolls) {
            when (r.tier) {
                MobTier.GRAY, MobTier.WHITE -> assertEquals(MobVariant.NORMAL, r.variant)
                MobTier.BLUE, MobTier.PURPLE ->
                    assertTrue(r.variant == MobVariant.NORMAL || r.variant == MobVariant.PLUS)
                MobTier.ORANGE, MobTier.GOLD -> Unit
            }
        }
        for (t in listOf(MobTier.ORANGE, MobTier.GOLD)) {
            assertEquals(
                setOf(MobVariant.NORMAL, MobVariant.PLUS, MobVariant.PLUS2, MobVariant.BOSS, MobVariant.ANCIENT),
                rolls.filter { it.tier == t }.map { it.variant }.toSet()
            )
        }
        // 级别占比：灰 25 / 白 20 / 蓝 17 / 紫 15 / 橙 12 / 金 11
        fun share(t: MobTier) = rolls.filter { it.tier == t }.sumOf { it.w }
        assertEquals(25.0, share(MobTier.GRAY), 1e-9)
        assertEquals(20.0, share(MobTier.WHITE), 1e-9)
        assertEquals(17.0, share(MobTier.BLUE), 1e-9)
        assertEquals(15.0, share(MobTier.PURPLE), 1e-9)
        assertEquals(12.0, share(MobTier.ORANGE), 1e-9)
        assertEquals(11.0, share(MobTier.GOLD), 1e-9)
        // 蓝紫 60/40；橙金 SS 3%
        fun variantShare(t: MobTier, v: MobVariant) = rolls.first { it.tier == t && it.variant == v }.w
        assertEquals(10.2, variantShare(MobTier.BLUE, MobVariant.NORMAL), 1e-9)
        assertEquals(6.8, variantShare(MobTier.BLUE, MobVariant.PLUS), 1e-9)
        assertEquals(9.0, variantShare(MobTier.PURPLE, MobVariant.NORMAL), 1e-9)
        assertEquals(6.0, variantShare(MobTier.PURPLE, MobVariant.PLUS), 1e-9)
        assertEquals(0.36, variantShare(MobTier.ORANGE, MobVariant.ANCIENT), 1e-9)
        assertEquals(0.33, variantShare(MobTier.GOLD, MobVariant.ANCIENT), 1e-9)
    }

    @Test
    fun zoneCoefDrivesMobScale() {
        for (zone in listOf(1, 5, 10)) {
            val room = NewbieVillage.rooms("${zone}区").first()
            val coef = NewbieVillage.zoneCoef(zone)
            val m = Combat.mobOf(room, coef, season = 1, difficulty = 1.0, salt = 7, playerAnchor = 1.0)
            assertEquals(m.tier.mult * m.variant.mult * coef, m.scale, 1e-9)
            assertTrue(!m.boss)
        }
        // 同一个「级别×变体」档位，10 区抽到的怪强度是 1 区的 10 倍
        val r1 = NewbieVillage.rooms("1区").first()
        val r10 = NewbieVillage.rooms("10区").first()
        val a = Combat.mobOf(r1, 1.0, 1, 1.0, 3, 1.0)
        val b = Combat.mobOf(r10, 10.0, 1, 1.0, 3, 1.0)
        val baseA = a.scale / (a.tier.mult * a.variant.mult)
        val baseB = b.scale / (b.tier.mult * b.variant.mult)
        assertEquals(10.0, baseB / baseA, 1e-9)
    }

    @Test
    fun everyTierAndVariantCanRoll() {
        val room = NewbieVillage.rooms("1区").first()
        val tiers = mutableSetOf<MobTier>()
        val combos = mutableSetOf<Pair<MobTier, MobVariant>>()
        for (salt in 0 until 6000) {
            val m = Combat.mobOf(room, 1.0, season = 1, difficulty = 1.0, salt = salt, playerAnchor = 1.0)
            tiers += m.tier
            combos += m.tier to m.variant
        }
        assertEquals(MobTier.values().toSet(), tiers)
        // 灰白普通、蓝紫普通/+、橙金五档都要能抽到
        assertTrue((MobTier.GRAY to MobVariant.NORMAL) in combos)
        assertTrue((MobTier.WHITE to MobVariant.NORMAL) in combos)
        for (v in listOf(MobVariant.NORMAL, MobVariant.PLUS)) {
            assertTrue((MobTier.BLUE to v) in combos)
            assertTrue((MobTier.PURPLE to v) in combos)
        }
        for (t in listOf(MobTier.ORANGE, MobTier.GOLD)) for (v in MobVariant.values()) {
            assertTrue("$t $v 没抽到", (t to v) in combos)
        }
        // 抽出来的组合都在表里、权重都 > 0
        val table = MobTable.rolls(MobKind.NEWBIE).map { it.tier to it.variant }.toSet()
        assertTrue(combos.all { it in table })
    }
}
