package com.example.a666.game.thermal

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 小区批量操作类型 */
enum class CommunityBatchOp(val label: String) {
    SIGN("签约"),
    TAKEOVER("协商接管"),
    WATER_ELIGIBILITY("协商水过户资格"),
    ELEC_ELIGIBILITY("协商电过户资格"),
    WATER_TRANSFER("办理水过户"),
    ELEC_TRANSFER("办理电过户"),
    WATER_PRICE("水价协商"),
    ELEC_PRICE("电价协商"),
    REBATE("管理返还调整"),
    VOLTAGE("变压器扩容"),
    INSPECT_PLAN("调整稽查方案")
}

/** 批量操作的参数（仅对应操作读取相关字段；稽查来源/频次为 null 表示保持不变） */
data class CommunityBatchParams(
    val waterTarget: Double = 3.20,
    val elecTarget: Double = 0.60,
    val rebateTargetPct: Int = 5,
    val inspectSource: Int? = null,
    val inspectFreq: Int? = null
)

data class CommunityBatchResult(
    val ok: Boolean,
    val op: CommunityBatchOp,
    val successIds: List<Int>,
    val skipped: List<Pair<Int, String>>,
    val spent: Double,
    val message: String
)

/** 单个小区的可变状态（只保存已签约/已触碰的小区；未签约小区直接用目录数据） */
data class CommunityState(
    var takeover: Int = 0,          // 0 未接管（物业代收代缴） 1 已接管（直接收费）
    var water: Int = 0,             // 0 未过户 1 可过户 2 已过户
    var elec: Int = 0,
    var waterPrice: Double = 4.5,
    var elecPrice: Double = 0.78,
    var rebateRate: Double = 0.05,
    var payRatio: Double = 0.80,    // 未接管：物业上缴热费比例
    var collectionRate: Double = 0.92, // 已接管：热费收缴率
    var areaVerify: Double = 0.88,  // 面积核验合格率
    var friendliness: Double = 60.0,
    var heatingRate: Double = 0.8,
    var inspectSource: Int = 1,     // 0 自建稽查 1 外包稽查 2 不稽查
    var inspectFreq: Int = 1,       // 0 关闭 1 每月 2 每半月 3 每周
    var nextInspectHour: Long = -1,
    var waterPendingHour: Long = -1,
    var elecPendingHour: Long = -1,
    var hvUpgraded: Boolean = false,
    var satisfied: Double = 90.0,
    var complaints: Int = 0,
    var collectedThisSeason: Double = 0.0, // 本季已收热费（按缴费节奏逐时入账 + 稽查追缴）
    var heatingEffectOffset: Double = 0.0, // 历年暖气效果累计偏移（小数，如 +0.02 = +2 个百分点）
    var seasonTempSum: Double = 0.0,       // 本季供暖小时实际室温累计
    var seasonHeatHours: Int = 0,          // 本季累计供暖小时数
    var lastSeasonAvgTemp: Double = 0.0,   // 上一季平均室温（0 表示无数据）
    var lastSeasonRateDelta: Double = 0.0  // 上一季结算带来的用暖率年度调整（小数）
) {
    val isTaken: Boolean get() = takeover == 1
    val isUntaken: Boolean get() = takeover == 0
}

data class SourceState(
    var contracted: Boolean = false,
    var contractQtyGJ: Double = 0.0,
    var contractPrice: Double = 0.0,
    var lastSignYear: Int = 0,
    var prepaidGJ: Double = 0.0
)

data class OwnedPlant(
    val id: Int,
    val cityIndex: Int,
    val name: String,
    val type: SourceType,
    val capacityMW: Double,
    val unitCost: Double,
    val capex: Double,
    val lifeYears: Int,
    val builtHour: Long,
    val acquired: Boolean,
    val sourceId: Int = -1,
    val enabled: Boolean = true
)

data class BuildProject(
    val buildId: String,
    val cityIndex: Int,
    val name: String,
    val startedHour: Long,
    val finishHour: Long,
    val capex: Double
)

data class AcquireOffer(
    val id: Int,
    val sourceName: String,
    val type: SourceType,
    val capacityMW: Double,
    val unitCost: Double,
    val price: Double,
    val year: Int,
    val cityIndex: Int,
    val sourceId: Int = -1
)

data class PendingEvent(
    val eventId: String,
    val year: Int,
    val title: String,
    val body: String,
    val optA: String,
    val optB: String
)

data class DayLedger(
    val dayKey: String,
    val gameDay: Long,
    val income: Double,
    val heatCost: Double,
    val utility: Double,
    val labor: Double,
    val outsource: Double,
    val repair: Double,
    val depreciation: Double,
    val tax: Double,
    val interest: Double,
    val other: Double,
    val profit: Double,
    val energySales: Double = 0.0
)

data class LogEntry(val gameHour: Long, val text: String)

class TodayAcc {
    var income: Double = 0.0
    var energySales: Double = 0.0
    var heatCost: Double = 0.0
    var utility: Double = 0.0
    var labor: Double = 0.0
    var outsource: Double = 0.0
    var repair: Double = 0.0
    var depreciation: Double = 0.0
    var tax: Double = 0.0
    var interest: Double = 0.0
    var other: Double = 0.0
    fun reset() {
        income = 0.0; energySales = 0.0; heatCost = 0.0; utility = 0.0; labor = 0.0; outsource = 0.0
        repair = 0.0; depreciation = 0.0; tax = 0.0; interest = 0.0; other = 0.0
    }
}

/** 热力公司模拟器全部可变状态（纯 Kotlin，可被保存/还原） */
class ThermalSaveState {
    var gameHour: Long = START_GAME_HOUR
    var pendingRealMs: Long = 0L
    var lastRealMs: Long = 0L
    /** 全局加速倍率（仅允许 1/2/4/… 档位，受当前 Key 级别限制） */
    var speed: Int = 1
    var cash: Double = 20_000_000.0
    var debt: Double = 0.0
    var creditLimit: Double = 50_000_000.0
    var reputation: Double = 62.0
    var welfareStage: Int = 0
    var housingPct: Double = 6.0
    var annuityPct: Double = 2.0
    var cityCount: Int = 1
    var fuelIndex: Double = 1.0
    var fuelSpotIndex: Double = 1.0
    /** 全公司供暖调控：室温下限（12.0–28.0℃，步进 0.1℃） */
    var roomTempMin: Double = ROOM_TEMP_MIN_DEFAULT
    var coldSnapUntilHour: Long = 0L
    var coldSnapDrop: Double = 0.0
    var coldPrepUntilHour: Long = 0L
    var lastEventKey: String = ""
    var pendingEvent: PendingEvent? = null
    var communityStates: MutableMap<Int, CommunityState> = HashMap()
    /** 用暖率口径版本：0=旧 60%–93%，1=15%–95%，2=暖气效果年度反馈 + 累计偏移 */
    var heatingRateVersion: Int = 0
    var sourceStates: MutableMap<Int, SourceState> = HashMap()
    var ownedPlants: MutableList<OwnedPlant> = ArrayList()
    var buildProjects: MutableList<BuildProject> = ArrayList()
    var acquireOffers: MutableList<AcquireOffer> = ArrayList()
    var staff: MutableMap<String, Int> = HashMap()
    var outsource: MutableMap<String, String> = HashMap()
    var ledger: MutableList<DayLedger> = ArrayList()
    var logs: MutableList<LogEntry> = ArrayList()
    var nextOwnedId: Int = 1
    var nextOfferId: Int = 1
    var today: TodayAcc = TodayAcc()
    var seasonIncome: Double = 0.0
    var seasonEnergySales: Double = 0.0
    var seasonHeatCost: Double = 0.0
    var seasonUtility: Double = 0.0
    var seasonLabor: Double = 0.0
    var seasonOutsource: Double = 0.0
    var seasonRepair: Double = 0.0
    var seasonDepreciation: Double = 0.0
    var seasonTax: Double = 0.0
    var seasonInterest: Double = 0.0
    var seasonOther: Double = 0.0
    var lastHourHeatGJ: Double = 0.0
    var seasonHeatGJ: Double = 0.0
    var lastSeasonSummaryYear: Int = 0
    var lastYearOffers: Int = 0
    var lifetimeIncome: Double = 0.0
    var lifetimeProfit: Double = 0.0
    var offlineNote: String = ""
}

/** 热源调度选项（用于成本排序） */
private data class SupplyOption(
    val sourceId: Int?, val plantId: Int?, val name: String, val cost: Double,
    val availableGJ: Double, val external: Boolean, val isSpot: Boolean = false,
    val prepaid: Boolean = false
) {
    /** 调度分档：已预付合同(0) → 未预付合同余量(1) → 自有热源与现货(2)。 */
    val tier: Int get() = when {
        prepaid -> 0
        external && !isSpot -> 1
        else -> 2
    }
}

class ThermalEngine(
    var catalog: ThermalCatalog,
    val state: ThermalSaveState
) {
    private var inspecting = false

    init {
        syncSelfBuiltPlantCosts()
        syncHeatingRateVersion()
        syncAcquiredSources()
    }

    /** 旧档已收购热源识别：补齐 sourceId，移出初始热源列表，终止同名外部合同并清理失效待收购标的。 */
    private fun syncAcquiredSources() {
        for (i in state.ownedPlants.indices) {
            val p = state.ownedPlants[i]
            if (p.acquired && p.sourceId < 0) {
                val sid = inferSourceIdFromOwnedName(p.name)
                if (sid >= 0) state.ownedPlants[i] = p.copy(sourceId = sid)
            }
        }
        for (i in state.acquireOffers.indices) {
            val o = state.acquireOffers[i]
            if (o.sourceId < 0) {
                val sid = inferSourceIdFromOfferName(o.sourceName, o.cityIndex)
                if (sid >= 0) state.acquireOffers[i] = o.copy(sourceId = sid)
            }
        }
        val acquired = acquiredSourceIds()
        if (acquired.isNotEmpty()) {
            state.acquireOffers.removeAll { resolveOfferSourceId(it) in acquired }
            for (id in acquired) state.sourceStates.remove(id)
        }
    }

    private fun inferSourceIdFromOfferName(name: String, cityIndex: Int): Int {
        val base = name.removeSuffix("（收购标的）")
        return catalog.sources.firstOrNull { it.name == base && it.cityIndex == cityIndex }?.id
            ?: catalog.sources.firstOrNull { it.name == base }?.id
            ?: -1
    }

    private fun inferSourceIdFromOwnedName(name: String): Int {
        val base = name.removePrefix("收购·").removeSuffix("（收购标的）")
        return catalog.sources.firstOrNull { it.name == base }?.id ?: -1
    }

    private fun resolveOfferSourceId(o: AcquireOffer): Int =
        if (o.sourceId >= 0) o.sourceId else inferSourceIdFromOfferName(o.sourceName, o.cityIndex)

    /** 已被收购的初始热源 id 集合（按 archive 记录推断，兼容旧档） */
    fun acquiredSourceIds(): Set<Int> {
        val out = HashSet<Int>()
        for (p in state.ownedPlants) {
            if (!p.acquired) continue
            val sid = if (p.sourceId >= 0) p.sourceId else inferSourceIdFromOwnedName(p.name)
            if (sid >= 0) out.add(sid)
        }
        return out
    }

    /** 初始热源列表中尚未被收购的热源 */
    fun availableInitialSources(): List<SourceDef> {
        val acquired = acquiredSourceIds()
        return catalog.sources.filter { it.id !in acquired }
    }

    /** 展示名称：旧档名称中的「自建」显示为「建设」，收购热源去掉内部前后缀 */
    fun ownedPlantDisplayName(p: OwnedPlant): String {
        val base = p.name.replace("自建", "建设")
        return if (p.acquired) base.removePrefix("收购·").removeSuffix("（收购标的）") else base
    }

    /** 自有热源可供面积：收购热源按原热源目录，建设热源按建设类型目录 */
    fun ownedPlantMaxAreaWan(p: OwnedPlant): Double {
        val sid = if (p.sourceId >= 0) p.sourceId else if (p.acquired) inferSourceIdFromOwnedName(p.name) else -1
        catalog.sources.firstOrNull { it.id == sid }?.let { return it.maxAreaWan }
        return BUILD_TYPES.firstOrNull { it.type == p.type }?.maxAreaWan ?: 0.0
    }

    /** 已建成的自建热源自动同步到最新自建单位成本表；收购热源保持原成本 */
    private fun syncSelfBuiltPlantCosts() {
        for (i in state.ownedPlants.indices) {
            val p = state.ownedPlants[i]
            if (p.acquired) continue
            val bt = BUILD_TYPES.firstOrNull { it.type == p.type } ?: continue
            if (p.unitCost != bt.unitCost) state.ownedPlants[i] = p.copy(unitCost = bt.unitCost)
        }
    }

    /** 旧档用暖率迁移：
     *  v0→v1：按新基础区间（15%–95%）与当前口碑重算已签约小区；
     *  v1→v2：保留当前用暖率，换算为暖气效果累计偏移（年度反馈新口径）。 */
    private fun syncHeatingRateVersion() {
        if (state.heatingRateVersion >= 2) return
        if (state.heatingRateVersion < 1) {
            for ((id, s) in state.communityStates) {
                val d = catalog.community(id)
                s.heatingEffectOffset = 0.0
                s.heatingRate = (d.heatingRate + (state.reputation - 60.0) * 0.001).coerceIn(0.05, 1.0)
            }
        } else {
            for ((id, s) in state.communityStates) {
                val d = catalog.community(id)
                val baseRate = d.heatingRate + (state.reputation - 60.0) * 0.001
                s.heatingEffectOffset = (s.heatingRate - baseRate).coerceIn(-0.95, 0.95)
            }
        }
        state.heatingRateVersion = 2
    }

    /** 全公司热负荷系数：室温下限相对 18℃ 每 ±1℃，热负荷 ±4% */
    fun roomTempHeatFactor(): Double = roomTempHeatFactor(state.roomTempMin)

    /** 设置室温下限：统一夹取 12.0–28.0℃ 并按 0.1℃ 取整 */
    fun setRoomTempMin(value: Double): String {
        val clamped = clampRoomTempMin(value)
        val changed = abs(clamped - state.roomTempMin) > 1e-9
        state.roomTempMin = clamped
        if (changed) {
            log("室温下限调整为 ${String.format("%.1f", clamped)}℃（热负荷系数 ${String.format("%.3f", roomTempHeatFactor())}，满供目标室温 ${String.format("%.1f", clamped + ROOM_TEMP_FULL_SUPPLY_MARGIN)}℃）。")
        }
        val boundNote = when {
            value < ROOM_TEMP_MIN_LOW - 1e-9 -> "（已按 ${String.format("%.1f", ROOM_TEMP_MIN_LOW)}℃ 下限调整）"
            value > ROOM_TEMP_MIN_HIGH + 1e-9 -> "（已按 ${String.format("%.1f", ROOM_TEMP_MIN_HIGH)}℃ 上限调整）"
            else -> ""
        }
        return "室温下限已应用为 ${String.format("%.1f", clamped)}℃$boundNote"
    }

    /** 单小区实际室温：有效供热 = 全系统可供比例 ×（未接管再乘核定送热系数 k） */
    private fun roomTempFor(s: CommunityState, k: Double, suppliedFraction: Double): Double {
        val effective = (suppliedFraction * (if (s.isUntaken) k else 1.0)).coerceIn(0.0, 1.0)
        return state.roomTempMin + ROOM_TEMP_FULL_SUPPLY_MARGIN - (1.0 - effective) * ROOM_TEMP_SUPPLY_DROP_C
    }

    /** 界面展示用：按当前天气/热源能力估算该小区实际室温 */
    fun communityRoomTemp(d: CommunityDef, s: CommunityState): Double {
        val need = peakDemandMW()
        val cap = totalCapacityMW()
        val suppliedFraction = if (need <= 0.0) 1.0 else (cap / need).coerceIn(0.0, 1.0)
        return roomTempFor(s, planHeatFactor(s), suppliedFraction)
    }

    /** 年度用暖率调整（百分点）：季均温相对 19℃ 每 ±1℃ 调整 ±1 个百分点，最多 ±5 */
    fun rateDeltaPpForTemp(avgTemp: Double): Double =
        (avgTemp - HEATING_RATE_NEUTRAL_TEMP).coerceIn(-HEATING_RATE_MAX_DELTA_PP, HEATING_RATE_MAX_DELTA_PP)

    /** 界面展示用：已签约小区本季累计平均室温（无数据返回 null） */
    fun seasonAvgRoomTemp(): Double? {
        var sum = 0.0
        var hours = 0
        for (s in state.communityStates.values) {
            sum += s.seasonTempSum
            hours += s.seasonHeatHours
        }
        return if (hours > 0) sum / hours else null
    }

    /** 11/15 年度结算：按上一季平均室温累计调整用暖率，并清零本季累计数据 */
    private fun rollHeatingRateForNewSeason(d: CommunityDef, s: CommunityState) {
        val avgTemp = if (s.seasonHeatHours > 0) s.seasonTempSum / s.seasonHeatHours else 0.0
        if (s.seasonHeatHours >= HEATING_RATE_EVAL_MIN_HOURS) {
            val deltaPp = rateDeltaPpForTemp(avgTemp)
            s.heatingEffectOffset = (s.heatingEffectOffset + deltaPp / 100.0).coerceIn(-0.95, 0.95)
            s.lastSeasonAvgTemp = avgTemp
            s.lastSeasonRateDelta = deltaPp / 100.0
        } else {
            s.lastSeasonAvgTemp = avgTemp
            s.lastSeasonRateDelta = 0.0
        }
        s.heatingRate = (d.heatingRate + (state.reputation - 60.0) * 0.001 + s.heatingEffectOffset).coerceIn(0.05, 1.0)
        s.seasonTempSum = 0.0
        s.seasonHeatHours = 0
    }

    // ─── 基础查询 ─────────────────────────────────────────────────

    val date: GameDate get() = dateOf(state.gameHour)
    val temperature: Double get() = temperatureAt(state.gameHour / 24, date.hour, state.coldSnapUntilHour, state.coldSnapDrop)

    fun activeIds(): List<Int> = state.communityStates.keys.toList()
    fun activeCount(): Int = state.communityStates.size
    fun signedUsableArea(): Double = activeIds().sumOf { catalog.community(it).heatingArea }
    fun activeWarmArea(): Double = activeIds().sumOf { id ->
        val d = catalog.community(id); val s = state.communityStates[id]!!
        d.heatingArea * s.heatingRate
    }
    fun activeAreaWan(): Double = signedUsableArea() / 10_000.0
    /** 在供小区采暖末端构成（按计费供暖面积加权，顺序 暖气片/水地暖/风机盘管/热风） */
    fun activeHeatingModeShares(): DoubleArray {
        val out = DoubleArray(4)
        var total = 0.0
        for (id in activeIds()) {
            val d = catalog.community(id)
            val a = d.heatingArea
            if (a <= 0.0) continue
            total += a
            out[0] += a * d.radiatorShare
            out[1] += a * d.floorShare
            out[2] += a * d.fanCoilShare
            out[3] += a * d.warmAirShare
        }
        if (total > 0.0) for (i in 0..3) out[i] /= total
        return out
    }
    fun activeModeHeatFactor(): Double {
        val shares = activeHeatingModeShares()
        var v = 0.0
        for (i in HeatingMode.values().indices) v += shares[i] * HeatingMode.values()[i].heatFactor
        return v
    }

    fun staffCount(): Int = state.staff.values.sum()
    fun effectiveStaff(): Int = staffCount() + seasonalStaffCount()
    fun seasonalStaffCount(): Int {
        if (!date.isHeatingSeason) return 0
        val p = outsourcePlan(OutsourceType.SEASONAL) ?: return 0
        return p.seasonalStaff.coerceIn(0, SEASONAL_STAFF_CAP)
    }
    fun requiredStaff(): Double = 10.0 + activeAreaWan() / 30.0
    fun staffingRatio(): Double = (effectiveStaff() / requiredStaff().coerceAtLeast(1.0)).coerceIn(0.0, 2.0)

    // ─── 福利与岗位加成 ───────────────────────────────────────────

    /** 福利档位带来的热费收益加成：按档位递增，公积金/年金比例提高可继续放大，封顶 +15% */
    fun welfareRevenueBonus(): Double {
        var b = when (state.welfareStage) {
            0 -> 0.0
            1 -> 0.02
            2 -> 0.05
            else -> 0.08
        }
        if (state.welfareStage >= 2) {
            b += (state.housingPct.coerceIn(5.0, 12.0) - 5.0) * 0.005
        }
        if (state.welfareStage >= 3) {
            b += (state.annuityPct.coerceIn(2.0, 8.0) - 2.0) * 0.005
        }
        return b.coerceAtMost(0.15)
    }

    private fun staffBonusSum(selector: (PositionBonus) -> Double): Double =
        state.staff.entries.sumOf { (k, n) ->
            n.coerceAtLeast(0) * selector(POSITION_BONUS[k] ?: PositionBonus())
        }

    /** 在岗岗位提供的按薪热费收益加成（按当前值 1/3 落地） */
    fun positionSalaryRevenueBonus(): Double =
        state.staff.entries.sumOf { (k, n) ->
            n.coerceAtLeast(0) * salaryLinkedRevenueBonus(POSITION_MAP[k]?.salary ?: 0.0)
        }
    /** 在岗岗位提供的热费收益加成 = 按薪基础收益 + 岗位专项收益（均为原值的 1/3），不设上限 */
    fun positionRevenueBonus(): Double =
        positionSalaryRevenueBonus() + staffBonusSum { it.revenue } * POSITION_REVENUE_BONUS_SCALE
    /** 在岗岗位提供的购热成本节省（1.5 倍），不设上限（结算时成本系数最低按 0 计） */
    fun positionHeatCostSave(): Double = staffBonusSum { it.heatCostSave } * POSITION_HEAT_COST_SAVE_MULT
    /** 在岗岗位提供的管网热损降低（1.3 倍），不设上限 */
    fun positionHeatLossSave(): Double = staffBonusSum { it.heatLossSave } * POSITION_HEAT_LOSS_SAVE_MULT
    /** 在岗岗位提供的水电成本节省（1.4 倍），不设上限（结算时成本系数最低按 0 计） */
    fun positionUtilitySave(): Double = staffBonusSum { it.utilitySave } * POSITION_UTILITY_SAVE_MULT
    /** 在岗岗位提供的维修费节省（1.8 倍），不设上限（结算时成本系数最低按 0 计） */
    fun positionRepairSave(): Double = staffBonusSum { it.repairSave } * POSITION_REPAIR_SAVE_MULT
    /** 在岗岗位提供的舒适度加分（直接加到目标舒适度），不设上限 */
    fun positionSatisfactionBonus(): Double = staffBonusSum { it.satisfaction }

    /** 热费收入总加成 = 福利档位加成 + 岗位收益加成 */
    fun totalRevenueBonus(): Double = welfareRevenueBonus() + positionRevenueBonus()

    fun staffBonusSummary(): String =
        "收益 +${String.format("%.1f", totalRevenueBonus() * 100)}% · 购热 -${String.format("%.1f", positionHeatCostSave() * 100)}% · " +
            "热损 -${String.format("%.1f", positionHeatLossSave() * 100)}% · 水电 -${String.format("%.1f", positionUtilitySave() * 100)}% · " +
            "维修 -${String.format("%.1f", positionRepairSave() * 100)}% · 满意度 +${String.format("%.2f", positionSatisfactionBonus())}"

    fun outsourcePlan(type: OutsourceType): OutsourcePlan? {
        val id = state.outsource[type.key] ?: return null
        return OUTSOURCE_PLANS.firstOrNull { it.id == id }
    }

    fun planMonthlyCost(plan: OutsourcePlan): Double = when (plan.billing) {
        BillingMode.MONTHLY, BillingMode.ANNUAL -> plan.monthlyFee
        BillingMode.AREA -> signedUsableArea() * plan.perSqmYear / 12.0
        BillingMode.PER_VISIT, BillingMode.COMMISSION, BillingMode.PER_ARREARS_HOUSEHOLD -> 0.0
    }

    /** 每天外包固定支出（按当前在供面积、季节计算） */
    fun dailyOutsourceCost(isHeatingDay: Boolean = date.isHeatingSeason): Double {
        var m = 0.0
        for (t in OutsourceType.values()) {
            val p = outsourcePlan(t) ?: continue
            if (t == OutsourceType.SEASONAL && !isHeatingDay) continue
            if (p.billing == BillingMode.PER_VISIT || p.billing == BillingMode.COMMISSION || p.billing == BillingMode.PER_ARREARS_HOUSEHOLD) continue
            m += planMonthlyCost(p)
        }
        return m / 30.4
    }

    fun monthlyPayroll(): Double {
        val base = state.staff.entries.sumOf { (k, n) ->
            n.coerceAtLeast(0) * (POSITION_MAP[k]?.salary ?: 0.0)
        }
        val welfare = base * welfareContributionRate(state.welfareStage, state.housingPct, state.annuityPct)
        val perks = staffCount() * 700.0
        val overtime = if (date.isHeatingSeason) base * 0.15 else 0.0
        return base + welfare + perks + overtime
    }

    fun dailyLaborCost(isHeatingDay: Boolean): Double {
        val base = state.staff.entries.sumOf { (k, n) -> n.coerceAtLeast(0) * (POSITION_MAP[k]?.salary ?: 0.0) }
        val welfare = base * welfareContributionRate(state.welfareStage, state.housingPct, state.annuityPct)
        val perks = staffCount() * 700.0
        val overtime = if (isHeatingDay) base * 0.15 else 0.0
        return (base + welfare + perks + overtime) / 30.4
    }

    fun totalCapacityMW(): Double {
        var c = 0.0
        for (p in state.ownedPlants) if (p.enabled) c += p.capacityMW
        val acquired = acquiredSourceIds()
        for ((id, ss) in state.sourceStates) {
            if (!ss.contracted || id in acquired) continue
            val d = catalog.sources.firstOrNull { it.id == id } ?: continue
            c += d.capacityMW * d.reliability
        }
        return c
    }

    fun peakDemandMW(weather: Double = weatherFactor(temperature)): Double {
        var mw = 0.0
        val tempFactor = roomTempHeatFactor()
        for (id in state.communityStates.keys) {
            val d = catalog.community(id); val s = state.communityStates[id]!!
            val warm = d.heatingArea * s.heatingRate
            mw += warm * d.energyClass.heatLoadW * d.modeHeatFactor * weather * tempFactor / 1_000_000.0
        }
        return mw
    }

    fun totalAssets(): Double {
        val fixed = state.ownedPlants.sumOf { p -> p.capex * (1.0 - (state.gameHour - p.builtHour) / (p.lifeYears * 365.0 * 24)).coerceIn(0.0, 1.0) } +
            state.buildProjects.sumOf { it.capex }
        return state.cash + fixed
    }

    fun netWorth(): Double = totalAssets() - state.debt

    // ─── 初始存档 ─────────────────────────────────────────────────

    fun initNewGame() {
        state.staff.clear()
        for (p in POSITIONS) if (p.defaultCount > 0) state.staff[p.key] = p.defaultCount
        state.sourceStates.clear()
        // 南郊热电：18 万 GJ 起步合同
        state.sourceStates[1] = SourceState(contracted = true, contractQtyGJ = 180_000.0, contractPrice = 36.0, lastSignYear = 2026)
        state.outsource[OutsourceType.INSPECTION.key] = "inspect_household"
        state.communityStates.clear()
        // 开局 3 个小区（东城片区中型小区）
        val initDefs = catalog.communities.filter { it.cityIndex == 0 && it.district == "东城" && it.sizeClass == SizeClass.MEDIUM }.take(3)
        for ((idx, d) in initDefs.withIndex()) {
            val s = defaultCommunityState(d)
            when (idx) {
                0 -> { s.takeover = 1; s.water = 2; s.elec = 0; s.collectionRate = 0.93 }
                1 -> { s.takeover = 0; s.water = 0; s.elec = 0; s.inspectSource = 1 }
                2 -> { s.takeover = 1; s.water = 1; s.elec = 1; s.collectionRate = 0.92; s.inspectSource = 0 }
            }
            s.payRatio = basePropertyPayRatio(d, s.friendliness)
            s.nextInspectHour = state.gameHour
            state.communityStates[d.id] = s
        }
        log("H 市永恒热力有限公司成立：开局接管 ${state.communityStates.size} 个小区，签约南郊热电 18 万 GJ。")
        log("提示：未接管小区由物业代收代缴，需按上缴费用、户数、面积核定送热量并制定稽查计划。")
    }

    private fun defaultCommunityState(d: CommunityDef): CommunityState = CommunityState(
        takeover = 0, water = d.initWater, elec = d.initElec,
        waterPrice = d.waterNegotiated, elecPrice = d.elecNegotiated,
        rebateRate = 0.05, payRatio = basePropertyPayRatio(d, d.propertyFriendliness),
        collectionRate = 0.92, areaVerify = 0.88, friendliness = d.propertyFriendliness,
        heatingRate = d.heatingRate, inspectSource = 1, inspectFreq = 1,
        nextInspectHour = state.gameHour, satisfied = 90.0, complaints = 0
    )

    fun basePropertyPayRatio(d: CommunityDef, friendliness: Double): Double =
        (0.62 + friendliness / 100.0 * 0.22 + state.reputation / 100.0 * 0.04).coerceIn(0.55, 0.92)

    fun log(text: String) {
        state.logs.add(LogEntry(state.gameHour, text))
        while (state.logs.size > 70) state.logs.removeAt(0)
    }

    // ─── 资金 ─────────────────────────────────────────────────────

    fun availableCredit(): Double = (state.creditLimit - state.debt).coerceAtLeast(0.0)

    /** 支付：现金不足自动动用授信；现金+授信仍不足返回 false */
    fun pay(amount: Double): Boolean {
        if (amount <= 0.0) return true
        if (state.cash + availableCredit() < amount) return false
        if (state.cash >= amount) {
            state.cash -= amount
        } else {
            val draw = amount - state.cash
            state.debt += draw
            state.cash = 0.0
        }
        return true
    }

    /** 当天尚未结算的经营性支出（日终统一扣款入账，避免重复扣减） */
    fun pendingTodayExpense(): Double = state.today.heatCost + state.today.utility + state.today.labor +
        state.today.outsource + state.today.repair + state.today.depreciation + state.today.tax +
        state.today.interest + state.today.other

    /** 经营性支出可用额度：现金 + 剩余授信 - 今日已挂账未结算支出 */
    fun canAffordOperating(amount: Double): Boolean =
        amount <= 0.0 || state.cash + availableCredit() - pendingTodayExpense() >= amount

    fun drawLoan(amount: Double): Boolean {
        if (amount <= 0 || state.debt + amount > state.creditLimit) return false
        state.debt += amount; state.cash += amount
        log("银行贷款到账 ${fmtMoney(amount)}，负债 ${fmtMoney(state.debt)}。")
        return true
    }

    fun repayLoan(amount: Double): Boolean {
        val amt = min(amount, state.debt).coerceAtLeast(0.0)
        if (amt <= 0 || state.cash < amt) return false
        state.cash -= amt; state.debt -= amt
        log("归还银行贷款 ${fmtMoney(amt)}，负债 ${fmtMoney(state.debt)}。")
        return true
    }

    // ─── 小区操作 ─────────────────────────────────────────────────

    fun communityDef(id: Int): CommunityDef = catalog.community(id)
    fun communityState(id: Int): CommunityState? = state.communityStates[id]
    fun isSigned(id: Int): Boolean = state.communityStates.containsKey(id)

    fun connectionFee(d: CommunityDef): Double = d.totalArea * 5.0
    fun takeoverFee(d: CommunityDef): Double = d.totalArea * 10.0

    fun signCommunity(id: Int): String {
        val d = catalog.community(id)
        if (state.communityStates.containsKey(id)) return "已签约"
        val fee = connectionFee(d)
        if (!pay(fee)) return "资金不足：接入改造费需 ${fmtMoney(fee)}"
        val s = defaultCommunityState(d)
        s.payRatio = basePropertyPayRatio(d, s.friendliness)
        s.nextInspectHour = state.gameHour
        state.communityStates[id] = s
        log("签约接入 ${d.name}（${fmtArea(d.totalArea)}），接入改造费 ${fmtMoney(fee)}。")
        return "已签约 ${d.name}"
    }

    fun takeoverCommunity(id: Int): String {
        val d = catalog.community(id)
        val s = state.communityStates[id] ?: return "尚未签约"
        if (s.isTaken) return "已是已接管状态"
        val fee = takeoverFee(d)
        if (!pay(fee)) return "资金不足：协商接管需 ${fmtMoney(fee)}"
        s.takeover = 1
        s.collectionRate = max(s.collectionRate, 0.89 + state.reputation / 100.0 * 0.05)
        log("${d.name} 完成接管：热费改为直接上缴公司，水电按过户状态由公司承担。")
        return "已接管 ${d.name}"
    }

    fun waterTransferCost(d: CommunityDef): Double = 50_000.0 + d.totalArea * 0.15
    fun elecTransferCost(d: CommunityDef): Double = 30_000.0 + d.totalArea * 0.08
    fun negotiateWaterCost(d: CommunityDef): Double = 60_000.0 + d.totalArea * 0.03
    fun negotiateElecCost(d: CommunityDef): Double = 40_000.0 + d.totalArea * 0.02
    fun transferDays(d: CommunityDef): Int = (20 + d.sizeClass.ordinal * 10).coerceIn(15, 60)

    /** 与物业协商水过户资格：水未过户（0）→ 水可过户（1） */
    fun negotiateWaterEligibility(id: Int): String {
        val d = catalog.community(id); val s = state.communityStates[id] ?: return "尚未签约"
        if (s.water >= 1) return if (s.water == 2) "水已过户" else "已具备水过户条件"
        val cost = negotiateWaterCost(d)
        if (!pay(cost)) return "资金不足：协商水过户需 ${fmtMoney(cost)}"
        s.water = 1
        s.friendliness = max(5.0, s.friendliness - 2.0)
        log("${d.name} 与物业达成水过户改造意向（水可过户），协商费用 ${fmtMoney(cost)}。")
        return "已谈妥：水可过户（${fmtMoney(cost)}）"
    }

    /** 与物业协商电过户资格：电未过户（0）→ 电可过户（1） */
    fun negotiateElecEligibility(id: Int): String {
        val d = catalog.community(id); val s = state.communityStates[id] ?: return "尚未签约"
        if (s.elec >= 1) return if (s.elec == 2) "电已过户" else "已具备电过户条件"
        val cost = negotiateElecCost(d)
        if (!pay(cost)) return "资金不足：协商电过户需 ${fmtMoney(cost)}"
        s.elec = 1
        s.friendliness = max(5.0, s.friendliness - 2.0)
        log("${d.name} 与物业达成电过户改造意向（电可过户），协商费用 ${fmtMoney(cost)}。")
        return "已谈妥：电可过户（${fmtMoney(cost)}）"
    }

    /** 未过户水站与物业压价：每次 -0.1 元/m³，底价 3.20，友好度 -1 */
    fun bargainWaterPrice(id: Int): String {
        val s = state.communityStates[id] ?: return "尚未签约"
        if (s.water == 2) return "已过户执行H市居民水价 3.90 元/m³，无需协商"
        if (s.waterPrice <= 3.2 + 1e-6) return "水价已到协商底价 3.20 元/m³"
        s.waterPrice = (max(3.2, s.waterPrice - 0.1) * 100).roundToInt() / 100.0
        s.friendliness = max(5.0, s.friendliness - 1.0)
        log("${catalog.community(id).name} 水价协商为 ${String.format("%.2f", s.waterPrice)} 元/m³（物业友好度 -1）。")
        return "协商后水价 ${String.format("%.2f", s.waterPrice)} 元/m³"
    }

    /** 未过户电站与物业压价：每次 -0.02 元/kWh，底价 0.60，友好度 -1 */
    fun bargainElecPrice(id: Int): String {
        val s = state.communityStates[id] ?: return "尚未签约"
        if (s.elec == 2) return "已过户执行H市居民电价，无需协商"
        if (s.elecPrice <= 0.60 + 1e-6) return "电价已到协商底价 0.60 元/kWh"
        s.elecPrice = (max(0.60, s.elecPrice - 0.02) * 100).roundToInt() / 100.0
        s.friendliness = max(5.0, s.friendliness - 1.0)
        log("${catalog.community(id).name} 电价协商为 ${String.format("%.2f", s.elecPrice)} 元/kWh（物业友好度 -1）。")
        return "协商后电价 ${String.format("%.2f", s.elecPrice)} 元/kWh"
    }

    /** 未接管小区管理返还比例协商：3%–10%，调高返还换友好度，调低返还省成本 */
    fun adjustRebate(id: Int, delta: Double): String {
        val s = state.communityStates[id] ?: return "尚未签约"
        if (!s.isUntaken) return "已接管小区无管理返还"
        val old = s.rebateRate
        s.rebateRate = (old + delta).coerceIn(0.03, 0.10)
        if (s.rebateRate == old) return if (delta > 0) "管理返还已达上限 10%" else "管理返还已达下限 3%"
        val d = s.rebateRate - old
        s.friendliness = (s.friendliness + d * 50.0).coerceIn(5.0, 100.0)
        log("${catalog.community(id).name} 管理返还比例 ${(old * 100).roundToInt()}% → ${(s.rebateRate * 100).roundToInt()}%。")
        return "管理返还调整为 ${(s.rebateRate * 100).roundToInt()}%（物业友好度 ${if (d > 0) "上升" else "下降"}）"
    }

    fun startWaterTransfer(id: Int): String {
        val d = catalog.community(id); val s = state.communityStates[id] ?: return "尚未签约"
        if (s.water != 1) return if (s.water == 2) "水已过户" else "水暂不可过户"
        if (s.waterPendingHour > 0) return "水过户正在办理中"
        val cost = waterTransferCost(d)
        if (!pay(cost)) return "资金不足：水过户需 ${fmtMoney(cost)}"
        val days = transferDays(d)
        s.waterPendingHour = state.gameHour + days * 24L
        log("${d.name} 启动水过户谈判：费用 ${fmtMoney(cost)}，预计 $days 天完成。")
        return "水过户办理中（$days 天）"
    }

    fun startElecTransfer(id: Int): String {
        val d = catalog.community(id); val s = state.communityStates[id] ?: return "尚未签约"
        if (s.elec != 1) return if (s.elec == 2) "电已过户" else "电暂不可过户"
        if (s.elecPendingHour > 0) return "电过户正在办理中"
        val cost = elecTransferCost(d)
        if (!pay(cost)) return "资金不足：电过户需 ${fmtMoney(cost)}"
        val days = transferDays(d)
        s.elecPendingHour = state.gameHour + days * 24L
        log("${d.name} 启动电过户谈判：费用 ${fmtMoney(cost)}，预计 $days 天完成。")
        return "电过户办理中（$days 天）"
    }

    fun upgradeVoltage(id: Int): String {
        val d = catalog.community(id); val s = state.communityStates[id] ?: return "尚未签约"
        if (s.elec != 2) return "需先完成电过户"
        if (s.hvUpgraded) return "已增容至 1kV 以上"
        val cost = 200_000.0
        if (!pay(cost)) return "资金不足：变压器增容需 ${fmtMoney(cost)}"
        s.hvUpgraded = true
        log("${d.name} 变压器增容完成，执行H市居民合表电价 1kV 及以上 0.5010 元/kWh。")
        return "已增容，电价 0.5010 元/kWh"
    }

    fun currentWaterPrice(s: CommunityState): Double = if (s.water == 2) WATER_PRICE_RESIDENT else s.waterPrice
    fun currentElecPrice(s: CommunityState): Double = when {
        s.elec == 2 && s.hvUpgraded -> ELEC_PRICE_RESIDENT_HV
        s.elec == 2 -> ELEC_PRICE_RESIDENT
        else -> s.elecPrice
    }

    /** 未接管小区核定送热系数 k */
    fun planHeatFactor(s: CommunityState): Double {
        if (s.isTaken) return 1.0
        return (0.8 * s.payRatio + 0.2 * s.areaVerify).coerceIn(0.35, 1.05)
    }

    fun inspectFreqDays(freq: Int): Int = when (freq) { 1 -> 30; 2 -> 14; 3 -> 7; else -> 0 }
    fun inspectFreqLabel(freq: Int): String = when (freq) { 0 -> "关闭"; 1 -> "每月"; 2 -> "每半月"; 3 -> "每周"; else -> "关闭" }
    fun inspectSourceLabel(src: Int): String = when (src) { 0 -> "自建稽查"; 1 -> "外包稽查"; 2 -> "不稽查"; else -> "外包稽查" }
    fun cycleInspectSource(id: Int): String {
        val s = state.communityStates[id] ?: return "尚未签约"
        s.inspectSource = (s.inspectSource + 1) % 3
        log("${catalog.community(id).name} 稽查来源改为：${inspectSourceLabel(s.inspectSource)}。")
        return inspectSourceLabel(s.inspectSource)
    }
    fun cycleInspectFreq(id: Int): String {
        val s = state.communityStates[id] ?: return "尚未签约"
        s.inspectFreq = (s.inspectFreq + 1) % 4
        log("${catalog.community(id).name} 稽查频次改为：${inspectFreqLabel(s.inspectFreq)}。")
        return inspectFreqLabel(s.inspectFreq)
    }

    // ─── 小区批量操作 ─────────────────────────────────────────────

    private fun sanitizeBatchParams(p: CommunityBatchParams): CommunityBatchParams = p.copy(
        waterTarget = p.waterTarget.coerceIn(3.20, 4.50),
        elecTarget = p.elecTarget.coerceIn(0.60, 0.78),
        rebateTargetPct = p.rebateTargetPct.coerceIn(3, 10),
        inspectSource = p.inspectSource?.takeIf { it in 0..2 },
        inspectFreq = p.inspectFreq?.takeIf { it in 0..3 }
    )

    /** 批量操作对单个小区的条件检查：null 表示可执行，否则返回跳过原因 */
    fun batchSkipReason(op: CommunityBatchOp, id: Int, params: CommunityBatchParams = CommunityBatchParams()): String? {
        val p = sanitizeBatchParams(params)
        val s = state.communityStates[id]
        return when (op) {
            CommunityBatchOp.SIGN -> if (s != null) "已签约" else null
            CommunityBatchOp.TAKEOVER -> when {
                s == null -> "未签约"
                s.isTaken -> "已接管"
                else -> null
            }
            CommunityBatchOp.WATER_ELIGIBILITY -> when {
                s == null -> "未签约"
                s.water == 2 -> "水已过户"
                s.water == 1 -> "已具备水过户资格"
                else -> null
            }
            CommunityBatchOp.ELEC_ELIGIBILITY -> when {
                s == null -> "未签约"
                s.elec == 2 -> "电已过户"
                s.elec == 1 -> "已具备电过户资格"
                else -> null
            }
            CommunityBatchOp.WATER_TRANSFER -> when {
                s == null -> "未签约"
                s.water == 0 -> "水未具备过户资格"
                s.water == 2 -> "水已过户"
                s.waterPendingHour > 0 -> "水过户办理中"
                else -> null
            }
            CommunityBatchOp.ELEC_TRANSFER -> when {
                s == null -> "未签约"
                s.elec == 0 -> "电未具备过户资格"
                s.elec == 2 -> "电已过户"
                s.elecPendingHour > 0 -> "电过户办理中"
                else -> null
            }
            CommunityBatchOp.WATER_PRICE -> when {
                s == null -> "未签约"
                s.water == 2 -> "水已过户"
                s.waterPrice <= 3.2 + 1e-6 -> "水价已到协商底价 3.20 元/m³"
                p.waterTarget >= s.waterPrice - 1e-6 -> "当前水价不高于目标价"
                else -> null
            }
            CommunityBatchOp.ELEC_PRICE -> when {
                s == null -> "未签约"
                s.elec == 2 -> "电已过户"
                s.elecPrice <= 0.60 + 1e-6 -> "电价已到协商底价 0.60 元/kWh"
                p.elecTarget >= s.elecPrice - 1e-6 -> "当前电价不高于目标价"
                else -> null
            }
            CommunityBatchOp.REBATE -> when {
                s == null -> "未签约"
                s.isTaken -> "已接管小区无管理返还"
                (s.rebateRate * 100).roundToInt() == p.rebateTargetPct -> "管理返还已为目标比例"
                else -> null
            }
            CommunityBatchOp.VOLTAGE -> when {
                s == null -> "未签约"
                s.elec != 2 -> "需先完成电过户"
                s.hvUpgraded -> "已增容至 1kV 以上"
                else -> null
            }
            CommunityBatchOp.INSPECT_PLAN -> when {
                s == null -> "未签约"
                p.inspectSource == null && p.inspectFreq == null -> "未选择要调整的稽查项"
                (p.inspectSource == null || p.inspectSource == s.inspectSource) &&
                    (p.inspectFreq == null || p.inspectFreq == s.inspectFreq) -> "稽查方案无需调整"
                else -> null
            }
        }
    }

    /** 批量操作单个小区的费用（不含条件判断；无可执行条件时仍返回该操作的名义费用） */
    fun batchCost(op: CommunityBatchOp, id: Int, params: CommunityBatchParams = CommunityBatchParams()): Double {
        val d = catalog.community(id)
        return when (op) {
            CommunityBatchOp.SIGN -> connectionFee(d)
            CommunityBatchOp.TAKEOVER -> takeoverFee(d)
            CommunityBatchOp.WATER_ELIGIBILITY -> negotiateWaterCost(d)
            CommunityBatchOp.ELEC_ELIGIBILITY -> negotiateElecCost(d)
            CommunityBatchOp.WATER_TRANSFER -> waterTransferCost(d)
            CommunityBatchOp.ELEC_TRANSFER -> elecTransferCost(d)
            CommunityBatchOp.VOLTAGE -> 200_000.0
            CommunityBatchOp.WATER_PRICE, CommunityBatchOp.ELEC_PRICE, CommunityBatchOp.REBATE,
            CommunityBatchOp.INSPECT_PLAN -> 0.0
        }
    }

    /**
     * 批量执行小区操作：先筛出可执行小区并核算总支出，资金不足时整批不执行。
     * 成功后只写一条汇总日志；不符合条件的小区进入 skipped，不产生任何变更。
     */
    fun batchExecute(op: CommunityBatchOp, ids: List<Int>, params: CommunityBatchParams = CommunityBatchParams()): CommunityBatchResult {
        val p = sanitizeBatchParams(params)
        val knownIds = catalog.communities.asSequence().map { it.id }.toHashSet()
        val skipped = ArrayList<Pair<Int, String>>()
        val eligible = ArrayList<Int>()
        for (id in ids.distinct()) {
            if (id !in knownIds) { skipped.add(id to "小区不存在"); continue }
            val reason = batchSkipReason(op, id, p)
            if (reason != null) skipped.add(id to reason) else eligible.add(id)
        }
        if (eligible.isEmpty()) {
            return CommunityBatchResult(false, op, emptyList(), skipped, 0.0, "没有符合条件的小区，未执行批量${op.label}")
        }
        val totalCost = eligible.sumOf { batchCost(op, it, p) }
        val funds = state.cash + availableCredit()
        if (totalCost > funds + 1e-6) {
            return CommunityBatchResult(
                false, op, emptyList(), skipped, 0.0,
                "可用资金不足：预计支出 ${fmtMoney(totalCost)}，当前可用 ${fmtMoney(funds)}（现金+授信），还差 ${fmtMoney(totalCost - funds)}；整批未执行"
            )
        }
        if (totalCost > 0.0 && !pay(totalCost)) {
            return CommunityBatchResult(false, op, emptyList(), skipped, 0.0, "可用资金不足：整批未执行")
        }
        val success = ArrayList<Int>()
        for (id in eligible) {
            val d = catalog.community(id)
            when (op) {
                CommunityBatchOp.SIGN -> {
                    val s = defaultCommunityState(d)
                    s.payRatio = basePropertyPayRatio(d, s.friendliness)
                    s.nextInspectHour = state.gameHour
                    state.communityStates[id] = s
                }
                CommunityBatchOp.TAKEOVER -> {
                    val s = state.communityStates[id]!!
                    s.takeover = 1
                    s.collectionRate = max(s.collectionRate, 0.89 + state.reputation / 100.0 * 0.05)
                }
                CommunityBatchOp.WATER_ELIGIBILITY -> {
                    val s = state.communityStates[id]!!
                    s.water = 1
                    s.friendliness = max(5.0, s.friendliness - 2.0)
                }
                CommunityBatchOp.ELEC_ELIGIBILITY -> {
                    val s = state.communityStates[id]!!
                    s.elec = 1
                    s.friendliness = max(5.0, s.friendliness - 2.0)
                }
                CommunityBatchOp.WATER_TRANSFER -> {
                    val s = state.communityStates[id]!!
                    s.waterPendingHour = state.gameHour + transferDays(d) * 24L
                }
                CommunityBatchOp.ELEC_TRANSFER -> {
                    val s = state.communityStates[id]!!
                    s.elecPendingHour = state.gameHour + transferDays(d) * 24L
                }
                CommunityBatchOp.WATER_PRICE -> {
                    val s = state.communityStates[id]!!
                    while (s.waterPrice > p.waterTarget + 1e-6 && s.waterPrice > 3.2 + 1e-6) {
                        s.waterPrice = (max(3.2, s.waterPrice - 0.1) * 100).roundToInt() / 100.0
                        s.friendliness = max(5.0, s.friendliness - 1.0)
                    }
                }
                CommunityBatchOp.ELEC_PRICE -> {
                    val s = state.communityStates[id]!!
                    while (s.elecPrice > p.elecTarget + 1e-6 && s.elecPrice > 0.60 + 1e-6) {
                        s.elecPrice = (max(0.60, s.elecPrice - 0.02) * 100).roundToInt() / 100.0
                        s.friendliness = max(5.0, s.friendliness - 1.0)
                    }
                }
                CommunityBatchOp.REBATE -> {
                    val s = state.communityStates[id]!!
                    val old = s.rebateRate
                    val newRate = p.rebateTargetPct / 100.0
                    s.rebateRate = newRate
                    s.friendliness = (s.friendliness + (newRate - old) * 50.0).coerceIn(5.0, 100.0)
                }
                CommunityBatchOp.VOLTAGE -> {
                    state.communityStates[id]!!.hvUpgraded = true
                }
                CommunityBatchOp.INSPECT_PLAN -> {
                    val s = state.communityStates[id]!!
                    if (p.inspectSource != null) s.inspectSource = p.inspectSource
                    if (p.inspectFreq != null) s.inspectFreq = p.inspectFreq
                }
            }
            success.add(id)
        }
        val detail = when (op) {
            CommunityBatchOp.WATER_PRICE -> "（目标 ${String.format("%.2f", p.waterTarget)} 元/m³）"
            CommunityBatchOp.ELEC_PRICE -> "（目标 ${String.format("%.2f", p.elecTarget)} 元/kWh）"
            CommunityBatchOp.REBATE -> "（目标 ${p.rebateTargetPct}%）"
            CommunityBatchOp.INSPECT_PLAN -> "（${p.inspectSource?.let { inspectSourceLabel(it) } ?: "来源不变"} / ${p.inspectFreq?.let { inspectFreqLabel(it) } ?: "频次不变"}）"
            else -> ""
        }
        val skipNote = if (skipped.isNotEmpty()) "；跳过 ${skipped.size} 个" else ""
        val moneyNote = if (totalCost > 0.0) "，支出 ${fmtMoney(totalCost)}" else ""
        log("批量${op.label}：成功 ${success.size} 个小区$detail$moneyNote$skipNote。")
        return CommunityBatchResult(
            true, op, success, skipped, totalCost,
            "已批量${op.label} ${success.size} 个小区$detail$moneyNote$skipNote"
        )
    }

    /** 当前欠费户构成（电梯/步梯/平房/别墅） */
    fun arrearsCounts(d: CommunityDef, s: CommunityState): ArrearsCounts {
        val unpaid = (1.0 - (if (s.isUntaken) s.payRatio else s.collectionRate)).coerceIn(0.0, 1.0)
        return ArrearsCounts(
            ceil(d.elevatorHouseholds * unpaid).toInt().coerceAtLeast(0),
            ceil(d.walkupHouseholds * unpaid).toInt().coerceAtLeast(0),
            ceil(d.bungalowHouseholds * unpaid).toInt().coerceAtLeast(0),
            ceil(d.villaHouseholds * unpaid).toInt().coerceAtLeast(0)
        )
    }

    fun communityWarmArea(d: CommunityDef, s: CommunityState): Double = d.heatingArea * s.heatingRate
    fun communityReceivable(d: CommunityDef, s: CommunityState): Double =
        d.heatingArea * s.heatingRate * d.blendedHeatPrice
    /** 客服热线的回访催缴加成（加到上缴率/收缴率，封顶 98.5%） */
    fun callCenterCollectionBoost(): Double = outsourcePlan(OutsourceType.CALL_CENTER)?.payBoost ?: 0.0

    /** 计入管理返还/收缴率后的实际热费回款比例（含客服回访催缴加成） */
    fun communityEffectiveRate(s: CommunityState): Double {
        val callBoost = callCenterCollectionBoost()
        return if (s.isUntaken) {
            (s.payRatio + callBoost).coerceIn(0.0, 0.985) * (1.0 - s.rebateRate)
        } else {
            (s.collectionRate + callBoost).coerceIn(0.0, 0.985)
        }
    }
    fun communitySeasonCap(d: CommunityDef, s: CommunityState): Double =
        communityReceivable(d, s) * communityEffectiveRate(s)

    /** 立即/手动稽查：返回结果文本；auto 时由引擎调用 */
    fun inspectCommunity(id: Int, manual: Boolean = false): String {
        val d = catalog.community(id)
        val s = state.communityStates[id] ?: return "尚未签约"
        if (!manual && inspecting) return ""
        if (manual && s.inspectSource != 2 && s.inspectFreq > 0 && s.nextInspectHour > state.gameHour) {
            val days = ceil((s.nextInspectHour - state.gameHour) / 24.0).toInt()
            return "距下次稽查还有 $days 天（可调高稽查频次缩短周期）"
        }
        if (s.inspectSource == 2) return "该小区已关闭稽查"
        inspecting = true
        try {
            val plan = outsourcePlan(OutsourceType.INSPECTION)
            val useOutsource = s.inspectSource == 1 && plan != null
            val ac = arrearsCounts(d, s)
            val arrearsFee = inspectionArrearsFee(ac.elevator, ac.walkup, ac.bungalow, ac.villa)
            val receivable = communityReceivable(d, s)
            val boost = if (useOutsource) plan!!.payBoost else 0.025
            val areaBoost = if (useOutsource) plan!!.areaBoost else 0.02
            val friendPenalty = when {
                !useOutsource -> 0.5
                plan!!.friendshipPenalty > 0 -> plan.friendshipPenalty
                else -> 1.0
            }
            val beforeRate = if (s.isUntaken) s.payRatio else s.collectionRate
            val newRate = min(0.985, beforeRate + boost)
            val effDelta = if (s.isUntaken) (newRate - beforeRate) * (1.0 - s.rebateRate) else (newRate - beforeRate)
            val recovered = effDelta.coerceAtLeast(0.0) * receivable
            var fee = 0.0
            var feeNote = ""
            if (useOutsource) {
                when (plan!!.billing) {
                    BillingMode.PER_ARREARS_HOUSEHOLD -> {
                        fee = arrearsFee
                        feeNote = "电梯${ac.elevator}×0.30 + 步梯${ac.walkup}×0.50 + 平房${ac.bungalow}×0.80 + 别墅${ac.villa}×0.80 = ${String.format("%.2f", fee)}元"
                    }
                    BillingMode.PER_VISIT -> { fee = plan.perVisitFee; feeNote = "按次 ${fmtMoney(fee)}" }
                    BillingMode.MONTHLY, BillingMode.ANNUAL, BillingMode.AREA -> { fee = 0.0; feeNote = "已含在固定服务费" }
                    BillingMode.COMMISSION -> { fee = recovered * plan.commission; feeNote = "追缴 ${fmtMoney(recovered)} 提成 ${(plan.commission * 100).roundToInt()}% = ${fmtMoney(fee)}" }
                }
            } else {
                fee = d.totalArea * 0.06
                feeNote = "自建稽查成本 ${fmtMoney(fee)}"
            }
            if (!canAffordOperating(fee)) return "资金不足：稽查费用需 ${fmtMoney(fee)}"
            if (useOutsource && fee > 0) {
                state.today.outsource += fee
            } else if (!useOutsource && fee > 0) {
                state.today.other += fee
            }
            if (recovered > 0) {
                // 追缴回款计入当日收入与税费，并占本季已收额度，避免与缴费节奏重复入账
                s.collectedThisSeason += recovered
                state.today.income += recovered
                state.today.tax += recovered * 0.03
            }
            if (s.isUntaken) s.payRatio = newRate else s.collectionRate = newRate
            s.areaVerify = min(1.0, s.areaVerify + areaBoost)
            s.friendliness = max(5.0, s.friendliness - friendPenalty)
            s.satisfied = min(100.0, s.satisfied + 0.5)
            s.nextInspectHour = state.gameHour + inspectFreqDays(s.inspectFreq).coerceAtLeast(1) * 24L
            val mode = if (useOutsource) "外包·${plan!!.planName}" else "自建稽查"
            val txt = "稽查 ${d.name}（$mode）：${if (s.isUntaken) "上缴率" else "收缴率"} ${(beforeRate * 100).roundToInt()}%→${(newRate * 100).roundToInt()}%，追缴入账 ${fmtMoney(recovered)}，费用 ${feeNote}（日终结算）。"
            log(txt)
            return txt
        } finally {
            inspecting = false
        }
    }

    fun collectArrears(): String {
        val cost = 50_000.0
        if (!canAffordOperating(cost)) return "资金不足"
        state.today.other += cost
        var changed = 0
        for ((id, s) in state.communityStates) {
            if (s.isUntaken) {
                s.payRatio = min(0.95, s.payRatio + 0.02); changed++
            } else {
                s.collectionRate = min(0.985, s.collectionRate + 0.015); changed++
            }
        }
        log("全员催收：支出 5 万元（日终结算），$changed 个小区上缴/收缴率提升 1.5–2 个百分点。")
        return "催收完成"
    }

    // ─── 热源操作 ─────────────────────────────────────────────────

    val sourceTiersGJ = doubleArrayOf(100_000.0, 300_000.0, 800_000.0)
    fun quoteSourcePrice(sourceId: Int, qtyGJ: Double): Double {
        val d = catalog.source(sourceId)
        val base = d.listPrice * state.fuelIndex
        val qtyBonus = when {
            qtyGJ >= 800_000 -> 0.20
            qtyGJ >= 300_000 -> 0.10
            else -> 0.05
        }
        val discount = (0.86 + (1.0 - state.reputation / 100.0) * 0.10 - qtyBonus).coerceIn(0.62, 0.94)
        val floor = d.floorPrice * state.fuelIndex * (1.0 - qtyBonus)
        val raw = max(floor, base * discount)
        return (raw * 10.0).roundToInt() / 10.0
    }

    fun signSource(sourceId: Int, qtyGJ: Double): String {
        val d = catalog.source(sourceId)
        val price = quoteSourcePrice(sourceId, qtyGJ)
        val total = qtyGJ * price
        if (!pay(total)) return "资金不足：需 ${fmtMoney(total)}（现金+授信不足）"
        val ss = state.sourceStates.getOrPut(sourceId) { SourceState() }
        val oldQty = ss.contractQtyGJ
        val oldPrice = ss.contractPrice
        ss.contractQtyGJ = oldQty + qtyGJ
        ss.contractPrice = if (oldQty > 0) (oldQty * oldPrice + qtyGJ * price) / (oldQty + qtyGJ) else price
        ss.prepaidGJ += qtyGJ
        ss.contracted = true
        ss.lastSignYear = date.year
        log("签约购热 ${d.name}：+${fmtGJ(qtyGJ)}，协商价 ${String.format("%.1f", price)} 元/GJ（均价 ${String.format("%.1f", ss.contractPrice)} 元/GJ），已支付 ${fmtMoney(total)}。")
        return "已签 ${d.name} ${fmtGJ(qtyGJ)} @ ${String.format("%.1f", price)} 元/GJ，支付 ${fmtMoney(total)}"
    }

    fun buildUnlockReason(b: BuildType): String? {
        if (state.reputation < b.minReputation) return "需口碑≥${b.minReputation}"
        if (activeAreaWan() < b.minAreaWan) return "需在供面积≥${b.minAreaWan}万㎡"
        return null
    }

    fun startBuild(buildId: String, cityIndex: Int = 0): String {
        val b = BUILD_TYPES.firstOrNull { it.id == buildId } ?: return "无此类型"
        if (state.buildProjects.any { it.buildId == buildId && it.cityIndex == cityIndex }) return "该热源已在建设中"
        val reason = buildUnlockReason(b)
        if (reason != null) return "尚未解锁：$reason"
        if (state.cash + availableCredit() < b.capex) return "资金不足：需 ${fmtMoney(b.capex)}（现金+授信不足）"
        pay(b.capex)
        val finish = state.gameHour + b.days * 24L
        val cityName = catalog.cities.firstOrNull { it.index == cityIndex }?.name ?: "H市"
        state.buildProjects.add(BuildProject(buildId, cityIndex, "${cityName}建设·${b.name}", state.gameHour, finish, b.capex))
        log("立项建设 ${b.name}（${cityName}）：投资 ${fmtMoney(b.capex)}，工期 ${b.days} 天，单位成本约 ${b.unitCost} 元/GJ。")
        return "已立项：${b.name}，工期 ${b.days} 天"
    }

    fun generateAcquireOffers(year: Int) {
        state.acquireOffers.removeAll { it.year < year }
        if (state.lastYearOffers == year) return
        state.lastYearOffers = year
        val acquired = acquiredSourceIds()
        val hSources = catalog.sourcesOfCity(0).filter { it.id !in acquired }
        if (hSources.isEmpty()) return
        val picks = hSources.sortedBy { ((it.id * 37 + year * 13) % 97) }.take(2)
        for (d in picks) {
            val bt = BUILD_TYPES.firstOrNull { it.type == d.type }
            val resetCapex = if (bt != null) bt.capex * (d.capacityMW / bt.capacityMW) else 200_000_000.0
            val factor = 0.48 + ((d.id * 7 + year) % 17) / 100.0
            val price = (resetCapex * factor / 100_000.0).roundToInt() * 100_000.0
            state.acquireOffers.add(AcquireOffer(state.nextOfferId++, "${d.name}（收购标的）", d.type, d.capacityMW, d.unitCost, price, year, 0, d.id))
        }
        log("${year} 年热源收购市场：新增 ${state.acquireOffers.count { it.year == year }} 个收购标的。")
    }

    fun buyOffer(offerId: Int): String {
        val o = state.acquireOffers.firstOrNull { it.id == offerId } ?: return "标的不存在"
        val sid = resolveOfferSourceId(o)
        if (sid >= 0 && sid in acquiredSourceIds()) return "该热源已收购"
        if (state.cash + availableCredit() < o.price) return "资金不足：需 ${fmtMoney(o.price)}"
        pay(o.price)
        val capexReset = BUILD_TYPES.firstOrNull { it.type == o.type }?.let { it.capex * (o.capacityMW / it.capacityMW) } ?: (o.price * 2)
        val life = BUILD_TYPES.firstOrNull { it.type == o.type }?.lifeYears ?: 25
        val displayName = o.sourceName.removeSuffix("（收购标的）")
        val p = OwnedPlant(state.nextOwnedId++, o.cityIndex, "收购·$displayName", o.type, o.capacityMW, o.unitCost, capexReset, life, state.gameHour, true, sid, true)
        state.ownedPlants.add(p)
        state.acquireOffers.remove(o)
        val oldContract = if (sid >= 0) state.sourceStates.remove(sid) else null
        val contractNote = if (oldContract?.contracted == true) "，原外部购热合同已终止" else ""
        log("收购成功：$displayName，作价 ${fmtMoney(o.price)}，新增自有供热能力 ${o.capacityMW.toInt()}MW；已从初始热源移入「自有 / 在建 / 收购」卡片$contractNote。")
        return "收购成功：$displayName$contractNote"
    }

    /** 启用/停用自有热源：停用后退出供热调度与非供暖季售电售汽，维护费与折旧继续计提 */
    fun setOwnedPlantEnabled(plantId: Int, enabled: Boolean): String {
        val idx = state.ownedPlants.indexOfFirst { it.id == plantId }
        if (idx < 0) return "热源不存在"
        val p = state.ownedPlants[idx]
        val displayName = ownedPlantDisplayName(p)
        if (p.enabled == enabled) return if (enabled) "$displayName 当前已启用" else "$displayName 当前已停用"
        state.ownedPlants[idx] = p.copy(enabled = enabled)
        if (enabled) {
            log("热源启用：$displayName 恢复参与调度与非供暖季售电售汽。")
            return "已重新启用：$displayName"
        }
        log("热源停用：$displayName 退出调度并停止非供暖季售电售汽，维护费与折旧继续计提。")
        return "已停用：$displayName"
    }

    fun toggleOwnedPlant(plantId: Int): String {
        val p = state.ownedPlants.firstOrNull { it.id == plantId } ?: return "热源不存在"
        return setOwnedPlantEnabled(plantId, !p.enabled)
    }

    // ─── 外包 / 员工 / 福利 ───────────────────────────────────────

    fun signOutsource(planId: String): String {
        val p = OUTSOURCE_PLANS.firstOrNull { it.id == planId } ?: return "无此方案"
        state.outsource[p.type.key] = p.id
        val extra = when {
            p.type == OutsourceType.SMART_NET && p.dividendRate > 0.0 ->
                "（含一次网水力调平，按日盈利 ${String.format("%.1f", p.dividendRate * 100)}% 分红）"
            p.type == OutsourceType.SEASONAL -> "（${p.seasonalStaff.coerceIn(0, SEASONAL_STAFF_CAP)} 人，封顶 $SEASONAL_STAFF_CAP 人）"
            p.type == OutsourceType.CALL_CENTER && p.payBoost > 0.0 ->
                "（回访催缴 +${fmtBoostPp(p.payBoost)} 个百分点，满意 +${fmtTrim(p.satisfactionBoost)}）"
            else -> ""
        }
        log("外包签约：${p.type.label} · ${p.vendor}「${p.planName}」$extra。")
        return "已签约 ${p.type.label}：${p.vendor}·${p.planName}"
    }

    fun cancelOutsource(typeKey: String): String {
        val removed = state.outsource.remove(typeKey)
        return if (removed != null) "已取消外包" else "当前无外包"
    }

    fun hire(positionKey: String): String {
        val p = POSITION_MAP[positionKey] ?: return "无此岗位"
        val fee = 2_000.0
        if (!canAffordOperating(fee)) return "资金不足"
        state.staff[positionKey] = (state.staff[positionKey] ?: 0) + 1
        state.today.other += fee
        log("招聘 ${p.dept}·${p.title} 1 人，招募费 ${fmtMoney(fee)}。")
        return "已招聘 ${p.title}"
    }

    fun fire(positionKey: String): String {
        val p = POSITION_MAP[positionKey] ?: return "无此岗位"
        val n = state.staff[positionKey] ?: 0
        if (n <= 0) return "无人在岗"
        val severance = p.salary * 1.0
        if (!canAffordOperating(severance)) return "资金不足：离职补偿需 ${fmtMoney(severance)}"
        state.today.other += severance
        state.staff[positionKey] = n - 1
        log("裁员/离职补偿：${p.title} 1 人，补偿 ${fmtMoney(severance)}。")
        return "已减员 ${p.title}"
    }

    fun welfareUpgradeReason(): String? {
        val n = staffCount()
        val area = activeAreaWan()
        return when (state.welfareStage) {
            0 -> if (n >= 25) null else "需员工≥25人（当前${n}人）"
            1 -> if (n >= 45 && area >= 120.0) null else "需员工≥45人且在供面积≥120万㎡（当前${n}人/${String.format("%.0f", area)}万㎡）"
            2 -> if (n >= 70 && area >= 400.0 && state.reputation >= 70.0) null else "需员工≥70人、在供≥400万㎡、口碑≥70"
            else -> "已达最高档"
        }
    }

    fun upgradeWelfare(): String {
        val reason = welfareUpgradeReason()
        if (reason != null) return reason
        state.welfareStage++
        log("福利升级为「${WELFARE_STAGES[state.welfareStage].name}」，企业缴费比例提升至 ${String.format("%.1f", welfareContributionRate(state.welfareStage, state.housingPct, state.annuityPct) * 100)}%。")
        return "福利升级：${WELFARE_STAGES[state.welfareStage].name}"
    }

    fun setHousingPct(v: Double): String {
        if (state.welfareStage < 2) return "需先升级到六险一金"
        state.housingPct = v.coerceIn(5.0, 12.0)
        return "公积金调整为 ${state.housingPct.toInt()}%"
    }
    fun setAnnuityPct(v: Double): String {
        if (state.welfareStage < 3) return "需先升级到六险二金"
        state.annuityPct = v.coerceIn(2.0, 8.0)
        return "企业年金调整为 ${state.annuityPct.toInt()}%"
    }

    // ─── 扩城 ─────────────────────────────────────────────────────

    fun nextCityName(): String? = if (state.cityCount >= 4) null else EXTRA_CITY_NAMES.getOrNull(state.cityCount - 1)
    fun expandCost(): Double = EXTRA_CITY_EXPAND_COST.getOrElse(state.cityCount - 1) { 0.0 }

    fun expandCity(): String {
        val nm = nextCityName() ?: return "暂无可入驻城市"
        val cost = expandCost()
        if (state.cash + availableCredit() < cost) return "资金不足：入驻 $nm 需 ${fmtMoney(cost)}"
        pay(cost)
        state.cityCount++
        catalog = ThermalCatalog.generate(state.cityCount)
        val cityDef = catalog.cities.firstOrNull { it.name == nm }
        val addedComms = cityDef?.communityCount ?: 0
        val addedSources = catalog.sources.count { it.cityIndex == state.cityCount - 1 }
        log("公司入驻 $nm：新增 ${cityDef?.districts?.size ?: 0} 片区 $addedComms 个小区与 $addedSources 个热源，投资 ${fmtMoney(cost)}。")
        return "已入驻 $nm"
    }

    // ─── 事件 ─────────────────────────────────────────────────────

    fun resolveEvent(choiceA: Boolean): String {
        val pe = state.pendingEvent ?: return "当前无待处理事件"
        val tpl = EVENT_TEMPLATES.firstOrNull { it.id == pe.eventId } ?: return "事件不存在"
        val cashDelta = if (choiceA) tpl.cashA else tpl.cashB
        val repDelta = if (choiceA) tpl.repA else tpl.repB
        val code = if (choiceA) tpl.codeA else tpl.codeB
        val now = state.gameHour
        if (cashDelta > 0) {
            state.cash += cashDelta
            state.today.income += cashDelta
        } else if (cashDelta < 0) {
            state.today.other += -cashDelta
        }
        state.reputation = (state.reputation + repDelta).coerceIn(0.0, 100.0)
        when (code) {
            "COLD_PREP" -> { state.coldPrepUntilHour = now + 7 * 24; state.coldSnapUntilHour = max(state.coldSnapUntilHour, now + 6 * 24) }
            "FUEL_UP" -> state.fuelIndex += 0.05
            "FUEL_UP_SPOT" -> { state.fuelIndex += 0.02; state.fuelSpotIndex += 0.08 }
            "PROPERTY_CRACK" -> for ((id, s) in state.communityStates) if (s.isUntaken) s.payRatio = min(0.95, s.payRatio + 0.04)
            "PROPERTY_CUT" -> for ((id, s) in state.communityStates) if (s.isUntaken) { s.payRatio = max(0.4, s.payRatio - 0.03); s.satisfied = max(40.0, s.satisfied - 4) }
        }
        state.lastEventKey = "${tpl.id}-${pe.year}"
        state.pendingEvent = null
        val choiceText = if (choiceA) tpl.optA else tpl.optB
        log("事件「${tpl.title}」处理：$choiceText；现金 ${if (cashDelta >= 0) "+" else ""}${fmtMoney(cashDelta)}，口碑 ${if (repDelta >= 0) "+" else ""}${repDelta.toInt()}。")
        return "已处理：${tpl.title}"
    }

    // ─── 时间推进 ─────────────────────────────────────────────────

    /** 当前游戏小时的分钟数：由现实毫秒余数换算（现实 1 秒 = 60 游戏分钟），仅用于 UI 展示 */
    fun currentMinute(): Int = ((state.pendingRealMs.coerceIn(0L, 999L)) * 60L / 1000L).toInt().coerceIn(0, 59)

    /** 当前日期时间文本（HH:mm），分钟随现实时间连续跳动 */
    fun clockText(): String = "%02d:%02d".format(date.hour, currentMinute())

    /**
     * 真实时间推进：基础 1 倍时现实 1 秒 = 游戏 1 小时；全局加速倍率 S 时现实 1 秒 = 游戏 S 小时。
     * 进度按「1 倍毫秒」累计，1000 单位 = 1 游戏小时；离线封顶 86400 游戏小时（1 倍下 24 真实小时）。
     */
    fun advanceReal(nowMs: Long, applyOffline: Boolean = true) {
        if (state.lastRealMs == 0L) { state.lastRealMs = nowMs; return }
        val elapsed = (nowMs - state.lastRealMs).coerceAtLeast(0L)
        state.lastRealMs = nowMs
        if (!applyOffline) return
        val speed = state.speed.coerceAtLeast(1).toLong()
        var units = state.pendingRealMs + elapsed * speed
        val capUnits = OFFLINE_CAP_GAME_HOURS * 1000L
        var capped = false
        if (units > capUnits) { units = capUnits; capped = true }
        val hours = units / 1_000L
        val rem = units - hours * 1_000L
        state.pendingRealMs = rem
        if (hours > 0) {
            advanceHours(hours)
            val capRealMs = capUnits / speed
            if (capped && elapsed > capRealMs) {
                state.offlineNote = "离线超过上限，按上限结算 ${hours} 游戏小时（${hours / 24} 天）。"
            } else if (elapsed > 60_000L) {
                state.offlineNote = "离线结算 ${hours} 游戏小时（${"%.1f".format(hours / 24.0)} 天）。"
            }
        }
    }

    fun advanceHours(hours: Long) {
        var left = hours.coerceAtLeast(0L)
        var guard = 0
        while (left > 0 && guard < 20_000) {
            guard++
            val d = dateOf(state.gameHour)
            handleCalendar(d)
            accrueHourlyFixedCosts(d.isHeatingSeason)
            val temp = if (d.isHeatingSeason) {
                temperatureAt(state.gameHour / 24, d.hour, state.coldSnapUntilHour, state.coldSnapDrop)
            } else 0.0
            if (d.isHeatingSeason) {
                simulateHeatingHour(d, temp)
            } else {
                state.lastHourHeatGJ = 0.0
                simulateOffseasonSales()
            }
            simulatePaymentCollection(d, temp)
            state.gameHour += 1
            left--
            if (state.gameHour % 24L == 0L) {
                closeDay(state.gameHour / 24L - 1L)
            }
        }
    }

    private fun handleCalendar(d: GameDate) {
        val now = state.gameHour
        // 办理中的水电过户
        for ((id, s) in state.communityStates) {
            if (s.waterPendingHour > 0 && now >= s.waterPendingHour) {
                s.water = 2; s.waterPendingHour = -1
                log("${catalog.community(id).name} 水过户完成，执行H市居民水价 3.90 元/m³。")
            }
            if (s.elecPendingHour > 0 && now >= s.elecPendingHour) {
                s.elec = 2; s.elecPendingHour = -1
                log("${catalog.community(id).name} 电过户完成，执行H市居民合表电价 0.5550 元/kWh。")
            }
        }
        // 自建热源完工
        if (state.buildProjects.isNotEmpty()) {
            val done = state.buildProjects.filter { now >= it.finishHour }
            for (p in done) {
                val b = BUILD_TYPES.firstOrNull { it.id == p.buildId } ?: continue
                val plant = OwnedPlant(state.nextOwnedId++, p.cityIndex, p.name, b.type, b.capacityMW, b.unitCost, p.capex, b.lifeYears, now, false, -1, true)
                state.ownedPlants.add(plant)
                state.buildProjects.remove(p)
                log("建设热源投产：${p.name.replace("自建", "建设")}，新增 ${b.capacityMW.toInt()}MW 供热能力。")
            }
        }
        if (d.hour != 0) {
            if (d.hour == 9) triggerEventIfAny(d)
            return
        }
        // 寒潮：每年 11 月 20 日
        if (d.month == 11 && d.day == 20) {
            state.coldSnapUntilHour = now + 5 * 24
            state.coldSnapDrop = 5.0
            log("寒潮来袭：H 市气温骤降 5℃，持续约 5 天，需热负荷大幅上升。")
        }
        // 新供暖季缴费期开始 10/1（10/1–1/15 按缴费节奏回款，10/1–11/10 为供暖前集中预收）
        if (d.month == 10 && d.day == 1) {
            state.seasonIncome = 0.0; state.seasonEnergySales = 0.0; state.seasonHeatCost = 0.0; state.seasonUtility = 0.0; state.seasonLabor = 0.0
            state.seasonOutsource = 0.0; state.seasonRepair = 0.0; state.seasonDepreciation = 0.0; state.seasonTax = 0.0
            state.seasonInterest = 0.0; state.seasonOther = 0.0; state.seasonHeatGJ = 0.0
            for (s in state.communityStates.values) s.collectedThisSeason = 0.0
            log("新供暖季缴费期开始（10/1–1/15）：10/1–11/10 集中预收约 40%，11/11–12/1 集中缴费约 55%，12/2–12/20 减缓约 4%、12/21–1/15 零星约 1%；每日与每小时均有随机波动，白天占 88%、上半夜 11%、后半夜 1%。")
        }
        // 供暖季开始 11/15
        if (d.month == 11 && d.day == 15) {
            var rateAdjusted = 0
            for ((id, s) in state.communityStates) {
                val def = catalog.community(id)
                if (s.isUntaken) s.payRatio = basePropertyPayRatio(def, s.friendliness)
                else s.collectionRate = (0.90 + state.reputation / 100.0 * 0.05).coerceIn(0.82, 0.98)
                s.areaVerify = 0.88
                rollHeatingRateForNewSeason(def, s)
                if (abs(s.lastSeasonRateDelta) > 1e-9) rateAdjusted++
                s.complaints = 0
                s.nextInspectHour = now + 24
            }
            log("${date.year}-${date.year + 1} 供暖季开始（11/15–3/15，共 121 天），在供 ${state.communityStates.size} 个小区；已按上季暖气效果调整 $rateAdjusted 个小区的用暖率。")
        }
        // 供暖季结束 3/16
        if (d.month == 3 && d.day == 16 && state.lastSeasonSummaryYear != d.year) {
            state.lastSeasonSummaryYear = d.year
            val profit = state.seasonIncome + state.seasonEnergySales - state.seasonHeatCost - state.seasonUtility - state.seasonLabor -
                state.seasonOutsource - state.seasonRepair - state.seasonDepreciation - state.seasonTax - state.seasonInterest - state.seasonOther
            val avgRoom = seasonAvgRoomTemp()
            val roomNote = if (avgRoom != null) "，累计平均室温 ${String.format("%.1f", avgRoom)}℃" else ""
            log("供暖季结束：收入 ${fmtMoney(state.seasonIncome + state.seasonEnergySales)}（热费 ${fmtMoney(state.seasonIncome)} / 售电售汽 ${fmtMoney(state.seasonEnergySales)}），购热 ${fmtMoney(state.seasonHeatCost)}，利润 ${fmtMoney(profit)}$roomNote。")
        }
        // 每年 1 月 1 日生成收购标的（折旧/利息/自有热源维护已改为按小时实时计提）
        if (d.day == 1 && d.month == 1) generateAcquireOffers(d.year)
    }

    /** 人工、外包、维修、折旧、利息按小时实时计提（每日额度 ÷ 24），使「今日收支（实时累计）」全天可见逐小时变化 */
    private fun accrueHourlyFixedCosts(isHeatingDay: Boolean) {
        val t = state.today
        t.labor += dailyLaborCost(isHeatingDay) / 24.0
        t.outsource += dailyOutsourceCost(isHeatingDay) / 24.0
        val pipe = outsourcePlan(OutsourceType.PIPE_MAINT)
        val smartForRepair = outsourcePlan(OutsourceType.SMART_NET)
        val secondaryForRepair = outsourcePlan(OutsourceType.SECONDARY_BALANCE)
        val repairReduce = ((pipe?.repairReduce ?: 0.0) + (smartForRepair?.repairReduce ?: 0.0) +
            (secondaryForRepair?.repairReduce ?: 0.0)).coerceIn(0.0, 0.9)
        var communityRepairDaily = 0.0
        for ((id, _) in state.communityStates) {
            val d = catalog.community(id)
            val ageFactor = if (d.stationAge > 18) 1.3 else 1.0
            communityRepairDaily += d.totalArea * 1.0 * ageFactor * (1.0 - repairReduce) / 365.0
        }
        communityRepairDaily *= (1.0 - positionRepairSave()).coerceAtLeast(0.0)
        val ownedMaintDaily = state.ownedPlants.sumOf { it.capex * 0.03 / 12.0 } / 30.4
        t.repair += (communityRepairDaily + ownedMaintDaily) / 24.0
        val deprMonthly = state.ownedPlants.sumOf { it.capex / (it.lifeYears * 12.0) }
        t.depreciation += deprMonthly / 30.4 / 24.0
        val interestMonthly = state.debt * 0.05 / 12.0
        t.interest += interestMonthly / 30.4 / 24.0
    }

    private fun triggerEventIfAny(d: GameDate) {
        if (state.pendingEvent != null) return
        val t = EVENT_TEMPLATES.firstOrNull { it.month == d.month && it.day == d.day } ?: return
        val key = "${t.id}-${d.year}"
        if (state.lastEventKey == key) return
        state.pendingEvent = PendingEvent(t.id, d.year, t.title, t.body, t.optA, t.optB)
        log("突发事件：${t.title}，等待总经理决策。")
    }

    private fun supplyOptions(): List<SupplyOption> {
        val list = ArrayList<SupplyOption>()
        for (p in state.ownedPlants) {
            if (!p.enabled) continue
            list.add(SupplyOption(null, p.id, ownedPlantDisplayName(p), p.unitCost, Double.MAX_VALUE, false))
        }
        val acquired = acquiredSourceIds()
        for ((id, ss) in state.sourceStates) {
            if (!ss.contracted || id in acquired) continue
            val d = catalog.sources.firstOrNull { it.id == id } ?: continue
            if (ss.contractQtyGJ > 0) {
                val prepaid = ss.prepaidGJ.coerceIn(0.0, ss.contractQtyGJ)
                if (prepaid > 0) {
                    list.add(SupplyOption(id, null, d.name + "（已预付）", 0.0, prepaid, true, prepaid = true))
                }
                val unpaid = ss.contractQtyGJ - prepaid
                if (unpaid > 0) {
                    list.add(SupplyOption(id, null, d.name, ss.contractPrice, unpaid, true))
                }
            }
            val spot = d.listPrice * state.fuelSpotIndex * 1.15
            list.add(SupplyOption(id, null, d.name + "（现货）", spot, Double.MAX_VALUE, true, true))
        }
        // 合同优先、现货兜底：先按分档，再按成本从低到高
        list.sortWith(compareBy<SupplyOption> { it.tier }.thenBy { it.cost })
        return list
    }

    /** 自有热源非供暖季预计年售电/售汽净收益 */
    fun offseasonAnnualIncome(capacityMW: Double, type: SourceType): Double =
        capacityMW * offseasonDailyNetPerMW(type) * OFFSEASON_DAYS

    /** 非供暖季自有热源售电/售汽净收益（已扣燃料成本，不叠加福利/岗位收益加成） */
    private fun simulateOffseasonSales() {
        if (state.ownedPlants.isEmpty()) return
        var rev = 0.0
        for (p in state.ownedPlants) if (p.enabled) rev += p.capacityMW * offseasonDailyNetPerMW(p.type) / 24.0
        if (rev > 0.0) state.today.energySales += rev
    }

    /**
     * 热费按时点缴纳：10/1–1/15 按 [PAYMENT_DAILY_WEIGHTS] 节奏确认收入。
     * 每日户数带 ±15% 随机起伏（阶段内归一，四阶段占比 40%/55%/4%/1% 不变）；
     * 每天内按 白天 88% / 上半夜 11% / 后半夜 1% 分布，各小时 ±30% 随机（组内归一）。
     * 非供暖日不扣供热达标系数，供暖季内按可供/需热比例折算；每季累计不超过应收×实际回款比例。
     */
    private fun simulatePaymentCollection(d: GameDate, temp: Double) {
        val w = paymentDailyWeight(d)
        if (w <= 0.0) return
        val hourFraction = paymentHourlyFraction(d, d.hour)
        if (hourFraction <= 0.0) return
        val suppliedFraction = if (d.isHeatingSeason) {
            val need = peakDemandMW(weatherFactor(temp))
            val capMW = totalCapacityMW()
            if (need <= 0.0) 1.0 else (capMW / need).coerceIn(0.0, 1.0)
        } else 1.0
        for ((id, s) in state.communityStates) {
            val def = catalog.community(id)
            val annual = communityReceivable(def, s)
            if (annual <= 0.0) continue
            val rate = communityEffectiveRate(s)
            val cap = annual * rate
            val remain = cap - s.collectedThisSeason
            if (remain <= 0.0) continue
            val due = annual * rate * w * hourFraction * suppliedFraction
            val paid = min(due, remain).coerceAtLeast(0.0)
            if (paid > 0.0) {
                val rev = paid * (1.0 + totalRevenueBonus())
                s.collectedThisSeason += paid
                state.today.income += rev
                state.today.tax += rev * 0.03
            }
        }
    }

    private fun simulateHeatingHour(d: GameDate, temp: Double) {
        val now = state.gameHour
        val wf = weatherFactor(temp)
        val supply = supplyOptions()
        val capMW = totalCapacityMW()
        val demandMW = peakDemandMW(wf)
        val suppliedFraction = if (demandMW <= 0.0) 1.0 else (capMW / demandMW).coerceIn(0.0, 1.0)
        val smart = outsourcePlan(OutsourceType.SMART_NET)
        val pipe = outsourcePlan(OutsourceType.PIPE_MAINT)
        val secondary = outsourcePlan(OutsourceType.SECONDARY_BALANCE)
        val call = outsourcePlan(OutsourceType.CALL_CENTER)
        val seasonal = outsourcePlan(OutsourceType.SEASONAL)
        val heatSave = (smart?.heatSave ?: 0.0) + positionHeatLossSave()
        // 二次网调平对购热量做独立折扣，避免与智慧热网的一次网节热叠加时撞 1.01 热损下限
        val secondaryHeatSave = (secondary?.heatSave ?: 0.0).coerceIn(0.0, 0.5)
        val powerSave = ((smart?.powerSave ?: 0.0) + (secondary?.powerSave ?: 0.0)).coerceIn(0.0, 0.6)
        val utilitySave = positionUtilitySave()
        val leakReduce = pipe?.leakReduce ?: 0.0
        val staffPenalty = ((1.0 - staffingRatio()).coerceIn(0.0, 1.0)) * 15.0
        val prepBonus = if (now < state.coldPrepUntilHour) 3.0 else 0.0
        val staffSatBonus = positionSatisfactionBonus()

        var totalHeatToBuy = 0.0
        for ((id, s) in state.communityStates) {
            val def = catalog.community(id)
            // 自动稽查
            if (s.inspectFreq > 0 && s.inspectSource != 2 && s.nextInspectHour > 0 && now >= s.nextInspectHour) {
                inspectCommunity(id, manual = false)
            }
            val warm = def.heatingArea * s.heatingRate
            val demandGJ = warm * def.energyClass.heatGJ * def.modeHeatFactor / (121.0 * 24.0) * wf * roomTempHeatFactor()
            val k = planHeatFactor(s)
            val planHeat = demandGJ * k
            val lossFactor = (1.0 + def.energyClass.baseLoss * (1.0 - leakReduce) - heatSave).coerceAtLeast(1.01)
            val purchasedFull = planHeat * lossFactor * (1.0 - secondaryHeatSave)
            val deliveredGJ = planHeat * suppliedFraction
            val roomTemp = roomTempFor(s, k, suppliedFraction)
            s.seasonTempSum += roomTemp
            s.seasonHeatHours += 1
            // 热费收入不再按供暖小时均匀确认，统一走 simulatePaymentCollection 的缴纳节奏（10/1–1/15）
            // 已接管小区水电成本
            if (s.isTaken) {
                val waterPerGJ = 0.02 + def.energyClass.baseLoss * 0.25
                val elecPerGJ = (3.5 + if (def.energyClass == EnergyClass.OLD) 0.8 else 0.0) * (1.0 - powerSave)
                val waterCost = purchasedFull * suppliedFraction * waterPerGJ * currentWaterPrice(s)
                val elecCost = purchasedFull * suppliedFraction * elecPerGJ * currentElecPrice(s)
                state.today.utility += (waterCost + elecCost) * (1.0 - utilitySave).coerceAtLeast(0.0)
            }
            totalHeatToBuy += purchasedFull * suppliedFraction
            // 满意度：按实际室温向目标舒适度缓慢靠拢；采暖末端只修正体感温度，不改变室温达标判定与年度用暖率反馈
            val perceivedTemp = roomTemp + def.modeComfortOffset
            val baseComfort = (ROOM_TEMP_COMFORT_BASE + (perceivedTemp - ROOM_TEMP_COMFORT_REF) * ROOM_TEMP_COMFORT_PER_DEG -
                staffPenalty + staffSatBonus + (smart?.satisfactionBoost ?: 0.0) + (pipe?.satisfactionBoost ?: 0.0) +
                (secondary?.satisfactionBoost ?: 0.0) + (call?.satisfactionBoost ?: 0.0) +
                (seasonal?.satisfactionBoost ?: 0.0) + prepBonus).coerceIn(30.0, 100.0)
            s.satisfied += (baseComfort - s.satisfied) * 0.004
        }
        // 热源调度（已预付 → 合同余量 → 自有热源与现货，同档按成本从低到高；岗位购热成本节省只作用于未预付部分）
        var remaining = totalHeatToBuy
        var cost = 0.0
        val heatCostMult = (1.0 - positionHeatCostSave()).coerceAtLeast(0.0)
        for (opt in supply) {
            if (remaining <= 0.0) break
            val take = if (opt.availableGJ >= remaining) remaining else opt.availableGJ
            cost += if (opt.prepaid) 0.0 else take * opt.cost * heatCostMult
            if (opt.external && !opt.isSpot) {
                val ss = opt.sourceId?.let { state.sourceStates[it] }
                if (ss != null) {
                    ss.contractQtyGJ = (ss.contractQtyGJ - take).coerceAtLeast(0.0)
                    if (opt.prepaid) ss.prepaidGJ = (ss.prepaidGJ - take).coerceAtLeast(0.0)
                    if (ss.contractQtyGJ <= 0.0) ss.contracted = true // 保留容量，超出部分走现货
                }
            }
            remaining -= take
        }
        state.today.heatCost += cost
        // 瞬时热量按本小时实际购热/供热量计（GJ/h，除以 3.6 换算平均 MW）；累计热量只统计当季
        state.lastHourHeatGJ = totalHeatToBuy
        state.seasonHeatGJ += totalHeatToBuy
    }

    private fun closeDay(endedDayIndex: Long) {
        val dayDate = dateOf(endedDayIndex * 24)
        val t = state.today
        // 人工、外包、维修、折旧、利息已按小时实时计提（accrueHourlyFixedCosts），日终结转不再一次性补记
        val baseProfit = t.income + t.energySales - t.heatCost - t.utility - t.labor - t.outsource - t.repair - t.depreciation - t.tax - t.interest - t.other
        // 智慧热网盈利分红：仅当日基础经营利润为正时按方案比例计提，计入外包支出
        val smartNet = outsourcePlan(OutsourceType.SMART_NET)
        val dividend = if (baseProfit > 0.0 && smartNet != null && smartNet.dividendRate > 0.0) baseProfit * smartNet.dividendRate else 0.0
        if (dividend > 0.0) t.outsource += dividend
        val profit = baseProfit - dividend
        state.cash += profit
        if (state.cash < 0 && state.debt < state.creditLimit) {
            val draw = min(-state.cash, state.creditLimit - state.debt)
            state.debt += draw
            state.cash += draw
        }
        state.ledger.add(DayLedger(dayDate.dateText, endedDayIndex, t.income, t.heatCost, t.utility, t.labor, t.outsource, t.repair, t.depreciation, t.tax, t.interest, t.other, profit, t.energySales))
        while (state.ledger.size > 400) state.ledger.removeAt(0)
        state.seasonIncome += t.income; state.seasonEnergySales += t.energySales; state.seasonHeatCost += t.heatCost; state.seasonUtility += t.utility
        state.seasonLabor += t.labor; state.seasonOutsource += t.outsource; state.seasonRepair += t.repair
        state.seasonDepreciation += t.depreciation; state.seasonTax += t.tax; state.seasonInterest += t.interest; state.seasonOther += t.other
        state.lifetimeIncome += t.income + t.energySales; state.lifetimeProfit += profit
        t.reset()
        // 满意度与口碑、物业上缴率的日级变化
        if (state.communityStates.isNotEmpty()) {
            val heatingDay = dateOf(endedDayIndex * 24 + 12).isHeatingSeason
            var satSum = 0.0
            for ((id, s) in state.communityStates) {
                val d = catalog.community(id)
                satSum += s.satisfied
                if (s.satisfied < 88.0) s.complaints += ((88.0 - s.satisfied) / 4.0).roundToInt().coerceAtLeast(1)
                if (heatingDay) {
                    if (s.isUntaken) {
                        val target = basePropertyPayRatio(d, s.friendliness)
                        s.payRatio += (target - s.payRatio) * 0.004
                        s.payRatio = s.payRatio.coerceIn(0.40, 0.96)
                    } else {
                        val target = (0.89 + state.reputation / 100.0 * 0.05 + s.satisfied / 100.0 * 0.03).coerceIn(0.80, 0.99)
                        s.collectionRate += (target - s.collectionRate) * 0.006
                        s.collectionRate = s.collectionRate.coerceIn(0.78, 0.99)
                    }
                }
            }
            val avgSat = satSum / state.communityStates.size
            state.reputation = (state.reputation + ((avgSat - 85.0) * 0.002).coerceIn(-0.05, 0.05)).coerceIn(0.0, 100.0)
        }
    }

    // ─── 报表辅助 ─────────────────────────────────────────────────

    fun seasonProfit(): Double = state.seasonIncome + state.seasonEnergySales - state.seasonHeatCost - state.seasonUtility - state.seasonLabor -
        state.seasonOutsource - state.seasonRepair - state.seasonDepreciation - state.seasonTax - state.seasonInterest - state.seasonOther

    fun ledgerBetween(fromDay: Long, toDay: Long): List<DayLedger> = state.ledger.filter { it.gameDay in fromDay..toDay }

    fun achievements(): List<Pair<String, Boolean>> {
        val n = activeCount()
        val area = activeAreaWan()
        val hasBuild = state.ownedPlants.any { !it.acquired }
        val hasAcquire = state.ownedPlants.any { it.acquired }
        return listOf(
            "签约 10 个小区" to (n >= 10),
            "签约 50 个小区" to (n >= 50),
            "签约 100 个小区" to (n >= 100),
            "签约 200 个小区" to (n >= 200),
            "签约 400 个小区" to (n >= 400),
            "全城 1000 小区在供" to (n >= 1000),
            "在供面积 100 万㎡" to (area >= 100.0),
            "在供面积 500 万㎡" to (area >= 500.0),
            "在供面积 2000 万㎡" to (area >= 2000.0),
            "首座建设热源" to hasBuild,
            "首次收购热源" to hasAcquire,
            "福利升至六险二金" to (state.welfareStage >= 3),
            "入驻第二座城市" to (state.cityCount >= 2),
            "累计利润 1 亿元" to (state.lifetimeProfit >= 100_000_000.0)
        )
    }
}
