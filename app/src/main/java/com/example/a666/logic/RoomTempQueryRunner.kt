package com.example.a666.logic

import android.content.Context
import com.example.a666.data.AppDatabase
import com.example.a666.data.RtisDatabase
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseStore
import com.example.a666.network.OpengisClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 室温查询的后台执行引擎（与 [OnlineQueryRunner] 同一套路子）。
 *
 * 勾选范围按级别分两种：
 *  - 标准：5300 当前室温账号可见、且有室温设备的小区（`getStationTree`）；
 *  - 专业及以上：8543 all 版全网名单 + 5300 小区树合并。5300 没登记 / 没有设备的
 *    小区仍然列出来、标「无数据」，查询时跳过，不会因为一项没数据就整轮失败。
 *
 * 任务跑在进程级作用域：退出页面、切别的页面、息屏、回桌面都继续跑；
 * 回到「室温查询」页时订阅同一份 [state]，接着看到最新进度与结果。
 */
object RoomTempQueryRunner {

    /** 全网可见名单的缓存有效期：超过 7 天在下次室温查询时刷新一次 */
    private const val SCOPE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    /** 一个可勾选的小区：可能可查询，也可能只是「名单里有、平台没数据」 */
    data class PickerItem(
        /** 稳定 key：5300 命中用 st:<id>，只有名字用 all:<name> */
        val key: String,
        val name: String,
        val station: OpengisClient.Station?,
        val devices: Int,
        val queryable: Boolean,
        val note: String,
    )

    /** 一次会话的完整界面状态：进度、勾选列表、查询结果都存在这里，页面只是它的视图 */
    data class State(
        /** 任务进行中（登录或取数），界面据此禁用按钮、显示转圈 */
        val running: Boolean = false,
        /** 状态行文字（登录 / 第几个小区 / 入库 / 完成） */
        val phase: String = "",
        /** 状态行是否为错误（红字 + 说明条） */
        val error: Boolean = false,
        /** 当前级别允许勾选的小区；无数据项也在列表里，只标 [PickerItem.queryable] = false */
        val picker: List<PickerItem> = emptyList(),
        /** 勾选列表上方的补充说明（全网账号不可用、标准范围口径等） */
        val pickerNote: String = "",
        /** 已处理的小区数 / 本次要查的小区数（通知栏进度用） */
        val done: Int = 0,
        val total: Int = 0,
        /** 上一次更新的入库小结（新增 / 更新 / 跳过 / 无数据跳过） */
        val summary: String = ""
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /**
     * 登录 / 查询的抢占闸（1.9.39）：原来是 `if (_running.value) return; _running.value = true`，
     * 「判断 + 占位」不是原子的，两个入口（比如进页面自动登录还没结束就点了查询）会各起一个
     * 协程、共用同一个 [job] 字段——后起的把前一个的引用覆盖掉，前一个还在跑却再也停不下来。
     */
    private val gate = AtomicBoolean(false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** 是否在跑（[com.example.a666.A666App] 用它开关保活前台服务） */
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** 只改状态行的快捷方法；[onLog] 回调来自其它线程，[MutableStateFlow.update] 本身线程安全 */
    private fun phase(text: String, error: Boolean = false) {
        _state.update { it.copy(phase = text, error = error) }
    }

    /**
     * 登录并把可勾选小区列表拉回来。
     *
     * @param includeAll true：专业及以上，全网名单 + 5300 合并（无数据项保留并标记）；
     *                   false：标准，只列「全网账号有权限名单 ∩ 5300 有设备小区」；
     *                   没有全网账号 / 名单为空 / 匹配不到时失败关闭，不出列表。
     */
    /** 手动停止当前登录拉列表或室温查询：已入库数据保留，运行标志由协程 finally 正常复位 */
    fun stop() {
        job?.cancel()
    }

    fun login(ctx: Context, includeAll: Boolean = false) {
        if (!AccessPolicy.allows(LicenseStore.currentLevel(), com.example.a666.license.LicenseFeature.ROOM_TEMP)) return
        if (!gate.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        // 级别兜底：数据范围只认当前授权级别。调用方即使传了 includeAll=true，
        // 当前级别不具备「看全量」的权限时也按标准范围收口，不靠界面自觉。
        val full = includeAll && AccessPolicy.seesAllData(LicenseStore.currentLevel())
        _running.value = true
        _state.value = State(running = true, phase = "登录供热运营平台…")
        job = scope.launch {
            try {
                val account = PlatformAccountStore.selected(app, PlatformAccountStore.ROOM)
                if (account == null) {
                    phase("还没有录入室温平台账号，请到「设置 → 平台账号管理」录入并选择账号", error = true)
                    return@launch
                }
                val token = OpengisClient.tokenOf(
                    app, account.username, account.password, onLog = { phase(it) }
                )
                val withDevices = OpengisClient.stations(token, onlyWithDevices = true)

                val note: String
                val picker: List<PickerItem>
                if (!full) {
                    // 标准不能拿 5300 的「账号可见」当范围：实测同一账号也会返回 114 个全量。
                    // 范围只认全网账号的有权限版名单（录入时采集，室温查询直接用缓存）。
                    val allAccount = PlatformAccountStore.selected(app, PlatformAccountStore.ALL_NET)
                    if (allAccount == null) {
                        RoomTempScopeStore.save(app, account.id, emptyList())
                        _state.update {
                            it.copy(
                                picker = emptyList(), pickerNote = "",
                                phase = "标准范围需要「全网」账号，请到「设置 → 平台账号管理」录入并选择",
                                error = true
                            )
                        }
                        return@launch
                    }

                    var names = AllNetScopeStore.load(app, allAccount.id)
                    val cachedAt = AllNetScopeStore.updatedAt(app, allAccount.id)
                    val stale = cachedAt > 0L && System.currentTimeMillis() - cachedAt > SCOPE_TTL_MS
                    if (names.isEmpty() || stale) {
                        phase("读取全网账号可见小区…")
                        val fresh = runCatching {
                            QuanwangStationReader.visibleCommunityNames(app, allAccount)
                        }.getOrNull()
                        if (fresh != null && fresh.isNotEmpty()) {
                            names = fresh.toSet()
                            AllNetScopeStore.save(app, allAccount.id, fresh)
                        }
                    }
                    if (names.isEmpty()) {
                        RoomTempScopeStore.save(app, account.id, emptyList())
                        _state.update {
                            it.copy(
                                picker = emptyList(), pickerNote = "",
                                phase = "全网账号没有返回可见小区，标准室温查询暂不可用",
                                error = true
                            )
                        }
                        return@launch
                    }

                    // 8543 名称 → 5300 小区：全名精确优先，只有一个包含候选才认，
                    // 多个候选说明名称有歧义，跳过而不是猜，避免勾了却查不到。
                    val matched = LinkedHashMap<String, OpengisClient.Station>()
                    for (name in names) {
                        val station = matchVisible(withDevices, name) ?: continue
                        matched.putIfAbsent(station.id, station)
                    }
                    val canonical = matched.values.sortedBy { it.name }
                    if (canonical.isEmpty()) {
                        RoomTempScopeStore.save(app, account.id, emptyList())
                        _state.update {
                            it.copy(
                                picker = emptyList(), pickerNote = "",
                                phase = "全网可见小区在 5300 里没有匹配到，标准室温查询暂不可用",
                                error = true
                            )
                        }
                        return@launch
                    }
                    // 室温记录按 5300 小区名精确过滤，所以缓存写 5300 的规范名，不写 8543 原名
                    RoomTempScopeStore.save(app, account.id, canonical.map { it.name })
                    note = "标准：全网账号可见范围内、且有室温设备的小区"
                    picker = canonical.map {
                        PickerItem(
                            key = "st:${it.id}",
                            name = it.name,
                            station = it,
                            devices = it.devices,
                            queryable = it.devices > 0,
                            note = if (it.devices > 0) "可查询" else "无室温设备"
                        )
                    }
                } else {
                    var allNote = "专业：全网名单 + 5300 合并；无数据项保留但查询时跳过"
                    val allNames = runCatching {
                        val allAccount = PlatformAccountStore.selected(app, PlatformAccountStore.ALL_NET)
                        if (allAccount == null) {
                            allNote = "未配置全网账号：只能显示 5300 能映射的小区"
                            emptyList()
                        } else {
                            QuanwangStationReader.allCommunityNames(app, allAccount)
                        }
                    }.getOrElse {
                        allNote = "全网账号登录失败：只能显示 5300 能映射的小区（${it.message ?: it.javaClass.simpleName}）"
                        emptyList()
                    }
                    val allStations = runCatching {
                        OpengisClient.stations(token, onlyWithDevices = false)
                    }.getOrDefault(withDevices)
                    note = allNote
                    picker = buildAllPicker(withDevices, allStations, allNames)
                }

                val queryable = picker.count { it.queryable }
                _state.update {
                    it.copy(
                        phase = if (picker.isEmpty()) "平台没有返回可勾选的小区"
                        else "共 ${picker.size} 个小区，可查询 $queryable 个，请勾选要查询的",
                        picker = picker,
                        pickerNote = note
                    )
                }
            } catch (e: OpengisClient.CredentialError) {
                phase(e.message ?: "登录被平台拒绝", error = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                phase("登录失败：${e.message ?: e.javaClass.simpleName}", error = true)
            } finally {
                _state.update { it.copy(running = false) }
                _running.value = false
                gate.set(false)
            }
        }
    }

    /** 专业范围的勾选表：8543 all 名单打底，5300 小区树补映射；无数据项保留并标记 */
    private fun buildAllPicker(
        withDevices: List<OpengisClient.Station>,
        allStations: List<OpengisClient.Station>,
        allNames: List<String>
    ): List<PickerItem> {
        val out = ArrayList<PickerItem>(allNames.size + withDevices.size)
        val usedStationIds = HashSet<String>()
        // 5300 的「登记树」不带设备数，真实设备数只能信「有设备树」
        val devicesById = withDevices.associate { it.id to it.devices }

        for (name in allNames) {
            val st = runCatching { OpengisClient.matchStation(allStations, name) }.getOrNull()
            val key = if (st != null) "st:${st.id}" else "all:$name"
            if (st != null && !usedStationIds.add(st.id)) {
                // 同一小区的高低区可能映射到同一个站，只留一条
                continue
            }
            val devices = if (st != null) devicesById[st.id] ?: st.devices else 0
            out.add(
                PickerItem(
                    key = key,
                    name = name,
                    station = st,
                    devices = devices,
                    queryable = st != null && devices > 0,
                    note = when {
                        st == null -> "5300 未登记"
                        devices <= 0 -> "无室温设备"
                        else -> "可查询"
                    }
                )
            )
        }

        // 5300 有设备、但 8543 名单没有的小区：仍然给出可查询项，避免漏掉实际有数据的
        for (st in withDevices) {
            if (!usedStationIds.add(st.id)) continue
            out.add(
                PickerItem(
                    key = "st:${st.id}",
                    name = st.name,
                    station = st,
                    devices = st.devices,
                    queryable = true,
                    note = "可查询（不在全网名单）"
                )
            )
        }
        return out.sortedBy { it.name }
    }

    /**
     * 查已勾选的小区：只对「可查询」的项逐站取数，每查完一个小区就写库；
     * 无数据项不发请求，计入 skipped。
     *
     * [ids] 是勾选的 key 快照，页面退出后任务照这个快照往下跑。
     */
    fun querySelected(ctx: Context, ids: Set<String>) {
        if (!AccessPolicy.allows(LicenseStore.currentLevel(), com.example.a666.license.LicenseFeature.ROOM_TEMP)) return
        if (!gate.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        // 勾选快照：页面退出后任务照这个快照往下跑
        val chosen = _state.value.picker.filter { it.key in ids }
        if (chosen.isEmpty()) {
            gate.set(false)
            return
        }
        _running.value = true
        _state.update {
            it.copy(running = true, error = false, summary = "", done = 0, total = 0, phase = "准备查询…")
        }
        job = scope.launch {
            var cards = 0
            var inserted = 0
            var updated = 0
            var unchanged = 0
            var failedComms = 0
            try {
                // 级别兜底：只放行「当前级别可见范围」内的小区（专业及以上 visibleFor 返回 null = 不限）。
                val visible = RoomTempScopeStore.visibleFor(app, LicenseStore.currentLevel())
                val selected = chosen.filter { visible == null || it.name in visible }
                val picked = selected.filter { it.queryable && it.station != null }
                if (selected.isEmpty()) {
                    _state.update {
                        it.copy(
                            summary = "所选 ${chosen.size} 个小区不在当前账号可见范围内，已跳过",
                            phase = "没有发起请求"
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        total = picked.size,
                        phase = if (picked.isEmpty()) "所选小区都没有可查询的室温数据，已跳过"
                        else "开始查询 ${picked.size} 个小区…"
                    )
                }
                if (picked.isEmpty()) {
                    _state.update {
                        it.copy(
                            summary = "所选 ${selected.size} 个小区均无可查询数据，已全部跳过",
                            phase = "没有发起请求"
                        )
                    }
                    return@launch
                }
                val account = PlatformAccountStore.selected(app, PlatformAccountStore.ROOM)
                if (account == null) {
                    phase("还没有录入室温平台账号，请到「设置 → 平台账号管理」录入并选择账号", error = true)
                    return@launch
                }
                val user = account.username
                val password = account.password
                var failStreak = 0
                var firstFailMsg = ""
                var abortedByStreak = false
                for (idx in picked.indices) {
                    val item = picked[idx]
                    val st = item.station
                    if (st == null) {
                        failedComms++
                        _state.update { it.copy(done = idx + 1) }
                        continue
                    }
                    phase("查询 ${item.name}（${idx + 1}/${picked.size}）…")
                    try {
                        val fetch = OpengisClient.records(app, user, password, st.org, st.id) { text ->
                            if (!text.startsWith("沿用")) phase("${item.name}（${idx + 1}/${picked.size}）：$text")
                        }
                        if (fetch.records.isNotEmpty()) {
                            val dist = RoomTempImporter.saveMerged(
                                db = AppDatabase.get(app),
                                rtisDb = RtisDatabase.get(app),
                                records = fetch.records, pages = fetch.pages,
                                rows = fetch.records.size,
                                scope = item.name
                            ) { }
                            cards += dist.cards
                            inserted += dist.inserted
                            updated += dist.updated
                            unchanged += dist.unchanged
                        }
                        failStreak = 0
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (ce: OpengisClient.CredentialError) {
                        throw ce
                    } catch (se: Exception) {
                        failedComms++
                        failStreak++
                        if (firstFailMsg.isBlank()) firstFailMsg = se.message ?: se.javaClass.simpleName
                    }
                    _state.update { it.copy(done = idx + 1) }
                    // 连续 3 个小区拉取失败：多半是断网或服务端异常，提前收口不再空转几十个小区；
                    // 前面已成功查到的数据已全部入库，统计照实展示。
                    if (failStreak >= 3) {
                        abortedByStreak = true
                        break
                    }
                }
                val skipped = selected.size - picked.size
                _state.update {
                    it.copy(
                        summary = buildString {
                            append("本次更新：").append(cards).append(" 户")
                            append(" · 新增 ").append(inserted)
                            append(" · 更新 ").append(updated)
                            append(" · 跳过 ").append(unchanged)
                            if (skipped > 0) append(" · 无数据跳过 ").append(skipped).append(" 个小区")
                            if (failedComms > 0) append(" · 失败 ").append(failedComms).append(" 个小区")
                        },
                        phase = if (abortedByStreak) "连续 3 个小区失败已提前结束（已查到的已入库）：$firstFailMsg"
                        else if (failedComms > 0) "部分小区失败（已入库 ${cards} 户，首个失败：$firstFailMsg）"
                        else "查询完成，已写入数据库",
                        error = false
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _state.update {
                    it.copy(
                        summary = "已手动停止：已查到的 ${cards} 户数据已写入数据库",
                        phase = "已停止（已查到的数据已保留）",
                        error = false
                    )
                }
                throw e
            } catch (e: OpengisClient.CredentialError) {
                phase(e.message ?: "登录被平台拒绝", error = true)
            } catch (e: Exception) {
                phase("查询失败：${e.message ?: e.javaClass.simpleName}（已入库 ${cards} 户）", error = true)
            } finally {
                _state.update { it.copy(running = false) }
                _running.value = false
                gate.set(false)
            }
        }
    }

    /**
     * 全网小区名 → 5300 小区：全名精确优先；否则只有在“互相包含”的候选唯一时才认。
     * 多个候选说明名称有歧义（如「中华世纪城」和「中华世纪城北」），跳过而不是猜。
     */
    private fun matchVisible(
        stations: List<OpengisClient.Station>,
        community: String
    ): OpengisClient.Station? {
        val want = normName(community)
        if (want.isEmpty()) return null
        stations.firstOrNull { normName(it.name) == want }?.let { return it }
        val candidates = stations.filter {
            val name = normName(it.name)
            name.isNotEmpty() && (name.contains(want) || want.contains(name))
        }
        return candidates.singleOrNull()
    }

    private fun normName(value: String): String =
        value.replace(" ", "").replace("　", "").trim()
}
