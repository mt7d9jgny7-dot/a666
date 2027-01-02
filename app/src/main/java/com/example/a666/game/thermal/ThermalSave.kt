package com.example.a666.game.thermal

import android.content.Context
import com.example.a666.game.GameSave
import com.example.a666.license.LicenseStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 《热力公司模拟器》独立存档：SharedPreferences 一个 JSON 字符串，按授权 Key 姓名摘要分槽。
 * 与《供暖大冒险》互不影响（PREF 名不同）。
 */
object ThermalSaveCodec {
    private const val PREF_BASE = "a666_thermal_v1"
    private const val KEY = "save"

    private fun prefs(ctx: Context, slot: String) =
        ctx.getSharedPreferences("${PREF_BASE}_$slot", Context.MODE_PRIVATE)

    fun loadState(ctx: Context, slot: String): ThermalSaveState {
        val raw = runCatching { prefs(ctx, slot).getString(KEY, null) }.getOrNull() ?: return ThermalSaveState()
        return runCatching { decode(JSONObject(raw)) }.getOrElse { ThermalSaveState() }
    }

    fun saveState(ctx: Context, slot: String, s: ThermalSaveState) {
        runCatching { prefs(ctx, slot).edit().putString(KEY, encode(s).toString()).apply() }
    }

    fun clear(ctx: Context, slot: String) {
        runCatching { prefs(ctx, slot).edit().clear().apply() }
    }

    fun encode(s: ThermalSaveState): JSONObject = JSONObject().apply {
        put("v", 1)
        put("gh", s.gameHour); put("prm", s.pendingRealMs); put("lr", s.lastRealMs); put("spd", s.speed)
        put("cash", s.cash); put("debt", s.debt); put("credit", s.creditLimit)
        put("rep", s.reputation); put("ws", s.welfareStage); put("hp", s.housingPct); put("ap", s.annuityPct)
        put("cc", s.cityCount); put("fi", s.fuelIndex); put("fsi", s.fuelSpotIndex); put("hrv", s.heatingRateVersion); put("rtm", s.roomTempMin)
        put("csuh", s.coldSnapUntilHour); put("csd", s.coldSnapDrop); put("cpuh", s.coldPrepUntilHour)
        put("lek", s.lastEventKey); put("lso", s.lastSeasonSummaryYear); put("lyo", s.lastYearOffers)
        put("no", s.nextOwnedId); put("nof", s.nextOfferId)
        put("li", s.lifetimeIncome); put("lp", s.lifetimeProfit); put("note", s.offlineNote)
        put("si", s.seasonIncome); put("ses", s.seasonEnergySales); put("sh", s.seasonHeatCost); put("su", s.seasonUtility); put("sl", s.seasonLabor)
        put("so", s.seasonOutsource); put("sr", s.seasonRepair); put("sd", s.seasonDepreciation); put("st", s.seasonTax)
        put("sint", s.seasonInterest); put("soth", s.seasonOther)
        put("lhg", s.lastHourHeatGJ); put("shg", s.seasonHeatGJ)
        s.pendingEvent?.let { e ->
            put("pe", JSONObject().apply {
                put("id", e.eventId); put("y", e.year); put("t", e.title); put("b", e.body); put("a", e.optA); put("o", e.optB)
            })
        }
        put("t", JSONObject().apply {
            put("i", s.today.income); put("es", s.today.energySales); put("h", s.today.heatCost); put("u", s.today.utility); put("l", s.today.labor)
            put("o", s.today.outsource); put("r", s.today.repair); put("d", s.today.depreciation); put("t", s.today.tax)
            put("in", s.today.interest); put("ot", s.today.other)
        })
        put("comm", JSONObject().apply {
            for ((id, c) in s.communityStates) put(id.toString(), JSONObject().apply {
                put("tk", c.takeover); put("w", c.water); put("e", c.elec)
                put("wp", c.waterPrice); put("ep", c.elecPrice); put("rb", c.rebateRate)
                put("pr", c.payRatio); put("cr", c.collectionRate); put("av", c.areaVerify)
                put("fr", c.friendliness); put("hr", c.heatingRate)
                put("is", c.inspectSource); put("ifq", c.inspectFreq); put("ni", c.nextInspectHour)
                put("wpnd", c.waterPendingHour); put("epnd", c.elecPendingHour); put("hv", c.hvUpgraded)
                put("sat", c.satisfied); put("cmp", c.complaints); put("col", c.collectedThisSeason)
                put("heff", c.heatingEffectOffset); put("sts", c.seasonTempSum); put("shh", c.seasonHeatHours)
                put("lsat", c.lastSeasonAvgTemp); put("lsrd", c.lastSeasonRateDelta)
            })
        })
        put("src", JSONObject().apply {
            for ((id, x) in s.sourceStates) put(id.toString(), JSONObject().apply {
                put("c", x.contracted); put("q", x.contractQtyGJ); put("p", x.contractPrice); put("y", x.lastSignYear); put("pq", x.prepaidGJ)
            })
        })
        put("plants", JSONArray().apply {
            for (p in s.ownedPlants) put(JSONObject().apply {
                put("id", p.id); put("ci", p.cityIndex); put("n", p.name); put("ty", p.type.name)
                put("cap", p.capacityMW); put("uc", p.unitCost); put("cx", p.capex); put("ly", p.lifeYears)
                put("bh", p.builtHour); put("aq", p.acquired); put("si", p.sourceId); put("en", p.enabled)
            })
        })
        put("projects", JSONArray().apply {
            for (p in s.buildProjects) put(JSONObject().apply {
                put("id", p.buildId); put("ci", p.cityIndex); put("n", p.name); put("sh", p.startedHour); put("fh", p.finishHour); put("cx", p.capex)
            })
        })
        put("offers", JSONArray().apply {
            for (o in s.acquireOffers) put(JSONObject().apply {
                put("id", o.id); put("n", o.sourceName); put("ty", o.type.name); put("cap", o.capacityMW)
                put("uc", o.unitCost); put("pr", o.price); put("y", o.year); put("ci", o.cityIndex); put("si", o.sourceId)
            })
        })
        put("staff", JSONObject().apply { for ((k, v) in s.staff) put(k, v) })
        put("out", JSONObject().apply { for ((k, v) in s.outsource) put(k, v) })
        put("ledger", JSONArray().apply {
            for (l in s.ledger) put(JSONObject().apply {
                put("k", l.dayKey); put("d", l.gameDay); put("i", l.income); put("es", l.energySales); put("h", l.heatCost); put("u", l.utility)
                put("l", l.labor); put("o", l.outsource); put("r", l.repair); put("dp", l.depreciation)
                put("tx", l.tax); put("in", l.interest); put("ot", l.other); put("p", l.profit)
            })
        })
        put("logs", JSONArray().apply {
            for (e in s.logs) put(JSONObject().apply { put("h", e.gameHour); put("x", e.text) })
        })
    }

    fun decode(o: JSONObject): ThermalSaveState {
        val s = ThermalSaveState()
        s.gameHour = o.optLong("gh", START_GAME_HOUR)
        s.pendingRealMs = o.optLong("prm", 0L)
        s.lastRealMs = o.optLong("lr", 0L)
        s.speed = o.optInt("spd", 1).coerceAtLeast(1)
        s.cash = o.optDouble("cash", s.cash); s.debt = o.optDouble("debt", 0.0); s.creditLimit = o.optDouble("credit", 50_000_000.0)
        s.reputation = o.optDouble("rep", 62.0); s.welfareStage = o.optInt("ws", 0); s.housingPct = o.optDouble("hp", 6.0); s.annuityPct = o.optDouble("ap", 2.0)
        s.cityCount = o.optInt("cc", 1).coerceIn(1, 4); s.fuelIndex = o.optDouble("fi", 1.0); s.fuelSpotIndex = o.optDouble("fsi", 1.0)
        s.heatingRateVersion = o.optInt("hrv", 0)
        s.roomTempMin = clampRoomTempMin(o.optDouble("rtm", ROOM_TEMP_MIN_DEFAULT))
        s.coldSnapUntilHour = o.optLong("csuh", 0L); s.coldSnapDrop = o.optDouble("csd", 0.0); s.coldPrepUntilHour = o.optLong("cpuh", 0L)
        s.lastEventKey = o.optString("lek", ""); s.lastSeasonSummaryYear = o.optInt("lso", 0); s.lastYearOffers = o.optInt("lyo", 0)
        s.nextOwnedId = o.optInt("no", 1); s.nextOfferId = o.optInt("nof", 1)
        s.lifetimeIncome = o.optDouble("li", 0.0); s.lifetimeProfit = o.optDouble("lp", 0.0); s.offlineNote = o.optString("note", "")
        s.seasonIncome = o.optDouble("si", 0.0); s.seasonEnergySales = o.optDouble("ses", 0.0); s.seasonHeatCost = o.optDouble("sh", 0.0); s.seasonUtility = o.optDouble("su", 0.0)
        s.seasonLabor = o.optDouble("sl", 0.0); s.seasonOutsource = o.optDouble("so", 0.0); s.seasonRepair = o.optDouble("sr", 0.0)
        s.seasonDepreciation = o.optDouble("sd", 0.0); s.seasonTax = o.optDouble("st", 0.0); s.seasonInterest = o.optDouble("sint", 0.0)
        s.seasonOther = o.optDouble("soth", 0.0)
        s.lastHourHeatGJ = o.optDouble("lhg", 0.0)
        s.seasonHeatGJ = o.optDouble("shg", 0.0)
        o.optJSONObject("pe")?.let { e ->
            s.pendingEvent = PendingEvent(e.optString("id"), e.optInt("y"), e.optString("t"), e.optString("b"), e.optString("a"), e.optString("o"))
        }
        o.optJSONObject("t")?.let { t ->
            s.today.income = t.optDouble("i", 0.0); s.today.energySales = t.optDouble("es", 0.0); s.today.heatCost = t.optDouble("h", 0.0); s.today.utility = t.optDouble("u", 0.0)
            s.today.labor = t.optDouble("l", 0.0); s.today.outsource = t.optDouble("o", 0.0); s.today.repair = t.optDouble("r", 0.0)
            s.today.depreciation = t.optDouble("d", 0.0); s.today.tax = t.optDouble("t", 0.0); s.today.interest = t.optDouble("in", 0.0); s.today.other = t.optDouble("ot", 0.0)
        }
        o.optJSONObject("comm")?.let { c ->
            for (k in c.keys()) {
                val id = k.toIntOrNull() ?: continue
                val x = c.optJSONObject(k) ?: continue
                s.communityStates[id] = CommunityState(
                    takeover = x.optInt("tk", 0), water = x.optInt("w", 0), elec = x.optInt("e", 0),
                    waterPrice = x.optDouble("wp", 4.5), elecPrice = x.optDouble("ep", 0.78), rebateRate = x.optDouble("rb", 0.05),
                    payRatio = x.optDouble("pr", 0.8), collectionRate = x.optDouble("cr", 0.92), areaVerify = x.optDouble("av", 0.88),
                    friendliness = x.optDouble("fr", 60.0), heatingRate = x.optDouble("hr", 0.8),
                    inspectSource = x.optInt("is", 1), inspectFreq = x.optInt("ifq", 1), nextInspectHour = x.optLong("ni", -1L),
                    waterPendingHour = x.optLong("wpnd", -1L), elecPendingHour = x.optLong("epnd", -1L), hvUpgraded = x.optBoolean("hv", false),
                    satisfied = x.optDouble("sat", 90.0), complaints = x.optInt("cmp", 0),
                    collectedThisSeason = x.optDouble("col", 0.0),
                    heatingEffectOffset = x.optDouble("heff", 0.0),
                    seasonTempSum = x.optDouble("sts", 0.0),
                    seasonHeatHours = x.optInt("shh", 0),
                    lastSeasonAvgTemp = x.optDouble("lsat", 0.0),
                    lastSeasonRateDelta = x.optDouble("lsrd", 0.0)
                )
            }
        }
        o.optJSONObject("src")?.let { c ->
            for (k in c.keys()) {
                val id = k.toIntOrNull() ?: continue
                val x = c.optJSONObject(k) ?: continue
                s.sourceStates[id] = SourceState(x.optBoolean("c", false), x.optDouble("q", 0.0), x.optDouble("p", 0.0), x.optInt("y", 0), x.optDouble("pq", 0.0))
            }
        }
        o.optJSONArray("plants")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                s.ownedPlants.add(OwnedPlant(x.optInt("id"), x.optInt("ci"), x.optString("n"),
                    runCatching { SourceType.valueOf(x.optString("ty")) }.getOrDefault(SourceType.COAL_BOILER),
                    x.optDouble("cap"), x.optDouble("uc"), x.optDouble("cx"), x.optInt("ly", 20), x.optLong("bh"), x.optBoolean("aq", false),
                    x.optInt("si", -1), x.optBoolean("en", true)))
            }
        }
        o.optJSONArray("projects")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                s.buildProjects.add(BuildProject(x.optString("id"), x.optInt("ci"), x.optString("n"), x.optLong("sh"), x.optLong("fh"), x.optDouble("cx")))
            }
        }
        o.optJSONArray("offers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                s.acquireOffers.add(AcquireOffer(x.optInt("id"), x.optString("n"),
                    runCatching { SourceType.valueOf(x.optString("ty")) }.getOrDefault(SourceType.COAL_BOILER),
                    x.optDouble("cap"), x.optDouble("uc"), x.optDouble("pr"), x.optInt("y"), x.optInt("ci"), x.optInt("si", -1)))
            }
        }
        o.optJSONObject("staff")?.let { c -> for (k in c.keys()) s.staff[k] = c.optInt(k, 0) }
        o.optJSONObject("out")?.let { c -> for (k in c.keys()) { val v = c.optString(k); if (v.isNotEmpty()) s.outsource[k] = v } }
        o.optJSONArray("ledger")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                s.ledger.add(DayLedger(x.optString("k"), x.optLong("d"), x.optDouble("i"), x.optDouble("h"), x.optDouble("u"),
                    x.optDouble("l"), x.optDouble("o"), x.optDouble("r"), x.optDouble("dp"), x.optDouble("tx"),
                    x.optDouble("in"), x.optDouble("ot"), x.optDouble("p"), x.optDouble("es", 0.0)))
            }
        }
        o.optJSONArray("logs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val x = arr.optJSONObject(i) ?: continue
                s.logs.add(LogEntry(x.optLong("h"), x.optString("x")))
            }
        }
        return s
    }
}

/** 进程内单例：与《供暖大冒险》相同，进出页面不丢进度，退出页面/切后台由心跳继续跑 */
object ThermalGame {
    @Volatile private var shared: ThermalEngine? = null
    private var appCtx: Context? = null
    private var slot: String = "default"
    private var slotName: String = "无名氏"

    /** 当前存档槽位对应的授权 Key 名称（无 Key 为「无名氏」） */
    fun slotLabel(): String = slotName

    /** 当前存档槽位摘要，用于存档页展示 */
    fun slotSummary(): String = "${slotName}（${slot.take(8)}…）"

    fun get(ctx: Context): ThermalEngine {
        shared?.let { return it }
        synchronized(this) {
            shared?.let { return it }
            val app = ctx.applicationContext
            appCtx = app
            val lic = LicenseStore.state.value
            val name = if (!lic.hasKey) "无名氏" else lic.name.trim().ifBlank { "无名氏" }
            slot = GameSave.slotOf(name)
            slotName = name
            val loaded = ThermalSaveCodec.loadState(app, slot)
            loaded.speed = lic.level.clampThermalSpeed(loaded.speed)
            val isNew = loaded.logs.isEmpty() && loaded.communityStates.isEmpty()
            val catalog = ThermalCatalog.generate(loaded.cityCount)
            val engine = ThermalEngine(catalog, loaded)
            if (isNew) {
                engine.initNewGame()
                loaded.lastRealMs = System.currentTimeMillis()
            } else {
                engine.advanceReal(System.currentTimeMillis())
            }
            persistEngine(engine)
            shared = engine
            return engine
        }
    }

    fun persist(ctx: Context) {
        shared?.let { persistEngine(it) }
    }

    private fun persistEngine(e: ThermalEngine) {
        val app = appCtx ?: return
        ThermalSaveCodec.saveState(app, slot, e.state)
    }

    fun reset(ctx: Context): ThermalEngine {
        synchronized(this) {
            ThermalSaveCodec.clear(ctx.applicationContext, slot)
            val st = ThermalSaveState()
            val cat = ThermalCatalog.generate(1)
            val eng = ThermalEngine(cat, st)
            eng.initNewGame()
            st.lastRealMs = System.currentTimeMillis()
            persistEngine(eng)
            shared = eng
            return eng
        }
    }
}
