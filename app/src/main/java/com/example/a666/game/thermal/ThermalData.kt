package com.example.a666.game.thermal

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 《热力公司模拟器》静态数据与规则目录（纯 Kotlin，不依赖 Android，便于单测）。
 *
 * 时间：现实 1 秒 = 游戏 1 小时（24 秒 = 1 游戏日）；离线封顶 24 实际小时。
 * 热量单位统一 GJ；H 市 10 片区 1000 小区，后续新城市 900–1300 小区（每片区 100 个）。
 * 热源按全球集中供热资料扩展为 17 类，H 市 24 座初始热源，新城市 25 座。
 */

const val SECONDS_PER_GAME_HOUR = 1.0
const val OFFLINE_CAP_REAL_MS = 24L * 60 * 60 * 1000
const val OFFLINE_CAP_GAME_HOURS = 24 * 60 * 60 // 86400
const val HOURS_PER_DAY = 24
const val START_YEAR = 2026
const val START_GAME_HOUR = 8L // 2026-09-01 08:00
const val DAYS_PER_YEAR = 365
const val BASE_ORDINAL_SEP1 = 243 // 2026-09-01 是当年第 244 天（0 基 243）

enum class SeasonPhase(val label: String) {
    PREPARE("供暖准备期"), CHARGE("收费期"), HEATING("供暖季"), POST("停暖结算期"), OFFSEASON("非供暖季")
}

data class GameDate(val year: Int, val month: Int, val day: Int, val hour: Int) {
    /** 0 基年内日：1 月 1 日 = 0 */
    val dayOfYear0: Int get() = dayOfYearOf(month, day) - 1
    val isHeatingSeason: Boolean get() = isHeatingDoy(dayOfYear0)
    val phase: SeasonPhase get() = phaseOf(month, day)
    /** 本供暖季归属年份：1-3 月算上一年冬季 */
    val heatingSeasonYear: Int get() = if (month <= 6) year - 1 else year
    val dateText: String get() = "%04d-%02d-%02d".format(year, month, day)
    val clockText: String get() = "%02d:%02d".format(hour, 0)
    val seasonDay: Int
        get() {
            if (!isHeatingSeason) return 0
            val startOrd = ordinalOf(year, 11, 15)
            val curOrd = ordinalOf(year, month, day)
            val s = if (month <= 6) startOrd - DAYS_PER_YEAR else startOrd
            return (curOrd - s).toInt() + 1
        }
}

private val MONTH_DAYS = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
private val MONTH_START = IntArray(13).also { arr ->
    var acc = 0
    for (m in 1..12) { arr[m] = acc; acc += MONTH_DAYS[m - 1] }
    arr[0] = 0
}

fun dayOfYearOf(month: Int, day: Int): Int = MONTH_START[month.coerceIn(1, 12)] + day
fun ordinalOf(year: Int, month: Int, day: Int): Long = (year - START_YEAR) * DAYS_PER_YEAR + dayOfYearOf(month, day) - 1L
fun isHeatingDoy(doy0: Int): Boolean = doy0 >= 318 || doy0 <= 73 // 11/15–3/15 共 121 天
fun phaseOf(month: Int, day: Int): SeasonPhase {
    val doy = dayOfYearOf(month, day) - 1
    return when {
        isHeatingDoy(doy) -> SeasonPhase.HEATING
        month == 10 -> SeasonPhase.CHARGE
        month == 11 && day <= 14 -> SeasonPhase.CHARGE
        month == 9 -> SeasonPhase.PREPARE
        month >= 3 && month <= 4 -> SeasonPhase.POST
        else -> SeasonPhase.OFFSEASON
    }
}

fun dateOf(gameHour: Long): GameDate {
    val totalDays = BASE_ORDINAL_SEP1 + gameHour / 24
    val year = START_YEAR + (totalDays / DAYS_PER_YEAR).toInt()
    val doy0 = (totalDays % DAYS_PER_YEAR).toInt()
    var m = 1
    while (m < 12 && doy0 >= MONTH_START[m + 1]) m++
    val day = doy0 - MONTH_START[m] + 1
    return GameDate(year, m, day, (gameHour % 24).toInt())
}

/**
 * 热费缴纳节奏：10/1–1/15 共 107 天，权重合计 1。
 * 10/1–11/10 供暖前集中预收（40.0%，逐日抬升）；
 * 11/11–12/1 供暖初期集中缴费（55.0%）；
 * 12/2–12/20 明显减缓（4.0%，逐日回落）；
 * 12/21–1/15 零星缴费至截止（1.0%，逐日回落）。
 */
const val PAYMENT_WINDOW_DAYS = 107
val PAYMENT_DAILY_WEIGHTS: DoubleArray = run {
    val raw = DoubleArray(PAYMENT_WINDOW_DAYS)
    for (i in 0..40) raw[i] = 0.9 + 1.4 * i / 40.0
    for (i in 41..61) raw[i] = 2.2
    for (i in 62..80) raw[i] = 0.85 - 0.70 * (i - 62) / 18.0
    for (i in 81..106) raw[i] = 0.42 - 0.18 * (i - 81) / 25.0
    val segments = arrayOf(
        (0..40) to 0.400,
        (41..61) to 0.550,
        (62..80) to 0.040,
        (81..106) to 0.010
    )
    for ((range, target) in segments) {
        val sum = range.sumOf { raw[it] }
        for (i in range) raw[i] = raw[i] / sum * target
    }
    raw
}
fun paymentDayIndex(date: GameDate): Int = when (date.month) {
    10 -> date.day - 1
    11 -> 31 + date.day - 1
    12 -> 61 + date.day - 1
    1 -> 92 + date.day - 1
    else -> -1
}.let { if (it in 0 until PAYMENT_WINDOW_DAYS) it else -1 }

/** 每天收费的随机起伏幅度：±15%，按缴费阶段归一化，保证四阶段总占比不变 */
private const val PAYMENT_DAILY_JITTER = 0.15
/** 每小时随机起伏幅度：±30%，按 白天/上半夜/后半夜 三组分别归一化，保证 88%/11%/1% 不变 */
private const val PAYMENT_HOURLY_JITTER = 0.30
const val PAYMENT_DAY_HOURS_SHARE = 0.88
const val PAYMENT_EVENING_HOURS_SHARE = 0.11
const val PAYMENT_NIGHT_HOURS_SHARE = 0.01

/** 用供暖季年份+日期索引+场景盐生成确定性伪随机数，同一存档重算结果一致 */
private fun paymentRandom01(seasonYear: Int, dayIndex: Int, salt: Int): Double {
    val seed = seasonYear.toLong() * 1_000_003L + dayIndex.toLong() * 97_409L + salt.toLong() * 7_919L
    return java.util.Random(seed).nextDouble()
}

private val paymentSeasonWeightCache = java.util.concurrent.ConcurrentHashMap<Int, DoubleArray>()

/** 按供暖季生成带随机起伏、但各阶段总占比严格不变的每日缴费权重 */
private fun paymentSeasonWeights(seasonYear: Int): DoubleArray =
    paymentSeasonWeightCache.getOrPut(seasonYear) {
        val out = DoubleArray(PAYMENT_WINDOW_DAYS)
        val stages = arrayOf(0..40 to 0.400, 41..61 to 0.550, 62..80 to 0.040, 81..106 to 0.010)
        for ((range, target) in stages) {
            var sum = 0.0
            for (i in range) {
                val jitter = 1.0 - PAYMENT_DAILY_JITTER + 2.0 * PAYMENT_DAILY_JITTER * paymentRandom01(seasonYear, i, 11)
                out[i] = PAYMENT_DAILY_WEIGHTS[i] * jitter
                sum += out[i]
            }
            for (i in range) out[i] = out[i] / sum * target
        }
        out
    }

fun paymentDailyWeight(date: GameDate): Double {
    val i = paymentDayIndex(date)
    if (i < 0) return 0.0
    return paymentSeasonWeights(date.heatingSeasonYear)[i]
}

/**
 * 某天某小时占当天缴费户数的比例。
 * 白天 6:00–17:59 合计 88%，上半夜 18:00–23:59 合计 11%，后半夜 0:00–5:59 合计 1%；
 * 每组内各小时在 ±30% 范围内随机后归一到组占比，因此每天比例严格成立、各小时又不均匀。
 */
fun paymentHourlyFraction(date: GameDate, hour: Int = date.hour): Double {
    val dayIndex = paymentDayIndex(date)
    if (dayIndex < 0) return 0.0
    val h = hour.coerceIn(0, 23)
    val start: Int
    val end: Int
    val target: Double
    when (h) {
        in 6..17 -> { start = 6; end = 17; target = PAYMENT_DAY_HOURS_SHARE }
        in 18..23 -> { start = 18; end = 23; target = PAYMENT_EVENING_HOURS_SHARE }
        else -> { start = 0; end = 5; target = PAYMENT_NIGHT_HOURS_SHARE }
    }
    val seasonYear = date.heatingSeasonYear
    var sum = 0.0
    var raw = 0.0
    for (x in start..end) {
        val r = 1.0 - PAYMENT_HOURLY_JITTER + 2.0 * PAYMENT_HOURLY_JITTER * paymentRandom01(seasonYear, dayIndex, 1000 + x)
        if (x == h) raw = r
        sum += r
    }
    return raw / sum * target
}

fun paymentCumulativeProgress(date: GameDate): Double {
    val i = paymentDayIndex(date)
    if (i < 0) return 0.0
    var acc = 0.0
    for (k in 0..i) acc += PAYMENT_DAILY_WEIGHTS[k]
    return acc
}
fun paymentStageLabel(date: GameDate): String = when {
    date.month == 10 || (date.month == 11 && date.day <= 10) -> "供暖前集中预收期（10/1–11/10）"
    (date.month == 11 && date.day >= 11) || (date.month == 12 && date.day <= 1) -> "供暖初期集中缴费期（11/11–12/1）"
    date.month == 12 && date.day <= 20 -> "缴费减缓期（12/2–12/20）"
    date.month == 12 || (date.month == 1 && date.day <= 15) -> "零星缴费期（12/21–1/15）"
    date.month == 1 || date.month == 2 -> "本季缴费期已结束（欠费靠稽查/催收）"
    else -> "非缴费期（10/1 起下季预收）"
}

/** 虚拟城市 H 市（菏泽牡丹区）历史气候平均气温，详见 ThermalClimate.kt */

/** 需热气温系数：供暖季平均约 1.0，寒潮 1.5+，暖天 0.4 */
fun weatherFactor(temp: Double): Double = ((18.0 - temp) / 16.0).coerceIn(0.35, 1.65)

/** 冷热源补充：每多 1℃ 寒潮，负荷约增加 1/16 */
fun fmtMoney(v: Double): String {
    val a = kotlin.math.abs(v)
    fun f(x: Double, d: Int = 1) = String.format("%.${d}f", x)
    return when {
        a >= 100_000_000 -> f(v / 100_000_000, 2) + "亿"
        a >= 10_000 -> f(v / 10_000, 1) + "万"
        else -> if (a < 0.5) "0元" else f(v, 0) + "元"
    }
}

fun fmtWan(v: Double): String = String.format("%.1f万", v / 10_000.0)
fun fmtArea(m2: Double): String {
    val w = m2 / 10_000.0
    return if (w >= 100) String.format("%.0f万㎡", w) else String.format("%.1f万㎡", w)
}
fun fmtGJ(gj: Double): String = if (gj >= 10_000) String.format("%.1f万GJ", gj / 10_000.0) else String.format("%.0fGJ", gj)

// ─── 城市与小区目录 ─────────────────────────────────────────────

enum class SizeClass(val label: String) { SUPER("超级大盘"), LARGE("大型"), MEDIUM("中型"), SMALL("小型") }

enum class EnergyClass(val label: String, val heatGJ: Double, val heatLoadW: Double, val baseLoss: Double, val factor: Double) {
    SAVING("节能建筑", 0.30, 38.0, 0.045, 0.82),
    NORMAL("普通建筑", 0.36, 45.0, 0.055, 1.0),
    OLD("老旧建筑", 0.42, 52.0, 0.085, 1.18)
}

/**
 * 采暖末端模式：集中水系统四类，可单独存在或混搭。
 * heatFactor 为综合热耗系数（1.00=旧版平均水平），comfortOffset 为体感温度修正（℃）。
 */
enum class HeatingMode(
    val bit: Int, val label: String, val heatFactor: Double,
    val comfortOffset: Double, val supplyTempLabel: String
) {
    RADIATOR(1, "暖气片", 1.04, 0.0, "75/50℃"),
    FLOOR(2, "水地暖", 0.92, 0.5, "35–45℃"),
    FAN_COIL(4, "风机盘管", 1.02, -0.3, "45–60℃"),
    WARM_AIR(8, "热风与暖风机", 1.16, -1.0, "60–80℃")
}

data class CityDef(val index: Int, val name: String, val districts: List<String>, val communityCount: Int)

/** 房屋类型：可单独存在、两两/三三混搭或四类全有 */
enum class HouseType(val bit: Int, val label: String) {
    ELEVATOR(1, "电梯"),
    WALKUP(2, "步梯"),
    BUNGALOW(4, "平房"),
    VILLA(8, "别墅")
}

data class CommunityDef(
    val id: Int,
    val cityIndex: Int,
    val cityName: String,
    val district: String,
    val name: String,
    val sizeClass: SizeClass,
    val buildings: Int,
    val households: Int,
    val totalArea: Double,
    val usableRatio: Double,
    val occupancy: Double,
    val heatingRate: Double,
    val energyClass: EnergyClass,
    val nonResRatio: Double,
    val lowIncomeRatio: Double,
    val propertyFriendliness: Double,
    val initWater: Int,
    val initElec: Int,
    val waterNegotiated: Double,
    val elecNegotiated: Double,
    val elevatorHouseholds: Int,
    val walkupHouseholds: Int,
    val bungalowHouseholds: Int,
    val villaHouseholds: Int,
    val elevatorCommonRatio: Double,
    val walkupCommonRatio: Double,
    val bungalowCommonRatio: Double,
    val villaCommonRatio: Double,
    val radiatorShare: Double,
    val floorShare: Double,
    val fanCoilShare: Double,
    val warmAirShare: Double,
    val stationAge: Int,
    val pipeLengthKm: Double
) {
    /** 计费供暖面积（套内折算，不含用暖率） */
    val heatingArea: Double get() = totalArea * usableRatio
    /** 兼容旧字段：平房 + 别墅合计 */
    val detachedHouseholds: Int get() = bungalowHouseholds + villaHouseholds
    /** 当前小区出现的房屋类型（按电梯/步梯/平房/别墅顺序） */
    val houseTypes: List<HouseType>
        get() = HouseType.values().filter { householdsOf(it) > 0 }
    /** 纯电梯、电梯+平房、四类混合等展示标签 */
    val housingMixLabel: String
        get() {
            val types = houseTypes
            return if (types.size == 1) "纯${types[0].label}" else types.joinToString("+") { it.label }
        }
    fun householdsOf(type: HouseType): Int = when (type) {
        HouseType.ELEVATOR -> elevatorHouseholds
        HouseType.WALKUP -> walkupHouseholds
        HouseType.BUNGALOW -> bungalowHouseholds
        HouseType.VILLA -> villaHouseholds
    }
    fun commonRatioOf(type: HouseType): Double = when (type) {
        HouseType.ELEVATOR -> elevatorCommonRatio
        HouseType.WALKUP -> walkupCommonRatio
        HouseType.BUNGALOW -> bungalowCommonRatio
        HouseType.VILLA -> villaCommonRatio
    }
    fun heatingModeShare(mode: HeatingMode): Double = when (mode) {
        HeatingMode.RADIATOR -> radiatorShare
        HeatingMode.FLOOR -> floorShare
        HeatingMode.FAN_COIL -> fanCoilShare
        HeatingMode.WARM_AIR -> warmAirShare
    }
    val heatingModes: List<HeatingMode>
        get() = HeatingMode.values().filter { heatingModeShare(it) > 1e-9 }
    val heatingMixLabel: String
        get() {
            val modes = heatingModes
            return if (modes.size == 1) "纯${modes[0].label}" else modes.joinToString("+") { it.label }
        }
    val heatingModeMixLabel: String
        get() = HeatingMode.values().filter { heatingModeShare(it) > 1e-9 }
            .joinToString(" · ") { "${it.label}${(heatingModeShare(it) * 100).roundToInt()}%" }
    val dominantHeatingMode: HeatingMode
        get() = HeatingMode.values().maxByOrNull { heatingModeShare(it) } ?: HeatingMode.RADIATOR
    val modeHeatFactor: Double
        get() {
            var v = 0.0
            for (m in HeatingMode.values()) v += heatingModeShare(m) * m.heatFactor
            return v
        }
    val modeComfortOffset: Double
        get() {
            var v = 0.0
            for (m in HeatingMode.values()) v += heatingModeShare(m) * m.comfortOffset
            return v
        }
    val blendedHeatPrice: Double
        get() = (1.0 - nonResRatio - lowIncomeRatio) * HEAT_PRICE_RESIDENT +
            nonResRatio * HEAT_PRICE_NONRES + lowIncomeRatio * HEAT_PRICE_LOW
}

const val HEAT_PRICE_RESIDENT = 24.0
const val HEAT_PRICE_NONRES = 30.0
const val HEAT_PRICE_LOW = 20.0
const val WATER_PRICE_RESIDENT = 3.90
const val ELEC_PRICE_RESIDENT = 0.5550
const val ELEC_PRICE_RESIDENT_HV = 0.5010

// ─── 供暖调控与用暖率年度反馈 ─────────────────────────────────
/** 室温下限默认 18℃；可调范围 12.0–28.0℃，步进 0.1℃ */
const val ROOM_TEMP_MIN_DEFAULT = 18.0
const val ROOM_TEMP_MIN_LOW = 12.0
const val ROOM_TEMP_MIN_HIGH = 28.0
const val ROOM_TEMP_MIN_STEP = 0.1
/** 室温下限相对 18℃ 每 ±1℃，热负荷系数 ±4% */
const val ROOM_TEMP_HEAT_LOAD_PER_DEG = 0.04
/** 满供时实际室温比室温下限高 1℃ */
const val ROOM_TEMP_FULL_SUPPLY_MARGIN = 1.0
/** 有效供热比例每缺 100%，实际室温下降 8℃ */
const val ROOM_TEMP_SUPPLY_DROP_C = 8.0
/** 舒适度基准：19℃ 对应 95 分，每 ±1℃ 约 ±4 分 */
const val ROOM_TEMP_COMFORT_REF = 19.0
const val ROOM_TEMP_COMFORT_BASE = 95.0
const val ROOM_TEMP_COMFORT_PER_DEG = 4.0
/** 年度用暖率调整：季均温相对 19℃ 每 ±1℃ 调整 ±1 个百分点，每年最多 ±5 个百分点 */
const val HEATING_RATE_NEUTRAL_TEMP = 19.0
const val HEATING_RATE_MAX_DELTA_PP = 5.0
/** 累计供暖不足 30 天（720 小时）不参与年度用暖率调整 */
const val HEATING_RATE_EVAL_MIN_HOURS = 30 * 24

fun clampRoomTempMin(v: Double): Double =
    (v.coerceIn(ROOM_TEMP_MIN_LOW, ROOM_TEMP_MIN_HIGH) * 10.0).roundToInt() / 10.0

fun roomTempHeatFactor(tempMin: Double): Double =
    1.0 + (tempMin - 18.0) * ROOM_TEMP_HEAT_LOAD_PER_DEG

data class ArrearsCounts(val elevator: Int, val walkup: Int, val bungalow: Int, val villa: Int)

const val INSPECT_PRICE_ELEVATOR = 0.30
const val INSPECT_PRICE_WALKUP = 0.50
const val INSPECT_PRICE_BUNGALOW = 0.80
const val INSPECT_PRICE_VILLA = 0.80
const val INSPECT_PRICE_DETACHED = 0.80
const val INSPECT_MAX_UNIT_PRICE = 0.80

fun inspectionArrearsFee(elevator: Int, walkup: Int, bungalow: Int, villa: Int): Double =
    elevator.coerceAtLeast(0) * INSPECT_PRICE_ELEVATOR +
        walkup.coerceAtLeast(0) * INSPECT_PRICE_WALKUP +
        bungalow.coerceAtLeast(0) * INSPECT_PRICE_BUNGALOW +
        villa.coerceAtLeast(0) * INSPECT_PRICE_VILLA

/** 兼容旧调用：单列“独栋”并入户数按平房单价计 */
fun inspectionArrearsFee(elevator: Int, walkup: Int, detached: Int): Double =
    inspectionArrearsFee(elevator, walkup, detached, 0)

const val COMMUNITIES_PER_DISTRICT = 100
val CITY_COMMUNITY_COUNTS = intArrayOf(1000, 900, 1100, 1300)
/** 单小区热风与暖风机份额上限；仅非居民占比达到门槛的小区可出现 */
const val HEATING_MODE_WARM_AIR_MAX_SHARE = 0.15
const val HEATING_MODE_WARM_AIR_MIN_NONRES = 0.10

private val DISTRICTS_H = listOf("东城", "西城", "南城", "北城", "高新", "经开", "老城", "新城", "滨河", "临港")
private val DISTRICTS_EXTRA_POOL = listOf(
    "东城", "西城", "南城", "北城", "高新", "经开", "滨湖", "临港",
    "老城", "新城", "河东", "河西", "空港"
)
val EXTRA_CITY_NAMES = listOf("L市", "Q市", "Y市")

val EXTRA_CITY_EXPAND_COST = doubleArrayOf(30_000_000.0, 50_000_000.0, 80_000_000.0)

private val NAME_A = listOf(
    "锦绣", "华府", "澜庭", "润景", "天悦", "龙湾", "御景", "盛世", "金域", "翠湖",
    "书香", "紫薇", "牡丹", "国色", "嘉和", "祥和", "瑞景", "颐和", "明珠", "阳光",
    "水岸", "云栖", "枫林", "橡树", "碧桂", "海棠", "丁香", "玫瑰", "百合", "望江",
    "听涛", "观澜", "星河", "银河", "月亮", "太阳", "朝阳", "晨光", "霞光", "春晖",
    "夏荷", "秋实", "冬韵", "平安", "吉祥", "如意", "幸福", "康乐", "福源", "禄康",
    "寿安", "喜盈", "财源", "广厦", "安居", "乐业", "和谐", "文明", "富强", "振兴"
)
private val NAME_B = listOf(
    "花园", "家园", "新城", "名邸", "公馆", "世家", "府邸", "佳苑", "雅苑", "馨苑",
    "华庭", "嘉园", "丽景", "美景", "春城", "绿洲", "港湾", "小镇", "里", "台",
    "广场", "国际", "学府", "庄园", "一号", "首府", "大院", "公寓", "社区", "苑"
)

private val SIZE_PATTERN = listOf(
    SizeClass.SUPER,
    SizeClass.LARGE, SizeClass.LARGE, SizeClass.LARGE,
    SizeClass.MEDIUM, SizeClass.MEDIUM, SizeClass.MEDIUM, SizeClass.MEDIUM, SizeClass.MEDIUM, SizeClass.MEDIUM, SizeClass.MEDIUM,
    SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL, SizeClass.SMALL
)

data class ThermalCatalog(
    val cities: List<CityDef>,
    val communities: List<CommunityDef>,
    val sources: List<SourceDef>
) {
    private val commMap: Map<Int, CommunityDef> = communities.associateBy { it.id }
    fun community(id: Int): CommunityDef = commMap[id] ?: communities.first()
    fun source(id: Int): SourceDef = sources.firstOrNull { it.id == id } ?: sources.first()
    fun communitiesOfCity(city: Int): List<CommunityDef> = communities.filter { it.cityIndex == city }
    fun sourcesOfCity(city: Int): List<SourceDef> = sources.filter { it.cityIndex == city }

    companion object {
        fun generate(cityCount: Int): ThermalCatalog {
            val cities = ArrayList<CityDef>()
            val comms = ArrayList<CommunityDef>()
            val sources = ArrayList<SourceDef>()
            cities.add(CityDef(0, "H市", DISTRICTS_H, CITY_COMMUNITY_COUNTS[0]))
            buildCityCommunities(0, "H市", DISTRICTS_H, CITY_COMMUNITY_COUNTS[0], comms)
            sources.addAll(hSources())
            for (ci in 1 until cityCount.coerceIn(1, 4)) {
                val nm = EXTRA_CITY_NAMES[ci - 1]
                val count = CITY_COMMUNITY_COUNTS[ci]
                val dCount = count / COMMUNITIES_PER_DISTRICT
                val districts = DISTRICTS_EXTRA_POOL.take(dCount)
                cities.add(CityDef(ci, nm, districts.map { it + "区" }, count))
                buildCityCommunities(ci, nm, districts, count, comms)
                sources.addAll(extraSources(ci, nm, count))
            }
            return ThermalCatalog(cities, comms, sources)
        }

        // 片区画像：1=老城（6、8），2=新区/节能（4、7），0=一般
        private fun districtProfile(dIdx: Int): Int = when (dIdx) {
            6, 8 -> 1
            4, 7 -> 2
            else -> 0
        }

        private fun cityHouseBase(cityIndex: Int): DoubleArray {
            val e0 = when (cityIndex) {
                0 -> 36.7
                1 -> 34.0
                2 -> 39.5
                else -> 42.0
            }
            val detached = when (cityIndex) {
                0 -> 6.0
                1 -> 6.5
                2 -> 5.5
                else -> 5.0
            }
            val b0 = detached * 0.75
            val v0 = detached * 0.25
            return doubleArrayOf(e0, 100.0 - e0 - detached, b0, v0)
        }

        private fun normalizeFour(e: Double, w: Double, b: Double, v: Double): DoubleArray {
            val ee = e.coerceAtLeast(10.0)
            val bb = b.coerceAtLeast(0.5)
            val vv = v.coerceAtLeast(0.5)
            val ww = w.coerceAtLeast(20.0)
            val sum = ee + ww + bb + vv
            return doubleArrayOf(ee / sum, ww / sum, bb / sum, vv / sum)
        }

        /** 片区四类目标占比（顺序 电梯/步梯/平房/别墅），含建筑年代修正，和为 1 */
        private fun districtHouseTargets(cityIndex: Int, dIdx: Int, energy: EnergyClass): DoubleArray {
            val base = cityHouseBase(cityIndex)
            var e = base[0]
            var b = base[2]
            var v = base[3]
            when (districtProfile(dIdx)) {
                1 -> { e -= 12.0; b += 4.0 }
                2 -> { e += 10.0; b -= 3.0; v += 0.5 }
            }
            when (energy) {
                EnergyClass.SAVING -> { e += 3.0; b -= 1.0; v += 0.5 }
                EnergyClass.OLD -> { e -= 3.0; b += 2.0; v -= 0.5 }
                EnergyClass.NORMAL -> {}
            }
            val w = 100.0 - e - b - v
            return normalizeFour(e, w, b, v)
        }

        private fun pickTypeCount(rnd: Random, profile: Int): Int {
            val p = when (profile) {
                1 -> doubleArrayOf(0.18, 0.34, 0.32, 0.16)
                2 -> doubleArrayOf(0.12, 0.26, 0.34, 0.28)
                else -> doubleArrayOf(0.12, 0.30, 0.34, 0.24)
            }
            val r = rnd.nextDouble()
            var acc = 0.0
            for (i in 0 until 4) {
                acc += p[i]
                if (r < acc) return i + 1
            }
            return 4
        }

        private fun pickMask(rnd: Random, k: Int, targets: DoubleArray): Int {
            val remaining = mutableListOf(0, 1, 2, 3)
            var mask = 0
            repeat(k) {
                val sum = remaining.sumOf { targets[it] }
                var r = rnd.nextDouble() * sum
                var pick = remaining.last()
                for (t in remaining) {
                    r -= targets[t]
                    if (r <= 0.0) { pick = t; break }
                }
                mask = mask or (1 shl pick)
                remaining.remove(pick)
            }
            return mask
        }

        /** 每城保底 34 个小区覆盖全部 15 种组合：每种至少 2 个，纯平房/纯别墅各至少 4 个 */
        private fun buildPatternMasks(cityIndex: Int, total: Int): IntArray {
            val masks = IntArray(total)
            val used = BooleanArray(total)
            val quotas = ArrayList<Int>()
            for (m in 1..15) { quotas.add(m); quotas.add(m) }
            quotas.add(4); quotas.add(4); quotas.add(8); quotas.add(8)

            val qRnd = Random(0x51A7L * (cityIndex + 3))
            for (mask in quotas) {
                val prefs: IntArray = when (mask) {
                    4 -> intArrayOf(1, 0, 2)          // 纯平房偏老城
                    1, 8 -> intArrayOf(2, 0, 1)       // 纯电梯/纯别墅偏新区与一般片区
                    2 -> intArrayOf(1, 0, 2)          // 纯步梯偏老城与一般片区
                    else -> intArrayOf(0, 1, 2)
                }
                var candidates = ArrayList<Int>()
                for (p in prefs) {
                    candidates = ArrayList()
                    for (idx in 0 until total) {
                        if (!used[idx] && districtProfile(idx / COMMUNITIES_PER_DISTRICT) == p) candidates.add(idx)
                    }
                    if (candidates.isNotEmpty()) break
                }
                if (candidates.isEmpty()) {
                    for (idx in 0 until total) if (!used[idx]) candidates.add(idx)
                }
                val chosen = candidates[qRnd.nextInt(candidates.size)]
                used[chosen] = true
                masks[chosen] = mask
            }

            val rnd = Random(0x9E3779B9L * (cityIndex + 7))
            for (idx in 0 until total) {
                if (masks[idx] != 0) continue
                val dIdx = idx / COMMUNITIES_PER_DISTRICT
                val k = pickTypeCount(rnd, districtProfile(dIdx))
                val targets = districtHouseTargets(cityIndex, dIdx, EnergyClass.NORMAL)
                masks[idx] = pickMask(rnd, k, targets)
            }
            return masks
        }

        private fun triangular(rnd: Random, min: Double, max: Double, mode: Double): Double {
            val u = rnd.nextDouble()
            val c = (mode - min) / (max - min)
            return if (u < c) min + sqrt(u * (max - min) * (mode - min))
            else max - sqrt((1.0 - u) * (max - min) * (max - mode))
        }

        private fun allocateHouseholds(total: Int, mask: Int, targets: DoubleArray, rnd: Random): IntArray {
            val weights = DoubleArray(4)
            var sum = 0.0
            for (t in 0..3) {
                if ((mask and (1 shl t)) != 0) {
                    weights[t] = targets[t] * (0.6 + rnd.nextDouble() * 0.8)
                    sum += weights[t]
                }
            }
            val counts = IntArray(4)
            if (sum <= 0.0) { counts[0] = total; return counts }
            val fractions = DoubleArray(4)
            var assigned = 0
            for (t in 0..3) {
                if (weights[t] <= 0.0) continue
                val exact = total * weights[t] / sum
                val base = max(1, floor(exact).toInt())
                counts[t] = base
                fractions[t] = exact - floor(exact)
                assigned += base
            }
            while (assigned < total) {
                var best = -1
                var bestFrac = -1.0
                for (t in 0..3) {
                    if (weights[t] > 0.0 && fractions[t] > bestFrac) {
                        bestFrac = fractions[t]; best = t
                    }
                }
                if (best < 0) break
                counts[best]++
                fractions[best] = -1.0
                assigned++
            }
            while (assigned > total) {
                var best = -1
                var bestCount = 1
                for (t in 0..3) {
                    if (counts[t] > bestCount) { bestCount = counts[t]; best = t }
                }
                if (best < 0) break
                counts[best]--
                assigned--
            }
            return counts
        }

        /** 按片区、建筑年代、房屋形态与非居民占比计算四类采暖末端目标占比（顺序 暖气片/水地暖/风机盘管/热风） */
        private fun heatingTargetShares(dIdx: Int, def: CommunityDef): DoubleArray {
            val base = when (districtProfile(dIdx)) {
                1 -> doubleArrayOf(0.62, 0.29, 0.06, 0.03) // 老城：暖气片为主
                2 -> doubleArrayOf(0.24, 0.67, 0.07, 0.02) // 新区：水地暖为主
                else -> doubleArrayOf(0.47, 0.43, 0.07, 0.03)
            }
            var r = base[0]; var f = base[1]; var c = base[2]; var w = base[3]
            when (def.energyClass) {
                EnergyClass.SAVING -> { r -= 0.10; f += 0.09; c += 0.01 }
                EnergyClass.OLD -> { r += 0.10; f -= 0.09; c -= 0.01 }
                EnergyClass.NORMAL -> {}
            }
            val hh = def.households.toDouble().coerceAtLeast(1.0)
            val e = def.elevatorHouseholds.toDouble() / hh
            val wk = def.walkupHouseholds.toDouble() / hh
            val b = def.bungalowHouseholds.toDouble() / hh
            val v = def.villaHouseholds.toDouble() / hh
            val lowRise = wk + b
            r += lowRise * 0.12
            f -= lowRise * 0.10
            c -= lowRise * 0.02
            val highRise = e + v
            f += highRise * 0.05
            c += v * 0.20
            r -= v * 0.12
            if (def.nonResRatio >= HEATING_MODE_WARM_AIR_MIN_NONRES) {
                w += (def.nonResRatio - HEATING_MODE_WARM_AIR_MIN_NONRES) * 0.12
                c += (def.nonResRatio - HEATING_MODE_WARM_AIR_MIN_NONRES) * 0.15
            } else {
                w = 0.0
            }
            r = r.coerceAtLeast(0.01)
            f = f.coerceAtLeast(0.01)
            c = c.coerceAtLeast(0.01)
            w = w.coerceIn(0.0, HEATING_MODE_WARM_AIR_MAX_SHARE)
            val sum = r + f + c + w
            return doubleArrayOf(r / sum, f / sum, c / sum, w / sum)
        }

        private fun pickHeatingMask(rnd: Random, profile: Int, allowWarm: Boolean): Int {
            val p = when (profile) {
                1 -> doubleArrayOf(0.92, 0.55, 0.22, if (allowWarm) 0.30 else 0.0)
                2 -> doubleArrayOf(0.55, 0.95, 0.30, if (allowWarm) 0.18 else 0.0)
                else -> doubleArrayOf(0.85, 0.80, 0.28, if (allowWarm) 0.22 else 0.0)
            }
            var mask = 0
            for (i in 0..3) if (rnd.nextDouble() < p[i]) mask = mask or (1 shl i)
            if (mask == 0) mask = when (profile) { 1 -> 1; 2 -> 2; else -> 3 }
            if (mask == 8) mask = 8 or if (profile == 2) 2 else 1
            if (!allowWarm) mask = mask and 7
            if (mask == 0) mask = 1
            return mask
        }

        /** 在 mask 指定的模式之间按目标权重分配 0.1% 份额，合计严格为 1 */
        private fun allocateHeatingShares(mask: Int, targets: DoubleArray, rnd: Random): DoubleArray {
            val out = DoubleArray(4)
            val allowed = (0..3).filter { (mask and (1 shl it)) != 0 }
            if (allowed.isEmpty()) { out[0] = 1.0; return out }
            if (allowed.size == 1) { out[allowed[0]] = 1.0; return out }
            val weights = DoubleArray(4)
            var sum = 0.0
            for (t in allowed) {
                weights[t] = targets[t].coerceAtLeast(0.004) * (0.55 + rnd.nextDouble() * 0.9)
                sum += weights[t]
            }
            val units = 1000
            val remain = units - allowed.size
            val unitsArr = IntArray(4)
            val frac = DoubleArray(4)
            var assigned = 0
            for (t in allowed) {
                val exact = 1.0 + remain * weights[t] / sum
                val base = floor(exact).toInt()
                unitsArr[t] = base
                frac[t] = exact - base
                assigned += base
            }
            while (assigned < units) {
                var best = allowed[0]
                for (t in allowed) if (frac[t] > frac[best]) best = t
                unitsArr[best]++
                frac[best] = -1.0
                assigned++
            }
            if (unitsArr[3] > 150) {
                var excess = unitsArr[3] - 150
                unitsArr[3] = 150
                val others = allowed.filter { it != 3 }
                var idx = 0
                while (excess > 0) {
                    unitsArr[others[idx % others.size]]++
                    idx++
                    excess--
                }
            }
            for (t in allowed) out[t] = unitsArr[t] / 1000.0
            return out
        }

        /**
         * 给一座城市全部小区分配采暖末端构成：
         * 1) 保底覆盖 14 种有效组合（不含纯热风）各至少 2 个，纯暖气片/纯水地暖各至少 6 个，纯风机盘管至少 2 个；
         * 2) 其余小区按片区画像随机组合，热风只在非居民占比 ≥10% 的小区出现且单小区 ≤15%；
         * 3) 使用独立随机序列，不改动既有房屋、公摊、用暖率等随机结果。
         */
        private fun assignHeatingModes(cityIndex: Int, start: Int, out: MutableList<CommunityDef>) {
            val n = out.size - start
            if (n <= 0) return
            val masks = IntArray(n)
            val used = BooleanArray(n)
            val quotas = ArrayList<Int>()
            for (m in 1..15) if (m != 8) { quotas.add(m); quotas.add(m) }
            repeat(4) { quotas.add(1); quotas.add(2) }
            val qRnd = Random(0x51A7C0DEL * (cityIndex + 5))
            for (mask in quotas) {
                val warm = (mask and 8) != 0
                val pool = (0 until n).filter { i ->
                    val d = out[start + i]
                    !used[i] && (!warm || d.nonResRatio >= HEATING_MODE_WARM_AIR_MIN_NONRES)
                }
                if (pool.isEmpty()) continue
                val pref: List<Int> = when {
                    mask == 1 -> pool.filter { districtProfile(it / COMMUNITIES_PER_DISTRICT) == 1 || out[start + it].energyClass == EnergyClass.OLD }
                    mask == 2 -> pool.filter { districtProfile(it / COMMUNITIES_PER_DISTRICT) == 2 || out[start + it].energyClass == EnergyClass.SAVING }
                    mask == 4 -> pool.filter { out[start + it].villaHouseholds > 0 || out[start + it].nonResRatio >= 0.12 }
                    warm -> pool.filter { out[start + it].nonResRatio >= 0.12 }.ifEmpty { pool }
                    else -> pool.filter { districtProfile(it / COMMUNITIES_PER_DISTRICT) == 0 }
                }
                val candidates = pref.ifEmpty { pool }
                val chosen = candidates[qRnd.nextInt(candidates.size)]
                used[chosen] = true
                masks[chosen] = mask
            }
            val pRnd = Random(0x7F4A7C15L * (cityIndex + 11))
            for (i in 0 until n) {
                if (masks[i] != 0) continue
                val d = out[start + i]
                val profile = districtProfile(i / COMMUNITIES_PER_DISTRICT)
                masks[i] = pickHeatingMask(pRnd, profile, d.nonResRatio >= HEATING_MODE_WARM_AIR_MIN_NONRES)
            }
            for (i in 0 until n) {
                val def = out[start + i]
                val allowWarm = def.nonResRatio >= HEATING_MODE_WARM_AIR_MIN_NONRES
                val mask = if (allowWarm) masks[i] else masks[i] and 7
                val targets = heatingTargetShares(i / COMMUNITIES_PER_DISTRICT, def)
                val rnd = Random(def.id * 43L + cityIndex * 17L + 0x2F6E2B1L)
                val s = allocateHeatingShares(mask, targets, rnd)
                out[start + i] = def.copy(
                    radiatorShare = s[0], floorShare = s[1],
                    fanCoilShare = s[2], warmAirShare = s[3]
                )
            }
        }

        private fun buildCityCommunities(
            cityIndex: Int, cityName: String, districts: List<String>, communityCount: Int, out: MutableList<CommunityDef>
        ) {
            val used = HashSet<String>()
            val masks = buildPatternMasks(cityIndex, communityCount)
            val cityStart = out.size
            var local = 0
            for (dIdx in districts.indices) {
                val district = districts[dIdx]
                for (i in 0 until COMMUNITIES_PER_DISTRICT) {
                    val id = cityIndex * 10000 + dIdx * 100 + i
                    val seed = 7919L * (id + 17) + cityIndex * 31
                    val rnd = Random(seed)
                    val size = SIZE_PATTERN[i % SIZE_PATTERN.size]
                    val areaWan = when (size) {
                        SizeClass.SUPER -> 50.0 + rnd.nextDouble() * 100.0
                        SizeClass.LARGE -> 20.0 + rnd.nextDouble() * 30.0
                        SizeClass.MEDIUM -> 8.0 + rnd.nextDouble() * 12.0
                        SizeClass.SMALL -> 2.0 + rnd.nextDouble() * 6.0
                    }
                    val totalArea = (areaWan * 10_000.0 / 100.0).roundToInt() * 100.0
                    val households = max(60, (totalArea / 105.0).roundToInt())
                    val buildings = max(1, (totalArea / 11_500.0).roundToInt())
                    // 保留旧 usableRatio 随机位，确保后续入住率/用暖率等旧字段序列不变
                    rnd.nextDouble()
                    val occupancy = (if (size == SizeClass.SUPER) 0.72 else 0.66) + rnd.nextDouble() * 0.26
                    val heatingRate = 0.15 + rnd.nextDouble() * 0.80
                    val energy = when {
                        dIdx == 6 || dIdx == 8 -> if (rnd.nextDouble() < 0.55) EnergyClass.OLD else EnergyClass.NORMAL
                        dIdx == 4 || dIdx == 7 -> if (rnd.nextDouble() < 0.55) EnergyClass.SAVING else EnergyClass.NORMAL
                        else -> {
                            val r = rnd.nextDouble()
                            when {
                                r < 0.24 -> EnergyClass.SAVING
                                r < 0.80 -> EnergyClass.NORMAL
                                else -> EnergyClass.OLD
                            }
                        }
                    }
                    val nonRes = 0.04 + rnd.nextDouble() * 0.18
                    val low = 0.02 + rnd.nextDouble() * 0.08
                    val friend = 35.0 + rnd.nextDouble() * 53.0
                    val initW = when {
                        rnd.nextInt(100) < 55 -> 0
                        rnd.nextInt(100) < 68 -> 1
                        else -> 2
                    }
                    val initE = when {
                        rnd.nextInt(100) < 55 -> 0
                        rnd.nextInt(100) < 68 -> 1
                        else -> 2
                    }
                    val wPrice = ((3.6 + rnd.nextDouble() * 1.7) * 10).roundToInt() / 10.0
                    val ePrice = ((0.66 + rnd.nextDouble() * 0.26) * 100).roundToInt() / 100.0
                    // 保留旧电梯/独栋比例随机位，避免旧小区的站龄、管长等属性漂移
                    rnd.nextDouble()
                    rnd.nextDouble()
                    val stationAge = 3 + rnd.nextInt(26)
                    val pipeKm = (totalArea / 100_000.0 * (0.75 + rnd.nextDouble() * 0.7) * 10).roundToInt() / 10.0

                    // 房屋构成与公摊率用独立随机序列，旧档无需迁移即按新口径重算
                    val cr = Random(seed * 31L - 7046029254386353131L)
                    val targets = districtHouseTargets(cityIndex, dIdx, energy)
                    val houses = allocateHouseholds(households, masks[local], targets, cr)
                    val common = doubleArrayOf(
                        triangular(cr, 0.15, 0.30, 0.20), // 电梯公摊 15%–30%，众数 20%
                        triangular(cr, 0.05, 0.12, 0.09), // 步梯公摊 5%–12%，众数 9%
                        triangular(cr, 0.02, 0.06, 0.035), // 平房公摊 2%–6%，众数 3.5%
                        triangular(cr, 0.02, 0.10, 0.05)  // 别墅公摊 2%–10%，众数 5%
                    )
                    val usable = (0..3).sumOf { t ->
                        houses[t].toDouble() / households * (1.0 - common[t])
                    }

                    var name = NAME_A[(i * 7 + dIdx * 11 + cityIndex * 23) % NAME_A.size] +
                        NAME_B[(i * 13 + dIdx * 5 + cityIndex * 3) % NAME_B.size]
                    if (cityIndex > 0 && !name.endsWith("市")) name = name
                    var k = 1
                    while (!used.add(name)) {
                        name = name.substringBeforeLast("·") + "·" + (++k) + "区"
                    }
                    out.add(
                        CommunityDef(
                            id = id, cityIndex = cityIndex, cityName = cityName, district = district, name = name,
                            sizeClass = size, buildings = buildings, households = households,
                            totalArea = totalArea, usableRatio = usable, occupancy = occupancy,
                            heatingRate = heatingRate, energyClass = energy, nonResRatio = nonRes,
                            lowIncomeRatio = low, propertyFriendliness = friend,
                            initWater = initW, initElec = initE, waterNegotiated = wPrice, elecNegotiated = ePrice,
                            elevatorHouseholds = houses[0], walkupHouseholds = houses[1],
                            bungalowHouseholds = houses[2], villaHouseholds = houses[3],
                            elevatorCommonRatio = common[0], walkupCommonRatio = common[1],
                            bungalowCommonRatio = common[2], villaCommonRatio = common[3],
                            radiatorShare = 0.52, floorShare = 0.39, fanCoilShare = 0.06, warmAirShare = 0.03,
                            stationAge = stationAge, pipeLengthKm = pipeKm
                        )
                    )
                    local++
                }
            }
            assignHeatingModes(cityIndex, cityStart, out)
        }

        private fun hSources(): List<SourceDef> = listOf(
            SourceDef(0, 0, "东城热电", SourceType.COAL_CHP, 900.0, 1600.0, 35.0, 29.8, 43.84, 30, 0.97, "主力稳定，煤价联动"),
            SourceDef(1, 0, "南郊热电", SourceType.COAL_CHP, 720.0, 1300.0, 36.0, 30.6, 43.84, 30, 0.97, "主力稳定，煤价联动"),
            SourceDef(2, 0, "西城热电", SourceType.COAL_CHP, 600.0, 1100.0, 34.0, 28.9, 43.84, 30, 0.96, "距西片区近"),
            SourceDef(3, 0, "高新燃气热电厂", SourceType.GAS_CHP, 592.0, 1000.0, 72.0, 61.2, 72.0, 25, 0.96, "稳定但气价联动"),
            SourceDef(4, 0, "老城燃煤锅炉房", SourceType.COAL_BOILER, 273.0, 500.0, 42.0, 35.7, 60.0, 25, 0.92, "老旧、环保压力大"),
            SourceDef(5, 0, "北郊燃气调峰锅炉房", SourceType.GAS_BOILER, 116.0, 200.0, 78.0, 66.3, 110.0, 20, 0.95, "启停快，只宜调峰"),
            SourceDef(6, 0, "东郊生物质锅炉", SourceType.BIOMASS, 60.0, 100.0, 80.0, 68.0, 80.0, 20, 0.93, "燃料收储半径受限"),
            SourceDef(7, 0, "化工园工业余热", SourceType.INDUSTRIAL, 400.0, 700.0, 24.0, 20.4, 28.0, 20, 0.88, "最便宜，受园区检修影响"),
            SourceDef(8, 0, "河西污水源热泵", SourceType.SEWAGE_HP, 108.0, 200.0, 56.0, 47.6, 56.0, 20, 0.94, "清洁，电耗较高"),
            SourceDef(9, 0, "东港核能供热首站", SourceType.NUCLEAR, 600.0, 1100.0, 28.0, 23.8, 27.6, 40, 0.99, "价低稳定，需长输配套"),
            SourceDef(10, 0, "高新垃圾焚烧热电", SourceType.WASTE_CHP, 200.0, 300.0, 36.0, 28.0, 22.0, 25, 0.94, "垃圾焚烧热电联产，需收运与烟气净化配套"),
            SourceDef(11, 0, "南郊垃圾焚烧热电", SourceType.WASTE_CHP, 150.0, 230.0, 36.0, 28.0, 22.0, 25, 0.94, "县域垃圾焚烧协同供热"),
            SourceDef(12, 0, "城南生物质热电", SourceType.BIOMASS_CHP, 120.0, 190.0, 62.0, 52.0, 50.0, 25, 0.94, "农林废弃物热电联产，燃料半径受限"),
            SourceDef(13, 0, "东郊地热供暖站", SourceType.GEOTHERMAL, 200.0, 340.0, 42.0, 32.0, 26.0, 30, 0.96, "中深层地热供暖，需回灌井与矿权"),
            SourceDef(14, 0, "西郊地热供暖站", SourceType.GEOTHERMAL, 160.0, 270.0, 42.0, 32.0, 26.0, 30, 0.97, "地热供暖，运行成本低"),
            SourceDef(15, 0, "北城地热供暖站", SourceType.GEOTHERMAL, 140.0, 240.0, 42.0, 32.0, 26.0, 30, 0.96, "地热供暖，需监测回灌"),
            SourceDef(16, 0, "高新太阳能光热站", SourceType.SOLAR_THERMAL, 120.0, 150.0, 48.0, 38.0, 36.0, 25, 0.62, "太阳能光热+蓄热，冬季出力受天气影响"),
            SourceDef(17, 0, "滨河电极调峰锅炉", SourceType.ELECTRIC_BOILER, 600.0, 900.0, 74.0, 62.0, 78.0, 25, 0.99, "电极锅炉调峰，电价敏感、零排放"),
            SourceDef(18, 0, "经开区数据中心余热", SourceType.DATA_CENTER, 100.0, 100.0, 28.0, 20.0, 12.0, 15, 0.86, "数据中心余热回收，需邻近大型机房"),
            SourceDef(19, 0, "临港江水源热泵", SourceType.WATER_HP, 220.0, 360.0, 62.0, 52.0, 48.0, 20, 0.93, "江水源热泵，需取排水与水温条件"),
            SourceDef(20, 0, "东港核能供热扩建", SourceType.NUCLEAR, 300.0, 550.0, 28.0, 23.8, 27.6, 40, 0.99, "核能供热扩建，价低稳定"),
            SourceDef(21, 0, "北郊生物质热电", SourceType.BIOMASS_CHP, 100.0, 160.0, 62.0, 52.0, 50.0, 25, 0.94, "郊区生物质热电联产"),
            SourceDef(22, 0, "北郊地源热泵", SourceType.GROUND_HP, 160.0, 300.0, 54.0, 45.0, 44.0, 20, 0.95, "地埋管地源热泵，受地质与打井条件影响"),
            SourceDef(23, 0, "东郊空气源热泵", SourceType.AIR_HP, 140.0, 260.0, 64.0, 54.0, 52.0, 15, 0.90, "CO₂空气源热泵，极寒天气衰减明显")
        )

        private fun extraSources(city: Int, cityName: String, communityCount: Int): List<SourceDef> {
            val scale = communityCount / 1000.0
            fun scaled(v: Double): Double = (v * scale * 10).roundToInt() / 10.0
            fun ns(idx: Int, name: String, type: SourceType, capMW: Double, areaPerMW: Double,
                   listPrice: Double, floorPrice: Double, unitCost: Double, life: Int, reliability: Double, note: String): SourceDef {
                val c = scaled(capMW)
                return SourceDef(city * 100 + idx, city, name, type, c, scaled(capMW * areaPerMW),
                    listPrice, floorPrice, unitCost, life, reliability, note)
            }
            val old = listOf(
                SourceDef(city * 10, city, "${cityName}东郊热电", SourceType.COAL_CHP, 700.0, 1300.0, 35.0, 29.8, 43.84, 30, 0.96, "新城主力热源"),
                SourceDef(city * 10 + 1, city, "${cityName}高新燃气电厂", SourceType.GAS_CHP, 400.0, 700.0, 72.0, 61.2, 72.0, 25, 0.95, "气价联动"),
                SourceDef(city * 10 + 2, city, "${cityName}北郊燃煤锅炉房", SourceType.COAL_BOILER, 250.0, 450.0, 42.0, 35.7, 60.0, 25, 0.92, "环保压力"),
                SourceDef(city * 10 + 3, city, "${cityName}工业园余热", SourceType.INDUSTRIAL, 300.0, 550.0, 25.0, 21.3, 28.0, 20, 0.88, "余热回收"),
                SourceDef(city * 10 + 4, city, "${cityName}滨湖污水源热泵", SourceType.SEWAGE_HP, 100.0, 190.0, 56.0, 47.6, 56.0, 20, 0.94, "清洁能源"),
                SourceDef(city * 10 + 5, city, "${cityName}南山生物质锅炉", SourceType.BIOMASS, 60.0, 100.0, 80.0, 68.0, 80.0, 20, 0.93, "生物质供热")
            )
            val added = listOf(
                ns(20, "${cityName}城东垃圾焚烧热电", SourceType.WASTE_CHP, 250.0, 1.5, 36.0, 28.0, 22.0, 25, 0.94, "垃圾焚烧热电联产"),
                ns(21, "${cityName}城南垃圾焚烧热电", SourceType.WASTE_CHP, 150.0, 1.5, 36.0, 28.0, 22.0, 25, 0.94, "县域垃圾协同处置"),
                ns(22, "${cityName}城北生物质热电", SourceType.BIOMASS_CHP, 150.0, 1.6, 62.0, 52.0, 50.0, 25, 0.94, "农林废弃物热电联产"),
                ns(23, "${cityName}城东生物质热电", SourceType.BIOMASS_CHP, 120.0, 1.6, 62.0, 52.0, 50.0, 25, 0.94, "生物质热电联产"),
                ns(24, "${cityName}东郊地热供暖站", SourceType.GEOTHERMAL, 300.0, 1.7, 42.0, 32.0, 26.0, 30, 0.96, "中深层地热，需回灌"),
                ns(25, "${cityName}西郊地热供暖站", SourceType.GEOTHERMAL, 250.0, 1.7, 42.0, 32.0, 26.0, 30, 0.97, "地热供暖，运行成本低"),
                ns(26, "${cityName}高新太阳能光热站", SourceType.SOLAR_THERMAL, 100.0, 1.3, 48.0, 38.0, 36.0, 25, 0.62, "光热+蓄热，受天气影响"),
                ns(27, "${cityName}滨河电极调峰锅炉", SourceType.ELECTRIC_BOILER, 600.0, 1.5, 74.0, 62.0, 78.0, 25, 0.99, "电极锅炉调峰，电价敏感"),
                ns(28, "${cityName}城南电极调峰锅炉", SourceType.ELECTRIC_BOILER, 400.0, 1.5, 74.0, 62.0, 78.0, 25, 0.99, "零排放调峰热源"),
                ns(29, "${cityName}经开区数据中心余热", SourceType.DATA_CENTER, 120.0, 1.0, 28.0, 20.0, 12.0, 15, 0.86, "数据中心余热回收"),
                ns(30, "${cityName}临港江水源热泵", SourceType.WATER_HP, 250.0, 1.6, 62.0, 52.0, 48.0, 20, 0.93, "江水源热泵，需取排水条件"),
                ns(31, "${cityName}滨湖水源热泵", SourceType.WATER_HP, 180.0, 1.6, 62.0, 52.0, 48.0, 20, 0.93, "湖水源热泵"),
                ns(32, "${cityName}北郊地源热泵", SourceType.GROUND_HP, 160.0, 1.85, 54.0, 45.0, 44.0, 20, 0.95, "地埋管地源热泵"),
                ns(33, "${cityName}东郊空气源热泵", SourceType.AIR_HP, 140.0, 1.85, 64.0, 54.0, 52.0, 15, 0.90, "极寒天气衰减明显"),
                ns(34, "${cityName}港区燃煤热电", SourceType.COAL_CHP, 600.0, 1.8, 35.0, 29.8, 43.84, 30, 0.96, "港区主力热电联产"),
                ns(35, "${cityName}空港燃煤热电", SourceType.COAL_CHP, 500.0, 1.8, 35.0, 29.8, 43.84, 30, 0.95, "空港片区主力热源"),
                ns(36, "${cityName}空港燃气热电", SourceType.GAS_CHP, 400.0, 1.75, 72.0, 61.2, 72.0, 25, 0.95, "气价联动调峰"),
                ns(37, "${cityName}工业园余热扩建", SourceType.INDUSTRIAL, 350.0, 1.75, 25.0, 21.3, 28.0, 20, 0.88, "园区余热扩建"),
                ns(38, "${cityName}南山燃气调峰锅炉", SourceType.GAS_BOILER, 180.0, 1.7, 78.0, 66.3, 110.0, 20, 0.95, "启停快，只宜调峰")
            )
            return old + added
        }
    }
}

enum class SourceType(val label: String) {
    COAL_CHP("燃煤热电联产"), GAS_CHP("燃气热电联产"), COAL_BOILER("燃煤锅炉房"), GAS_BOILER("燃气调峰锅炉"),
    BIOMASS("生物质锅炉"), INDUSTRIAL("工业余热"), SEWAGE_HP("污水源热泵"), NUCLEAR("核能供热"),
    GROUND_HP("地源热泵"), AIR_HP("CO₂空气源热泵"),
    WASTE_CHP("垃圾焚烧热电联产"), BIOMASS_CHP("生物质热电联产"), GEOTHERMAL("地热供暖"),
    SOLAR_THERMAL("太阳能光热"), ELECTRIC_BOILER("电极锅炉"), DATA_CENTER("数据中心余热"),
    WATER_HP("江海湖水源热泵")
}

data class SourceDef(
    val id: Int, val cityIndex: Int, val name: String, val type: SourceType,
    val capacityMW: Double, val maxAreaWan: Double, val listPrice: Double, val floorPrice: Double,
    val unitCost: Double, val lifeYears: Int, val reliability: Double, val note: String
)

// ─── 自建 / 收购热源目录 ────────────────────────────────────────

data class BuildType(
    val id: String, val name: String, val type: SourceType,
    val capacityMW: Double, val maxAreaWan: Double, val capex: Double, val days: Int,
    val lifeYears: Int, val unitCost: Double, val note: String,
    val minReputation: Int = 0, val minAreaWan: Double = 0.0, val oemPerYear: Double = 0.03
)

val BUILD_TYPES: List<BuildType> = listOf(
    BuildType("coal_chp", "燃煤热电联产", SourceType.COAL_CHP, 900.0, 1600.0, 3_000_000_000.0, 800, 30, 26.0, "2×350MW 机组，环评/煤指标/并网，可收购、可建设", 65, 150.0, 0.03),
    BuildType("nuclear", "核能供热首站+长输管网", SourceType.NUCLEAR, 600.0, 1100.0, 2_300_000_000.0, 450, 40, 20.0, "600MW 首站及长输管网，需政府核准与临近核电厂", 75, 300.0, 0.02),
    BuildType("coal_boiler", "燃煤热水锅炉房", SourceType.COAL_BOILER, 273.0, 500.0, 440_000_000.0, 270, 25, 32.0, "3×91MW 循环流化床，环保限产风险", 0, 0.0, 0.03),
    BuildType("gas_boiler", "燃气调峰锅炉房", SourceType.GAS_BOILER, 116.0, 200.0, 36_000_000.0, 100, 20, 64.0, "2×58MW 燃气调峰，启停快、气价敏感", 0, 0.0, 0.025),
    BuildType("sewage_hp", "污水源热泵+燃气调峰", SourceType.SEWAGE_HP, 108.0, 200.0, 190_000_000.0, 210, 20, 42.0, "5×10MW 污水源热泵 + 燃气调峰，需邻近污水厂", 0, 0.0, 0.03),
    BuildType("ground_hp", "地源热泵", SourceType.GROUND_HP, 100.0, 185.0, 110_000_000.0, 180, 20, 44.0, "受地质/打井条件限制", 0, 0.0, 0.025),
    BuildType("air_hp", "CO₂空气源热泵", SourceType.AIR_HP, 100.0, 185.0, 110_000_000.0, 110, 15, 52.0, "极寒天气衰减明显", 0, 0.0, 0.03),
    BuildType("biomass", "生物质锅炉", SourceType.BIOMASS, 60.0, 100.0, 60_000_000.0, 210, 20, 60.0, "需稳定燃料收储半径", 0, 0.0, 0.03),
    BuildType("industrial", "工业余热接入", SourceType.INDUSTRIAL, 200.0, 300.0, 150_000_000.0, 150, 20, 18.0, "需园区 5km 内并签余热协议", 0, 0.0, 0.02),
    BuildType("waste_chp", "垃圾焚烧热电联产", SourceType.WASTE_CHP, 200.0, 300.0, 900_000_000.0, 420, 25, 22.0, "需垃圾收运量与烟气净化配套，可收购/建设", 45, 60.0, 0.03),
    BuildType("biomass_chp", "生物质热电联产", SourceType.BIOMASS_CHP, 120.0, 190.0, 360_000_000.0, 300, 25, 50.0, "农林废弃物热电联产，燃料半径受限", 0, 0.0, 0.03),
    BuildType("geothermal", "地热供暖站", SourceType.GEOTHERMAL, 200.0, 340.0, 600_000_000.0, 240, 30, 26.0, "中深层地热，需回灌井与地热矿权", 30, 50.0, 0.025),
    BuildType("solar_thermal", "太阳能光热站", SourceType.SOLAR_THERMAL, 120.0, 150.0, 260_000_000.0, 150, 25, 36.0, "光热+蓄热，冬季出力受天气影响，宜作补充热源", 0, 0.0, 0.03),
    BuildType("electric_boiler", "电极调峰锅炉", SourceType.ELECTRIC_BOILER, 600.0, 900.0, 120_000_000.0, 90, 25, 78.0, "零排放调峰，运行成本受电价影响大", 0, 0.0, 0.02),
    BuildType("data_center", "数据中心余热回收", SourceType.DATA_CENTER, 100.0, 100.0, 180_000_000.0, 120, 15, 12.0, "需邻近大型数据中心并签余热协议", 50, 80.0, 0.03),
    BuildType("water_hp", "江海湖水源热泵", SourceType.WATER_HP, 220.0, 360.0, 420_000_000.0, 240, 20, 48.0, "需江/湖/海水源与取排水条件", 0, 0.0, 0.03)
)

/** 非供暖季天数（3/16–11/14，全年 365 天扣除 121 天供暖季） */
const val OFFSEASON_DAYS = 244.0

/** 自有热源非供暖季售电/售汽净收益（元/MW·天，已扣燃料成本）；仅热电联产可卖电，锅炉/生物质可卖汽 */
fun offseasonDailyNetPerMW(type: SourceType): Double = when (type) {
    SourceType.COAL_CHP -> 540.0     // 售电 360 + 售汽 180
    SourceType.GAS_CHP -> 340.0      // 售电 220 + 售汽 120
    SourceType.COAL_BOILER -> 180.0  // 售汽 180
    SourceType.GAS_BOILER -> 100.0   // 售汽 100
    SourceType.BIOMASS -> 150.0      // 售汽 150
    SourceType.WASTE_CHP -> 300.0    // 垃圾处理费 + 售电/售汽
    SourceType.BIOMASS_CHP -> 260.0  // 售电 + 售汽
    else -> 0.0
}

// ─── 岗位、福利与外包 ──────────────────────────────────────────

data class PositionDef(
    val key: String, val dept: String, val title: String, val salary: Double,
    val heatingHours: String, val offHours: String, val defaultCount: Int
)

val POSITIONS: List<PositionDef> = listOf(
    PositionDef("gm", "公司领导", "总经理", 28000.0, "常白班+值班，周休1天", "8h×5天双休", 1),
    PositionDef("vp", "公司领导", "副总经理", 18000.0, "常白班+值班，周休1天", "8h×5天双休", 0),
    PositionDef("disp_chief", "生产运行部", "调度值长", 8000.0, "四班三倒，24h值班", "8h×5天，检修留守", 1),
    PositionDef("dispatcher", "生产运行部", "调度员", 6200.0, "四班三倒，24h值班", "8h×5天，检修留守", 1),
    PositionDef("boiler_master", "生产运行部", "热源主值（司炉）", 7000.0, "四班三倒/干24休24，夜班津贴", "8h×5天，设备检修", 0),
    PositionDef("boiler_patrol", "生产运行部", "热源巡检", 5000.0, "四班三倒，夜班津贴", "8h×5天，设备检修", 0),
    PositionDef("station_chief", "生产运行部", "换热站站长", 7000.0, "三班两倒/四班三倒，30分钟待命", "8h×5天，技改培训", 0),
    PositionDef("station_op", "生产运行部", "换热站运行工", 4700.0, "四班三倒，夜间值班", "8h×5天，技改培训", 2),
    PositionDef("repairman", "生产运行部", "外网维修工", 5500.0, "8h+24h轮值抢修", "8h×5天，管网改造", 2),
    PositionDef("welder", "生产运行部", "焊工", 6000.0, "8h+24h轮值抢修", "8h×5天，管网改造", 0),
    PositionDef("electrician", "生产运行部", "电工", 6000.0, "8h+24h轮值抢修", "8h×5天，电气检修", 0),
    PositionDef("cs_seat", "客户服务部", "客服坐席", 4500.0, "8h+轮班，高峰加班", "8h×5天双休", 1),
    PositionDef("collector", "客户服务部", "收费员", 4500.0, "8h+轮班，收费高峰加班", "8h×5天双休", 1),
    PositionDef("market_mgr", "客户服务部", "市场开发经理", 7500.0, "8h+接待值班", "8h×5天，项目拓展", 0),
    PositionDef("hvac_eng", "工程技术部", "暖通工程师", 7500.0, "8h+值班待命", "8h×5天，项目集中", 1),
    PositionDef("elec_eng", "工程技术部", "电气自控工程师", 7500.0, "8h+值班待命", "8h×5天，项目集中", 0),
    PositionDef("safety", "工程技术部", "安全环保员", 6000.0, "8h+现场巡查", "8h×5天", 0),
    PositionDef("site_mgr", "工程技术部", "施工管理员", 6500.0, "8h+现场巡查", "8h×5天", 0),
    PositionDef("finance", "职能管理部", "财务/会计", 5500.0, "8h+收费高峰加班", "8h×5天双休", 1),
    PositionDef("hr_admin", "职能管理部", "人力/行政", 5500.0, "8h+收费高峰加班", "8h×5天双休", 1),
    PositionDef("procurement", "职能管理部", "采购/合同", 6000.0, "8h+值班", "8h×5天双休", 1),
    PositionDef("legal", "职能管理部", "法务/审计", 8500.0, "8h+值班", "8h×5天双休", 0),
    PositionDef("warehouse", "后勤保障部", "仓管", 4500.0, "8h+值班，倒班", "8h×5天", 1),
    PositionDef("driver", "后勤保障部", "司机", 4500.0, "8h+值班，倒班", "8h×5天", 1),
    PositionDef("support", "后勤保障部", "食堂/保洁/安保", 4000.0, "8h+值班，倒班", "8h×5天，部分外包", 0)
)
val POSITION_MAP: Map<String, PositionDef> = POSITIONS.associateBy { it.key }
val DEPARTMENTS: List<String> = POSITIONS.map { it.dept }.distinct()

/** 岗位在岗加成（每名员工，引擎侧按在岗人数累加，不设总上限） */
data class PositionBonus(
    val revenue: Double = 0.0,
    val heatCostSave: Double = 0.0,
    val heatLossSave: Double = 0.0,
    val utilitySave: Double = 0.0,
    val repairSave: Double = 0.0,
    val satisfaction: Double = 0.0
)

val POSITION_BONUS: Map<String, PositionBonus> = mapOf(
    "gm" to PositionBonus(revenue = 0.008, satisfaction = 0.05),
    "vp" to PositionBonus(revenue = 0.005, heatCostSave = 0.002),
    "disp_chief" to PositionBonus(heatCostSave = 0.006),
    "dispatcher" to PositionBonus(heatCostSave = 0.003),
    "boiler_master" to PositionBonus(heatCostSave = 0.004, heatLossSave = 0.001),
    "boiler_patrol" to PositionBonus(heatCostSave = 0.002, heatLossSave = 0.001),
    "station_chief" to PositionBonus(heatLossSave = 0.004, utilitySave = 0.003),
    "station_op" to PositionBonus(heatLossSave = 0.002, utilitySave = 0.002),
    "repairman" to PositionBonus(repairSave = 0.008),
    "welder" to PositionBonus(repairSave = 0.005),
    "electrician" to PositionBonus(repairSave = 0.005, utilitySave = 0.002),
    "cs_seat" to PositionBonus(revenue = 0.0015, satisfaction = 0.25),
    "collector" to PositionBonus(revenue = 0.0025, satisfaction = 0.1),
    "market_mgr" to PositionBonus(revenue = 0.006, satisfaction = 0.1),
    "hvac_eng" to PositionBonus(heatLossSave = 0.003, satisfaction = 0.15),
    "elec_eng" to PositionBonus(heatCostSave = 0.002, utilitySave = 0.003),
    "safety" to PositionBonus(repairSave = 0.004, satisfaction = 0.1),
    "site_mgr" to PositionBonus(repairSave = 0.004),
    "finance" to PositionBonus(revenue = 0.0015),
    "hr_admin" to PositionBonus(satisfaction = 0.2),
    "procurement" to PositionBonus(heatCostSave = 0.005),
    "legal" to PositionBonus(revenue = 0.001, heatCostSave = 0.003),
    "warehouse" to PositionBonus(repairSave = 0.0015),
    "driver" to PositionBonus(repairSave = 0.0015),
    "support" to PositionBonus(repairSave = 0.001, satisfaction = 0.05)
)

/** 岗位按薪热费收益加成：每 1000 元月薪 +0.5%（按当前值 1/3 落地） */
const val POSITION_SALARY_REVENUE_PER_THOUSAND = 0.005
const val POSITION_REVENUE_BONUS_SCALE = 1.0 / 3.0
const val POSITION_HEAT_COST_SAVE_MULT = 1.5
const val POSITION_HEAT_LOSS_SAVE_MULT = 1.3
const val POSITION_UTILITY_SAVE_MULT = 1.4
const val POSITION_REPAIR_SAVE_MULT = 1.8
fun salaryLinkedRevenueBonus(salary: Double): Double =
    salary / 1000.0 * POSITION_SALARY_REVENUE_PER_THOUSAND * POSITION_REVENUE_BONUS_SCALE

private fun pct2(v: Double): String = String.format("%.2f", v * 100).trimEnd('0').trimEnd('.') + "%"

fun positionBonusText(key: String): String {
    val b = POSITION_BONUS[key] ?: return ""
    val parts = ArrayList<String>()
    val totalRevenue = b.revenue * POSITION_REVENUE_BONUS_SCALE + salaryLinkedRevenueBonus(POSITION_MAP[key]?.salary ?: 0.0)
    if (totalRevenue > 0) parts.add("收益 +${pct2(totalRevenue)}")
    if (b.heatCostSave > 0) parts.add("购热成本 -${pct2(b.heatCostSave * POSITION_HEAT_COST_SAVE_MULT)}")
    if (b.heatLossSave > 0) parts.add("热损 -${pct2(b.heatLossSave * POSITION_HEAT_LOSS_SAVE_MULT)}")
    if (b.utilitySave > 0) parts.add("水电 -${pct2(b.utilitySave * POSITION_UTILITY_SAVE_MULT)}")
    if (b.repairSave > 0) parts.add("维修 -${pct2(b.repairSave * POSITION_REPAIR_SAVE_MULT)}")
    if (b.satisfaction > 0) parts.add("满意度 +${String.format("%.2f", b.satisfaction).trimEnd('0').trimEnd('.')}")
    return if (parts.isEmpty()) "" else parts.joinToString(" · ") + " /人"
}

data class WelfareStageDef(val stage: Int, val name: String, val costHint: String, val desc: String)

val WELFARE_STAGES: List<WelfareStageDef> = listOf(
    WelfareStageDef(0, "五险", "企业约 26.2% 工资总额", "养老16% + 医疗8% + 失业0.7% + 工伤约0.5% + 生育1%"),
    WelfareStageDef(1, "六险", "企业约 27.7% 工资总额", "五险 + 补充医疗/雇主责任险/意外险，士气+5、离职率下降"),
    WelfareStageDef(2, "六险一金", "六险 + 公积金 5%–12%", "增加住房公积金，可按 5%→8%→12% 自选档，招聘吸引力提升"),
    WelfareStageDef(3, "六险二金", "六险 + 公积金 + 企业年金 2%–8%", "增加企业年金，核心员工流失大幅下降")
)

/** 企业社保公积金/年金综合缴费比例（占工资总额） */
fun welfareContributionRate(stage: Int, housingPct: Double, annuityPct: Double): Double {
    var r = 0.262
    if (stage >= 1) r += 0.015
    if (stage >= 2) r += housingPct.coerceIn(0.0, 12.0) / 100.0
    if (stage >= 3) r += annuityPct.coerceIn(0.0, 8.0) / 100.0
    return r
}

enum class OutsourceType(val key: String, val label: String) {
    SMART_NET("smart_net", "智慧热网"),
    PIPE_MAINT("pipe_maint", "管网建设维修改造"),
    SECONDARY_BALANCE("secondary_bal", "二次网调平"),
    CALL_CENTER("call_center", "客服热线"),
    SEASONAL("seasonal", "季节工"),
    INSPECTION("inspection", "稽查外包")
}

enum class BillingMode(val label: String) {
    MONTHLY("按月"), ANNUAL("按年"), PER_VISIT("按次"), AREA("按面积·年"), COMMISSION("专项提成"), PER_ARREARS_HOUSEHOLD("按欠费户")
}

const val SEASONAL_STAFF_CAP = 600

/** 去掉多余小数零的展示文本（如 3.0 -> 3、0.045 -> 0.045） */
fun fmtTrim(v: Double): String = String.format("%.3f", v).trimEnd('0').trimEnd('.')
/** 比例值转百分点文本：0.0006 -> 0.06 */
fun fmtBoostPp(fraction: Double): String = fmtTrim(fraction * 100.0)

data class OutsourcePlan(
    val id: String, val type: OutsourceType, val vendor: String, val planName: String,
    val billing: BillingMode, val monthlyFee: Double = 0.0, val perVisitFee: Double = 0.0,
    val perSqmYear: Double = 0.0, val commission: Double = 0.0, val quality: Int = 80,
    val payBoost: Double = 0.0, val areaBoost: Double = 0.0,
    val heatSave: Double = 0.0, val powerSave: Double = 0.0,
    val satisfactionBoost: Double = 0.0, val friendshipPenalty: Double = 0.0,
    val repairReduce: Double = 0.0, val leakReduce: Double = 0.0,
    /** 智慧热网盈利分红比例：仅当日基础经营利润为正时按此比例计提 */
    val dividendRate: Double = 0.0,
    /** 季节工方案的上岗人数（封顶 [SEASONAL_STAFF_CAP]） */
    val seasonalStaff: Int = 0,
    val desc: String
)

val OUTSOURCE_PLANS: List<OutsourcePlan> = listOf(
    // 智慧热网（签约即接入一次网水力调平；按日盈利分红）
    OutsourcePlan("smart_basic", OutsourceType.SMART_NET, "云暖科技", "基础版", BillingMode.ANNUAL, monthlyFee = 700_000.0 / 12, quality = 78, heatSave = 0.010, powerSave = 0.05, satisfactionBoost = 1.0, dividendRate = 0.005, desc = "一次网水力调平；年费 70 万，按日盈利 0.5% 分红；节热 1%、电耗 -5%"),
    OutsourcePlan("smart_pro", OutsourceType.SMART_NET, "云暖科技", "专业版", BillingMode.ANNUAL, monthlyFee = 1_700_000.0 / 12, quality = 88, heatSave = 0.025, powerSave = 0.10, satisfactionBoost = 2.0, dividendRate = 0.008, desc = "一次网水力调平+全网平衡；年费 170 万，按日盈利 0.8% 分红；节热 2.5%、电耗 -10%"),
    OutsourcePlan("smart_flag", OutsourceType.SMART_NET, "华热数智", "旗舰版", BillingMode.ANNUAL, monthlyFee = 3_600_000.0 / 12, quality = 94, heatSave = 0.040, powerSave = 0.15, satisfactionBoost = 3.0, dividendRate = 0.010, desc = "一次网水力调平+AI 调度；年费 360 万，按日盈利 1.0% 分红；节热 4%、电耗 -15%"),
    OutsourcePlan("smart_haisuan_light", OutsourceType.SMART_NET, "海算能源", "轻量云", BillingMode.AREA, perSqmYear = 0.025, quality = 74, heatSave = 0.008, powerSave = 0.04, satisfactionBoost = 1.0, dividendRate = 0.003, desc = "一次网水力调平；0.025 元/㎡·年，按日盈利 0.3% 分红；节热 0.8%、电耗 -4%"),
    OutsourcePlan("smart_haisuan_std", OutsourceType.SMART_NET, "海算能源", "标准云", BillingMode.AREA, perSqmYear = 0.06, quality = 84, heatSave = 0.020, powerSave = 0.08, satisfactionBoost = 2.0, dividendRate = 0.005, desc = "一次网水力调平+云端寻优；0.06 元/㎡·年，按日盈利 0.5% 分红；节热 2.0%、电耗 -8%"),
    OutsourcePlan("smart_beichen_warn", OutsourceType.SMART_NET, "北辰智控", "预警版", BillingMode.AREA, perSqmYear = 0.09, quality = 85, heatSave = 0.015, powerSave = 0.06, satisfactionBoost = 1.0, repairReduce = 0.05, dividendRate = 0.005, desc = "一次网水力调平+故障预警；0.09 元/㎡·年，按日盈利 0.5% 分红；节热 1.5%、电耗 -6%、维修费 -5%"),
    OutsourcePlan("smart_beichen_mgmt", OutsourceType.SMART_NET, "北辰智控", "托管版", BillingMode.AREA, perSqmYear = 0.18, quality = 93, heatSave = 0.030, powerSave = 0.12, satisfactionBoost = 3.0, repairReduce = 0.10, dividendRate = 0.010, desc = "一次网水力调平+设备托管；0.18 元/㎡·年，按日盈利 1.0% 分红；节热 3.0%、电耗 -12%、维修费 -10%"),
    // 管网维保
    OutsourcePlan("pipe_basic", OutsourceType.PIPE_MAINT, "恒通管网", "基础维保", BillingMode.AREA, perSqmYear = 0.08, quality = 76, repairReduce = 0.10, desc = "年度维保 0.08 元/㎡；维修费 -10%"),
    OutsourcePlan("pipe_std", OutsourceType.PIPE_MAINT, "恒通管网", "标准维保", BillingMode.AREA, perSqmYear = 0.16, quality = 86, repairReduce = 0.18, leakReduce = 0.15, desc = "年度维保 0.16 元/㎡；维修费 -18%、热损 -15%"),
    OutsourcePlan("pipe_prem", OutsourceType.PIPE_MAINT, "鲁安建设", "旗舰抢修", BillingMode.AREA, perSqmYear = 0.26, quality = 93, repairReduce = 0.28, leakReduce = 0.25, desc = "年度维保 0.26 元/㎡；30分钟到场、维修费 -28%、热损 -25%"),
    OutsourcePlan("pipe_chengjian_daily", OutsourceType.PIPE_MAINT, "城建养护", "日常巡检", BillingMode.AREA, perSqmYear = 0.06, quality = 74, repairReduce = 0.07, leakReduce = 0.05, desc = "年度维保 0.06 元/㎡；日常巡检，维修费 -7%、热损 -5%"),
    OutsourcePlan("pipe_chengjian_old", OutsourceType.PIPE_MAINT, "城建养护", "老旧专修", BillingMode.AREA, perSqmYear = 0.14, quality = 82, repairReduce = 0.16, leakReduce = 0.12, desc = "年度维保 0.14 元/㎡；老旧管网专修，维修费 -16%、热损 -12%"),
    OutsourcePlan("pipe_qilu_regional", OutsourceType.PIPE_MAINT, "齐鲁热力工程", "区域包保", BillingMode.AREA, perSqmYear = 0.20, quality = 88, repairReduce = 0.22, leakReduce = 0.18, satisfactionBoost = 1.0, desc = "年度维保 0.20 元/㎡；区域包保 2 小时到场，维修费 -22%、热损 -18%、满意 +1"),
    OutsourcePlan("pipe_zhongre_full", OutsourceType.PIPE_MAINT, "中热运维", "全年托管", BillingMode.AREA, perSqmYear = 0.32, quality = 94, repairReduce = 0.34, leakReduce = 0.28, satisfactionBoost = 2.0, desc = "年度维保 0.32 元/㎡；全年托管，维修费 -34%、热损 -28%、满意 +2"),
    // 二次网调平：调平二次网水力平衡，独立按购热量折扣节热
    OutsourcePlan("sec_hengliu_basic", OutsourceType.SECONDARY_BALANCE, "衡流科技", "基础户调", BillingMode.AREA, perSqmYear = 0.04, quality = 78, heatSave = 0.008, powerSave = 0.05, repairReduce = 0.02, satisfactionBoost = 1.0, desc = "0.04 元/㎡·年；户用平衡阀基础调平，节热 0.8%、电耗 -5%、维修 -2%、满意 +1"),
    OutsourcePlan("sec_hengliu_fine", OutsourceType.SECONDARY_BALANCE, "衡流科技", "精细户调", BillingMode.AREA, perSqmYear = 0.09, quality = 88, heatSave = 0.018, powerSave = 0.10, repairReduce = 0.04, satisfactionBoost = 2.0, desc = "0.09 元/㎡·年；户用平衡阀精细调平，节热 1.8%、电耗 -10%、维修 -4%、满意 +2"),
    OutsourcePlan("sec_lushui_building", OutsourceType.SECONDARY_BALANCE, "鲁水暖通", "楼栋级调平", BillingMode.AREA, perSqmYear = 0.06, quality = 80, heatSave = 0.012, powerSave = 0.07, repairReduce = 0.02, satisfactionBoost = 1.5, desc = "0.06 元/㎡·年；楼栋级水力平衡，节热 1.2%、电耗 -7%、维修 -2%、满意 +1.5"),
    OutsourcePlan("sec_lushui_unit", OutsourceType.SECONDARY_BALANCE, "鲁水暖通", "单元级动态调平", BillingMode.AREA, perSqmYear = 0.12, quality = 90, heatSave = 0.022, powerSave = 0.13, repairReduce = 0.05, satisfactionBoost = 3.0, desc = "0.12 元/㎡·年；单元级动态水力平衡，节热 2.2%、电耗 -13%、维修 -5%、满意 +3"),
    OutsourcePlan("sec_huanuan_basic", OutsourceType.SECONDARY_BALANCE, "华暖节能", "年度基础托管", BillingMode.ANNUAL, monthlyFee = 1_400_000.0 / 12, quality = 82, heatSave = 0.010, powerSave = 0.06, repairReduce = 0.02, satisfactionBoost = 1.0, desc = "年费 140 万；二次网年度基础托管，节热 1.0%、电耗 -6%、维修 -2%、满意 +1"),
    OutsourcePlan("sec_huanuan_deep", OutsourceType.SECONDARY_BALANCE, "华暖节能", "年度深度托管", BillingMode.ANNUAL, monthlyFee = 3_200_000.0 / 12, quality = 91, heatSave = 0.025, powerSave = 0.14, repairReduce = 0.05, satisfactionBoost = 3.0, desc = "年费 320 万；二次网年度深度托管，节热 2.5%、电耗 -14%、维修 -5%、满意 +3"),
    OutsourcePlan("sec_zhongheng_ai", OutsourceType.SECONDARY_BALANCE, "中衡能源", "AI 平衡阀群控", BillingMode.AREA, perSqmYear = 0.16, quality = 86, heatSave = 0.026, powerSave = 0.15, repairReduce = 0.06, satisfactionBoost = 4.0, desc = "0.16 元/㎡·年；AI 平衡阀群控，节热 2.6%、电耗 -15%、维修 -6%、满意 +4"),
    OutsourcePlan("sec_zhongheng_net", OutsourceType.SECONDARY_BALANCE, "中衡能源", "全网智慧调平", BillingMode.AREA, perSqmYear = 0.21, quality = 95, heatSave = 0.035, powerSave = 0.20, repairReduce = 0.08, satisfactionBoost = 5.0, desc = "0.21 元/㎡·年；全网智慧水力调平，节热 3.5%、电耗 -20%、维修 -8%、满意 +5"),
    // 客服热线：旧声联两档保留；新增 4 家公司各 3 档（按面积计费，回访催缴 + 满意度）
    OutsourcePlan("call_std", OutsourceType.CALL_CENTER, "声联客服", "标准坐席（2席）", BillingMode.MONTHLY, monthlyFee = 10_000.0, quality = 82, satisfactionBoost = 2.0, desc = "2 席，4500–6000 元/席·月；接通率≥90%"),
    OutsourcePlan("call_prem", OutsourceType.CALL_CENTER, "声联客服", "高峰坐席（4席）", BillingMode.MONTHLY, monthlyFee = 18_000.0, quality = 90, satisfactionBoost = 4.0, desc = "4 席，供暖高峰专用；接通率≥95%"),
    // 联信呼叫：人工坐席均衡型
    OutsourcePlan("call_lianxin_basic", OutsourceType.CALL_CENTER, "联信呼叫", "基础回访", BillingMode.AREA, perSqmYear = 0.008, quality = 78, payBoost = 0.0006, satisfactionBoost = 1.5, desc = "0.008 元/㎡·年；回访催缴 +0.06 个百分点、满意 +1.5"),
    OutsourcePlan("call_lianxin_std", OutsourceType.CALL_CENTER, "联信呼叫", "标准坐席", BillingMode.AREA, perSqmYear = 0.016, quality = 86, payBoost = 0.0012, satisfactionBoost = 3.0, desc = "0.016 元/㎡·年；回访催缴 +0.12 个百分点、满意 +3"),
    OutsourcePlan("call_lianxin_onsite", OutsourceType.CALL_CENTER, "联信呼叫", "驻场经理", BillingMode.AREA, perSqmYear = 0.028, quality = 92, payBoost = 0.0021, satisfactionBoost = 5.0, desc = "0.028 元/㎡·年；回访催缴 +0.21 个百分点、满意 +5"),
    // 齐鲁热线：本地社区服务，偏满意度
    OutsourcePlan("call_qilu_community", OutsourceType.CALL_CENTER, "齐鲁热线", "社区热线", BillingMode.AREA, perSqmYear = 0.009, quality = 80, payBoost = 0.0005, satisfactionBoost = 2.5, desc = "0.009 元/㎡·年；回访催缴 +0.05 个百分点、满意 +2.5"),
    OutsourcePlan("call_qilu_area", OutsourceType.CALL_CENTER, "齐鲁热线", "片区专线", BillingMode.AREA, perSqmYear = 0.017, quality = 88, payBoost = 0.0010, satisfactionBoost = 4.5, desc = "0.017 元/㎡·年；回访催缴 +0.10 个百分点、满意 +4.5"),
    OutsourcePlan("call_qilu_season", OutsourceType.CALL_CENTER, "齐鲁热线", "供暖季专班", BillingMode.AREA, perSqmYear = 0.026, quality = 93, payBoost = 0.0016, satisfactionBoost = 7.0, desc = "0.026 元/㎡·年；回访催缴 +0.16 个百分点、满意 +7"),
    // 云听智能：AI 低成本高效率路线
    OutsourcePlan("call_yunting_ai", OutsourceType.CALL_CENTER, "云听智能", "AI 自助预约", BillingMode.AREA, perSqmYear = 0.006, quality = 76, payBoost = 0.00045, satisfactionBoost = 1.0, desc = "0.006 元/㎡·年；AI 自助+回访催缴 +0.045 个百分点、满意 +1"),
    OutsourcePlan("call_yunting_hybrid", OutsourceType.CALL_CENTER, "云听智能", "AI+人工混合", BillingMode.AREA, perSqmYear = 0.012, quality = 84, payBoost = 0.00095, satisfactionBoost = 2.5, desc = "0.012 元/㎡·年；AI+人工混合、回访催缴 +0.095 个百分点、满意 +2.5"),
    OutsourcePlan("call_yunting_pro", OutsourceType.CALL_CENTER, "云听智能", "智能客服旗舰", BillingMode.AREA, perSqmYear = 0.022, quality = 92, payBoost = 0.00175, satisfactionBoost = 4.0, desc = "0.022 元/㎡·年；智能客服旗舰、回访催缴 +0.175 个百分点、满意 +4"),
    // 民声管家：高端投诉闭环与口碑管理
    OutsourcePlan("call_minsheng_complaint", OutsourceType.CALL_CENTER, "民声管家", "投诉闭环", BillingMode.AREA, perSqmYear = 0.012, quality = 84, payBoost = 0.0007, satisfactionBoost = 5.0, desc = "0.012 元/㎡·年；投诉闭环、回访催缴 +0.07 个百分点、满意 +5"),
    OutsourcePlan("call_minsheng_pr", OutsourceType.CALL_CENTER, "民声管家", "口碑管家", BillingMode.AREA, perSqmYear = 0.022, quality = 90, payBoost = 0.0013, satisfactionBoost = 8.0, desc = "0.022 元/㎡·年；口碑管家、回访催缴 +0.13 个百分点、满意 +8"),
    OutsourcePlan("call_minsheng_city", OutsourceType.CALL_CENTER, "民声管家", "城市级服务托管", BillingMode.AREA, perSqmYear = 0.036, quality = 96, payBoost = 0.0022, satisfactionBoost = 12.0, desc = "0.036 元/㎡·年；城市级服务托管、回访催缴 +0.22 个百分点、满意 +12"),
    // 季节工（按人数分档，封顶 600 人，仅供暖季计费）
    OutsourcePlan("seasonal_std", OutsourceType.SEASONAL, "暖冬劳务", "季节工 12 人", BillingMode.MONTHLY, monthlyFee = 54_000.0, quality = 72, satisfactionBoost = 1.0, seasonalStaff = 12, desc = "12 人×4500 元/月，仅供暖季计费；缓解一线缺员"),
    OutsourcePlan("seasonal_large", OutsourceType.SEASONAL, "暖冬劳务", "季节工 20 人", BillingMode.MONTHLY, monthlyFee = 90_000.0, quality = 75, satisfactionBoost = 2.0, seasonalStaff = 20, desc = "20 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_50", OutsourceType.SEASONAL, "暖冬劳务", "季节工 50 人", BillingMode.MONTHLY, monthlyFee = 225_000.0, quality = 76, satisfactionBoost = 2.5, seasonalStaff = 50, desc = "50 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_100", OutsourceType.SEASONAL, "暖冬劳务", "季节工 100 人", BillingMode.MONTHLY, monthlyFee = 450_000.0, quality = 78, satisfactionBoost = 3.0, seasonalStaff = 100, desc = "100 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_200", OutsourceType.SEASONAL, "暖冬劳务", "季节工 200 人", BillingMode.MONTHLY, monthlyFee = 900_000.0, quality = 80, satisfactionBoost = 4.0, seasonalStaff = 200, desc = "200 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_300", OutsourceType.SEASONAL, "暖冬劳务", "季节工 300 人", BillingMode.MONTHLY, monthlyFee = 1_350_000.0, quality = 82, satisfactionBoost = 4.5, seasonalStaff = 300, desc = "300 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_450", OutsourceType.SEASONAL, "暖冬劳务", "季节工 450 人", BillingMode.MONTHLY, monthlyFee = 2_025_000.0, quality = 84, satisfactionBoost = 5.0, seasonalStaff = 450, desc = "450 人×4500 元/月，仅供暖季计费"),
    OutsourcePlan("seasonal_600", OutsourceType.SEASONAL, "暖冬劳务", "季节工 600 人（封顶）", BillingMode.MONTHLY, monthlyFee = 2_700_000.0, quality = 86, satisfactionBoost = 6.0, seasonalStaff = 600, desc = "600 人×4500 元/月（封顶 600 人），仅供暖季计费"),
    // 稽查外包：含按欠费户收费（电梯 0.30 / 步梯 0.50 / 平房 0.80 / 别墅 0.80，封顶 0.8 元/户·次）
    OutsourcePlan("inspect_household", OutsourceType.INSPECTION, "安盾稽查", "按欠费户计费", BillingMode.PER_ARREARS_HOUSEHOLD, quality = 82, payBoost = 0.045, areaBoost = 0.05, friendshipPenalty = 3.0, desc = "按欠费户收费：电梯 0.30 元/户·次、步梯 0.50 元/户·次、平房 0.80 元/户·次、别墅 0.80 元/户·次，最高不超过 0.8 元；上缴率 +4.5%"),
    OutsourcePlan("inspect_monthly", OutsourceType.INSPECTION, "恒信稽查", "标准稽查（按月）", BillingMode.MONTHLY, monthlyFee = 18_000.0, quality = 88, payBoost = 0.055, areaBoost = 0.05, friendshipPenalty = 4.0, desc = "1.8 万元/月，每月 1–2 次全项检查；上缴率 +5.5%"),
    OutsourcePlan("inspect_visit", OutsourceType.INSPECTION, "迅捷巡查", "基础巡查（按次）", BillingMode.PER_VISIT, perVisitFee = 1_200.0, quality = 75, payBoost = 0.030, areaBoost = 0.04, friendshipPenalty = 2.0, desc = "1200 元/小区·次；抽查 10–20% 户数，上缴率 +3%"),
    OutsourcePlan("inspect_commission", OutsourceType.INSPECTION, "铁面稽查", "专项稽查（提成）", BillingMode.COMMISSION, commission = 0.20, quality = 90, payBoost = 0.080, areaBoost = 0.07, friendshipPenalty = 8.0, desc = "按追缴热费 20% 提成；上缴率 +8%，物业关系明显下降")
)

val OUTSOURCE_PLANS_BY_TYPE: Map<OutsourceType, List<OutsourcePlan>> = OUTSOURCE_PLANS.groupBy { it.type }

// ─── 固定事件 ──────────────────────────────────────────────────

data class EventTemplate(
    val id: String, val month: Int, val day: Int, val title: String, val body: String,
    val optA: String, val cashA: Double, val repA: Double, val codeA: String,
    val optB: String, val cashB: Double, val repB: Double, val codeB: String
)

val EVENT_TEMPLATES: List<EventTemplate> = listOf(
    EventTemplate(
        "cold_snap", 11, 20, "寒潮预警",
        "气象台发布寒潮蓝色预警，未来 5 天气温骤降 6–8℃，用热负荷将明显抬升，热源与管网面临考验。",
        "启动调峰锅炉、加强巡检（支出 8 万，保供加分）", -80_000.0, 2.0, "COLD_PREP",
        "维持现有调度（省下 8 万，但可能被投诉）", 0.0, -3.0, "NONE"
    ),
    EventTemplate(
        "fuel_up", 12, 15, "煤价/气价上涨",
        "上游煤价、天然气价格上行，热源企业提出下采暖季采购价上调 5%。",
        "与热源共担成本并锁定长期协议（采购成本 +5%，口碑 +1）", 0.0, 1.0, "FUEL_UP",
        "坚持压价，转向现货市场（本季现货价上浮，口碑 -2）", 0.0, -2.0, "FUEL_UP_SPOT"
    ),
    EventTemplate(
        "pipe_burst", 1, 12, "一次网爆管",
        "老城区一次网主管道突发泄漏，影响约 3 个小区供暖，抢修队需立即进场。",
        "立即停暖抢修，承担抢修费 25 万", -250_000.0, 1.0, "NONE",
        "带压堵漏、边供边修（支出 10 万，但投诉上升）", -100_000.0, -3.0, "NONE"
    ),
    EventTemplate(
        "complaint", 2, 8, "业主投诉上热搜",
        "部分小区业主反映室温不达标，短视频平台出现“供暖不热”话题，舆情正在发酵。",
        "上门测温、公开道歉并对不达标户退费 12 万", -120_000.0, 3.0, "NONE",
        "冷处理，等热度过去", 0.0, -6.0, "NONE"
    ),
    EventTemplate(
        "subsidy", 3, 1, "清洁供热补贴申报",
        "市发改委开展清洁供热与老旧管网改造补贴申报，需准备材料并接受审计。",
        "安排专人申报（支出 2 万，预计获得补贴 60 万）", 580_000.0, 2.0, "NONE",
        "放弃申报，专注经营", 0.0, 0.0, "NONE"
    ),
    EventTemplate(
        "property_hold", 11, 25, "物业截留热费",
        "多个未接管小区物业上缴热费不及时，部分小区上缴率低于 70%。",
        "派稽查队联合约谈、加密稽查（支出 6 万，上缴率回升）", -60_000.0, 1.0, "PROPERTY_CRACK",
        "对这些小区降低送热量（省热费，但投诉增加）", 0.0, -4.0, "PROPERTY_CUT"
    )
)

// ─── 文本状态映射 ──────────────────────────────────────────────

fun transferLabel(water: Int, elec: Int): String = when {
    water == 0 && elec == 0 -> "水、电均未过户"
    water == 1 && elec == 0 -> "水可过户"
    water == 0 && elec == 1 -> "电可过户"
    water == 1 && elec == 1 -> "水、电均可过户"
    water == 2 && elec == 0 -> "水已过户"
    water == 0 && elec == 2 -> "电已过户"
    water == 2 && elec == 2 -> "水、电均已过户"
    water == 2 && elec == 1 -> "水已过户、电可过户"
    water == 1 && elec == 2 -> "电已过户、水可过户"
    else -> "未知"
}

fun transferShort(water: Int, elec: Int): String {
    fun one(v: Int): String = when (v) { 2 -> "已过户"; 1 -> "可过户"; else -> "未过户" }
    return "水${one(water)}/电${one(elec)}"
}
