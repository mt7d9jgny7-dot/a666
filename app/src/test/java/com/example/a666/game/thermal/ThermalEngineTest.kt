package com.example.a666.game.thermal

import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 《热力公司模拟器》纯 Kotlin 引擎自检。 */
class ThermalEngineTest {

    @Test
    fun catalogHas1000CommunitiesAnd24Sources() {
        val c = ThermalCatalog.generate(1)
        assertEquals(1000, c.communities.size)
        assertEquals(1000, c.communities.map { it.id }.toSet().size)
        assertEquals(1000, c.communities.map { it.name }.toSet().size)
        assertEquals(10, c.cities[0].districts.size)
        assertEquals(24, c.sources.size)
        assertEquals(17, c.sources.map { it.type }.toSet().size)
        assertTrue(c.communities.all { it.totalArea > 0 && it.heatingArea > 0 && it.heatingArea < it.totalArea })
        assertTrue(c.communities.any { it.initWater == 1 || it.initWater == 2 })
        assertTrue(c.communities.any { it.initElec >= 1 })
        assertEquals(100, c.communities.count { it.district == c.cities[0].districts[0] })
        assertTrue(c.communities.all {
            it.households >= 60 &&
                it.elevatorHouseholds + it.walkupHouseholds + it.bungalowHouseholds + it.villaHouseholds == it.households
        })
        val c2 = ThermalCatalog.generate(2)
        assertEquals(1900, c2.communities.size)
        assertEquals(1900, c2.communities.map { it.id }.toSet().size)
    }

    @Test
    fun cityExpansionCountsStayWithin900To1300() {
        val c = ThermalCatalog.generate(4)
        assertEquals(4300, c.communities.size)
        assertEquals(listOf(1000, 900, 1100, 1300), c.cities.map { it.communityCount })
        assertEquals(listOf(10, 9, 11, 13), c.cities.map { it.districts.size })
        assertTrue(c.cities.drop(1).all { it.communityCount in 900..1300 })
        assertEquals(listOf(24, 25, 25, 25), c.cities.map { ci -> c.sources.count { it.cityIndex == ci.index } })
    }

    @Test
    fun housingCompositionCoversAllCombinationsWithGuaranteedPureTypes() {
        val c = ThermalCatalog.generate(4)
        for (city in c.cities) {
            val list = c.communitiesOfCity(city.index)
            val combos = list.groupBy { it.houseTypes.map { t -> t.bit }.sum() }
            // 非空 4 类共有 15 种组合，每城每种至少 2 个
            assertEquals("${city.name} 应覆盖 15 种组合", 15, combos.size)
            for (m in 1..15) assertTrue("${city.name} 组合 $m 至少 2 个", (combos[m]?.size ?: 0) >= 2)
            assertTrue((combos[4]?.size ?: 0) >= 4) // 纯平房
            assertTrue((combos[8]?.size ?: 0) >= 4) // 纯别墅
            assertTrue((combos[1]?.size ?: 0) >= 2) // 纯电梯
            assertTrue((combos[2]?.size ?: 0) >= 2) // 纯步梯
            assertTrue(list.all { it.houseTypes.isNotEmpty() })
            assertTrue(list.all { d -> d.householdsOf(HouseType.ELEVATOR) + d.householdsOf(HouseType.WALKUP) + d.householdsOf(HouseType.BUNGALOW) + d.householdsOf(HouseType.VILLA) == d.households })
        }
    }

    @Test
    fun commonRatiosStayInRangeAndUsableRatioMatchesWeightedShare() {
        val c = ThermalCatalog.generate(4)
        for (d in c.communities) {
            for (t in HouseType.values()) {
                val r = d.commonRatioOf(t)
                val (lo, hi) = when (t) {
                    HouseType.ELEVATOR -> 0.15 to 0.30
                    HouseType.WALKUP -> 0.05 to 0.12
                    HouseType.BUNGALOW -> 0.02 to 0.06
                    HouseType.VILLA -> 0.02 to 0.10
                }
                assertTrue("${d.cityName} ${d.name} ${t.label} 公摊率 $r 越界", r >= lo - 1e-9 && r <= hi + 1e-9)
            }
            val weighted = HouseType.values().sumOf { t ->
                d.householdsOf(t).toDouble() / d.households * (1.0 - d.commonRatioOf(t))
            }
            assertEquals("${d.name} 套内折算应等于加权口径", weighted, d.usableRatio, 1e-9)
            assertTrue(d.usableRatio > 0.70 && d.usableRatio < 0.98)
        }
        // H 市综合套内约 86%–88%，明显高于旧版 72%–80%
        val avgH = c.communitiesOfCity(0).sumOf { it.usableRatio } / 1000.0
        assertTrue("H 市平均套内 $avgH", avgH in 0.84..0.90)
    }

    @Test
    fun oldSaveReadsNewCompositionWithoutMigration() {
        val c = ThermalCatalog.generate(1)
        val target = c.communities.first { it.houseTypes.size >= 2 }
        val st = ThermalSaveState()
        val e = ThermalEngine(c, st)
        e.initNewGame()
        e.signCommunity(target.id)
        val saved = e.state.communityStates[target.id]!!
        val e2 = ThermalEngine(ThermalCatalog.generate(1), e.state)
        assertEquals(target.households, e2.catalog.community(target.id).households)
        assertEquals(target.usableRatio, e2.catalog.community(target.id).usableRatio, 1e-9)
        assertTrue(e2.state.communityStates.containsKey(target.id))
        assertEquals(saved.payRatio, e2.state.communityStates[target.id]!!.payRatio, 1e-9)
    }

    @Test
    fun heatingModesCoverAllCombinationsAndStayWithinDistributionTarget() {
        val c = ThermalCatalog.generate(4)
        for (city in c.cities) {
            val list = c.communitiesOfCity(city.index)
            for (d in list) {
                val shares = HeatingMode.values().map { d.heatingModeShare(it) }
                assertTrue("${d.name} 采暖份额越界", shares.all { it >= -1e-9 && it <= 1.0 + 1e-9 })
                assertEquals("${d.name} 采暖份额合计应为 1", 1.0, shares.sum(), 1e-9)
                assertTrue("${d.name} 至少一种采暖模式", d.heatingModes.isNotEmpty())
                if (d.warmAirShare > 1e-9) {
                    assertTrue("${d.name} 非居民占比不足却出现热风", d.nonResRatio >= HEATING_MODE_WARM_AIR_MIN_NONRES - 1e-9)
                    assertTrue("${d.name} 热风份额越界", d.warmAirShare <= HEATING_MODE_WARM_AIR_MAX_SHARE + 1e-9)
                }
                assertEquals(HeatingMode.values().sumOf { it.heatFactor * d.heatingModeShare(it) }, d.modeHeatFactor, 1e-9)
            }
            val combos = list.groupBy { d -> d.heatingModes.sumOf { it.bit } }
            // 14 种有效组合（不含纯热风）每种至少 2 个；纯暖气片/纯水地暖各至少 6 个，纯风机盘管至少 2 个
            for (m in 1..15) if (m != 8) assertTrue("${city.name} 采暖组合 $m 至少 2 个", (combos[m]?.size ?: 0) >= 2)
            assertTrue("不应出现纯热风小区", (combos[8]?.size ?: 0) == 0)
            assertTrue((combos[1]?.size ?: 0) >= 6)
            assertTrue((combos[2]?.size ?: 0) >= 6)
            assertTrue((combos[4]?.size ?: 0) >= 2)
        }
        val h = c.communitiesOfCity(0)
        val area = h.sumOf { it.heatingArea }
        val targets = doubleArrayOf(0.52, 0.39, 0.06, 0.03)
        for ((idx, mode) in HeatingMode.values().withIndex()) {
            val share = h.sumOf { it.heatingArea * it.heatingModeShare(mode) } / area
            assertTrue("H 市 ${mode.label} 面积占比 $share 偏离目标 ${targets[idx]}", kotlin.math.abs(share - targets[idx]) <= 0.04)
        }
    }

    @Test
    fun heatingModeFactorAppliesToPeakDemandAndComfortOffset() {
        val c = ThermalCatalog.generate(1)
        val pureRadiator = c.communities.first { it.heatingModes == listOf(HeatingMode.RADIATOR) }
        val pureFloor = c.communities.first { it.heatingModes == listOf(HeatingMode.FLOOR) }
        assertEquals(1.04, pureRadiator.modeHeatFactor, 1e-9)
        assertEquals(0.92, pureFloor.modeHeatFactor, 1e-9)
        assertEquals(0.5, pureFloor.modeComfortOffset, 1e-9)
        assertEquals(-0.3, c.communities.first { it.heatingModes == listOf(HeatingMode.FAN_COIL) }.modeComfortOffset, 1e-9)

        val st = ThermalSaveState()
        val e = ThermalEngine(c, st)
        st.communityStates[pureRadiator.id] = CommunityState(heatingRate = 1.0)
        val expected = pureRadiator.heatingArea * pureRadiator.energyClass.heatLoadW * 1.04 / 1_000_000.0
        assertEquals(expected, e.peakDemandMW(weather = 1.0), 1e-9)
        st.communityStates.clear()
        st.communityStates[pureFloor.id] = CommunityState(heatingRate = 1.0)
        val expectedFloor = pureFloor.heatingArea * pureFloor.energyClass.heatLoadW * 0.92 / 1_000_000.0
        assertEquals(expectedFloor, e.peakDemandMW(weather = 1.0), 1e-9)
    }

    @Test
    fun activeHeatingModeSharesAreAreaWeightedAndOldSaveReadsModes() {
        val c = ThermalCatalog.generate(1)
        val e = ThermalEngine(c, ThermalSaveState())
        e.initNewGame()
        val shares = e.activeHeatingModeShares()
        assertEquals(1.0, shares.sum(), 1e-9)
        val ids = e.activeIds()
        val area = ids.sumOf { c.community(it).heatingArea }
        val expected = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        for (id in ids) {
            val d = c.community(id)
            for ((idx, mode) in HeatingMode.values().withIndex()) expected[idx] += d.heatingArea * d.heatingModeShare(mode) / area
        }
        for (i in 0..3) assertEquals(expected[i], shares[i], 1e-9)
        assertTrue(e.activeModeHeatFactor() in 0.92..1.16)

        val target = c.communities.first { it.heatingModes.size >= 2 }
        val e2 = ThermalEngine(ThermalCatalog.generate(1), e.state)
        assertEquals(target.modeHeatFactor, e2.catalog.community(target.id).modeHeatFactor, 1e-9)
        assertEquals(target.heatingModeMixLabel, e2.catalog.community(target.id).heatingModeMixLabel)
    }

    @Test
    fun heatingRateBaseDistributionIs15To95() {
        val c = ThermalCatalog.generate(1)
        val rates = c.communities.map { it.heatingRate }
        assertTrue(rates.all { it >= 0.15 && it <= 0.95 })
        assertTrue(rates.min() < 0.20 && rates.max() > 0.90)
        val mean = rates.average()
        assertTrue("均值应接近 55%，实际 $mean", mean in 0.52..0.58)
        // H 市固定种子样例：低用暖区间与高用暖区间都应覆盖到
        assertTrue(rates.count { it < 0.25 } > 40)
        assertTrue(rates.count { it > 0.85 } > 40)
    }

    @Test
    fun oldSaveHeatingRateMigratesOnce() {
        val c = ThermalCatalog.generate(1)
        val target = c.communities[10]
        val st = ThermalSaveState()
        st.reputation = 80.0
        st.heatingRateVersion = 0
        st.communityStates[target.id] = CommunityState(heatingRate = 0.90)
        val e = ThermalEngine(c, st)
        val expected = (target.heatingRate + (80.0 - 60.0) * 0.001).coerceIn(0.05, 1.0)
        assertEquals(expected, e.state.communityStates[target.id]!!.heatingRate, 1e-9)
        assertEquals(2, e.state.heatingRateVersion)
        assertEquals(0.0, e.state.communityStates[target.id]!!.heatingEffectOffset, 1e-9)
        // 迁移只执行一次：之后存档中的用暖率被保留，不会因重启反复重算
        e.state.communityStates[target.id]!!.heatingRate = 0.777
        val e2 = ThermalEngine(c, e.state)
        assertEquals(0.777, e2.state.communityStates[target.id]!!.heatingRate, 1e-9)
    }

    @Test
    fun v1SavePreservesHeatingRateAsCumulativeOffset() {
        val c = ThermalCatalog.generate(1)
        val target = c.communities[10]
        val st = ThermalSaveState()
        st.reputation = 62.0
        st.heatingRateVersion = 1
        st.communityStates[target.id] = CommunityState(heatingRate = 0.333)
        val e = ThermalEngine(c, st)
        val s = e.state.communityStates[target.id]!!
        assertEquals(0.333, s.heatingRate, 1e-9)
        val expectedOffset = (0.333 - (target.heatingRate + (62.0 - 60.0) * 0.001)).coerceIn(-0.95, 0.95)
        assertEquals(expectedOffset, s.heatingEffectOffset, 1e-9)
        assertEquals(2, e.state.heatingRateVersion)
        // v2 存档再次加载不重复迁移
        val e2 = ThermalEngine(c, e.state)
        assertEquals(expectedOffset, e2.state.communityStates[target.id]!!.heatingEffectOffset, 1e-9)
        assertEquals(0.333, e2.state.communityStates[target.id]!!.heatingRate, 1e-9)
    }

    @Test
    fun roomTempMinBoundsRoundingAndHeatFactor() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        assertEquals(18.0, e.state.roomTempMin, 1e-9)
        assertEquals(1.0, e.roomTempHeatFactor(), 1e-9)
        val msg = e.setRoomTempMin(21.34)
        assertEquals(21.3, e.state.roomTempMin, 1e-9)
        assertTrue(msg.contains("21.3"))
        assertEquals(1.0 + (21.3 - 18.0) * 0.04, e.roomTempHeatFactor(), 1e-9)

        e.setRoomTempMin(12.0)
        assertEquals(12.0, e.state.roomTempMin, 1e-9)
        assertEquals(0.76, e.roomTempHeatFactor(), 1e-9)
        e.setRoomTempMin(28.0)
        assertEquals(28.0, e.state.roomTempMin, 1e-9)
        assertEquals(1.40, e.roomTempHeatFactor(), 1e-9)

        val lowMsg = e.setRoomTempMin(5.0)
        assertEquals(12.0, e.state.roomTempMin, 1e-9)
        assertTrue(lowMsg.contains("下限"))
        val highMsg = e.setRoomTempMin(35.0)
        assertEquals(28.0, e.state.roomTempMin, 1e-9)
        assertTrue(highMsg.contains("上限"))
    }

    @Test
    fun heatDemandScalesWithRoomTempMin() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val base = e.peakDemandMW(1.0)
        e.setRoomTempMin(20.0)
        assertEquals(base * 1.08, e.peakDemandMW(1.0), 1e-6)
        e.setRoomTempMin(12.0)
        assertEquals(base * 0.76, e.peakDemandMW(1.0), 1e-6)
    }

    @Test
    fun actualRoomTempUsesSupplyAndTakeoverState() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val takenId = e.state.communityStates.entries.first { !it.value.isUntaken }.key
        val takenDef = e.catalog.community(takenId)
        val taken = e.state.communityStates[takenId]!!
        assertTrue(e.totalCapacityMW() >= e.peakDemandMW())
        assertEquals(19.0, e.communityRoomTemp(takenDef, taken), 1e-6)
        e.setRoomTempMin(21.0)
        assertTrue(e.totalCapacityMW() >= e.peakDemandMW())
        assertEquals(22.0, e.communityRoomTemp(takenDef, taken), 1e-6)

        // 未接管小区在满供时还受核定送热系数 k 影响：k=0.5 → 室温下降 4℃
        val untakenId = e.state.communityStates.entries.first { it.value.isUntaken }.key
        val untakenDef = e.catalog.community(untakenId)
        val untaken = e.state.communityStates[untakenId]!!
        untaken.payRatio = 0.5; untaken.areaVerify = 0.5
        assertEquals(0.5, e.planHeatFactor(untaken), 1e-9)
        assertEquals(18.0, e.communityRoomTemp(untakenDef, untaken), 1e-6)

        // 热源能力为 0 时，已接管小区有效供热 0 → 21+1-8 = 14℃
        e.state.sourceStates.clear()
        e.state.ownedPlants.clear()
        assertEquals(14.0, e.communityRoomTemp(takenDef, taken), 1e-6)
    }

    @Test
    fun satisfactionTracksActualRoomTempWithNewFormula() {
        fun satAfterOneHeatingHour(tempMin: Double): Double {
            val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
            e.initNewGame()
            e.setRoomTempMin(tempMin)
            e.state.gameHour = (ordinalOf(2026, 11, 15) - BASE_ORDINAL_SEP1) * 24L
            val id = e.state.communityStates.keys.first()
            val before = e.state.communityStates[id]!!.satisfied
            e.advanceHours(1)
            return e.state.communityStates[id]!!.satisfied - before
        }
        // 16℃満供 → 实际 17℃，舒适目标 87；18℃满供 → 实际 19℃，舒适目标 95；单小时变化差 8*0.004=0.032
        val cold = satAfterOneHeatingHour(16.0)
        val normal = satAfterOneHeatingHour(18.0)
        assertEquals(0.032, normal - cold, 1e-6)
        assertTrue("降低室温下限应降低满意度", normal > cold)
    }

    @Test
    fun annualRateAdjustmentUsesSeasonAverageTempAndThirtyDayThreshold() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.reputation = 60.0
        val ids = e.state.communityStates.keys.toList()
        val plus = e.state.communityStates[ids[0]]!!
        val minus = e.state.communityStates[ids[1]]!!
        val short = e.state.communityStates[ids[2]]!!
        plus.heatingEffectOffset = 0.0; plus.seasonHeatHours = 720; plus.seasonTempSum = 720 * 21.0
        minus.heatingEffectOffset = 0.0; minus.seasonHeatHours = 800; minus.seasonTempSum = 800 * 16.0
        short.heatingEffectOffset = 0.0; short.seasonHeatHours = 719; short.seasonTempSum = 719 * 25.0
        e.state.gameHour = (ordinalOf(2026, 11, 15) - BASE_ORDINAL_SEP1) * 24L
        e.advanceHours(1)

        assertEquals(0.02, plus.heatingEffectOffset, 1e-9)
        assertEquals(0.02, plus.lastSeasonRateDelta, 1e-9)
        assertEquals(21.0, plus.lastSeasonAvgTemp, 1e-9)
        val plusDef = e.catalog.community(ids[0])
        assertEquals((plusDef.heatingRate + 0.02).coerceIn(0.05, 1.0), plus.heatingRate, 1e-9)
        assertEquals(1, plus.seasonHeatHours) // 11/15 结算清零后已开始累计新一季首个供暖小时

        assertEquals(-0.03, minus.heatingEffectOffset, 1e-9)
        assertEquals(-0.03, minus.lastSeasonRateDelta, 1e-9)
        assertEquals(16.0, minus.lastSeasonAvgTemp, 1e-9)
        val minusDef = e.catalog.community(ids[1])
        assertEquals((minusDef.heatingRate - 0.03).coerceIn(0.05, 1.0), minus.heatingRate, 1e-9)

        // 不足 720 小时不参与年度调整，但清零本季累计
        assertEquals(0.0, short.heatingEffectOffset, 1e-9)
        assertEquals(0.0, short.lastSeasonRateDelta, 1e-9)
        assertEquals(25.0, short.lastSeasonAvgTemp, 1e-9)
        assertEquals(1, short.seasonHeatHours)
    }

    @Test
    fun annualRateDeltaClampsAtFivePointsAndRateClampsAtFiveToHundred() {
        val c = ThermalCatalog.generate(1)
        val target = c.communities[10]
        val st = ThermalSaveState()
        st.reputation = 60.0; st.heatingRateVersion = 2
        st.communityStates[target.id] = CommunityState(
            heatingRate = 0.5, heatingEffectOffset = 0.94, seasonHeatHours = 720, seasonTempSum = 720 * 25.0
        )
        val e = ThermalEngine(c, st)
        assertEquals(5.0, e.rateDeltaPpForTemp(25.0), 1e-9)
        assertEquals(-5.0, e.rateDeltaPpForTemp(13.0), 1e-9)
        e.state.gameHour = (ordinalOf(2026, 11, 15) - BASE_ORDINAL_SEP1) * 24L
        e.advanceHours(1)
        val high = e.state.communityStates[target.id]!!
        assertEquals(0.95, high.heatingEffectOffset, 1e-9)
        assertEquals(1.0, high.heatingRate, 1e-9)

        val st2 = ThermalSaveState()
        st2.reputation = 60.0; st2.heatingRateVersion = 2
        st2.communityStates[target.id] = CommunityState(
            heatingRate = 0.5, heatingEffectOffset = -0.94, seasonHeatHours = 720, seasonTempSum = 720 * 13.0
        )
        val e2 = ThermalEngine(c, st2)
        e2.state.gameHour = (ordinalOf(2026, 11, 15) - BASE_ORDINAL_SEP1) * 24L
        e2.advanceHours(1)
        val low = e2.state.communityStates[target.id]!!
        assertEquals(-0.95, low.heatingEffectOffset, 1e-9)
        assertEquals(0.05, low.heatingRate, 1e-9)
    }

    @Test
    fun heatingSeasonRateClampAllowsLowHeatingRate() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.reputation = 0.0
        e.state.gameHour = (ordinalOf(2026, 11, 15) - BASE_ORDINAL_SEP1) * 24L
        e.advanceHours(1)
        for ((id, s) in e.state.communityStates) {
            val expected = (e.catalog.community(id).heatingRate + (0.0 - 60.0) * 0.001).coerceIn(0.05, 1.0)
            assertEquals(expected, s.heatingRate, 1e-9)
        }
        assertTrue(e.state.communityStates.values.any { it.heatingRate < 0.50 })
    }

    @Test
    fun newGameAndWaterElecRules() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        assertEquals(1000, e.catalog.communities.size)
        assertTrue(e.state.cash > 0)
        // 开局自带 3 个小区与南郊热电 18 万 GJ 起步合同
        assertEquals(3, e.activeCount())
        assertTrue(e.state.sourceStates[1]?.contracted == true)
        val first = e.catalog.community(0)
        if (e.isSigned(first.id)) {
            // 开局小区之一，取一个未签约的
        }
        val unsig = e.catalog.communities.first { !e.isSigned(it.id) && e.communityState(it.id) == null }
        val fee = e.connectionFee(unsig)
        val cash0 = e.state.cash
        val msg = e.signCommunity(unsig.id)
        assertTrue(msg, e.isSigned(unsig.id))
        assertTrue(e.state.cash <= cash0 - fee + 1.0)
        val cs = e.communityState(unsig.id)!!
        assertTrue(cs.isUntaken)
        // 水已过户执行 3.90；未过户执行协商价
        cs.waterPrice = 4.2
        cs.water = 1
        assertEquals(4.2, e.currentWaterPrice(cs), 1e-9)
        cs.water = 2
        assertEquals(3.90, e.currentWaterPrice(cs), 1e-9)
        // 电已过户且未增容 0.5550；增容后 0.5010
        cs.elec = 2; cs.hvUpgraded = false
        assertEquals(0.5550, e.currentElecPrice(cs), 1e-9)
        cs.hvUpgraded = true
        assertEquals(0.5010, e.currentElecPrice(cs), 1e-9)
    }

    @Test
    fun inspectionArrearsFeeCapsAtPointEight() {
        // 按欠费户收费：电梯 0.30、步梯 0.50、平房 0.80、别墅 0.80，最高不超 0.8 元/户·次
        assertEquals(0.30, inspectionArrearsFee(1, 0, 0, 0), 1e-9)
        assertEquals(0.50, inspectionArrearsFee(0, 1, 0, 0), 1e-9)
        assertEquals(0.80, inspectionArrearsFee(0, 0, 1, 0), 1e-9)
        assertEquals(0.80, inspectionArrearsFee(0, 0, 0, 1), 1e-9)
        assertEquals(2.40, inspectionArrearsFee(1, 1, 1, 1), 1e-9)
        assertEquals(0.80, inspectionArrearsFee(0, 0, 1), 1e-9)
        assertTrue(OUTSOURCE_PLANS.filter { it.billing == BillingMode.PER_ARREARS_HOUSEHOLD }.all { it.type == OutsourceType.INSPECTION })
        assertTrue(OUTSOURCE_PLANS_BY_TYPE[OutsourceType.INSPECTION]!!.any { it.billing == BillingMode.PER_ARREARS_HOUSEHOLD })
    }

    @Test
    fun sourceSignBuildAcquireAndOutsource() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 5_000_000_000.0
        val src = e.catalog.sources[0]
        val price = e.quoteSourcePrice(src.id, 100_000.0)
        assertTrue(price >= src.floorPrice * 0.95 - 0.1 && price <= src.listPrice + 1e-9)
        val r = e.signSource(src.id, 100_000.0)
        assertTrue(r, e.state.sourceStates[src.id]!!.contracted)
        // 自建燃煤热电：开局受口碑/面积门槛限制，达到条件后可立项
        val coal = BUILD_TYPES.first { it.type == SourceType.COAL_CHP }
        assertNotNull(e.buildUnlockReason(coal))
        e.state.reputation = 90.0
        for (d in e.catalog.communities) {
            if (e.activeAreaWan() >= 320.0) break
            if (!e.isSigned(d.id)) e.signCommunity(d.id)
        }
        assertTrue(e.activeAreaWan() >= 320.0)
        assertNull(e.buildUnlockReason(coal))
        val bmsg = e.startBuild(coal.id, 0)
        assertTrue(bmsg, e.state.buildProjects.isNotEmpty())
        e.advanceHours(coal.days * 24L + 1)
        assertTrue(e.state.ownedPlants.any { it.name.contains(coal.name) })
        // 生成并收购
        e.generateAcquireOffers(2027)
        val offer = e.state.acquireOffers.firstOrNull()
        assertNotNull(offer)
        val amsg = e.buyOffer(offer!!.id)
        assertTrue(amsg, e.state.ownedPlants.any { it.acquired })
        // 稽查外包按欠费户方案
        val plan = OUTSOURCE_PLANS.first { it.billing == BillingMode.PER_ARREARS_HOUSEHOLD }
        val omsg = e.signOutsource(plan.id)
        assertTrue(omsg, e.outsourcePlan(OutsourceType.INSPECTION)?.id == plan.id)
    }

    @Test
    fun fullYearSimulationDoesNotCrashAndShowsProfit() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        // 接入 30 个小区并签热源/外包，模拟一个完整自然年（8760 小时）
        for (d in e.catalog.communities.take(30)) {
            e.signCommunity(d.id)
        }
        for (s in e.catalog.sources.take(5)) {
            e.signSource(s.id, 800_000.0)
        }
        for (p in OUTSOURCE_PLANS_BY_TYPE[OutsourceType.INSPECTION]!!.filter { it.billing == BillingMode.PER_ARREARS_HOUSEHOLD }) {
            e.signOutsource(p.id)
        }
        e.signOutsource(OUTSOURCE_PLANS_BY_TYPE[OutsourceType.CALL_CENTER]!!.first().id)
        e.advanceHours(8760)
        assertTrue(e.state.ledger.isNotEmpty())
        assertTrue(e.state.lifetimeIncome > 0)
        assertTrue(e.state.gameHour >= 8760)
        assertNotNull(e.seasonProfit())
    }

    @Test
    fun expandCityAddsDistrictsAndSources() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 500_000_000.0
        val msg = e.expandCity()
        assertTrue(msg, e.state.cityCount == 2)
        assertEquals(1900, e.catalog.communities.size)
        assertTrue(e.catalog.cities.size == 2)
        assertEquals(9, e.catalog.cities[1].districts.size)
        assertEquals(900, e.catalog.communitiesOfCity(1).size)
        assertEquals(25, e.catalog.sourcesOfCity(1).size)
    }

    @Test
    fun operatingFeesSettleOnceAndInspectionRecoveryCredited() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        // 招聘费只挂当日账，不立即扣现金、不重复累计进赛季
        val cash0 = e.state.cash
        val hireMsg = e.hire(POSITIONS.first().key)
        assertTrue(hireMsg, (e.state.staff[POSITIONS.first().key] ?: 0) >= 1)
        assertEquals(cash0, e.state.cash, 1e-6)
        assertEquals(2_000.0, e.state.today.other, 1e-6)
        assertEquals(0.0, e.state.seasonOther, 1e-6)

        // 稽查：追缴回款计入当日收入，费用只挂账一次
        val plan = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.INSPECTION]!!
            .first { it.billing == BillingMode.PER_ARREARS_HOUSEHOLD }
        e.signOutsource(plan.id)
        assertEquals(plan.id, e.outsourcePlan(OutsourceType.INSPECTION)?.id)
        val id = e.state.communityStates.entries.first { it.value.isUntaken }.key
        val s = e.state.communityStates[id]!!
        s.payRatio = 0.70; s.nextInspectHour = e.state.gameHour
        val recv = e.communityReceivable(e.catalog.community(id), s)
        val incomeBefore = e.state.today.income
        val outBefore = e.state.today.outsource
        val inspectMsg = e.inspectCommunity(id, manual = true)
        assertTrue(inspectMsg, s.payRatio > 0.70)
        val recovered = e.state.today.income - incomeBefore
        assertTrue("追缴应计入当日收入", recovered > 0.0 && recovered <= recv * 0.3 + 1e-6)
        assertTrue(e.state.today.outsource > outBefore)
        assertEquals(0.0, e.state.seasonOutsource, 1e-6)

        // 过日终：招聘费与稽查费各只入账一次，赛季账与当日账一致
        e.advanceHours(16)
        assertEquals(1, e.state.ledger.size)
        val day = e.state.ledger.last()
        assertTrue("稽查回款应进入当日收入", day.income >= recovered - 1e-6)
        assertEquals(2_000.0, day.other, 1e-6)
        assertEquals(day.outsource, e.state.seasonOutsource, 1e-6)
        assertEquals(day.income, e.state.seasonIncome, 1e-6)
        assertEquals(1, e.state.ledger.size)
    }

    @Test
    fun negotiateEligibilityPriceAndRebate() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 100_000_000.0
        val id = e.state.communityStates.keys.first()
        val s = e.state.communityStates[id]!!
        val d = e.catalog.community(id)
        // 已接管小区才能体现水电价格（这里直接切为已接管）
        s.takeover = 1
        s.water = 0; s.elec = 0; s.waterPrice = 4.0; s.elecPrice = 0.80
        val wmsg = e.negotiateWaterEligibility(id)
        assertTrue(wmsg, s.water == 1)
        val emsg = e.negotiateElecEligibility(id)
        assertTrue(emsg, s.elec == 1)
        assertTrue(e.negotiateWaterEligibility(id).isNotEmpty())
        // 价格协商有底价
        repeat(20) { e.bargainWaterPrice(id) }
        assertEquals(3.2, s.waterPrice, 1e-6)
        repeat(20) { e.bargainElecPrice(id) }
        assertEquals(0.60, s.elecPrice, 1e-6)
        // 过户办理
        val wt = e.startWaterTransfer(id)
        assertTrue(wt, s.waterPendingHour > 0)
        val et = e.startElecTransfer(id)
        assertTrue(et, s.elecPendingHour > 0)
        e.advanceHours(e.transferDays(d) * 24L + 1)
        assertEquals(2, s.water)
        assertEquals(2, s.elec)
        // 管理返还 3%–10% 边界
        val untakenId = e.state.communityStates.keys.firstOrNull { e.state.communityStates[it]?.isUntaken == true }
        if (untakenId != null) {
            val u = e.state.communityStates[untakenId]!!
            repeat(20) { e.adjustRebate(untakenId, 0.01) }
            assertEquals(0.10, u.rebateRate, 1e-9)
            repeat(20) { e.adjustRebate(untakenId, -0.01) }
            assertEquals(0.03, u.rebateRate, 1e-9)
        }
    }

    @Test
    fun paymentScheduleWindowAndConcentration() {
        assertEquals(107, PAYMENT_WINDOW_DAYS)
        assertEquals(1.0, PAYMENT_DAILY_WEIGHTS.sum(), 1e-9)
        val pre = (0..40).sumOf { PAYMENT_DAILY_WEIGHTS[it] }
        val peak = (41..61).sumOf { PAYMENT_DAILY_WEIGHTS[it] }
        val dec = (62..80).sumOf { PAYMENT_DAILY_WEIGHTS[it] }
        val tail = (81..106).sumOf { PAYMENT_DAILY_WEIGHTS[it] }
        assertTrue("预收期 40.0%：$pre", pre in 0.399..0.401)
        assertTrue("集中期 55.0%：$peak", peak in 0.549..0.551)
        assertTrue("减缓期 4.0%：$dec", dec in 0.039..0.041)
        assertTrue("零星期 1.0%：$tail", tail in 0.009..0.011)
        assertEquals(0.0, paymentDailyWeight(GameDate(2026, 9, 30, 12)), 1e-12)
        assertTrue(paymentDailyWeight(GameDate(2026, 10, 1, 0)) > 0.0)
        assertTrue(paymentDailyWeight(GameDate(2026, 11, 11, 0)) > paymentDailyWeight(GameDate(2026, 10, 1, 0)))
        assertTrue(paymentDailyWeight(GameDate(2026, 12, 2, 0)) < paymentDailyWeight(GameDate(2026, 12, 1, 0)))
        assertTrue(paymentDailyWeight(GameDate(2027, 1, 15, 23)) > 0.0)
        assertEquals(0.0, paymentDailyWeight(GameDate(2027, 1, 16, 0)), 1e-12)
        assertEquals(1.0, paymentCumulativeProgress(GameDate(2027, 1, 15, 0)), 1e-9)
        assertTrue(paymentStageLabel(GameDate(2026, 10, 15, 0)).contains("集中预收"))
        assertTrue(paymentStageLabel(GameDate(2026, 11, 5, 0)).contains("集中预收"))
        assertTrue(paymentStageLabel(GameDate(2026, 11, 20, 0)).contains("集中缴费"))
        assertTrue(paymentStageLabel(GameDate(2026, 12, 1, 0)).contains("集中缴费"))
        assertTrue(paymentStageLabel(GameDate(2026, 12, 10, 0)).contains("减缓"))
        assertTrue(paymentStageLabel(GameDate(2026, 12, 25, 0)).contains("零星"))
        assertTrue(paymentStageLabel(GameDate(2027, 1, 10, 0)).contains("零星"))
        assertTrue(paymentStageLabel(GameDate(2027, 1, 20, 0)).contains("结束"))
        assertTrue(paymentStageLabel(GameDate(2027, 3, 10, 0)).contains("非缴费期"))
    }

    @Test
    fun paymentDailyRandomnessPreservesStageShares() {
        fun dateAt(i: Int): GameDate = when {
            i < 31 -> GameDate(2026, 10, i + 1, 12)
            i < 61 -> GameDate(2026, 11, i - 30, 12)
            i < 92 -> GameDate(2026, 12, i - 60, 12)
            else -> GameDate(2027, 1, i - 91, 12)
        }
        val actual = (0..106).map { paymentDailyWeight(dateAt(it)) }
        assertEquals(1.0, actual.sum(), 1e-9)
        assertEquals(0.400, actual.subList(0, 41).sum(), 1e-9)
        assertEquals(0.550, actual.subList(41, 62).sum(), 1e-9)
        assertEquals(0.040, actual.subList(62, 81).sum(), 1e-9)
        assertEquals(0.010, actual.subList(81, 107).sum(), 1e-9)
        // 同一日期重复计算结果一致，但不再等于固定斜率/平台
        assertEquals(actual[20], paymentDailyWeight(dateAt(20)), 0.0)
        var changed = 0
        for (i in 0..106) if (kotlin.math.abs(actual[i] - PAYMENT_DAILY_WEIGHTS[i]) > 1e-7) changed++
        assertTrue("绝大多数日期应有随机起伏：$changed", changed > 95)
        val peak = actual.subList(41, 62)
        assertTrue("集中期每日也应有波动", peak.maxOrNull()!! > peak.minOrNull()!! * 1.08)
        val pre = actual.subList(0, 41)
        assertTrue("预收期随机起伏后总趋势仍向上", pre.last() > pre.first() * 1.8)
        // 不同供暖季的随机序列不同
        assertTrue(paymentDailyWeight(GameDate(2027, 11, 5, 12)) != paymentDailyWeight(GameDate(2026, 11, 5, 12)))
    }

    @Test
    fun paymentHourlySharesFollowDayEveningNightAndVary() {
        val dates = listOf(
            GameDate(2026, 10, 1, 0),
            GameDate(2026, 11, 11, 0),
            GameDate(2026, 12, 2, 0),
            GameDate(2026, 12, 21, 0),
            GameDate(2027, 1, 15, 0)
        )
        for (d in dates) {
            val shares = (0..23).map { paymentHourlyFraction(d, it) }
            assertEquals(1.0, shares.sum(), 1e-9)
            assertEquals("白天 6–18 点应占 88%", 0.88, shares.subList(6, 18).sum(), 1e-9)
            assertEquals("上半夜 18–24 点应占 11%", 0.11, shares.subList(18, 24).sum(), 1e-9)
            assertEquals("后半夜 0–6 点应占 1%", 0.01, shares.subList(0, 6).sum(), 1e-9)
            assertTrue("白天各小时应有随机差异", shares.subList(6, 18).maxOrNull()!! > shares.subList(6, 18).minOrNull()!! * 1.15)
            assertTrue("上半夜各小时应有随机差异", shares.subList(18, 24).maxOrNull()!! > shares.subList(18, 24).minOrNull()!! * 1.15)
            assertTrue("后半夜各小时应有随机差异", shares.subList(0, 6).maxOrNull()!! > shares.subList(0, 6).minOrNull()!! * 1.15)
        }
        val a = (0..23).map { paymentHourlyFraction(dates[0], it) }
        val b = (0..23).map { paymentHourlyFraction(dates[1], it) }
        assertTrue("不同日期的每小时分布不应完全相同", a.indices.any { kotlin.math.abs(a[it] - b[it]) > 1e-7 })
        assertEquals(0.0, paymentHourlyFraction(GameDate(2026, 9, 30, 12), 12), 1e-12)
        assertEquals(0.0, paymentHourlyFraction(GameDate(2027, 1, 16, 12), 12), 1e-12)
    }

    @Test
    fun paymentsCollectedBySeasonScheduleNotUniformly() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        for (s in e.state.communityStates.values) { s.inspectFreq = 0 }
        fun gameHourAt(y: Int, m: Int, d: Int, h: Int = 0): Long =
            (ordinalOf(y, m, d) - BASE_ORDINAL_SEP1) * 24L + h
        val oct1 = gameHourAt(2026, 10, 1)
        val sep1 = gameHourAt(2026, 9, 1, 8)
        assertEquals(START_GAME_HOUR, 8L)
        assertEquals(8L, sep1)
        // 9/1–9/30：非缴费期，无热费收入
        e.advanceHours(oct1 - e.state.gameHour)
        assertEquals("2026-10-01", e.date.dateText)
        assertEquals(0.0, e.state.seasonIncome, 1e-6)
        assertTrue(e.state.communityStates.values.all { it.collectedThisSeason == 0.0 })

        // 10/1–11/10 供暖前集中预收（41 天，40%）
        e.advanceHours(41L * 24L)
        assertEquals("2026-11-11", e.date.dateText)
        val pre = e.state.seasonIncome
        assertTrue("供暖前预收期应有集中预收", pre > 0.0)
        // 11/11–12/1 供暖初期集中缴费（21 天，55%）
        val beforePeak = e.state.seasonIncome
        e.advanceHours(21L * 24L)
        assertEquals("2026-12-02", e.date.dateText)
        val peak = e.state.seasonIncome - beforePeak
        assertTrue("集中期收款应高于预收期：$peak vs $pre", peak > pre * 1.1)
        // 12/2–12/20 明显减缓（19 天，4%）
        val beforeDec = e.state.seasonIncome
        e.advanceHours(19L * 24L)
        assertEquals("2026-12-21", e.date.dateText)
        val dec = e.state.seasonIncome - beforeDec
        assertTrue("减缓期收款应明显低于集中期：$dec vs $peak", dec > 0.0 && dec < peak * 0.2)
        // 12/21–1/15 零星缴费（26 天，1%）
        val beforeTail = e.state.seasonIncome
        e.advanceHours(26L * 24L)
        assertEquals("2027-01-16", e.date.dateText)
        val tail = e.state.seasonIncome - beforeTail
        assertTrue("零星期仍应缴费：$tail", tail > 0.0)
        assertTrue("零星期收款低于减缓期：$tail vs $dec", tail < dec * 0.5)
        // 缴费截止后（1/16 起）不再自动确认热费收入，且本季累计不超应缴上限
        val afterCutoff = e.state.seasonIncome
        e.advanceHours(24L)
        assertEquals("2027-01-17", e.date.dateText)
        assertEquals("1/16 起不再按缴费节奏入账", afterCutoff, e.state.seasonIncome, 1e-6)
        var totalCap = 0.0
        var totalPaid = 0.0
        for ((id, s) in e.state.communityStates) {
            val d = e.catalog.community(id)
            val cap = e.communitySeasonCap(d, s)
            assertTrue("小区 $id 本季已收不应超过上限", s.collectedThisSeason <= cap + 1e-3)
            totalCap += cap; totalPaid += s.collectedThisSeason
        }
        assertTrue("全年应基本收满：$totalPaid / $totalCap", totalPaid > totalCap * 0.90)
    }

    @Test
    fun realTimeOneSecondAdvancesOneGameHour() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        for (s in e.state.communityStates.values) { s.inspectFreq = 0 }
        val start = e.state.gameHour
        e.advanceReal(1_000L)
        assertEquals(start, e.state.gameHour)
        e.advanceReal(1_000L + 10_000L)
        assertEquals(start + 10L, e.state.gameHour)
    }

    @Test
    fun heatStatsTrackInstantaneousAndCumulativeHeat() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        for (s in e.state.communityStates.values) { s.inspectFreq = 0 }
        e.advanceHours(1)
        assertEquals("非供暖季瞬时热量为 0", 0.0, e.state.lastHourHeatGJ, 1e-9)
        e.advanceHours(24L * 100L)
        assertTrue("供暖季瞬时热量应大于 0", e.state.lastHourHeatGJ > 0.0)
        assertTrue("本季累计热量应大于 0", e.state.seasonHeatGJ > 0.0)
    }

    @Test
    fun hezeClimateUsesHistoricalNormalsWithSmallDeterministicJitter() {
        // 菏泽牡丹区 40 年历史气候：1 月近 0℃，7 月约 27℃
        val jan = baseTemperatureAtDay(0)
        val jul = baseTemperatureAtDay(181)
        assertTrue("1 月均温应接近历史值：$jan", jan in -2.0..2.0)
        assertTrue("7 月均温应接近历史值：$jul", jul in 25.0..30.0)
        // 日内正弦：15:00 高于 03:00；同一天同一小时可复现
        val jan1 = 122L // BASE_ORDINAL_SEP1 + 122 = 365 -> 年内第 0 天
        assertTrue(temperatureAt(jan1, 15) > temperatureAt(jan1, 3))
        assertEquals(temperatureAt(jan1, 15), temperatureAt(jan1, 15), 0.0)
        // 每日随机波动存在且幅度受控（无寒潮时相对日均温偏离有限）
        val dayTemps = (0L until 30L).map { temperatureAt(it, 12) }
        assertTrue(dayTemps.any { it != dayTemps[0] })
        // 同一日期跨年会带不同的随机扰动
        val nextYear = (365L until 395L).map { temperatureAt(it, 12) }
        assertTrue(dayTemps.indices.any { kotlin.math.abs(dayTemps[it] - nextYear[it]) > 1e-9 })
    }

    @Test
    fun signingHeatContractDeductsCashUpfrontAndRecordsPrepaidHeat() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 100_000_000.0
        val src = e.catalog.sources[2]
        val qty = 100_000.0
        val price = e.quoteSourcePrice(src.id, qty)
        val cashBefore = e.state.cash
        val msg = e.signSource(src.id, qty)
        assertTrue(msg, e.state.sourceStates[src.id]!!.contracted)
        assertEquals(cashBefore - qty * price, e.state.cash, 1e-6)
        assertEquals(qty, e.state.sourceStates[src.id]!!.prepaidGJ, 1e-6)
        // 资金不足时不签约、不扣款
        val other = e.catalog.sources[3]
        e.state.cash = 1.0
        e.state.creditLimit = 0.0
        e.state.debt = 0.0
        val poorMsg = e.signSource(other.id, qty)
        assertTrue(poorMsg.contains("资金不足"))
        assertEquals(1.0, e.state.cash, 1e-9)
        assertTrue(e.state.sourceStates[other.id]?.contracted != true)
    }

    @Test
    fun realTimeClockShowsTickingMinutesInsideHour() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.advanceReal(1_000L) // 初始化基准
        assertEquals(0, e.currentMinute())
        val h0 = e.state.gameHour
        e.advanceReal(1_250L)
        assertEquals(h0, e.state.gameHour)
        assertEquals(15, e.currentMinute())
        assertEquals("08:15", e.clockText())
        e.advanceReal(1_500L)
        assertEquals(30, e.currentMinute())
        assertEquals("08:30", e.clockText())
        e.advanceReal(2_000L)
        assertEquals(h0 + 1, e.state.gameHour)
        assertEquals(0, e.currentMinute())
        assertEquals("09:00", e.clockText())
    }

    @Test
    fun globalSpeedScalesTimeAndShowsOnlyLicenseVisibleTiers() {
        assertEquals(listOf(1, 2, 4), LicenseLevel.BASIC.thermalSpeeds())
        assertEquals(listOf(1, 2, 4, 8), LicenseLevel.STANDARD.thermalSpeeds())
        assertEquals(listOf(1, 2, 4, 8, 16), LicenseLevel.PRO.thermalSpeeds())
        assertEquals(listOf(1, 2, 4, 8, 16, 32), LicenseLevel.INSIDER.thermalSpeeds())
        assertEquals(listOf(1, 2, 4, 8, 16, 32, 64), LicenseLevel.DEVELOPER.thermalSpeeds())
        assertEquals(listOf(1, 2, 4, 8, 16, 32, 64, 128), LicenseLevel.OWNER.thermalSpeeds())
        assertEquals(4, LicenseLevel.BASIC.clampThermalSpeed(16))
        assertEquals(8, LicenseLevel.STANDARD.clampThermalSpeed(16))
        assertEquals(1, LicenseLevel.BASIC.clampThermalSpeed(0))

        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.speed = 4
        e.advanceReal(1_000L) // 基准
        val h0 = e.state.gameHour
        e.advanceReal(1_250L) // 250ms × 4 倍 = 1 游戏小时
        assertEquals(h0 + 1, e.state.gameHour)
        e.advanceReal(1_500L)
        assertEquals(h0 + 2, e.state.gameHour)
        assertEquals(0, e.currentMinute())
    }

    @Test
    fun welfareLevelAndPositionStaffProvideBonuses() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        assertEquals(0.0, e.welfareRevenueBonus(), 1e-9)
        e.state.welfareStage = 1
        assertEquals(0.02, e.welfareRevenueBonus(), 1e-9)
        e.state.welfareStage = 2
        e.state.housingPct = 5.0
        assertEquals(0.05, e.welfareRevenueBonus(), 1e-9)
        e.state.housingPct = 12.0
        assertEquals(0.085, e.welfareRevenueBonus(), 1e-9)
        e.state.welfareStage = 3
        e.state.annuityPct = 2.0
        assertEquals(0.115, e.welfareRevenueBonus(), 1e-9)
        e.state.annuityPct = 8.0
        assertEquals(0.145, e.welfareRevenueBonus(), 1e-9)

        // 按薪基础收益：每 1000 元月薪 +0.5%（按当前值 1/3 落地），默认 15 人月薪合计 105100 元 → +17.52%
        assertEquals(0.14 / 3.0, salaryLinkedRevenueBonus(28_000.0), 1e-12)
        assertEquals(0.02 / 3.0, salaryLinkedRevenueBonus(4_000.0), 1e-12)
        assertEquals(0.5255 / 3.0, e.positionSalaryRevenueBonus(), 1e-9)
        // 加上岗位专项收益（总计 1.35%，按原值 1/3）→ 17.97%
        assertEquals(0.5390 / 3.0, e.positionRevenueBonus(), 1e-9)
        assertTrue(positionBonusText("gm").contains("收益 +4.93%"))
        assertTrue(positionBonusText("support").contains("收益 +0.67%"))

        // 岗位在岗人员提供多类加成，增员提升且不设上限
        val repairBefore = e.positionRepairSave()
        e.state.staff["repairman"] = (e.state.staff["repairman"] ?: 0) + 1
        assertTrue(e.positionRepairSave() > repairBefore)
        val revBefore = e.positionRevenueBonus()
        e.state.staff["gm"] = 100
        assertTrue(e.positionRevenueBonus() > revBefore)
        // 收益 = 原值 15.2185 的 1/3，远超旧上限 +100% 且不封顶
        assertEquals(15.2185 / 3.0, e.positionRevenueBonus(), 1e-9)
        assertTrue(e.positionSalaryRevenueBonus() > 4.0)
        // 其余岗位加成同样突破旧上限（15% / 8% / 10% / 20% / +4）
        e.state.staff["procurement"] = 100
        e.state.staff["station_chief"] = 30
        e.state.staff["welder"] = 100
        e.state.staff["electrician"] = 100
        e.state.staff["cs_seat"] = 100
        assertTrue(e.positionHeatCostSave() > 0.15)
        assertTrue(e.positionHeatLossSave() > 0.08)
        assertTrue(e.positionUtilitySave() > 0.10)
        assertTrue(e.positionRepairSave() > 0.20)
        assertTrue(e.positionSatisfactionBonus() > 4.0)

        // 热费收入按福利+岗位收益加成放大
        val e2 = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e2.initNewGame()
        for (s in e2.state.communityStates.values) { s.inspectFreq = 0 }
        val nov1 = (ordinalOf(2026, 11, 1) - BASE_ORDINAL_SEP1) * 24L
        e2.advanceHours(nov1 - e2.state.gameHour)
        val collectedBefore = e2.state.communityStates.values.sumOf { it.collectedThisSeason }
        val seasonBefore = e2.state.seasonIncome
        e2.advanceHours(1L)
        val collected = e2.state.communityStates.values.sumOf { it.collectedThisSeason } - collectedBefore
        assertTrue(collected > 0.0)
        assertEquals(collected * (1.0 + e2.totalRevenueBonus()), e2.state.today.income + (e2.state.seasonIncome - seasonBefore), 1e-3)
        assertTrue(e2.state.today.income > collected)
    }

    @Test
    fun fixedCostsAccrueHourlyInTodayLedger() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val capex = 12_000_000.0
        e.state.ownedPlants.add(OwnedPlant(1, 0, "测试热源", SourceType.COAL_BOILER, 100.0, 20.0, capex, 20, e.state.gameHour, false))
        e.state.debt = 1_200_000.0
        val dailyLabor = e.dailyLaborCost(e.date.isHeatingSeason)
        val dailyOutsource = e.dailyOutsourceCost(e.date.isHeatingSeason)
        assertEquals(0.0, e.state.today.labor, 1e-9)
        assertEquals(0.0, e.state.today.repair, 1e-9)
        e.advanceHours(1)
        assertEquals(dailyLabor / 24.0, e.state.today.labor, 1e-6)
        assertEquals(dailyOutsource / 24.0, e.state.today.outsource, 1e-6)
        assertTrue(e.state.today.repair > 0.0)
        assertEquals(capex / (20 * 12.0) / 30.4 / 24.0, e.state.today.depreciation, 1e-6)
        assertEquals(1_200_000.0 * 0.05 / 12.0 / 30.4 / 24.0, e.state.today.interest, 1e-6)
        // 到日终统一结转进台账与赛季账，当日累计清零且不重复补记
        e.advanceHours(15)
        val day = e.state.ledger.last()
        assertTrue(day.labor > 0.0 && day.repair > 0.0 && day.depreciation > 0.0 && day.interest > 0.0)
        assertEquals(day.labor, e.state.seasonLabor, 1e-6)
        assertEquals(day.repair, e.state.seasonRepair, 1e-6)
        assertEquals(day.depreciation, e.state.seasonDepreciation, 1e-6)
        assertEquals(day.interest, e.state.seasonInterest, 1e-6)
        assertEquals(0.0, e.state.today.labor, 1e-9)
        assertEquals(0.0, e.state.today.repair, 1e-9)
    }

    @Test
    fun contractRemainderDispatchedBeforeCheaperSpot() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        // 工业余热(挂牌 24)合同已用完，现货 24×1.15=27.6，比南郊合同 35.7 便宜且不限量
        e.state.sourceStates[7] = SourceState(contracted = true, contractQtyGJ = 0.0, contractPrice = 24.0, lastSignYear = 2026)
        e.state.sourceStates[1] = SourceState(contracted = true, contractQtyGJ = 180_000.0, contractPrice = 35.7, lastSignYear = 2026)
        e.state.fuelSpotIndex = 1.0
        e.state.gameHour = (ordinalOf(2026, 12, 1) - BASE_ORDINAL_SEP1) * 24L
        e.state.seasonHeatGJ = 0.0
        val before = e.state.sourceStates[1]!!.contractQtyGJ
        e.advanceHours(24)
        val used = before - e.state.sourceStates[1]!!.contractQtyGJ
        assertTrue("合同余量应被消耗，实际消耗 $used", used > 0.0)
        assertEquals("合同优先于更低价的现货", e.state.seasonHeatGJ, used, 1e-6)
    }

    @Test
    fun contractVolumeDiscountReducesFloorPrice() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.reputation = 100.0
        e.state.fuelIndex = 1.5
        // 东港核能：挂牌 28 / 底价 23.8 / 燃料指数 1.5；量大优惠同时作用于底价
        assertEquals(34.0, e.quoteSourcePrice(9, 100_000.0), 1e-9)
        assertEquals(32.1, e.quoteSourcePrice(9, 300_000.0), 1e-9)
        assertEquals(28.6, e.quoteSourcePrice(9, 800_000.0), 1e-9)
    }

    @Test
    fun selfBuiltPlantCostsSyncOnlyForBuiltPlants() {
        val st = ThermalSaveState()
        st.ownedPlants.add(OwnedPlant(1, 0, "自建煤电", SourceType.COAL_CHP, 900.0, 43.8, 3_000_000_000.0, 30, 0, false))
        st.ownedPlants.add(OwnedPlant(2, 0, "收购核能", SourceType.NUCLEAR, 600.0, 27.6, 2_300_000_000.0, 40, 0, true))
        val e = ThermalEngine(ThermalCatalog.generate(1), st)
        assertEquals(26.0, e.state.ownedPlants[0].unitCost, 1e-9)
        assertEquals(27.6, e.state.ownedPlants[1].unitCost, 1e-9)
    }

    @Test
    fun offseasonEnergySalesBookedSeparately() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.ownedPlants.add(OwnedPlant(1, 0, "自建煤电", SourceType.COAL_CHP, 900.0, 26.0, 3_000_000_000.0, 30, e.state.gameHour, false))
        e.state.gameHour = (ordinalOf(2027, 6, 15) - BASE_ORDINAL_SEP1) * 24L
        e.state.ledger.clear()
        e.advanceHours(24)
        val day = e.state.ledger.last()
        assertEquals(486_000.0, day.energySales, 1e-3)
        assertEquals(486_000.0, e.state.seasonEnergySales, 1e-3)
        assertEquals(486_000.0, e.state.lifetimeIncome, 1e-3)
        assertEquals(0.0, e.state.today.income, 1e-9)
        assertEquals(0.0, e.state.today.energySales, 1e-9)
    }

    @Test
    fun noEnergySalesDuringHeatingSeason() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.ownedPlants.add(OwnedPlant(1, 0, "自建煤电", SourceType.COAL_CHP, 900.0, 26.0, 3_000_000_000.0, 30, e.state.gameHour, false))
        e.state.gameHour = (ordinalOf(2026, 12, 1) - BASE_ORDINAL_SEP1) * 24L
        e.advanceHours(1)
        assertEquals(0.0, e.state.today.energySales, 1e-9)
        assertEquals(0.0, offseasonDailyNetPerMW(SourceType.NUCLEAR), 1e-9)
        assertEquals(340.0, offseasonDailyNetPerMW(SourceType.GAS_CHP), 1e-9)
    }

    @Test
    fun acquiredSourceMovesOutOfInitialListAndIntoCards() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 10_000_000_000.0
        e.generateAcquireOffers(2027)
        val offer = e.state.acquireOffers.first()
        val sid = offer.sourceId
        assertTrue(sid >= 0)
        val def = e.catalog.source(sid)
        assertTrue(e.availableInitialSources().any { it.id == sid })
        // 模拟该热源此前已签外部购热合同
        e.state.sourceStates[sid] = SourceState(contracted = true, contractQtyGJ = 50_000.0, contractPrice = 30.0, lastSignYear = 2027, prepaidGJ = 20_000.0)
        val msg = e.buyOffer(offer.id)
        assertTrue(msg, msg.contains("收购成功"))
        val plant = e.state.ownedPlants.firstOrNull { it.acquired && it.sourceId == sid }
        assertNotNull(plant)
        assertEquals(true, plant!!.enabled)
        assertTrue(e.availableInitialSources().none { it.id == sid })
        assertTrue(e.state.acquireOffers.none { it.id == offer.id })
        assertNull(e.state.sourceStates[sid])
        assertEquals(def.maxAreaWan, e.ownedPlantMaxAreaWan(plant), 1e-9)
        assertEquals(def.name, e.ownedPlantDisplayName(plant))
    }

    @Test
    fun annualOffersExcludeAlreadyAcquiredSources() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 10_000_000_000.0
        e.generateAcquireOffers(2027)
        val bought = e.state.acquireOffers.first()
        val sid = bought.sourceId
        assertTrue(e.buyOffer(bought.id).contains("收购成功"))
        for (year in 2028..2030) {
            e.generateAcquireOffers(year)
            assertTrue("已收购热源不应再次成为 $year 年标的", e.state.acquireOffers.none { it.sourceId == sid })
        }
    }

    @Test
    fun disabledOwnedPlantStopsCapacityAndOffseasonSalesButKeepsCosts() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.gameHour = (ordinalOf(2027, 6, 1) - BASE_ORDINAL_SEP1) * 24L
        val capex = 12_000_000.0
        e.state.ownedPlants.add(OwnedPlant(99, 0, "测试建设热源", SourceType.COAL_BOILER, 100.0, 20.0, capex, 20, e.state.gameHour, false))
        val capBefore = e.totalCapacityMW()
        val offMsg = e.toggleOwnedPlant(99)
        assertTrue(offMsg, offMsg.contains("停用"))
        assertEquals(capBefore - 100.0, e.totalCapacityMW(), 1e-6)
        e.state.today.repair = 0.0
        e.state.today.depreciation = 0.0
        e.state.today.energySales = 0.0
        e.advanceHours(1)
        assertEquals(0.0, e.state.today.energySales, 1e-9)
        assertTrue(e.state.today.repair > 0.0)
        assertTrue(e.state.today.depreciation > 0.0)

        val onMsg = e.toggleOwnedPlant(99)
        assertTrue(onMsg, onMsg.contains("重新启用"))
        assertEquals(capBefore, e.totalCapacityMW(), 1e-6)
        e.state.today.energySales = 0.0
        e.advanceHours(1)
        assertTrue(e.state.today.energySales > 0.0)
    }

    @Test
    fun legacyAcquiredPlantInferredAndRemovedFromInitialList() {
        val c = ThermalCatalog.generate(1)
        val d = c.sourcesOfCity(0).first()
        val st = ThermalSaveState()
        st.heatingRateVersion = 2
        st.sourceStates[d.id] = SourceState(contracted = true, contractQtyGJ = 10_000.0, contractPrice = 20.0, lastSignYear = 2026, prepaidGJ = 5_000.0)
        st.ownedPlants.add(OwnedPlant(1, 0, "收购·${d.name}（收购标的）", d.type, d.capacityMW, d.unitCost, 1_000_000_000.0, 30, 0, true))
        st.acquireOffers.add(AcquireOffer(1, "${d.name}（收购标的）", d.type, d.capacityMW, d.unitCost, 100_000_000.0, 2026, 0))
        val e = ThermalEngine(c, st)
        val p = e.state.ownedPlants[0]
        assertEquals(d.id, p.sourceId)
        assertTrue(p.enabled)
        assertEquals(d.maxAreaWan, e.ownedPlantMaxAreaWan(p), 1e-9)
        assertNull(e.state.sourceStates[d.id])
        assertTrue(e.state.acquireOffers.none { it.sourceId == d.id })
        assertTrue(e.availableInitialSources().none { it.id == d.id })
    }

    @Test
    fun outsourceCatalogHasFourSecondaryCompaniesSmartDividendAndSeasonalCap() {
        val smart = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.SMART_NET].orEmpty()
        assertTrue(smart.size >= 7)
        assertTrue(smart.all { it.dividendRate > 0.0 && it.dividendRate <= 0.02 })

        val secondary = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.SECONDARY_BALANCE].orEmpty()
        val byVendor = secondary.groupBy { it.vendor }
        assertEquals(4, byVendor.size)
        assertTrue(byVendor.values.all { it.size >= 2 })
        assertTrue(secondary.all { it.heatSave > 0.0 && it.satisfactionBoost > 0.0 })

        val pipe = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.PIPE_MAINT].orEmpty()
        assertTrue(pipe.size >= 7)
        assertTrue(pipe.all { it.perSqmYear > 0.0 && it.perSqmYear < 0.5 })

        val seasonal = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.SEASONAL].orEmpty()
        assertTrue(seasonal.size >= 8)
        assertTrue(seasonal.all { it.seasonalStaff in 1..SEASONAL_STAFF_CAP })
        assertEquals(SEASONAL_STAFF_CAP, seasonal.maxOf { it.seasonalStaff })
        assertEquals(12, seasonal.first { it.id == "seasonal_std" }.seasonalStaff)
        assertEquals(20, seasonal.first { it.id == "seasonal_large" }.seasonalStaff)
        assertTrue(seasonal.filter { it.seasonalStaff >= 50 }.all { it.monthlyFee == it.seasonalStaff * 4500.0 })
    }

    @Test
    fun seasonalStaffTiersFollowPlanAndCapAt600() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val dec = (ordinalOf(2027, 12, 1) - BASE_ORDINAL_SEP1) * 24L + 12
        e.state.gameHour = dec
        val plan = OUTSOURCE_PLANS.first { it.id == "seasonal_600" }
        e.signOutsource(plan.id)
        assertEquals(600, e.seasonalStaffCount())
        assertEquals(2_700_000.0, e.planMonthlyCost(plan), 1e-9)

        val jun = (ordinalOf(2027, 6, 1) - BASE_ORDINAL_SEP1) * 24L + 12
        e.state.gameHour = jun
        assertEquals(0, e.seasonalStaffCount())
    }

    @Test
    fun smartNetDividendAccruesOnlyWhenDailyProfitIsPositive() {
        val plan = OUTSOURCE_PLANS.first { it.id == "smart_basic" }
        val dayEnd = (ordinalOf(2027, 6, 1) - BASE_ORDINAL_SEP1) * 24L + 23
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.outsource.remove(OutsourceType.INSPECTION.key)
        e.signOutsource(plan.id)
        e.state.gameHour = dayEnd
        e.state.today.income = 10_000_000.0
        val fixedHour = e.dailyOutsourceCost(false) / 24.0
        val cashBefore = e.state.cash
        e.advanceHours(1)
        val day = e.state.ledger.last()
        val dividend = day.outsource - fixedHour
        assertTrue("盈利日应计提盈利分红", dividend > 0.0)
        // 分红前利润 = 税后/费后日利润 + 分红
        val baseProfit = day.profit + dividend
        assertEquals(baseProfit * plan.dividendRate, dividend, 1e-3)
        assertEquals(baseProfit - dividend, day.profit, 1e-3)
        assertEquals(cashBefore + day.profit, e.state.cash, 1e-3)

        // 亏损日不分红，外包支出只含固定费用
        val e2 = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e2.initNewGame()
        e2.state.outsource.remove(OutsourceType.INSPECTION.key)
        e2.signOutsource(plan.id)
        e2.state.gameHour = dayEnd
        val fixedHour2 = e2.dailyOutsourceCost(false) / 24.0
        e2.advanceHours(1)
        val day2 = e2.state.ledger.last()
        assertTrue(day2.profit < 0.0)
        assertEquals(fixedHour2, day2.outsource, 1e-6)
    }

    @Test
    fun secondaryBalanceReducesPurchasedHeatIndependently() {
        fun setupEngine(): ThermalEngine {
            val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
            e.initNewGame()
            for (d in e.catalog.communities.take(10)) e.signCommunity(d.id)
            e.state.sourceStates[7] = SourceState(contracted = true, contractQtyGJ = 50_000_000.0, contractPrice = 20.0, lastSignYear = 2027)
            e.state.fuelSpotIndex = 1.0
            e.state.gameHour = (ordinalOf(2027, 12, 1) - BASE_ORDINAL_SEP1) * 24L + 12
            e.state.today.reset()
            return e
        }
        val base = setupEngine()
        base.advanceHours(1)
        val baseCost = base.state.today.heatCost
        assertTrue("基准购热成本应大于 0", baseCost > 0.0)

        val withSec = setupEngine()
        withSec.signOutsource("sec_hengliu_fine")
        withSec.advanceHours(1)
        val secPlan = OUTSOURCE_PLANS.first { it.id == "sec_hengliu_fine" }
        assertEquals(baseCost * (1.0 - secPlan.heatSave), withSec.state.today.heatCost, baseCost * 1e-6)
    }

    @Test
    fun callCenterCatalogHasFourNewCompaniesEachWithThreePlans() {
        val plans = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.CALL_CENTER].orEmpty()
        val newVendors = setOf("联信呼叫", "齐鲁热线", "云听智能", "民声管家")
        val byVendor = plans.filter { it.vendor in newVendors }.groupBy { it.vendor }
        assertEquals(4, byVendor.size)
        assertTrue(byVendor.values.all { it.size >= 3 })
        assertTrue(plans.any { it.id == "call_std" && it.billing == BillingMode.MONTHLY })
        assertTrue(plans.any { it.id == "call_prem" && it.billing == BillingMode.MONTHLY })
        val added = plans.filter { it.vendor in newVendors }
        assertTrue(added.all { it.billing == BillingMode.AREA && it.perSqmYear > 0.0 })
        assertTrue(added.all { it.payBoost > 0.0 && it.satisfactionBoost > 0.0 })
        assertEquals(plans.size, plans.map { it.id }.toSet().size)
    }

    @Test
    fun callCenterBoostRaisesEffectiveRateAndCapsAt985() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val taken = e.state.communityStates.values.first { !it.isUntaken }
        val untaken = e.state.communityStates.values.first { it.isUntaken }
        taken.collectionRate = 0.90
        untaken.payRatio = 0.80
        untaken.rebateRate = 0.05
        assertEquals(0.90, e.communityEffectiveRate(taken), 1e-9)
        assertEquals(0.80 * 0.95, e.communityEffectiveRate(untaken), 1e-9)

        e.signOutsource("call_lianxin_basic") // +0.06 个百分点
        assertEquals(0.9006, e.communityEffectiveRate(taken), 1e-9)
        assertEquals(0.8006 * 0.95, e.communityEffectiveRate(untaken), 1e-9)

        e.signOutsource("call_lianxin_onsite") // +0.21 个百分点，封顶 98.5%
        taken.collectionRate = 0.984
        untaken.payRatio = 0.984
        assertEquals(0.985, e.communityEffectiveRate(taken), 1e-9)
        assertEquals(0.985 * 0.95, e.communityEffectiveRate(untaken), 1e-9)
    }

    @Test
    fun callCenterAreaPlanCostIsCoveredByCollectionUplift() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        for (s in e.state.communityStates.values) s.heatingRate = 0.85
        val plan = OUTSOURCE_PLANS.first { it.id == "call_lianxin_std" }
        e.signOutsource(plan.id)
        val monthly = e.signedUsableArea() * plan.perSqmYear / 12.0
        assertEquals(monthly, e.planMonthlyCost(plan), 1e-6)
        val annualFee = monthly * 12.0
        val annualReceivable = e.state.communityStates.entries.sumOf { (id, s) ->
            e.communityReceivable(e.catalog.community(id), s)
        }
        val uplift = annualReceivable * plan.payBoost
        assertTrue("回访催缴年收益应覆盖年费", uplift > annualFee)
    }

    @Test
    fun thermalEntryVisibleFromBasicLicense() {
        assertTrue(AccessPolicy.allows(LicenseLevel.BASIC, LicenseFeature.THERMAL_ENTRY))
        assertTrue(AccessPolicy.allows(LicenseLevel.STANDARD, LicenseFeature.THERMAL_ENTRY))
        assertTrue(AccessPolicy.allows(LicenseLevel.PRO, LicenseFeature.THERMAL_ENTRY))
        assertTrue(AccessPolicy.allows(LicenseLevel.DEVELOPER, LicenseFeature.THERMAL_ENTRY))
        assertTrue(AccessPolicy.allows(LicenseLevel.OWNER, LicenseFeature.THERMAL_ENTRY))
    }

    @Test
    fun inspectionCopyAndOutsourceVendorsUseJichai() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        assertEquals("自建稽查", e.inspectSourceLabel(0))
        assertEquals("外包稽查", e.inspectSourceLabel(1))
        assertEquals("不稽查", e.inspectSourceLabel(2))
        assertEquals("稽查外包", OutsourceType.INSPECTION.label)
        val plans = OUTSOURCE_PLANS_BY_TYPE[OutsourceType.INSPECTION].orEmpty()
        assertTrue(plans.isNotEmpty())
        assertTrue(plans.none { it.vendor.contains("督察") || it.planName.contains("督察") || it.desc.contains("督察") })
        assertTrue(plans.any { it.vendor == "安盾稽查" })
        assertTrue(plans.any { it.vendor == "恒信稽查" })
        assertTrue(e.state.logs.any { it.text.contains("稽查") })
        assertTrue(e.state.logs.none { it.text.contains("督察") })
    }

    @Test
    fun batchSignSkipsSignedDeduplicatesAndWritesSingleLog() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 1_000_000_000.0
        val unsigned = e.catalog.communities.filter { !e.isSigned(it.id) }.take(5)
        val already = e.state.communityStates.keys.first()
        val ids = unsigned.map { it.id } + already + unsigned.first().id
        val expectedCost = unsigned.sumOf { e.connectionFee(it) }
        val logsBefore = e.state.logs.size
        val res = e.batchExecute(CommunityBatchOp.SIGN, ids)
        assertTrue(res.ok)
        assertEquals(5, res.successIds.size)
        assertEquals(1, res.skipped.size)
        assertEquals(already, res.skipped[0].first)
        assertEquals("已签约", res.skipped[0].second)
        assertEquals(expectedCost, res.spent, 1e-6)
        assertTrue(unsigned.all { e.isSigned(it.id) })
        assertEquals(logsBefore + 1, e.state.logs.size)
        assertTrue(e.state.logs.last().text.contains("批量签约：成功 5 个小区"))
    }

    @Test
    fun batchSpendInsufficientFundsLeavesEverythingUntouched() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        val targets = e.catalog.communities.filter { !e.isSigned(it.id) }.take(2).map { it.id }
        e.state.cash = 1.0
        e.state.debt = e.state.creditLimit
        val logsBefore = e.state.logs.size
        val res = e.batchExecute(CommunityBatchOp.SIGN, targets)
        assertTrue(!res.ok)
        assertEquals(0, res.successIds.size)
        assertEquals(0.0, res.spent, 1e-9)
        assertTrue(res.message.contains("整批未执行"))
        assertEquals(1.0, e.state.cash, 1e-9)
        assertEquals(e.state.creditLimit, e.state.debt, 1e-9)
        assertTrue(targets.none { e.isSigned(it) })
        assertEquals(logsBefore, e.state.logs.size)
    }

    @Test
    fun batchTakeoverAndUtilityEligibilityTransfers() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 1_000_000_000.0
        val ids = e.catalog.communities.filter { !e.isSigned(it.id) }.take(3).map { it.id }
        val signRes = e.batchExecute(CommunityBatchOp.SIGN, ids)
        assertTrue(signRes.ok)
        val (a, b, c) = Triple(ids[0], ids[1], ids[2])
        val sa = e.state.communityStates[a]!!
        val sb = e.state.communityStates[b]!!
        val sc = e.state.communityStates[c]!!
        // 接管：一个已接管初始小区应被跳过
        val initialTaken = e.state.communityStates.entries.first { it.value.isTaken }.key
        val takeRes = e.batchExecute(CommunityBatchOp.TAKEOVER, listOf(a, b, initialTaken))
        assertTrue(takeRes.ok)
        assertEquals(2, takeRes.successIds.size)
        assertEquals("已接管", takeRes.skipped.single().second)
        assertTrue(sa.isTaken && sb.isTaken && sc.isUntaken)

        // 协商水电资格
        sa.water = 0; sa.elec = 0; sa.friendliness = 60.0
        sb.water = 2; sb.elec = 2
        sc.water = 1; sc.elec = 1
        val dr = e.catalog.community(a)
        val wr = e.batchExecute(CommunityBatchOp.WATER_ELIGIBILITY, listOf(a, b, c))
        assertTrue(wr.ok)
        assertEquals(listOf(a), wr.successIds)
        assertEquals(e.negotiateWaterCost(dr), wr.spent, 1e-6)
        assertEquals(1, sa.water)
        assertEquals(58.0, sa.friendliness, 1e-9)
        assertEquals("水已过户", wr.skipped[0].second)
        assertEquals("已具备水过户资格", wr.skipped[1].second)
        val er = e.batchExecute(CommunityBatchOp.ELEC_ELIGIBILITY, listOf(a, b, c))
        assertTrue(er.ok)
        assertEquals(listOf(a), er.successIds)
        assertEquals(1, sa.elec)
        assertEquals(56.0, sa.friendliness, 1e-9)
        assertEquals("电已过户", er.skipped[0].second)
        assertEquals("已具备电过户资格", er.skipped[1].second)

        // 办理过户：已在办理中的再次批量应跳过
        val wtr = e.batchExecute(CommunityBatchOp.WATER_TRANSFER, listOf(a, b))
        assertTrue(wtr.ok)
        assertEquals(listOf(a), wtr.successIds)
        assertTrue(sa.waterPendingHour > e.state.gameHour)
        assertEquals("水已过户", wtr.skipped.single().second)
        val wtr2 = e.batchExecute(CommunityBatchOp.WATER_TRANSFER, listOf(a))
        assertTrue(!wtr2.ok)
        assertEquals("水过户办理中", wtr2.skipped.single().second)
        val etr = e.batchExecute(CommunityBatchOp.ELEC_TRANSFER, listOf(a, b))
        assertTrue(etr.ok)
        assertEquals(listOf(a), etr.successIds)
        assertTrue(sa.elecPendingHour > e.state.gameHour)
        assertEquals("电已过户", etr.skipped.single().second)
    }

    @Test
    fun batchPriceAdjustmentsRespectTargetsFloorsAndFriendliness() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 1_000_000_000.0
        val ids = e.catalog.communities.filter { !e.isSigned(it.id) }.take(6).map { it.id }
        assertTrue(e.batchExecute(CommunityBatchOp.SIGN, ids).ok)
        val a = e.state.communityStates[ids[0]]!!
        val b = e.state.communityStates[ids[1]]!!
        val c = e.state.communityStates[ids[2]]!!
        val d = e.state.communityStates[ids[3]]!!
        // 水价：4.50 → 3.80 共 7 步
        a.water = 0; a.waterPrice = 4.50; a.friendliness = 60.0
        b.water = 1; b.waterPrice = 3.80; b.friendliness = 60.0
        c.water = 2; c.waterPrice = 4.50; c.friendliness = 60.0
        d.water = 0; d.waterPrice = 3.20; d.friendliness = 60.0
        val wr = e.batchExecute(CommunityBatchOp.WATER_PRICE, ids.take(4), CommunityBatchParams(waterTarget = 3.80))
        assertTrue(wr.ok)
        assertEquals(listOf(ids[0]), wr.successIds)
        assertEquals(3.80, a.waterPrice, 1e-6)
        assertEquals(53.0, a.friendliness, 1e-9)
        assertEquals(listOf("当前水价不高于目标价", "水已过户", "水价已到协商底价 3.20 元/m³"), wr.skipped.map { it.second })

        // 电价：0.78 → 0.68 共 5 步
        val p = e.state.communityStates[ids[2]]!!
        val q = e.state.communityStates[ids[3]]!!
        val r = e.state.communityStates[ids[4]]!!
        p.elec = 0; p.elecPrice = 0.78; p.friendliness = 60.0
        q.elec = 0; q.elecPrice = 0.60; q.friendliness = 60.0
        r.elec = 2; r.elecPrice = 0.78; r.friendliness = 60.0
        val er = e.batchExecute(CommunityBatchOp.ELEC_PRICE, listOf(ids[2], ids[3], ids[4]), CommunityBatchParams(elecTarget = 0.68))
        assertTrue(er.ok)
        assertEquals(listOf(ids[2]), er.successIds)
        assertEquals(0.68, p.elecPrice, 1e-6)
        assertEquals(55.0, p.friendliness, 1e-9)
        assertEquals(listOf("电价已到协商底价 0.60 元/kWh", "电已过户"), er.skipped.map { it.second })

        // 管理返还：5% → 8%，友好度 +1.5；已接管跳过
        r.takeover = 1
        q.rebateRate = 0.05; q.friendliness = 60.0
        val rb = e.batchExecute(CommunityBatchOp.REBATE, listOf(ids[3], ids[4]), CommunityBatchParams(rebateTargetPct = 8))
        assertTrue(rb.ok)
        assertEquals(listOf(ids[3]), rb.successIds)
        assertEquals(0.08, q.rebateRate, 1e-9)
        assertEquals(61.5, q.friendliness, 1e-9)
        assertEquals("已接管小区无管理返还", rb.skipped.single().second)
        val rb2 = e.batchExecute(CommunityBatchOp.REBATE, listOf(ids[3]), CommunityBatchParams(rebateTargetPct = 3))
        assertTrue(rb2.ok)
        assertEquals(0.03, q.rebateRate, 1e-9)
        assertEquals(59.0, q.friendliness, 1e-9)
    }

    @Test
    fun batchVoltageAndInspectionPlanAdjustments() {
        val e = ThermalEngine(ThermalCatalog.generate(1), ThermalSaveState())
        e.initNewGame()
        e.state.cash = 1_000_000_000.0
        val ids = e.catalog.communities.filter { !e.isSigned(it.id) }.take(4).map { it.id }
        assertTrue(e.batchExecute(CommunityBatchOp.SIGN, ids).ok)
        val (a, b, c, d) = ids
        val sa = e.state.communityStates[a]!!
        val sb = e.state.communityStates[b]!!
        val sc = e.state.communityStates[c]!!
        sa.elec = 2; sa.hvUpgraded = false
        sb.elec = 1; sb.hvUpgraded = false
        sc.elec = 2; sc.hvUpgraded = true
        val cashBefore = e.state.cash
        val unsigned = e.catalog.communities.first { !e.isSigned(it.id) }.id
        val vr = e.batchExecute(CommunityBatchOp.VOLTAGE, listOf(a, b, c, unsigned))
        assertTrue(vr.ok)
        assertEquals(listOf(a), vr.successIds)
        assertEquals(200_000.0, vr.spent, 1e-9)
        assertTrue(sa.hvUpgraded)
        assertEquals(cashBefore - 200_000.0, e.state.cash, 1e-6)
        assertEquals(listOf("需先完成电过户", "已增容至 1kV 以上", "未签约"), vr.skipped.map { it.second })

        // 稽查方案：来源/频次可分别调整，未选择或无需调整均不执行
        for (id in ids) {
            val s = e.state.communityStates[id]!!
            s.inspectSource = 1; s.inspectFreq = 1
        }
        val logsBefore = e.state.logs.size
        val ir = e.batchExecute(CommunityBatchOp.INSPECT_PLAN, listOf(a, b, unsigned), CommunityBatchParams(inspectSource = 2))
        assertTrue(ir.ok)
        assertEquals(listOf(a, b), ir.successIds)
        assertEquals(2, sa.inspectSource)
        assertEquals(1, sa.inspectFreq)
        assertEquals(2, sb.inspectSource)
        assertEquals("未签约", ir.skipped.single().second)
        assertEquals(logsBefore + 1, e.state.logs.size)
        assertTrue(e.state.logs.last().text.contains("不稽查 / 频次不变"))

        val ir2 = e.batchExecute(CommunityBatchOp.INSPECT_PLAN, listOf(a), CommunityBatchParams(inspectFreq = 3))
        assertTrue(ir2.ok)
        assertEquals(2, sa.inspectSource)
        assertEquals(3, sa.inspectFreq)
        val same = e.batchExecute(CommunityBatchOp.INSPECT_PLAN, listOf(a), CommunityBatchParams(inspectSource = 2))
        assertTrue(!same.ok)
        assertEquals("稽查方案无需调整", same.skipped.single().second)
        val none = e.batchExecute(CommunityBatchOp.INSPECT_PLAN, listOf(a), CommunityBatchParams())
        assertTrue(!none.ok)
        assertEquals("未选择要调整的稽查项", none.skipped.single().second)
        assertTrue(e.state.communityStates[d]!!.inspectFreq == 1)
    }
}
