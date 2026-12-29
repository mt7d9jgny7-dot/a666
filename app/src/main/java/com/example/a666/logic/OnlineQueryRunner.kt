package com.example.a666.logic

import android.content.Context
import android.os.SystemClock
import com.example.a666.PrefsManager
import com.example.a666.data.AppDatabase
import com.example.a666.data.Sec
import com.example.a666.data.SeasonStack
import com.example.a666.data.entity.UserInfoEntity
import com.example.a666.data.entity.shortAddressOf
import com.example.a666.network.HeatingPayClient
import com.example.a666.network.PayQueryResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.withLock
import androidx.room.withTransaction
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * 在线查询的后台执行引擎。
 *
 * 它不依赖任何界面，跑在进程级作用域里：退出「在线查询」页面、去别的页面，查询都继续往下跑；
 * 再次进入页面时订阅同一份日志与统计，接着看到最新进度。
 */
object OnlineQueryRunner {

    @Volatile private var lastPrefs: PrefsManager? = null

    /** 并行数默认值（可在「设置 → 在线查询并行数」里改，范围见下面两个常量） */
    const val DEFAULT_CONCURRENCY = 32
    const val MIN_CONCURRENCY = 8
    const val MAX_CONCURRENCY = 256

    /** 单户即时重试次数（不含首次）；开发者模式可改 */
    private val MAX_RETRY: Int get() = com.example.a666.dev.DevCfg.i("oq.max_retry", 3).coerceIn(0, 10)

    /**
     * 单户整体超时（毫秒）：把「查缴费 + 查房间信息」两步一起框住。
     *
     * 原来只有 HttpURLConnection 自己的 connect/read 超时，两步叠起来最坏能等 35 秒以上，
     * 再乘 3 次重试就是一分多钟；88 路并发时只要有一批请求同时变慢，
     * 界面上的完成数就会长时间一动不动（用户反馈的“卡在一个进度很久”）。
     * 现在超过这个时间直接按一次失败收口，交给收尾的单线程补查。
     */
    private val QUERY_TIMEOUT_MS: Long
        get() = com.example.a666.dev.DevCfg.i("oq.timeout_ms", 15_000).toLong().coerceIn(3000L, 120_000L)

    /** 日志缓冲的最多行数，超了丢最早的，避免 3.7 万户时内存膨胀 */
    private val MAX_LOG_LINES: Int get() = com.example.a666.dev.DevCfg.i("oq.max_log", 3000).coerceIn(100, 20_000)

    /** 界面只渲染最近的这么多行（每次只复制这一段，避免大列表反复拷贝拖慢查询） */
    private val LOG_WINDOW: Int get() = com.example.a666.dev.DevCfg.i("oq.log_window", 200).coerceIn(20, 2000)

    /** 查询结果攒够这么多条再一次性写库，避免逐条写入拖慢整体速度 */
    private val DB_BATCH: Int get() = com.example.a666.dev.DevCfg.i("oq.db_batch", 300).coerceIn(50, 2000)

    /** 因 token 失效停下时进度卡上的阶段文字（界面按这个值改提示与配色） */
    const val PHASE_TOKEN_INVALID = "Token 已失效"

    private val scope = CoroutineScope(SupervisorJob() + FeatureDispatchers.query)
    private var job: Job? = null

    /**
     * 开批的互斥闸：`_running.value` 是 StateFlow，检查与置位之间不是原子的，
     * 手快点两下「查询」/「继续」有可能两批一起进 runBatch，同一个结果表被两路写。
     * 这里用一次 CAS 把窗口堵死，收尾时（runBatch 的 finally）再放闸。
     */
    private val startGate = java.util.concurrent.atomic.AtomicBoolean(false)

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** 已暂停（进度已落盘，点「继续」从暂停处接着查） */
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    /** 收到暂停指令后，各并发协程在取下一户之前退出 */
    @Volatile private var pauseRequested = false
    /** 主动「停止」标记：收尾时用它把阶段文字改成「已停止」，别停在「继续查询 / 查询中」 */
    @Volatile private var stopRequested = false

    /** 当前生效的并发数：查询跑着时改它，下一户立刻按新值派发（实时生效） */
    private val dynamicConcurrency = AtomicInteger(DEFAULT_CONCURRENCY)

    /**
     * 实时改并发：拖动「并发数」滑块时调用，正在跑的批次立即按新值限制在途请求数，
     * 不用等下一批。
     */
    fun setConcurrency(value: Int) {
        dynamicConcurrency.set(value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY))
    }

    /** 日志缓冲与节流发布统一走 LogBuffer（Token 库共用同一套实现）。
     *  有日志写入时顺便唤醒统计刷新：日志与统计同节拍更新，界面每秒只重组几次 */
    private val logBuf = LogBuffer(capacity = MAX_LOG_LINES, window = LOG_WINDOW, onActivity = { statsSignal.trySend(Unit) })
    val logs: StateFlow<List<LogLine>> = logBuf.lines

    private val _stats = MutableStateFlow(QueryStats())
    val stats: StateFlow<QueryStats> = _stats.asStateFlow()

    /** 统计刷新信号：合并多次写入，避免每户都新建 QueryStats、触发界面重组 */
    private val statsSignal = Channel<Unit>(Channel.CONFLATED)
    private var statsFlusher: Job? = null

    /** 本批查询的开始时刻（SystemClock.elapsedRealtime），用于算速度与预计剩余时间 */
    @Volatile private var batchStartMs = 0L

    /**
     * 正在查的这一户（只记最近开始的一户），界面底部「正在查询：某户」就显示它。
     *
     * 只写门牌和时刻、不带结果：并发状态下结果每秒变几十次，跟着结果一起刷会让那一行
     * 反复改字、改色，整张卡片跟着重排，实测会出现明显卡顿。
     * 用普通 volatile 字段而不是单独的 StateFlow：每秒几十次改值，单独发流会让界面高频重组。
     * 这里只记值，由 [publishStatsNow] 按 250ms 节拍顺手带进 QueryStats。
     */
    @Volatile private var currentPlace = ""
    @Volatile private var currentSinceMs = 0L

    /**
     * 本批是不是因为 token 失效停下的。
     * 接口只在某一户返回 errcode==2 时才暴露「token 没了」，这一批就不能再往下跑；
     * 界面进度卡、系统通知、关于页的「继续」入口都靠它给出明确提示，
     * 否则用户只会看到进度莫名停住（日志早已不在界面上显示）。
     */
    @Volatile private var tokenInvalid = false

    /** 标记某一户开始请求 */
    private fun markCurrent(place: String) {
        currentPlace = place
        currentSinceMs = SystemClock.elapsedRealtime()
    }

    private fun append(text: String, kind: LogKind = LogKind.NORMAL) = logBuf.append(text, kind)

    private fun publishLogs() = logBuf.publish()

    private fun clearLogs() = logBuf.clear()

    private fun startFlusher() = logBuf.startFlusher(scope)

    /** 开始一批全新查询；已在跑则忽略。[communities] 为空 = 查全部小区 */
    fun start(ctx: Context, prefs: PrefsManager, token: String, communities: Set<String> = emptySet()) =
        launch(ctx, prefs, token, communities, resume = false)

    /**
     * 继续查询：不清「查询结果」表，直接把表里已有的户当成已完成，
     * 从剩下没查的户接着跑。所以「暂停 → 换新 token → 继续」也是这条路。
     */
    fun resume(
        ctx: Context,
        prefs: PrefsManager,
        token: String,
        communities: Set<String> = emptySet(),
        buildings: Set<String> = emptySet()
    ) = launch(ctx, prefs, token, communities, resume = true, buildings = buildings)

    /**
     * 解析 `query_communities` 存档（[BatchScope.prefsValue] 写的格式）：
     * `C:小区` / `B:楼栋`，不带前缀的老格式按小区认。
     *
     * @return 小区集合 to 楼栋集合
     */
    fun decodeScope(raw: String): Pair<Set<String>, Set<String>> {
        val comms = HashSet<String>()
        val blds = HashSet<String>()
        raw.split('\n').forEach { line ->
            val s = line.trim()
            when {
                s.isEmpty() -> Unit
                s.startsWith("C:") -> comms.add(s.removePrefix("C:").trim())
                s.startsWith("B:") -> blds.add(s.removePrefix("B:").trim())
                else -> comms.add(s)
            }
        }
        return comms to blds
    }

    /**
     * 按范围「刷新」：只重查指定小区 / 指定大楼里的户，覆盖写查询结果，
     * 不清别的范围（大楼查看页右上角的更新按钮走这条）。
     * [communities] 为空 = 全部小区；[buildings] 为空 = 所选小区的整栋范围。
     */
    fun refreshScope(
        ctx: Context,
        prefs: PrefsManager,
        token: String,
        communities: Set<String>,
        buildings: Set<String> = emptySet()
    ) = launch(
        ctx, prefs, token, communities, resume = false,
        buildings = buildings, clearBefore = false
    )

    private fun launch(
        ctx: Context,
        prefs: PrefsManager,
        token: String,
        communities: Set<String>,
        resume: Boolean,
        buildings: Set<String> = emptySet(),
        clearBefore: Boolean = true
    ): Boolean {
        if (_running.value) return false
        val tk = token.trim()
        if (tk.isBlank()) return false
        // 原子占闸：两路同时点进来只有一路能继续（见 startGate 上的说明）
        if (!startGate.compareAndSet(false, true)) return false

        lastPrefs = prefs
        try {
            prefs.token = tk
            prefs.updateString("token", tk)
            // 记住查询范围（小区 + 楼栋），重启 App / 回来接着查时保持一致
            prefs.updateQueryCommunities(BatchScope(communities, buildings).prefsValue())

            // 并发数先取设置里的值；跑起来之后还能随时改（见 setConcurrency）
            val concurrency = prefs.concurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
            dynamicConcurrency.set(concurrency)

            _running.value = true
            _paused.value = false
            pauseRequested = false
            stopRequested = false
            tokenInvalid = false
            // 查询期间暂停 token 使用次数落库：每秒上百请求的计数写库会和 OA 保存、
            // 首页热源读账号抢 Violation 库，造成它们长时间排队
            prefs.updateQueryTokenInvalid(false)
            if (!resume) {
                clearLogs()
                _stats.value = QueryStats()
            }
            // 标记“有一批查询没收尾”：App 被杀掉后重进页面，能凭这个 + 查询结果表接着查
            prefs.updateQueryBatchOpen(true)
            batchStartMs = SystemClock.elapsedRealtime()
            startFlusher()

            val db = AppDatabase.get(ctx)
            job = scope.launch {
                runBatch(
                    ctx.applicationContext, db, tk, resume,
                    BatchScope(communities, buildings), clearBefore, prefs
                )
            }
            return true
        } catch (e: Exception) {
            // 起批失败（配置写盘 / 库打不开）：把闸放开，别让后面再也点不动「查询」
            startGate.set(false)
            _running.value = false
            append("启动查询失败：${e.message}", LogKind.ERROR)
            return false
        }
    }

    /**
     * 暂停：不再派发新户，等已经发出去的请求回来、结果落库后停下，
     * 进度写进 SharedPreferences，退出页面 / 重启 App 都能接着查。
     */
    fun pause() {
        if (!_running.value || pauseRequested) return
        pauseRequested = true
        append("收到暂停指令，等已发出的请求收尾后停下…", LogKind.HINT)
        runCatching { publishLogs() }
    }

    /** 主动停止（不是暂停）：结束本批，已查到的结果保留，不再保留“继续”入口 */
    fun stop(prefs: PrefsManager? = null) {
        pauseRequested = false
        stopRequested = true
        tokenInvalid = false
        job?.cancel()
        // 不在这里提前把 _running / job 清掉：取消是异步的，runBatch 的 finally 还要做
        // NonCancellable 的收尾落库（flush）、放开 startGate、写阶段文案。
        // 提前把 _running 置 false 会让界面以为已经空闲，此时再点「查询」会被还握在手里的
        // startGate 静默拒掉（点了没反应）。统一让 finally 收尾，_running=false 时闸一定已放开。
        _paused.value = false
        (prefs ?: lastPrefs)?.updateQueryBatchOpen(false)
        (prefs ?: lastPrefs)?.updateQueryTokenInvalid(false)
        append("已手动停止", LogKind.ERROR)
        runCatching { publishLogs() }
    }

    /** 放弃暂停的那一批（已查到的结果照样保留，只是不再提供「继续」） */
    fun discardPaused(prefs: PrefsManager) {
        if (_running.value) return
        _paused.value = false
        tokenInvalid = false
        prefs.updateQueryBatchOpen(false)
        prefs.updateQueryTokenInvalid(false)
        // 放弃的是「token 失效 / 已中止」的那一批：统计区一起清空，
        // 否则红色失效提示会一直留在页面上，看着像还没处理完
        if (_stats.value.tokenInvalid) _stats.value = QueryStats()
    }

    /** 进页面时调一次：把上次暂停 / 被系统杀掉的进度恢复到界面 */
    fun restoreState(prefs: PrefsManager) {
        if (_running.value) return
        if (prefs.queryBatchOpen) {
            _paused.value = true
            // 上次是因为 token 失效停下的：恢复出来的阶段文字也要说清楚，别只显示「已暂停」
            tokenInvalid = prefs.queryTokenInvalid
            val s = prefs.querySnapshot
            if (s.isNotBlank()) {
                val p = s.split(",")
                if (p.size >= 6) {
                    val total = p[0].toIntOrNull() ?: 0
                    val done = p[1].toIntOrNull() ?: 0
                    if (total > 0) {
                        _stats.value = QueryStats(
                            total = total, done = done,
                            owed = p[2].toIntOrNull() ?: 0,
                            paid = p[3].toIntOrNull() ?: 0,
                            blocked = p[4].toIntOrNull() ?: 0,
                            failed = p[5].toIntOrNull() ?: 0,
                            phase = if (tokenInvalid) PHASE_TOKEN_INVALID else "已暂停",
                            elapsedMs = 0L,
                            tokenInvalid = tokenInvalid
                        )
                    }
                }
            }
        } else {
            _paused.value = false
            tokenInvalid = false
            // 没有未完成的批次，却还挂着上次「token 失效」的红色提示：一并清掉
            if (_stats.value.tokenInvalid) _stats.value = QueryStats()
        }
    }

    /** 进度快照：done,total,owed,paid,blocked,failed —— 只给界面恢复用 */
    private fun saveSnapshot(prefs: PrefsManager) {
        val s = _stats.value
        prefs.updateQuerySnapshot("${s.total},${s.done},${s.owed},${s.paid},${s.blocked},${s.failed}")
    }

    private suspend fun runBatch(
        app: Context,
        db: AppDatabase,
        token: String,
        resume: Boolean,
        range: BatchScope,
        clearBefore: Boolean = true,
        prefs: PrefsManager
    ) {
        val owed = AtomicInteger(0)
        val paid = AtomicInteger(0)
        val blockedCount = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val done = AtomicInteger(0)
        val total = AtomicInteger(0)
        var stopped = false
        // 卡顿看门狗协程（批结束时取消）
        var watchJob: Job? = null
        var dbWriterJob: Job? = null
        /** 本批开始前已完成户数（继续查询的基数），算速度时要扣掉 */
        var baseDone = 0

        val scopeText = range.text

        /**
         * 统计发布：默认只记脏标记，由 [statsFlusher] 按固定节拍合并成一次 StateFlow 更新；
         * 带 phase 时（开始 / 补查 / 暂停 / 结束）立即发布，保证阶段文字不滞后。
         *
         * 原来每户成功、失败、禁缴都各调一次 refresh()：37k 户全量要新建 7 万多个 QueryStats，
         * 每秒上千次重组跟日志刷新抢锁，查询越忙界面越卡。
         */
        var statsPhaseCache = ""

        /** 立即把当前计数推给界面（阶段切换 / 节拍刷新共用） */
        fun publishStatsNow() {
            val elapsed = if (batchStartMs > 0L)
                (SystemClock.elapsedRealtime() - batchStartMs).coerceAtLeast(0L) else 0L
            _stats.value = QueryStats(
                total = total.get(),
                done = done.get(),
                owed = owed.get(),
                paid = paid.get(),
                blocked = blockedCount.get(),
                failed = failed.get(),
                phase = statsPhaseCache,
                elapsedMs = elapsed,
                baseDone = baseDone,
                currentPlace = currentPlace,
                currentSinceMs = currentSinceMs,
                tokenInvalid = tokenInvalid
            )
        }

        fun refresh(phase: String = "") {
            if (phase.isNotEmpty()) statsPhaseCache = phase
            if (phase.isEmpty()) statsSignal.trySend(Unit) else publishStatsNow()
        }

        // 统计刷新协程：跟日志一样事件驱动，没有新进度时完全挂起
        statsFlusher = scope.launch(Dispatchers.Default) {
            while (isActive) {
                statsSignal.receive()
                delay(250)
                runCatching { publishStatsNow() }
            }
        }

        // 使用次数不在这里记：口径改成「每发一次接口请求 +1」，

        // 结果写库缓冲（放在 try 外面：finally 里要能把剩下的那一批落库，
        // 否则点「停止」时正在缓冲区里、还没到 300 条的那些结果会整批丢掉）
        val rowBuf = ArrayList<PendingResult>(DB_BATCH)
        val rowLock = Any()
        val flushMutex = kotlinx.coroutines.sync.Mutex()
        var lastFlushAt = SystemClock.elapsedRealtime()

        suspend fun flush(force: Boolean = false) {
            flushMutex.withLock {
                val batch = synchronized(rowLock) {
                    if (rowBuf.isEmpty() || (!force && rowBuf.size < DB_BATCH)) null
                    else ArrayList(rowBuf).also { rowBuf.clear() }
                } ?: return@withLock
                // 哈希定位与字段加密放在数据库事务外，缩短事务持锁时间；写失败时整批放回缓冲区头部防丢
                val prepared = batch.map {
                    RawResultWrite(
                        hCard = Sec.loc(it.cardNo),
                        code = it.code,
                        bit = SeasonStack.bitOfCode(it.code).toString(),
                        cNote = Sec.enc(it.note),
                        buildArea = it.buildArea,
                        heatArea = it.heatArea,
                        receivable = it.receivable,
                        at = it.at
                    )
                }
                try {
                    db.withTransaction {
                        val dao = db.userInfoDao()
                        for (r in prepared) {
                            dao.writeResultRaw(
                                r.hCard, r.code, r.bit, r.cNote,
                                r.buildArea, r.heatArea, r.receivable, r.at
                            )
                        }
                    }
                    synchronized(rowLock) { lastFlushAt = SystemClock.elapsedRealtime() }
                } catch (t: Throwable) {
                    synchronized(rowLock) { rowBuf.addAll(0, batch) }
                    throw t
                }
            }
        }

        try {
            // 全新一批：先把本次范围内的本季结果清成「未查询」（勾了小区就只清这些小区）。
            // 必须清在读数之前——读完再看 season 才能拿到真实状态。
            // 继续查询 / 范围刷新（大楼查看页的更新按钮）：不清，已有结论直接算“已完成”。
            if (!resume && clearBefore) range.clearResults(db)

            // 范围内全部户直接在 SQL 层按范围取，不把整张用户表读进内存
            val users = range.loadUsers(db)

            if (users.isEmpty()) {
                append(
                    "数据库里没有符合条件的用户信息，请先到「数据导入 → 导入采暖用户信息表」导入，或换一个查询范围",
                    LogKind.ERROR
                )
                prefs.updateQueryBatchOpen(false)
                refresh("已结束")
                return
            }

            // 同卡号只留一行（库里可能有重复行）：uniq 是本批的户清单，seen 同时充当卡号集合。
            // 继续查询时顺便把「本季已有结论」的户数按状态码分类统计出来（代替原来重读结果表）。
            val uniq = ArrayList<UserInfoEntity>(users.size)
            val seen = HashSet<String>(users.size * 2)
            var alreadyDone = 0
            for (u in users) {
                val k = CardText.cleanCardNo(u.cardNo)
                if (k.isEmpty() || !seen.add(k)) continue
                uniq.add(u)
                if (resume) {
                    when (u.stateCode) {
                        SeasonStack.CODE_PAID -> { paid.incrementAndGet(); alreadyDone++ }
                        SeasonStack.CODE_UNPAID -> { owed.incrementAndGet(); alreadyDone++ }
                        SeasonStack.CODE_BLOCKED -> { blockedCount.incrementAndGet(); alreadyDone++ }
                    }
                }
            }

            // 待查队列：本季尚未查询（状态码 11）的户；全新一批时范围内全部都要查。
            val queueRows = if (resume) uniq.filter { it.stateCode == SeasonStack.CODE_UNCHECKED } else uniq
            val queueCards = ArrayList<String>(queueRows.size)
            val queuePlaces = ArrayList<String>(queueRows.size)
            for (u in queueRows) {
                queueCards.add(CardText.cleanCardNo(u.cardNo))
                queuePlaces.add(u.placeText())
            }

            total.set(uniq.size)
            done.set(alreadyDone)
            baseDone = alreadyDone

            refresh(if (resume) "继续查询" else "查询中")
            if (queueCards.isEmpty()) {
                append("$scopeText 共 ${total.get()} 户，都已有查询结果，无需再查", LogKind.HINT)
            } else {
                if (resume) {
                    append("继续查询：$scopeText 共 ${total.get()} 户，已完成 $baseDone 户，剩 ${queueCards.size} 户", LogKind.HINT)
                } else {
                    append("$scopeText 待查询 ${queueCards.size} 户，${minOf(dynamicConcurrency.get(), queueCards.size)} 路并发开始查询…（查询过程中可随时调整）", LogKind.HINT)
                }
                append("本页可以随时退出，查询在后台继续；点「暂停」会保存进度，之后从这里接着查", LogKind.HINT)
            }

            /** 暂停 / 中止的公共收尾：落库 → 存快照 → 留「继续」入口（原来两处各写了一遍） */
            suspend fun haltPaused(remaining: Boolean) {
                flush(force = true)
                _paused.value = true
                prefs.updateQueryBatchOpen(true)
                saveSnapshot(prefs)
                if (remaining) {
                    append("已暂停：$scopeText 已完成 ${done.get()} / ${total.get()} 户，剩 ${total.get() - done.get()} 户未查", LogKind.HINT)
                    append("进度已保存，点「继续」从这里接着查（退出页面、重启 App 都不丢）", LogKind.HINT)
                } else {
                    append("已暂停：$scopeText 已完成 ${done.get()} / ${total.get()} 户", LogKind.HINT)
                    append("进度已保存，点「继续」接着查", LogKind.HINT)
                }
                refresh("已暂停")
            }

            val nextIndex = AtomicInteger(0)
            val failedItems = Collections.synchronizedList(mutableListOf<FailedItem>())

            /** 记一条成功结果：写库 + 计数。[cardNo] 已规范化，直接入库。
             *  [countDone]=false 用于「补查」：这一户在失败时已经算过一次「已完成」，
             *  补查成功再 +1 会让 done 超过 total（进度条冲到 100% 之后还在涨、剩余户数变负数）。 */
            suspend fun record(cardNo: String, r: PayQueryResult.Success, countDone: Boolean = true) {
                synchronized(rowLock) {
                    rowBuf.add(
                        PendingResult(
                            cardNo = cardNo,
                            code = if (r.isOwed) SeasonStack.CODE_UNPAID else SeasonStack.CODE_PAID,
                            note = if (r.zeroMeter) "本季无账单（停供/未出账），按欠费计" else "",
                            buildArea = r.buildArea,
                            heatArea = r.heatArea,
                            receivable = r.receivable,
                            at = System.currentTimeMillis()
                        )
                    )
                }
                if (r.isOwed) owed.incrementAndGet() else paid.incrementAndGet()
                if (countDone) done.incrementAndGet()
                refresh()
            }

            /** 记一条「禁止缴费」：查不出欠缴状态，但同样入表，备注里写明原因 */
            suspend fun recordBlocked(cardNo: String, reason: String, countDone: Boolean = true) {
                val note = "禁止缴费：$reason"
                synchronized(rowLock) {
                    rowBuf.add(
                        PendingResult(
                            cardNo = cardNo,
                            code = SeasonStack.CODE_BLOCKED,
                            note = note,
                            at = System.currentTimeMillis()
                        )
                    )
                }
                blockedCount.incrementAndGet()
                if (countDone) done.incrementAndGet()
                refresh()
            }

            // 写库与网络并发解耦：worker 只往缓冲入队，独立写库协程攒批或最多 1.5 秒落库一次
            dbWriterJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(150)
                    val nowMs = SystemClock.elapsedRealtime()
                    val should = synchronized(rowLock) {
                        rowBuf.isNotEmpty() && (rowBuf.size >= DB_BATCH || nowMs - lastFlushAt >= 1500L)
                    }
                    if (should) {
                        try {
                            flush(force = false)
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            append("结果落库暂时受阻，稍后自动重试：${t.message ?: t.javaClass.simpleName}", LogKind.HINT)
                            delay(800)
                        }
                    }
                }
            }

            /**
             * 动态并发：worker 常驻，名额由 [permits] 这个「可动态调整配额的信号量」控制。
             * 原来 256 个 worker 每 30ms 轮询一次 inFlight 抢名额，每秒约 8500 次空唤醒 + 原子读；
             * 现在拿不到名额就直接挂起，零轮询。调低并发时多出来的请求跑完不再放名额，
             * 调高时立即补放差额，滑动「并发数」依旧实时生效。
             */
            val permits = DynamicPermits(dynamicConcurrency.get())
            val workerCount = minOf(queueCards.size, MAX_CONCURRENCY).coerceAtLeast(1)
            // 用于在日志里提示「并发已调整」，只提示一次
            val announced = AtomicInteger(dynamicConcurrency.get())

            // ── 卡顿看门狗 ──────────────────────────────────────────────
            // 用户反馈过“卡在一个进度很久”。绝大多数情况不是线程挂死，而是某一批请求
            // 全在等服务端/网络（单户最长要等 connect+read 两次超时）。这里每 10 秒看一次
            // 完成数有没有涨，连续 30 秒没涨就把「在途几路、已等多久」写进日志，
            // 既能让界面上的提示有据可依，事后也能直接从日志看出来是在等网络还是真卡死。
            watchJob = scope.launch(Dispatchers.Default) {
                var lastDone = done.get()
                var lastAt = SystemClock.elapsedRealtime()
                while (isActive) {
                    delay(10_000)
                    val d = done.get()
                    val now = SystemClock.elapsedRealtime()
                    if (d != lastDone) {
                        lastDone = d
                        lastAt = now
                        continue
                    }
                    if (d >= total.get()) break
                    val idleSec = (now - lastAt) / 1000
                    if (idleSec >= 30) {
                        append(
                            "已 ${idleSec} 秒没有新结果：${permits.inFlight} 路请求在途，正在等待服务器响应" +
                                "（网络慢或服务端延时，单户最多等 ${QUERY_TIMEOUT_MS / 1000} 秒会转失败）",
                            LogKind.HINT
                        )
                        lastAt = now
                    }
                }
            }

            coroutineScope {
                repeat(workerCount) {
                    launch {
                        while (!stopped && !pauseRequested) {
                            // 每户只做一次 volatile 读；值真变了才写回去并调名额、打日志。
                            // 原来是无条件 getAndSet（原子读改写），88 户/秒时每秒近百次没必要的写屏障。
                            val t = dynamicConcurrency.get()
                            if (announced.getAndSet(t) != t) {
                                permits.resize(t)
                                append("并发数已调整为 $t 路，正在按新并发继续", LogKind.HINT)
                            }
                            // 先拿并发名额再取任务号：暂停/停止未拿到名额直接退出，不吞掉户号造成漏查
                            if (!permits.acquire { stopped || pauseRequested }) break
                            val i = nextIndex.getAndIncrement()
                            if (i >= queueCards.size) {
                                permits.release()
                                break
                            }
                            try {
                                // 真要发请求了：记下正在查哪一户（不带结果）
                                val cardNo = queueCards[i]
                                val place = queuePlaces[i]
                                markCurrent(place)

                                when (val result = queryWithRetry(token, cardNo)) {
                                    is PayQueryResult.Success -> record(cardNo, result)

                                    is PayQueryResult.Blocked -> recordBlocked(cardNo, result.reason)

                                    PayQueryResult.TokenInvalid -> {
                                        stopped = true
                                        // 只有第一个撞上失效的协程负责提示，别让 88 路一起弹通知
                                        if (!tokenInvalid) {
                                            tokenInvalid = true
                                            prefs.updateQueryTokenInvalid(true)
                                            append("token 已失效，请在微信里重新获取 token 后点「继续」（已停止）", LogKind.ERROR)
                                            runCatching {
                                                QueryForegroundService.notifyTokenInvalid(
                                                    app, done.get(), total.get()
                                                )
                                            }
                                        }
                                    }

                                    is PayQueryResult.Failed -> {
                                        failed.incrementAndGet(); done.incrementAndGet()
                                        failedItems.add(FailedItem(cardNo, place, result.message))
                                        refresh()
                                    }
                                }
                            } finally {
                                permits.release()
                            }
                        }
                    }
                }
            }

            // 暂停：把已收到的结果落库、记下进度，直接收工（补查和重建欠费表等「继续」跑完再做）
            if (pauseRequested) {
                haltPaused(remaining = true)
                return
            }

            // ── 收尾：把失败卡号收集起来，用单线程补查一轮 ──────────────
            val stillFailed = mutableListOf<FailedItem>()
            val retryList = synchronized(failedItems) { failedItems.toList() }
            if (retryList.isNotEmpty() && !stopped) {
                append("本批有 ${retryList.size} 户失败，开始单线程补查…", LogKind.HINT)
                refresh("补查中")
                for ((idx, item) in retryList.withIndex()) {
                    if (pauseRequested) break
                    markCurrent(item.place)
                    when (val r = queryWithRetry(token, item.cardNo)) {
                        is PayQueryResult.Success -> {
                            record(item.cardNo, r, countDone = false)
                            failed.decrementAndGet()
                            append("补查 (${idx + 1}/${retryList.size}) ${item.place} → ${if (r.isOwed) "欠费" else "已缴"}",
                                if (r.isOwed) LogKind.OWED else LogKind.PAID)
                        }

                        is PayQueryResult.Blocked -> {
                            recordBlocked(item.cardNo, r.reason, countDone = false)
                            failed.decrementAndGet()
                            append("补查 (${idx + 1}/${retryList.size}) ${item.place} → 禁止缴费", LogKind.ERROR)
                        }

                        PayQueryResult.TokenInvalid -> {
                            append("补查过程中 token 失效，补查中止（剩余 ${retryList.size - idx} 户未补）", LogKind.ERROR)
                            if (!tokenInvalid) {
                                tokenInvalid = true
                                prefs.updateQueryTokenInvalid(true)
                                runCatching {
                                    QueryForegroundService.notifyTokenInvalid(
                                        app, done.get(), total.get()
                                    )
                                }
                            }
                            stillFailed.addAll(retryList.drop(idx))
                            stopped = true
                            break
                        }

                        is PayQueryResult.Failed -> {
                            stillFailed.add(item.copy(message = r.message))
                        }
                    }
                }
                refresh()
            }

            // 补查阶段被暂停
            if (pauseRequested) {
                haltPaused(remaining = false)
                return
            }

            flush(force = true)

            if (stillFailed.isNotEmpty()) {
                append("以下 ${stillFailed.size} 户补查后仍未成功，请人工核对：", LogKind.ERROR)
                for (item in stillFailed) {
                    append("    卡号 ${item.cardNo} ｜ ${item.place} ｜ ${item.message}", LogKind.ERROR)
                }
            }
            failed.set(stillFailed.size)

            // token 失效导致中止：保留「继续」入口，换新 token 接着查，不用从头再来
            if (stopped) {
                prefs.updateQueryBatchOpen(true)
                saveSnapshot(prefs)
                _paused.value = true
                refresh(if (tokenInvalid) PHASE_TOKEN_INVALID else "已中止")
                return
            }

            // ── 本季结论在 record / recordBlocked 里已逐户写进 user_info.season，这里只做汇总 ──
            val oweCount = db.userInfoDao().countUnpaid()
            // 禁止缴费的户不能缴费，实质也是欠费，日志里把两类拆开显示
            val blockedPart = if (blockedCount.get() > 0) " + 禁止缴费 ${blockedCount.get()} 户" else ""
            append("【本季欠费】已更新：全表 $oweCount 户（本次 $scopeText：欠费 ${owed.get()} 户$blockedPart）", LogKind.HINT)

            // ── 更新「用暖率」汇总表 warm_stat：弹窗以后直接读表，不再实时聚合 ──
            append("正在更新【用暖率】汇总表…", LogKind.HINT)
            refresh("写入用暖率")
            try {
                range.rebuildWarmStat(db)
                append("【用暖率】汇总表更新完成", LogKind.HINT)
            } catch (e: Exception) {
                append("【用暖率】汇总表更新失败：${e.message}", LogKind.ERROR)
            }

            // ── 物化库（wh_heating.db）──
            // 1) 版本号 +1：所有已落库的矩阵行瞬间过期，下次打开某栋楼就地重算（这里不批量重算，
            //    3 万户查询刚结束就重算几百栋楼会把收尾拖成几分钟）；
            // 2) 本次范围内的小区用暖率汇总重写一遍（只有几十行，很快）。
            append("正在更新【物化矩阵】…", LogKind.HINT)
            try {
                val whCount = range.rebuildWh(app, db, users)
                append("【物化矩阵】版本 +1，$whCount 个小区的用暖率汇总已重写（矩阵按楼按需重算）", LogKind.HINT)
            } catch (e: Exception) {
                append("【物化矩阵】更新失败：${e.message}", LogKind.ERROR)
            }

            val tail = buildString {
                if (failed.get() > 0) append("，失败 ${failed.get()} 户")
                val skipped = total.get() - done.get()
                if (skipped > 0) append("，未查询 $skipped 户")
            }
            val blockedTail = if (blockedCount.get() > 0) "，禁止缴费 ${blockedCount.get()} 户" else ""
            append(
                "查询结束（$scopeText）：欠费 ${owed.get()} 户，已缴 ${paid.get()} 户$blockedTail$tail",
                LogKind.HINT
            )
            _paused.value = false
            prefs.updateQueryBatchOpen(false)
            tokenInvalid = false
            prefs.updateQueryTokenInvalid(false)
            saveSnapshot(prefs)
            refresh("已结束")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 手动「停止」/ 系统取消协程：不是故障，别在日志里写一条「批量查询中断：Job was cancelled」
            throw e
        } catch (e: Exception) {
            append("批量查询中断：${e.message}", LogKind.ERROR)
        } finally {
            watchJob?.cancel()
            if (stopRequested) {
                runCatching { prefs.updateQueryBatchOpen(false); prefs.updateQueryTokenInvalid(false) }
            }
            // 停止 / 出错 / 协程被取消时，缓冲区里可能还有不到 300 条结果没落库：
            // 取消态下 Room 的挂起调用会立刻抛 CancellationException，所以挪到 NonCancellable 里写
            runCatching {
                withContext(NonCancellable) {
                    runCatching { dbWriterJob?.cancelAndJoin() }
                    flush(force = true)
                }
            }
            statsFlusher?.cancel()
            statsFlusher = null
            // 手动停止：阶段文字改成「已停止」，并清掉最后那一户
            if (stopRequested) statsPhaseCache = "已停止"
            // 收工后不再显示“正在查询某户”，并把这一版统计推给界面（否则会停在最后一户）
            currentPlace = ""
            currentSinceMs = 0L
            runCatching { publishStatsNow() }
            _running.value = false
            // 查询收工，放开 token 计数落库（攒的内存计数由 flusher 一秒内写回）
            startGate.set(false)
            runCatching { publishLogs() }
            job = null
        }
    }

    /** 单户查询：网络类失败即时重试 MAX_RETRY 次；业务类失败（卡号查无此人）不重试 */
    private suspend fun queryWithRetry(token: String, cardNo: String): PayQueryResult {
        var attempt = 0
        while (true) {
            // 单户整体封顶：连接 + 读 + 房间信息都算在这一次里，超时按不可重试的失败收口
            val r = withTimeoutOrNull(QUERY_TIMEOUT_MS) {
                HeatingPayClient.query(token, cardNo)
            } ?: PayQueryResult.Failed("请求超时（${QUERY_TIMEOUT_MS / 1000} 秒未返回）", retryable = false)
            if (r !is PayQueryResult.Failed || !r.retryable || attempt >= MAX_RETRY) return r
            attempt++
            delay(300L * attempt)
        }
    }

    private data class FailedItem(val cardNo: String, val place: String, val message: String)

    /**
     * 待落库的一户查询结果。
     * v23 起不再有 `query_result` 表：状态码 / 备注 / 面积直接写进 `user_info`（season + q_*）。
     */
    private data class RawResultWrite(
        val hCard: String,
        val code: String,
        val bit: String,
        val cNote: String,
        val buildArea: Double,
        val heatArea: Double,
        val receivable: Double,
        val at: Long
    )

    private data class PendingResult(
        val cardNo: String,
        val code: String,
        val note: String,
        val buildArea: Double = 0.0,
        val heatArea: Double = 0.0,
        val receivable: Double = 0.0,
        val at: Long = 0L
    )

    /**
     * 本批的查询范围：三种形态互斥——整库 / 若干小区 / 某个小区里的若干楼栋。
     *
     * 原来「范围文字」「按范围取待查户」「按范围清旧结果」「按范围重建今年欠费」「按范围重建用暖率」
     * 五处各写了一遍同样的 when 分支，加一种范围要改五处、漏一处就出现统计和表对不上。
     * 现在范围只在这里判一次，跑批只认这一个对象。
     */
    private class BatchScope(
        private val communities: Set<String>,
        private val buildings: Set<String>
    ) {
        /** 一个小区都不勾 = 整库 */
        private val wholeDb = communities.isEmpty()
        private val buildingScoped = buildings.isNotEmpty()

        /** 日志与通知里的范围描述 */
        val text: String = when {
            buildingScoped && communities.size == 1 -> "${communities.first()} ${buildings.joinToString("、")}"
            buildingScoped -> "已勾选的 ${communities.size} 个小区里的 ${buildings.size} 栋楼"
            wholeDb -> "全部小区"
            else -> "已勾选的 ${communities.size} 个小区"
        }

        /** 待查户：直接按范围在 SQL 层取，不把整张用户表读进内存 */
        suspend fun loadUsers(db: AppDatabase): List<UserInfoEntity> = when {
            wholeDb -> db.userInfoDao().getAll()
            buildingScoped && communities.isNotEmpty() ->
                db.userInfoDao().getByCommunitiesAndBuildings(communities.toList(), buildings.toList())
            buildingScoped -> db.userInfoDao().getByBuildingsOnly(buildings.toList())
            else -> db.userInfoDao().getByCommunities(communities.toList())
        }

        /** 全新一批：只清本次范围内的本季结果（状态码回「未查询」+ 清掉 q_*），范围口径与 loadUsers 严格一致 */
        suspend fun clearResults(db: AppDatabase) {
            val d = db.userInfoDao()
            when {
                wholeDb -> d.clearResultsAllRaw()
                buildingScoped && communities.isNotEmpty() ->
                    d.clearResultsInCommBldPairs(communities.toList(), buildings.toList())
                buildingScoped -> d.clearResultsInBldsOnly(buildings.toList())
                else -> d.clearResultsInCommsFiltered(communities.toList())
            }
        }

        /** 【用暖率】汇总表同样按范围重建 */
        suspend fun rebuildWarmStat(db: AppDatabase) {
            if (wholeDb) WarmStatBuilder.rebuildAll(db)
            else WarmStatBuilder.rebuildCommunities(db, communities.toList())
        }

        /** 本次范围涉及的小区：整库范围时直接用本批已经读进来的用户数据，不再把全表读第二遍 */
        private fun communitiesOf(users: List<UserInfoEntity>): List<String> =
            if (wholeDb) {
                val out = LinkedHashSet<String>()
                for (u in users) {
                    val c = u.community.trim()
                    if (c.isNotEmpty()) out.add(c)
                }
                out.toList()
            } else {
                communities.toList()
            }

        /**
         * 物化库（wh_heating.db）收尾：按本次范围重写小区用暖率汇总，再整体 +1 版本号。
         * 矩阵行不在这里批量重算——几万行查询刚跑完就重算几百栋楼，收尾会拖成几分钟，
         * 交给下次打开某栋楼时按需重算（WhMaterializer.loadMatrix 里做）。
         *
         * @return 本次重写汇总的小区数
         */
        suspend fun rebuildWh(app: Context, db: AppDatabase, users: List<UserInfoEntity>): Int {
            val list = communitiesOf(users)
            WhMaterializer.rebuildSummaries(app, db, list)
            WhMaterializer.invalidate(app)
            return list.size
        }

        /**
         * 存进设置项（换行分隔），重启 App / 回来接着查时范围保持一致。
         *
         * 楼栋也必须存：原来只 join 了 communities，大楼查看页「更新室温 / 更新查询」按某栋楼
         * 跑了一轮之后进程被杀，重进页面恢复成整个小区，一按「继续」就把整小区重查一遍。
         * 编码：`C:小区`、`B:楼栋`；不带前缀的老格式（1.3.39 之前写的）按小区认。
         */
        fun prefsValue(): String = buildList {
            communities.filter { it.isNotBlank() }.forEach { add("C:$it") }
            buildings.filter { it.isNotBlank() }.forEach { add("B:$it") }
        }.joinToString("\n")
    }

    /** 拼出「大楼-单元-房间」，例：`东泰小区#2-1单元-1-101室` */
    private fun UserInfoEntity.placeText(): String = shortAddressOf(building, unit, room, roomNo)
}