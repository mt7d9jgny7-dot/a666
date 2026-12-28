package com.example.a666.logic

import android.content.Context
import com.example.a666.BuildConfig
import com.example.a666.network.OpengisClient
import com.example.a666.network.QuanwangClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * 「全网小区」卡片的数据源（全网平衡平台 + 供热运营平台）。
 *
 * 接口（抓包 + 平台 swagger 确认）：
 *  1. POST api/tree/all/statsrcbyheatnet?statsrcType=0  body 是「热网名数组」，如 ["<热网名>"]
 *     （body 是字符串数组 netNames，必填；传 {} 这类对象平台直接回 HTTP 400）
 *     返回 热网 → 换热站（type=0，code 是站号）→ 换热系统（type=11，code 是系统名）
 *     **用 all 版而不是有权限版**：有权限版（api/tree/statsrcbyheatnet）只给本账号能看到的
 *     80 个系统，all 版把被屏蔽 / 隐藏的系统也列出来（实测 693 个）。
 *  2. POST api/data/station/realdatabysystem?netName=…&pageModule=2&retDataFormat=3
 *     body 是系统名数组（一次可传多个，平台按数组返回），每条自带 100+ 个点位
 *  3. 2 取不到的系统，退到供热运营平台：
 *     POST /opengis/dataManagement/temperature/getStationTree          运营部 → 小区（含 deviceNum）
 *     POST /opengis/dataManagement/temperature/getRealRoomTempSummary  单个小区的室温汇总
 *     运营平台能给什么就显示什么（多数被隐藏的小区在那边只是登记过、没有室温表）。
 *
 * 卡片只取模板上那 15 个点位，其余点位解析完全跳过，不做多余对象分配。
 */
object QuanwangStationReader {

    /** 热网名：本公司换热站都挂在同一个热网下，具体名字由构建期注入 */
    private val NET = BuildConfig.QW_NET_NAME

    /**
     * 一次批量提交多少个子系统：实测平台对 48 个一批的响应仍是几百毫秒
     * （693 个系统 15 批、约 3 秒），太少就变成几十次往返。
     */
    private val BATCH: Int get() = com.example.a666.dev.DevCfg.i("station.batch", 48).coerceIn(8, 500)

    /** 按系统单查配置的并发数：实测单查约 25~180ms，694 个系统 6 并发一轮 20 秒左右 */
    private const val CFG_CONCURRENCY = 6

    /**
     * 模板上的指标：id / 标题 / 值后缀（阀门开度这类点位平台没给单位，补一个 %）
     * / 单位覆盖（平台单位是英文缩写而卡片要中文时用，留空则用平台自带单位）
     */
    data class Field(
        val id: String,
        val label: String,
        val suffix: String = "",
        val unit: String = "",
    )

    val FIELDS = listOf(
        Field("shifoupingheng", "全网平衡"),
        Field("benzhanmubiaowendu", "目标温度"),
        Field("pingjunwendu", "实际温度"),
        Field("famensheding", "电调阀 GD", "%"),
        Field("famenfankui", "FK", "%"),
        Field("shunshiliuliang", "瞬时流量"),
        // 液位点位 id 是 yewei（不是 yewi），平台单位 m，卡片按米显示
        Field("yewei", "水箱液位", unit = "米"),
        Field("yigongyali", "一网供水压力"),
        Field("yihuiyali", "一网回水压力"),
        Field("ergongyali", "二网供水压力"),
        Field("erhuiyali", "二网回水压力"),
        Field("yigongwendu", "一网供水温度"),
        Field("yihuiwendu", "一网回水温度"),
        Field("ergongwendu", "二网供水温度"),
        Field("erhuiwendu", "二网回水温度"),
    )

    /** id → 指标（解析点位时按 id 直接命中，不用每个点位线性找一遍） */
    private val FIELD_BY_ID = FIELDS.associateBy { it.id }

    /**
     * 循环泵频率反馈：8543 每个系统的响应里本来就带这三路（单位 Hz），
     * 不用额外请求，所以在 [FIELDS] 之外单独解析、卡片上合成一行。
     */
    private val PUMP_QW = linkedMapOf(
        "1#" to "xunhuanbeng1pinglvfankui",
        "2#" to "xunhuanbeng2pinglvfankui",
        "3#" to "xunhuanbeng3pinglvfankui",
    )

    /** 5300 机组组态里的泵反馈（p221_v 1# / p222_v 2#），只有两路 */
    private val PUMP_OG = linkedMapOf("1#" to "p221_v", "2#" to "p222_v")

    /** 8543 点位 id → 泵编号（解析 100+ 个点位时直接命中） */
    private val PUMP_NO_BY_ID = PUMP_QW.entries.associate { it.value to it.key }

    /** 泵频率复核的并发数：5300 单请求 620ms 左右，10 路一批（限流但不丢卡） */
    private val PUMP_CONCURRENCY: Int get() = com.example.a666.dev.DevCfg.i("station.pump_concurrency", 10).coerceIn(1, 64)

    /** 循环泵满频：反馈超过这个数一定是坏点 / 量纲问题，要回 5300 复核 */
    private val PUMP_MAX_HZ: Double get() = com.example.a666.dev.DevCfg.f("station.pump_max_hz", 50f).toDouble().coerceIn(10.0, 120.0)

    /** 一张小区卡片 */
    data class Card(
        val stationCode: String,
        /** 小区名（去掉低区/高区后缀） */
        val title: String,
        /** 低区 / 高区 这类分区后缀，没有就是空串 */
        val zone: String,
        val dataTime: String,
        /** 只放 [FIELDS] 里的值，已经带好单位 */
        val values: Map<String, String>,
        /** 数据来源：[SRC_QW] 平衡平台（15 个点位）/ [SRC_RT] 运营平台（有几个显示几个） */
        val source: String = SRC_QW,
        /** [SRC_RT] 的指标：标签 → 值（该平台只给这些，没有的不显示） */
        val extra: List<Pair<String, String>> = emptyList(),
        /** [SRC_RT] 的补充说明，例如「平台未登记」「未配置室温账号」 */
        val note: String = "",
        /** 循环泵频率一行（已排好版，如「1# 38.24  2# 42.96」）；没有泵数据是空串 */
        val pump: String = "",
        /** [pump] 的来源标签：平衡平台 / 运营平台 / 空 */
        val pumpSrc: String = "",
        /** 反馈全是 0（先把「全停」显示出来，随后由运营平台复核） */
        val pumpSuspect: Boolean = false,
        /** 平台系统名（tree 的 code / realdatabysystem 请求里的 name），用来和配置表对齐 */
        val sysName: String = "",
        /** 平台配置：采暖类型，如「地板采暖二（地暖一+）」；没配是空串 */
        val heatType: String = "",
        /** 平台配置：温度加权值，已格式化成两位小数（3 → 3.00）；没配是空串 */
        val tempWeight: String = "",
    ) {
        companion object {
            const val SRC_QW = "8543"
            const val SRC_RT = "5300"
        }
    }

    /** 一次刷新的结果 */
    data class Snapshot(
        val cards: List<Card>,
        val requested: Int,
        val failed: Int,
        /** 其中有多少张是从 5300 补来的 */
        val fromRoomTemp: Int = 0,
        /** 有多少张卡的循环泵频率是从 5300 复核来的 */
        val pumpFromRt: Int = 0,
        /** 本轮因异常没送去 5300 复核的卡片数（现在全查，恒为 0，留作统计位） */
        val pumpSkipped: Int = 0,
    )

    // ───────────────────────── 对外 ─────────────────────────

    /**
     * 拉一次全部小区的实时数据。
     *
     * @param onProgress 已完成的系统数 / 总数，供界面显示进度
     * @param onPump 5300 泵频率复核进度（已完成 / 待复核），没有要复核的就不回调
     * @throws QuanwangClient.CredentialError 账号密码被平台拒绝（调用方不要再重试）
     */
    suspend fun load(
        ctx: Context,
        account: PlatformAccountStore.Account,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        onPump: (done: Int, total: Int) -> Unit = { _, _ -> },
        /** 采暖配置的查询进度（每次刷新都全查一遍） */
        onCfg: (done: Int, total: Int) -> Unit = { _, _ -> },
        /** true：all 版（含被屏蔽系统，专业及以上）；false：有权限版（标准） */
        allSystems: Boolean = true,
        /**
         * 非 null 时只刷这批换热系统（= [Card.sysName]，含低区 / 高区），其余系统不请求。
         * 「重点关注」筛选态下的刷新走这里：几百个系统里只取用户关注的那几个。
         */
        onlySystems: Set<String>? = null
    ): Snapshot = withContext(Dispatchers.IO) {
        val session = Session(ctx, account)
        // 专业及以上走 all 版：连本账号看不到（被屏蔽 / 隐藏）的系统也一起列出来；
        // 标准走有权限版，只列平台允许本账号看到的系统。
        val treeAll = session.call(
            if (allSystems) "api/tree/all/statsrcbyheatnet" else "api/tree/statsrcbyheatnet",
            "statsrcType=0",
            "[\"" + escape(NET) + "\"]"
        ) { tree(it) }
        // 关注态只留关注的那几个系统；系统名（tree 的 code）就是卡片上的 sysName
        val systems = if (onlySystems == null) treeAll else treeAll.filter { it.name in onlySystems }
        if (systems.isEmpty()) return@withContext Snapshot(emptyList(), 0, 0)

        // 三条线并行跑，谁先办好谁先落地：
        //  ① 采暖配置：一个系统一次 querySystem。缓存够新、且这批系统全都有配置时直接用缓存，
        //     不再把 690 多次单查重打一遍（重复刷新时这一步最费时、也最容易把账号顶掉）
        //  ② 实时数据：按 BATCH 批量取卡片
        //  ③ 泵频率复核：某一批卡片里出现可疑值（全 0 / 超满频）就立刻送去 5300 复核，不等全量读完
        val cachedCfg = SystemConfigStore.load(ctx)
        val cfgUsable = SystemConfigStore.fresh(ctx) && cachedCfg != null &&
            systems.all { cachedCfg.hasName(it.name) }
        val cfgTask = if (cfgUsable) null else async { runCatching { fetchConfig(ctx, session, systems, onCfg) }.getOrElse { e -> if (e is kotlinx.coroutines.CancellationException) throw e; null } }
        val benchTask = async { PumpBench.of(ctx) }

        val pumps = java.util.concurrent.ConcurrentHashMap<Card, Pump>()
        val pumpDone = java.util.concurrent.atomic.AtomicInteger(0)
        val pumpTotal = java.util.concurrent.atomic.AtomicInteger(0)
        val pumpJobs = ArrayList<Job>()

        val out = ArrayList<Card>(systems.size)
        val missing = ArrayList<System>()
        withContext(Dispatchers.Main) { onProgress(0, systems.size) }
        var index = 0
        while (index < systems.size) {
            val batch = systems.subList(index, minOf(index + BATCH, systems.size))
            val names = batch.joinToString(",") { "\"" + escape(it.name) + "\"" }
            val body = "[$names]"
            // 整批失败（超时 / 平台抖动）先原样重试一次；这类失败十有八九是偶发的，
            // 直接退化成「每系统单查」会让一批 48 个系统排成队，进度条看着就像卡死。
            val got = runCatching {
                session.call(
                    "api/data/station/realdatabysystem",
                    "netName=" + URLEncoder.encode(NET, "UTF-8") + "&pageModule=2&retDataFormat=3",
                    body
                ) { items(it) }
            }.getOrElse {
                runCatching {
                    session.call(
                        "api/data/station/realdatabysystem",
                        "netName=" + URLEncoder.encode(NET, "UTF-8") + "&pageModule=2&retDataFormat=3",
                        body
                    ) { items(it) }
                }.getOrDefault(emptyList())   // 重试也失败：一个都没拿到，下面并发单查兜底
            }
            // 平台可能少返回（系统没数据 / 被过滤），缺的单独再要一次，别整批丢。
            // 匹配键必须用 name（= 换热系统 code，就是请求里传的名字）；
            // displayName 是给界面看的中文名（带高低区），拿它当键会一个都匹配不上。
            val byName = HashMap<String, JSONObject>(got.size)
            for (item in got) {
                val key = item.optString("name").ifBlank { item.optString("displayName") }
                if (key.isNotEmpty()) byName[key] = item
            }
            // 缺的这几户并发补（原来是 for 循环串行单查，一批缺 40 多个就要干等几十轮超时）；
            // 真正的并发上限由 QuanwangHttp 的在途名额统一压住，不会一起把平台怼崩。
            val batchItems = coroutineScope {
                batch.map { sys ->
                    async(Dispatchers.IO) {
                        sys to (byName[sys.name] ?: runCatching {
                            session.call(
                                "api/data/station/realdatabysystem",
                                "netName=" + URLEncoder.encode(NET, "UTF-8") + "&pageModule=2&retDataFormat=3",
                                "[\"" + escape(sys.name) + "\"]"
                            ) { items(it) }.firstOrNull()
                        }.getOrNull())
                    }
                }.map { it.await() }
            }
            val batchCards = ArrayList<Card>(batch.size)
            for ((sys, item) in batchItems) {
                if (item == null) missing.add(sys) else card(sys, item).also { out.add(it); batchCards.add(it) }
            }
            index += BATCH
            val done = minOf(index, systems.size)
            withContext(Dispatchers.Main) { onProgress(done, systems.size) }

            // 这一批里可疑的卡片立刻送 5300 复核，和后面几批的读取同时进行
            val batchSuspect = batchCards.filter { it.pumpSuspect }
            if (batchSuspect.isNotEmpty()) {
                pumpJobs += launch {
                    try {
                        val (bench, _) = benchTask.await()
                        if (bench != null) bench.recheck(batchSuspect, pumps, pumpDone, pumpTotal, onPump)
                        else pumpDone.addAndGet(batchSuspect.size)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        pumpDone.addAndGet(batchSuspect.size)
                    }
                }
            }
        }

        // 等三条线收口：配置（可能直接用缓存）+ 泵频率复核 + 5300 取不到的小区兜底卡
        val cfg = cfgTask?.await() ?: cachedCfg
        pumpJobs.forEach { it.join() }
        val (bench, benchNote) = benchTask.await()
        val (fallback, fromRtFallback) = if (bench == null) {
            missing.map { cardOf(it, benchNote) } to 0
        } else {
            bench.fallbackCards(missing)
        }

        val cards = ArrayList<Card>(out.size + fallback.size)
        for (c in out) {
            val p = pumps[c]
            cards.add(if (p == null) c else c.copy(pump = p.text, pumpSrc = p.src, pumpSuspect = false))
        }
        cards.addAll(fallback)

        // 采暖类型 / 温度加权：本次刷新查到的配置直接配上（拿不到就留空，卡片照常显示）
        val enriched = SystemConfigStore.enrich(cards, cfg)

        Snapshot(
            cards = enriched,
            requested = systems.size,
            failed = missing.size - fallback.size,
            fromRoomTemp = fallback.size,
            pumpFromRt = pumps.size + fromRtFallback,
            pumpSkipped = 0
        )
    }

    /**
     * 只取全网全量名单（不拉实时数据）：给「专业」室温查询的手动勾选范围用。
     *
     * 走 all 版系统树，约 693 个系统；按小区名去重（去掉低区 / 高区后缀），
     * 不保证 5300 能查到，能否查询由 [RoomTempQueryRunner] 再按 5300 映射判断。
     */
    suspend fun allCommunityNames(
        ctx: Context,
        account: PlatformAccountStore.Account
    ): List<String> = communityNames(ctx, account, allSystems = true)

    /**
     * 只取本账号有权限看到的名单（不拉实时数据）：给「标准」室温查询收口用。
     *
     * 走有权限版系统树（`api/tree/statsrcbyheatnet`），不是 all 版；
     * 同样按小区名去重、去掉低区 / 高区后缀。标准账号在 5300 可能拿到全量，
     * 所以标准范围必须认这一份，再由 [RoomTempQueryRunner] 和 5300 小区树求交集。
     */
    suspend fun visibleCommunityNames(
        ctx: Context,
        account: PlatformAccountStore.Account
    ): List<String> = communityNames(ctx, account, allSystems = false)

    private suspend fun communityNames(
        ctx: Context,
        account: PlatformAccountStore.Account,
        allSystems: Boolean
    ): List<String> = withContext(Dispatchers.IO) {
        val session = Session(ctx, account)
        val systems = session.call(
            if (allSystems) "api/tree/all/statsrcbyheatnet" else "api/tree/statsrcbyheatnet",
            "statsrcType=0",
            "[\"" + escape(NET) + "\"]"
        ) { tree(it) }
        systems.asSequence()
            .map { splitZone(it.display).first.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .toList()
    }

    /** 5300 那边能补出来的东西：泵频率 */
    private class Pump(val text: String, val src: String)

    /**
     * 5300 那条线的一次性准备（登录 + 站名索引），三条并行线共用同一份。
     *
     * - [recheck]：8543 泵反馈全 0 / 超过满频 50Hz 的卡片 → 按小区名找到机组，取真实泵频率；
     *   某一批卡片一读完就能送来复核，和后面几批的读取同时跑（多批之间用 [gate] 串行，批内并发）。
     * - [fallbackCards]：8543 完全取不到的小区 → 补一张卡（室温汇总 + 泵频率，有多少显示多少）。
     *
     * 一个小区在 5300 里要三跳：站名 → objid、objid → 机组 setId、setId → 23 个点位，
     * 后两跳都要联网，所以按 [PUMP_CONCURRENCY] 并发、同一站点只查一次。
     */
    private class PumpBench(
        private val token: String,
        private val resolver: PumpResolver,
        private val tree: List<OpengisClient.Station>,
    ) {
        private val gate = Mutex()

        suspend fun recheck(
            cards: List<Card>,
            into: MutableMap<Card, Pump>,
            done: java.util.concurrent.atomic.AtomicInteger,
            total: java.util.concurrent.atomic.AtomicInteger,
            onPump: (Int, Int) -> Unit,
        ) {
            total.addAndGet(cards.size)
            var lastCb = java.lang.System.currentTimeMillis()
            withContext(Dispatchers.Main) { onPump(done.get(), total.get()) }
            gate.withLock {
                coroutineScope {
                    cards.chunked(PUMP_CONCURRENCY).forEach { chunk ->
                        chunk.map { c ->
                            async {
                                runCatching { resolver.resolve(c.title + c.zone, c.zone)?.let { into[c] = it } }
                                val d = done.incrementAndGet()
                                val nowMs = java.lang.System.currentTimeMillis()
                                if (nowMs - lastCb >= 120L || d >= total.get()) {
                                    lastCb = nowMs
                                    withContext(Dispatchers.Main) { onPump(d, total.get()) }
                                }
                            }
                        }.forEach { it.await() }
                    }
                    withContext(Dispatchers.Main) { onPump(done.get(), total.get()) }
                }
            }
        }

        /** 8543 取不到的小区 → 一张卡 + 5300 能给的全部信息；返回 (卡片, 其中泵频率来自 5300 的条数) */
        suspend fun fallbackCards(missing: List<System>): Pair<List<Card>, Int> {
            if (missing.isEmpty()) return emptyList<Card>() to 0
            val sem = kotlinx.coroutines.sync.Semaphore(PUMP_CONCURRENCY)
            val rows = coroutineScope {
                missing.map { sys ->
                    async {
                        sem.withPermit {
                            val display = sys.display.ifBlank { sys.name }
                            val (title, zone) = splitZone(display)
                            val pump = resolver.resolve(display, zone)
                            val hit = if (sys.name.isBlank()) null else OpengisClient.matchStation(tree, display)
                            val sum = hit?.let {
                                runCatching { OpengisClient.summary(token, it.org, it.id) }.getOrNull()
                            }
                            val card = if (hit == null) {
                                cardOf(sys, "5300 未登记该小区").let {
                                    if (pump == null) it else it.copy(pump = pump.text, pumpSrc = pump.src)
                                }
                            } else {
                                Card(
                                    stationCode = sys.stationCode, title = title, zone = zone, dataTime = "",
                                    values = emptyMap(), source = Card.SRC_RT,
                                    extra = summaryFields(sum, hit.devices),
                                    note = "供热运营平台（5300）",
                                    pump = pump?.text.orEmpty(),
                                    pumpSrc = pump?.src.orEmpty(),
                                    sysName = sys.name
                                )
                            }
                            card to (pump?.src == Card.SRC_RT)
                        }
                    }
                }.awaitAll()
            }
            return rows.map { it.first } to rows.count { it.second }
        }

        companion object {
            /** 登录 5300 + 建站名索引；失败时返回 (null, 卡片上要写的原因) */
            suspend fun of(ctx: Context): Pair<PumpBench?, String> {
                val acc = runCatching {
                    PlatformAccountStore.selected(ctx, PlatformAccountStore.ROOM)
                }.getOrNull() ?: return null to "未配置室温账号"
                val token = runCatching { OpengisClient.tokenOf(ctx, acc.username, acc.password, {}) }.getOrNull()
                    ?: return null to "5300 登录失败"
                val objids = runCatching { OpengisClient.objStations(token) }.getOrDefault(emptyList())
                if (objids.isEmpty()) return null to "5300 未登记该小区"
                // 室温汇总要的是「小区树」里的 stationId（和 objid 不是一套 id），整棵树只拉一次
                val tree = runCatching { OpengisClient.stations(token, onlyWithDevices = false) }
                    .getOrNull().orEmpty()
                return PumpBench(token, PumpResolver(token, objids), tree) to ""
            }
        }
    }

    /** 一张「8543 没取到」的空卡（5300 也没有时只写小区名 + 原因） */
    private fun cardOf(sys: System, note: String): Card {
        val display = sys.display.ifBlank { sys.name }
        val (title, zone) = splitZone(display)
        return Card(
            stationCode = sys.stationCode, title = title, zone = zone, dataTime = "",
            values = emptyMap(), source = Card.SRC_RT, extra = emptyList(), note = note,
            sysName = sys.name
        )
    }

    /**
     * 小区名 → 5300 机组 → 泵频率。
     *
     * 名称匹配按「全名相等 → 一方包含另一方」两档；机组这一层能拿到 setCode A/B 和带分区的
     * setName（如「天华领秀城一期低区」），所以卡片的高/低区能直接落到对应机组上。
     * 同一小区 / 同一站点在一次刷新里只查一次，全部缓存在实例上。
     */
    private class PumpResolver(
        private val token: String,
        private val objids: List<OpengisClient.ObjStation>
    ) {
        private val setCache = java.util.concurrent.ConcurrentHashMap<String, List<OpengisClient.StationSet>>()
        private val paramCache = java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>()
        private val resultCache = java.util.concurrent.ConcurrentHashMap<String, Pump>()

        fun resolve(display: String, zone: String): Pump? {
            val key = display
            if (resultCache.containsKey(key)) return resultCache[key]
            val pump = runCatching { find(display, zone) }.getOrNull()
            resultCache[key] = pump ?: return null
            return pump
        }

        private fun find(display: String, zone: String): Pump? {
            val want = norm(display)
            if (want.isEmpty()) return null
            // 候选站：名字整段相等 → 站名是小区名的前缀 → 互相包含；长的更具体，排前面
            val candidates = objids.asSequence()
                .filter {
                    val n = norm(it.name)
                    n.isNotEmpty() && (
                        n == want ||
                            (want.startsWith(n) && n.length >= 2) ||
                            n.contains(want) || want.contains(n)
                        )
                }
                .sortedByDescending { it.name.length }
                .take(3)
                .toList()
            for (cand in candidates) {
                val sets = setCache.getOrPut(cand.objid) {
                    runCatching { OpengisClient.stationSets(token, cand.objid) }.getOrDefault(emptyList())
                }
                val set = pickSet(sets, display, zone) ?: continue
                val params = paramCache.getOrPut(set.setId) {
                    runCatching { OpengisClient.setParams(token, set.setId, set.artworkId) }.getOrDefault(emptyMap())
                }
                if (params.isEmpty()) continue
                return pumpOf(params) ?: continue
            }
            return null
        }

        /** 机组里挑对得上分区的那一套 */
        private fun pickSet(
            sets: List<OpengisClient.StationSet>,
            display: String,
            zone: String
        ): OpengisClient.StationSet? {
            if (sets.isEmpty()) return null
            val want = norm(display)
            sets.firstOrNull { norm(it.setName) == want }?.let { return it }
            sets.firstOrNull {
                val n = norm(it.setName)
                n.contains(want) || want.contains(n)
            }?.let { return it }
            if (zone.isNotEmpty()) {
                sets.firstOrNull { norm(it.setName).endsWith(norm(zone)) }?.let { return it }
            }
            return if (sets.size == 1) sets[0] else null
        }

        /** 机组点位 → 「1# 38.24  2# 42.96」；没有有效反馈（全 0 / 超满频）就是「全停」 */
        private fun pumpOf(params: Map<String, String>): Pump? {
            val parts = ArrayList<String>(2)
            var saw = false
            for ((no, pname) in PUMP_OG) {
                val raw = params[pname] ?: continue
                saw = true
                val v = raw.trim().toDoubleOrNull() ?: continue
                // 满频 50Hz：>50 的点位当坏点丢掉，不往卡片上写不可能的转速
                if (v > 0.0 && v <= PUMP_MAX_HZ) parts.add("$no ${hz(v)}")
            }
            if (!saw) return null
            return Pump(if (parts.isEmpty()) "全停" else parts.joinToString("  "), Card.SRC_RT)
        }

        private fun norm(s: String): String = s
            .replace(" ", "").replace("　", "")
            .replace("（", "(").replace("）", ")")
            .trim()
    }

    /** 8543 那边解析一段泵频率，两处共用 */
    private fun hz(v: Double): String {
        val r = Math.round(v * 100.0) / 100.0
        return if (r == Math.floor(r)) r.toLong().toString() else r.toString()
    }

    /** 5300 汇总 → 「标签 值」列表，平台没给的项一律不写 */
    private fun summaryFields(json: JSONObject?, devices: Int): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(8)
        val all = json?.optInt("allDeviceCount", devices) ?: devices
        out.add("室温表户数" to "$all 户")
        if (json == null) return out
        val temp = json.optString("temperature")
        if (temp.isNotBlank() && temp != "null") out.add("平均室温" to "$temp ℃")
        fun n(key: String, label: String) {
            if (!json.has(key) || json.isNull(key)) return
            out.add(label to "${json.optInt(key)} 户")
        }
        n("onlineDeviceCount", "在线")
        n("offlineDeviceCount", "离线")
        n("superDeviceCount", "偏高")
        n("lowerDeviceCount", "偏低")
        return out
    }

    // ───────────────────────── 换热系统配置（采暖类型 / 温度加权） ─────────────────────────

    /**
     * 每次刷新都把两项配置问一遍：一个系统一次 `querySystem`，[CFG_CONCURRENCY] 并发。
     *
     * 为什么不用批量 `systemAll`：它只回本账号所属运营部的 80 个系统，「安全局家属院」「奥林花园北区」
     * 这类权限外小区在批量口径下就是「没配置」；而单查的键是 tree 的 code（如 `国安全局`、`奥林北区`），
     * 不受权限限制，回来的 `heatType.heatingUser` 已是文字、`tempWeight` 是数值（实测 694 个系统全都有）。
     *
     * 694 个系统 6 并发约 20 秒，但这条线是和应用实时数据、泵频率复核**同时**跑的，不单独拖慢刷新。
     * 查到的照旧落一份缓存，只用于「没网 / 刷新失败」时读快照显示，不再当「过期就跳过」的依据。
     */
    private suspend fun fetchConfig(
        ctx: Context,
        session: Session,
        systems: List<System>,
        onCfg: (done: Int, total: Int) -> Unit,
    ): SystemConfigStore.Index? {
        val total = systems.size
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        withContext(Dispatchers.Main) { onCfg(0, total) }
        val rows = java.util.concurrent.ConcurrentHashMap<String, SystemConfigStore.Row>(total * 2)
        coroutineScope {
            systems.chunked(CFG_CONCURRENCY).forEach { chunk ->
                chunk.map { sys ->
                    async(Dispatchers.IO) {
                        querySystemCfg(session, sys.name)?.let { rows[sys.name] = it }
                        val d = done.incrementAndGet()
                        if (d == total || d % 8 == 0) withContext(Dispatchers.Main) { onCfg(d, total) }
                    }
                }.forEach { it.await() }
            }
        }
        if (rows.isEmpty()) return SystemConfigStore.load(ctx)
        // 字典兜底：某个系统只回了编号没回文字时，拿「二次网用户采暖类型」字典把名字补上
        val names = runCatching {
            session.call(
                "api/stationSystem/queryHeatType",
                "heatNet=" + URLEncoder.encode(NET, "UTF-8") + "&no=0",
                null
            ) { heatTypeNames(it) }
        }.getOrNull().orEmpty().toMap()
        val list = rows.values.toList()
        SystemConfigStore.save(ctx, list, names)
        return SystemConfigStore.Index.of(list, names)
    }

    /** `queryHeatType` 字典 → (编号, 采暖类型名)，例如 (2, 地板采暖二（地暖一+）) */
    private fun heatTypeNames(json: JSONObject): List<Pair<String, String>> {
        val arr = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Pair<String, String>>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val no = if (o.has("no") && !o.isNull("no")) o.optInt("no").toString() else continue
            val name = o.optString("heatingUser").trim()
            if (name.isEmpty()) continue
            out.add(no to name)
        }
        return out
    }

    /** 温度加权两位小数：3 → 3.00（平台界面就是这么显示的） */
    private fun fmt2(v: Double): String =
        if (v.isNaN() || v.isInfinite()) "" else String.format(Locale.US, "%.2f", v)

    /**
     * 单查一个系统的配置（`GET api/stationSystem/querySystem?sysName=&heatNet=&active=1`）。
     *
     * 坑：缺 `active` 平台直接 500；`data` 有时是对象、有时是**数组**，权限外是 null。
     * 返回 null 表示这次请求本身失败（不占位，下次再试），空 Row 表示平台确实没配。
     */
    private fun querySystemCfg(session: Session, sysName: String): SystemConfigStore.Row? =
        runCatching {
            session.call(
                "api/stationSystem/querySystem",
                "sysName=" + URLEncoder.encode(sysName, "UTF-8") +
                    "&heatNet=" + URLEncoder.encode(NET, "UTF-8") + "&active=1",
                null
            ) { listOf(it) }.firstOrNull()
        }.getOrNull()?.let { json ->
            // 平台明确拒绝 / 报错就当「这次没拿到」，下次刷新再问；只有 code=1000 才当作真实结论
            if (json.optInt("code", 0) != 1000) return@let null
            val d = when (val raw = json.opt("data")) {
                is JSONArray -> raw.optJSONObject(0)
                is JSONObject -> raw
                else -> null            // data:null → 平台确实没配
            }
            if (d == null) {
                SystemConfigStore.Row(sysName, "", "", "", "")
            } else {
                val ht = d.optJSONObject("heatType")
                val heatName = if (ht == null || ht.isNull("heatingUser")) "" else ht.optString("heatingUser").trim()
                val heatNo = run {
                    val byHeat = if (ht != null && !ht.isNull("no")) ht.optInt("no") else 0
                    when {
                        byHeat > 0 -> byHeat.toString()
                        d.has("n2heatingType") && !d.isNull("n2heatingType") -> d.optInt("n2heatingType").toString()
                        else -> ""
                    }
                }
                val w = if (d.has("tempWeight") && !d.isNull("tempWeight")) fmt2(d.optDouble("tempWeight")) else ""
                SystemConfigStore.Row(sysName, d.optString("statCode"), heatNo, heatName, w)
            }
        }

    // ───────────────────────── 解析 ─────────────────────────

    /** 一个换热系统（= 一张卡片）：name 是平台系统名（请求 realdatabysystem 用），display 是中文小区名 */
    private data class System(
        val name: String,
        val display: String,
        val station: String,
        val stationCode: String
    )

    /** 站点树 → 叶子上的换热系统 */
    private fun tree(json: JSONObject): List<System> {
        val root = json.optJSONArray("data")?.optJSONObject(0) ?: return emptyList()
        val stations = root.optJSONArray("children") ?: return emptyList()
        val out = ArrayList<System>(64)
        for (i in 0 until stations.length()) {
            val st = stations.optJSONObject(i) ?: continue
            val stationName = st.optString("name")
            val stationCode = st.optString("code")
            val children = st.optJSONArray("children")
            if (children == null || children.length() == 0) {
                // 没有子系统节点：站本身就是系统，用站名兜底
                if (stationName.isNotEmpty()) out.add(System(stationName, stationName, stationName, stationCode))
                continue
            }
            for (k in 0 until children.length()) {
                val c = children.optJSONObject(k) ?: continue
                val name = c.optString("code").ifBlank { c.optString("name") }
                val display = c.optString("name").ifBlank { name }
                if (name.isNotEmpty()) out.add(System(name, display, stationName, stationCode))
            }
        }
        return out
    }

    private fun items(json: JSONObject): List<JSONObject> {
        val arr = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { out.add(it) }
        return out
    }

    private fun card(sys: System, item: JSONObject): Card {
        val display = item.optString("displayName").ifBlank {
            item.optString("name").ifBlank { sys.name }
        }
        val (title, zone) = splitZone(display)
        // 只索引模板用到的 15 个 id，其余点位不建 Map；泵反馈这几路另外收一行
        val raw = item.optJSONArray("values")
        val values = HashMap<String, String>(FIELDS.size * 2)
        val pumps = ArrayList<String>(PUMP_QW.size)
        var sawPump = false
        var overHz = false
        if (raw != null) {
            for (i in 0 until raw.length()) {
                val v = raw.optJSONObject(i) ?: continue
                val id = v.optString("id")
                val field = FIELD_BY_ID[id]
                if (field != null) {
                    values[field.id] = format(v.optString("value"), v.optString("unit"), field.suffix, field.unit)
                    continue
                }
                val no = PUMP_NO_BY_ID[id] ?: continue
                sawPump = true
                val f = v.optString("value").trim().toDoubleOrNull() ?: continue
                if (f > 0.0) {
                    pumps.add("$no ${hz(f)}")
                    // 循环泵满频 50Hz：超过 50 的数不可能是真的，先照原样显示，同时标成可疑交给 5300 复核
                    if (f > PUMP_MAX_HZ) overHz = true
                }
            }
        }
        // 全 0 / 超过满频都按 5300 复核：全 0 显示「全停」，超频先把原值 + 提示显示出来
        val pump = when {
            pumps.isNotEmpty() && overHz -> pumps.joinToString("  ") + "  超满频"
            pumps.isNotEmpty() -> pumps.joinToString("  ")
            sawPump -> "全停"
            else -> ""
        }
        return Card(
            stationCode = item.optString("stationCode").ifBlank { sys.stationCode },
            title = title,
            zone = zone,
            dataTime = item.optString("dataTime"),
            values = values,
            pump = pump,
            pumpSrc = if (pump.isNotEmpty()) Card.SRC_QW else "",
            pumpSuspect = sawPump && (pumps.isEmpty() || overHz),
            sysName = sys.name,
        )
    }

    private val ZONE = Regex("^(.*?)((?:高|低|中|东|西|南|北|一|二|三|四)区)$")

    /** 「天润嘉园低区」→（天润嘉园，低区） */
    private fun splitZone(display: String): Pair<String, String> {
        val m = ZONE.find(display)
        return if (m != null) m.groupValues[1] to m.groupValues[2] else display to ""
    }

    /** 值 + 单位；"--" 表示平台没这个数。单位优先级：卡片指定 > 平台单位 > 后缀 */
    private fun format(value: String, unit: String, suffix: String, fixedUnit: String = ""): String {
        val v = value.trim()
        if (v.isEmpty() || v == "--") return "--"
        return when {
            fixedUnit.isNotBlank() -> "$v $fixedUnit"
            unit.isNotBlank() -> "$v $unit"
            suffix.isNotEmpty() -> v + suffix
            else -> v
        }
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    // ───────────────────────── 会话 ─────────────────────────

    /**
     * 一次刷新里的凭证生命周期：优先用缓存票，被别的设备顶掉（code=1005）才清缓存重登一次，
     * 重登也按平台的规矩只提交一次密码（平台错 3 次锁号）。
     */
    private class Session(
        private val ctx: Context,
        private val account: PlatformAccountStore.Account,
    ) {
        /** 多路并发（批量数据 / 6 路配置单查 / 泵频率复核）共用同一张票，必须可见性安全 */
        @Volatile private var token: String? = null

        fun current(): String =
            token ?: QuanwangClient.cachedToken(ctx, account.username) ?: relogin(null)

        /**
         * 重登：把「手上这张已经失效的票」交给平台层去做去重，
         * 同一轮里只会有一次真登录，其余并发路直接复用新票。
         */
        private fun relogin(stale: String?): String =
            QuanwangClient.login(ctx, account.username, account.password, force = true, staleToken = stale)
                .also { token = it }

        /** 带一次自动恢复的调用：凭证被顶 → 清缓存 → 重登一次 */
        fun <T> call(path: String, query: String, body: String?, parse: (JSONObject) -> List<T>): List<T> {
            // 每次调用各自持有一份票：并发下不会有一路把 token 清成 null、另一路拿着 null 去请求
            val used = current()
            return try {
                parse(QuanwangClient.api(used, path, query, body))
            } catch (e: QuanwangClient.SessionExpired) {
                QuanwangClient.invalidateTokenIfStale(ctx, account.username, used)
                token = null
                parse(QuanwangClient.api(relogin(used), path, query, body))
            }
        }
    }
}
