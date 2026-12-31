package com.example.a666.game

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.a666.data.AppDatabase
import com.example.a666.data.Sec
import com.example.a666.data.SeasonStack
import com.example.a666.data.entity.shortAddressOf
import com.example.a666.license.LicenseLevel
import com.example.a666.license.LicenseStore
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** 大地图一项：一个小区（warm = 本季已缴费户数、blocked = 禁止缴费户数，用来算难度） */
data class CommunityInfo(
    val name: String,
    val households: Int,
    val buildings: Int,
    val warm: Int = 0,
    val blocked: Int = 0,
    /** 这个小区里有没有终极关卡（户面积 > 1000㎡）：有的话那个关卡排在该小区最后 */
    val boss: Boolean = false,
    /** 内置新手村：不读用户库、固定排最上，不参与升档、不进自动换图轮转（区难度看 [BuildingInfo.zone]） */
    val newbie: Boolean = false
) {
    /** 用暖率 0~1；没有户数据时按 100% 处理，不额外加惩罚（新手村按 100%） */
    val warmRate: Double get() = if (newbie) 1.0 else if (households > 0) (warm.toDouble() / households).coerceIn(0.0, 1.0) else 1.0

    /** 小区难度：户数系数 × 用暖率系数，再加每户禁缴户 +3.5×（新手村按 ×1 起算，实际每区单独按 [BuildingInfo.zoneCoef]） */
    val coef: Double get() = if (newbie) 1.0 else Combat.communityCoef(households, warmRate, blocked)

    /** 整个小区只有这一个关卡，而且它就是终极关卡 → 这个大地图排到所有大地图的最后面 */
    val bossOnly: Boolean get() = boss && households <= 1
}

/** 小地图一项：一栋楼（boss = 这栋楼里有终极关卡，排在小区里最后开打；zone = 新手村区号 1..10，普通楼为 0） */
data class BuildingInfo(val name: String, val households: Int, val boss: Boolean = false, val zone: Int = 0) {
    /** 新手村每区的难度：1区 ×1 … 10区 ×10；普通楼 0 */
    val zoneCoef: Double get() = if (zone > 0) NewbieVillage.zoneCoef(zone) else 0.0
}

/** 只读的数据源：地图与怪物全部从本机用户库现算，不写库；新手村是内置的，不依赖用户库 */
class GameRepo(ctx: Context) {
    private val dao = AppDatabase.get(ctx).userInfoDao()

    suspend fun communities(): List<CommunityInfo> {
        val real = dao.commStatsRaw()
            .map { CommunityInfo(Sec.dec(it.name), it.n, it.b, it.w, it.b10, it.bg != 0) }
            .filter { it.name.isNotBlank() }
            .sortedBy { it.name }
        // 新手村固定存在（用户库为空也能开局）；万一用户库里有同名小区，以内置为准只留一份
        return listOf(NewbieVillage.community()) + real.filter { it.name != NewbieVillage.NAME }
    }

    suspend fun buildings(community: String): List<BuildingInfo> {
        if (community == NewbieVillage.NAME) return NewbieVillage.buildings()
        return dao.bldStatsRaw(Sec.loc(community))
            .map { BuildingInfo(Sec.dec(it.name), it.n, it.bg != 0) }
            .filter { it.name.isNotBlank() }
            // 有终极关卡的那栋楼排在最后：终极关卡就是该小区最后一关
            .sortedWith(compareBy({ if (it.boss) 1 else 0 }, { it.name }))
    }

    /** 一栋楼里的全部户 → 关卡列表（按单元/楼层/房号排好，进度就是「打到第几户」） */
    suspend fun rooms(community: String, building: String): List<Room> {
        if (community == NewbieVillage.NAME) return NewbieVillage.rooms(building)
        return dao.getRooms(community, building).map { e ->
            // 台账列没有值时退到「在线查询结果」列，两者都空才算没有计量数据
            val effHeat = if (e.heatArea > 0.0) e.heatArea else e.qHeatArea
            val effAmount = if (e.amount > 0.0) e.amount else e.qReceivable
            val kind = Combat.kindOf(
                e.stateCode,
                SeasonStack.bitAt(e.season, 1),
                runCatching { Sec.dec(e.curStatus) }.getOrDefault(""),
                effHeat,
                effAmount
            )
            val area = if (effHeat > 0.0) effHeat else e.buildArea
            Room(
                roomKey = "$community|$building|${e.unit}|${e.roomNo}",
                unit = e.unit,
                floor = e.floor,
                roomNo = e.roomNo,
                area = area,
                kind = kind,
                // 与用户卡片「详细地址」同口径：楼栋-单元-房间
                addr = shortAddressOf(e.building, e.unit, e.room, e.roomNo)
            )
        }
        // 终极关卡（面积 > 1000㎡）排在这一栋的最后（稳定排序，其余户仍按楼层/单元/房号）
        .sortedWith(compareBy { if (it.boss) 1 else 0 })
    }
}

/**
 * 游戏运行时：战斗、掉落、增量产出、存档。
 *
 * 引擎是进程内单例（[GameEngine.get]），自带 0.25s 心跳：只要进过一次关卡，
 * 战斗就一直跑，退到小地图 / 大地图 / App 主页都不停，只有关掉「自动战斗」才暂停。
 * 界面通过读 [rev] 感知变化。
 * 面板 / 玩家锚在内存里缓存一份，换装、强化、升级、换 Key 档、交季、清档时立刻作废重算（见 [invalidatePanel]）。
 */
class GameEngine private constructor(private val ctx: Context) {

    /** 角色名：取授权 Key 里登记的使用者姓名；没导入过 Key 时叫「无名氏」 */
    val playerName: String = run {
        val lic = LicenseStore.state.value
        if (!lic.hasKey) "无名氏" else lic.name.trim().ifBlank { "无名氏" }
    }

    /** 存档槽位跟着姓名走：同名接着玩，换了姓名就是换号、重新开局 */
    private val slot: String = GameSave.slotOf(playerName)

    val save: GameSave = GameSave.load(ctx, slot)
    private val repo = GameRepo(ctx)
    private val rnd = Random(System.currentTimeMillis())

    /** 面板 / 玩家锚缓存：只在存档里影响面板的字段变化时作废（见 [invalidatePanel]） */
    private var panelCache: Panel? = null
    private var anchorCache: Stats.Anchor? = null

    /** 小区已清户数汇总（小区名 → 已清户数）：进度变了才重建，列表每帧刷新不再逐个小区扫前缀 */
    private var clearedByComm: Map<String, Int>? = null

    /** 授权 Key 的真实级别：决定能看到哪些功能，玩家不能自己改 */
    val licenseLevel: LicenseLevel get() = LicenseStore.state.value.level

    /** 只有「所有者」能自选角色加成级别 */
    val canPickKeyLevel: Boolean get() = KeyLevelRule.canPick(licenseLevel)

    /** 当前生效的加成级别：所有者自选的优先，其它级别一律跟随授权级别 */
    val activeLevel: LicenseLevel get() = KeyLevelRule.active(licenseLevel, save.keyLevelCode)

    /** Key 级别带来的角色属性倍率：基础 1.0、标准 1.2、专业 1.5、内测 2.0、开发者 3.0、所有者 5.0 */
    val levelMult: Double get() = activeLevel.statMultiplier()
    val levelLabel: String get() = activeLevel.label

    // ─── 全局加速 ─────────────────────────────────────────────────────
    /** 当前生效级别允许的最高加速倍率（基础 3× / 标准 5× / 专业 7× / 内测 9× / 开发者 11× / 所有者 13×） */
    val maxSpeed: Int get() = activeLevel.maxSpeed()

    /** 本级可选的倍率清单：界面只渲染这一段，更高档位不出现 */
    val speedChoices: List<Int> get() = activeLevel.speeds()

    /**
     * 实际生效的加速倍率：存档值夹到本级上限。
     * 换 Key 或所有者自调级别降到低档时，存档里超上限的旧值读出来就自动回落，不用等玩家手动改。
     */
    val speed: Int get() = activeLevel.clampSpeed(save.speed)

    /**
     * 设全局加速：1 = 原速。只压缩时间流速——战斗节奏、挂机收益、离线结算按同一倍率放大，
     * 怪物攻/血、装备属性、掉落概率、难度系数一个都不动。
     */
    fun setSpeed(n: Int) {
        val v = activeLevel.clampSpeed(n)
        if (v == save.speed) return
        save.speed = v
        persist()
        addLog(if (v == 1) "全局加速关闭，回到 1× 原速" else "全局加速 ×$v（只压缩时间，不额外加属性）")
    }

    /** 所有者可切换的六档（基础 → 所有者），按倍率从小到大 */
    val keyLevelChoices: List<LicenseLevel> get() = LicenseLevel.entries

    /**
     * 所有者切换角色加成级别：只影响攻/血/防的 Key 倍率（暴击、攻速、玩家锚都不吃这个倍率），
     * 换完立刻按新面版重算血量条并落盘，界面同一帧就能看到数值变化。
     */
    fun setKeyLevel(lv: LicenseLevel) {
        if (!canPickKeyLevel) return
        if (lv == activeLevel) return
        val oldHp = panel().hp
        val ratio = if (oldHp > 0.0) (playerHp / oldHp).coerceIn(0.0, 1.0) else 1.0
        // 选回「所有者」= 清掉自选，恢复跟随授权级别
        save.keyLevelCode = if (lv == LicenseLevel.OWNER) "" else lv.code
        // 加速上限跟着「当前生效级别」走：自调到低档时，存档里超上限的倍率当场上限回落
        save.speed = activeLevel.clampSpeed(save.speed)
        invalidatePanel()
        val newHp = panel().hp
        playerHp = (ratio * newHp).coerceIn(1.0, newHp)
        persist()
        bump()
        addLog("角色加成切到 ${lv.label} ×${String.format("%.1f", lv.statMultiplier())}（所有者自调）")
    }

    /** 变化计数器：界面读它来触发重组（内部写，外部只读） */
    var rev by mutableStateOf(0)

    /** 全局难度档（简单 1.0 / 标准 1.5 / 一般 2.0 / 困难 3.0 / 噩梦 5.0 / 地狱 10.0） */
    val diff: Difficulty get() = Difficulty.of(save.difficulty)

    var communities by mutableStateOf<List<CommunityInfo>>(emptyList())
    var buildings by mutableStateOf<List<BuildingInfo>>(emptyList())
    var rooms by mutableStateOf<List<Room>>(emptyList())
    var comm by mutableStateOf("")
    /** 地图列表正在浏览的小区（和 [comm] 分开：浏览别的图不会把战斗搬走） */
    var browseComm by mutableStateOf("")
    var bld by mutableStateOf("")
    /** 地图页当前看的是哪一层：0 小区列表、1 楼栋列表、2 户列表（战斗不受它影响，一直跑） */
    var mapView by mutableStateOf(0)
    var households by mutableStateOf(0)
    var coef by mutableStateOf(1.0)
    /** 当前小区的用暖率（0~1），难度按「户数系数 × 用暖率系数」算 */
    var commRate by mutableStateOf(1.0)
    var mob by mutableStateOf<Mob?>(null)
    var mobHp by mutableStateOf(0.0)
    /** 当前这一户的怪物血量上限 */
    var mobHpCap by mutableStateOf(0.0)
    var playerHp by mutableStateOf(0.0)
    var cooldown by mutableStateOf(0.0)
    /** 自动战斗开关：读存档里的值，关掉后跨进程重启也保持关 */
    var auto by mutableStateOf(save.autoBattle)
    var logs by mutableStateOf<List<String>>(emptyList())
    var offlineNote by mutableStateOf("")
    var loading by mutableStateOf(false)

    private var atkTimer = 0.0
    private var mobTimer = 0.0
    /** 关卡失败：等冷却结束把这个小区进度归零，从第一个小地图（第一栋）的第一关卡重开 */
    private var pendingRestart = false
    /** 进关随机盐，每进一次关 +1；rollBase 每个会话随机，保证不同会话也不会撞同一只 */
    private var rollSeq = 0
    private val rollBase = java.util.Random().nextInt()

    private val loopScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )
    private var loopJob: kotlinx.coroutines.Job? = null

    /** 引擎自带心跳：不依赖游戏页面是否在前台，退出页面、锁屏、切后台都照跑 */
    private fun startLoop() {
        if (loopJob != null) return
        loopJob = loopScope.launch {
            var last = System.currentTimeMillis()
            var lastSave = last
            while (isActive) {
                kotlinx.coroutines.delay(250)
                val now = System.currentTimeMillis()
                val gap = (now - last) / 1000.0
                last = now
                // 心跳被系统冻住过（锁屏进休眠、ROM 挂起进程）时：多出来的时间按离线挂机折算，
                // 战斗只按最多 10 秒推进，不假装一口气打了几百户
                val dt = gap.coerceAtMost(10.0)
                if (gap > 10.0) runCatching { catchUpIdle(gap - dt) }
                // 全局加速：把这一帧的时间流速整体放大，攻击/怪物出手/冷却/挂机全部同速推进
                val sp = speed
                runCatching { tick(dt * sp); autoAdvance() }
                if (now - lastSave > 15_000) { lastSave = now; runCatching { persist() } }
            }
        }
    }

    /** 心跳缺席的那段时间：按离线挂机的六折收益补值班点，并记一条提示（加速也乘在这一段上） */
    private fun catchUpIdle(seconds: Double) {
        if (seconds <= 0.0) return
        val gain = idleRate() * seconds * 0.6 * speed
        if (gain <= 0.0) return
        save.points += gain
        offlineNote = "后台停了 ${fmt(seconds)} 秒，按挂机 +${fmt(gain)} 值班点补上"
    }

    private fun bump() { rev++ }

    init {
        settleOffline()
        save.lastSeen = System.currentTimeMillis()
        GameSave.save(ctx, save, slot)
        // 自动战斗开着就拉起常驻前台服务：锁屏、切后台都不冻心跳（见 GamePushService）
        if (auto) runCatching { GamePushService.start(ctx) }
        // 进程上次被杀掉时正在打哪一栋，就悄悄接回来，玩家一进游戏页已经在打
        loopScope.launch { runCatching { restoreFight() } }
    }

    /** 进程重启后接着打：按存档里记住的小区/楼把地图和进度铺回来，怪重新满血现抽 */
    private suspend fun restoreFight() {
        val c = save.lastComm
        val b = save.lastBld
        if (c.isBlank() || b.isBlank()) return
        if (communities.isEmpty()) communities = runCatching { repo.communities() }.getOrDefault(listOf(NewbieVillage.community()))
        val civ = communities.firstOrNull { it.name == c } ?: return
        loading = true; bump()
        try {
            val bl = runCatching { repo.buildings(c) }.getOrDefault(emptyList())
            val info = bl.firstOrNull { it.name == b }
            if (info == null) {
                // 这栋楼在用户库里已经没了（重新导入 / 改名）：作废战位，别让 loading 卡在 true
                save.lastBld = ""
                return
            }
            buildings = bl
            browseComm = c
            comm = c
            bld = b
            households = info.households
            commRate = civ.warmRate
            // 难度：新手村按区难度（1区 ×1 … 10区 ×10）；普通小区按户数按整个小区算，与大地图卡片同口径
            coef = coefOf(civ, b, info.households)
            rooms = runCatching { repo.rooms(c, b) }.getOrDefault(emptyList())
            if (rooms.isEmpty()) return
            playerHp = panel().hp
            cooldown = 0.0
            atkTimer = 0.0
            mobTimer = 1.5
            pendingRestart = false
            mapView = 2
            addLog("回到 ${c} · ${b}，接着打第 ${clearedCount() + 1} ${unitWord(c)}。")
            spawnNext()
        } finally {
            // 任何提前 return / 异常都要把 loading 放开，否则 autoAdvance 会永远停在第一行
            loading = false
            bump()
        }
    }

    // ─── 面板 / 进度 ───────────────────────────────────────────────

    fun panel(): Panel = panelCache ?: Stats.panel(
        save.level, save.equipped.values.toList(), save.prestiges, levelMult,
        Skills.atkMult(Skills.levelOf(save.skills, Skills.ATK))
    ).also { panelCache = it }

    /** 当前玩家锚（等级锚 × 战力锚），界面上展示用 */
    fun anchor(): Stats.Anchor = anchorCache ?: Stats.anchor(panel(), save.level, save.prestiges, levelMult)
        .also { anchorCache = it }

    /** 影响面板的存档变化（换装 / 强化 / 升级 / 换 Key 档 / 交季 / 清档）后必须调用 */
    private fun invalidatePanel() {
        panelCache = null
        anchorCache = null
    }

    fun idleRate(): Double = 0.6 * (1.0 + save.killed * 0.8).pow(0.5)

    fun clearedCount(): Int = save.clearedOf("$comm|$bld")

    fun currentRoom(): Room? {
        val idx = clearedCount()
        return rooms.getOrNull(idx)
    }

    /** 小区已清户数：从汇总索引取，单次 O(1)，不用每次刷新都遍历整个进度表 */
    fun communityCleared(c: CommunityInfo): Int = clearedSumOf(c.name)

    fun buildingCleared(community: String, b: BuildingInfo): Int = save.clearedOf("$community|${b.name}")

    private fun clearedSumOf(community: String): Int {
        val idx = clearedByComm ?: HashMap<String, Int>().also { m ->
            for ((k, v) in save.cleared) {
                val sep = k.indexOf('|')
                if (sep > 0) {
                    val c = k.substring(0, sep)
                    m[c] = (m[c] ?: 0) + v
                }
            }
            clearedByComm = m
        }
        return idx[community] ?: 0
    }

    /** 进度表（save.cleared）有任何改动后必须调用 */
    private fun invalidateCleared() { clearedByComm = null }

    // ─── 载入地图 ──────────────────────────────────────────────────

    suspend fun loadCommunities() {
        loading = true; bump()
        communities = runCatching { repo.communities() }.getOrDefault(listOf(NewbieVillage.community()))
        loading = false; bump()
    }

    /**
     * 打开某小区看楼栋列表。
     * 只是「浏览」：正在打的关不中断，所以战斗所在地（[comm]）不跟着改，
     * 只有点进某栋楼（[openBuilding]）时才把战斗搬过去。
     */
    suspend fun loadBuildings(community: String) {
        browseComm = community
        mapView = 1
        loading = true; bump()
        buildings = runCatching { repo.buildings(community) }.getOrDefault(emptyList())
        loading = false; bump()
    }

    /** 回到小区列表（大地图）；正在打的关同样不中断 */
    fun backToCommunities() {
        mapView = 0
        bump()
    }

    /** 新手村的关卡叫「关」、普通小区的叫「户」（只用于文案） */
    private fun unitWord(community: String): String = if (community == NewbieVillage.NAME) "关" else "户"

    /**
     * 当前战位的小区/区难度系数：
     * 新手村按区难度（1区 ×1 … 10区 ×10，直接顶替小区系数）；
     * 普通小区 = 户数系数 × 用暖率系数 + 每户禁缴户 +3.5×（户数按整个小区算，和大地图卡片同口径）。
     */
    private fun coefOf(civ: CommunityInfo?, building: String, total: Int): Double =
        if (civ?.newbie == true) NewbieVillage.zoneCoef(NewbieVillage.zoneOf(building).coerceAtLeast(1))
        else Combat.communityCoef(civ?.households ?: total, civ?.warmRate ?: 1.0, civ?.blocked ?: 0)

    suspend fun openBuilding(building: String, total: Int) {
        if (browseComm.isNotBlank()) comm = browseComm
        if (communities.isEmpty()) communities = runCatching { repo.communities() }.getOrDefault(listOf(NewbieVillage.community()))
        bld = building
        households = total
        val civ = communities.firstOrNull { it.name == comm }
        commRate = civ?.warmRate ?: 1.0
        // 小区难度 = 户数系数 × 用暖率系数 + 每户禁缴户 +3.5×（用暖率越低、禁缴户越多越难）。
        // 户数按「整个小区」算，和大地图卡片上显示的难度同一个口径（以前误用了楼栋户数，显示的难度≠实战强度）
        // 新手村例外：直接按区难度 ×区号（1区 ×1 … 10区 ×10）
        coef = coefOf(civ, building, total)
        loading = true; bump()
        rooms = runCatching { repo.rooms(comm, building) }.getOrDefault(emptyList())
        loading = false
        playerHp = panel().hp
        cooldown = 0.0
        atkTimer = 0.0
        mobTimer = 1.5
        pendingRestart = false
        mapView = 2
        save.lastComm = comm
        save.lastBld = building
        addLog("进入 ${comm} · ${building}，共 ${rooms.size} ${unitWord(comm)}。")
        spawnNext()
        bump()
    }

    /** 出楼看小地图：只切界面层级，当前这一户的战斗继续跑 */
    fun leaveBuilding() {
        mapView = 1
        bump()
    }

    private fun spawnNext() {
        val key = "$comm|$bld"
        var idx = clearedCount()
        if (rooms.isNotEmpty() && idx > rooms.size) {
            // 用户库重导后这栋楼户数变少：把超出的旧进度夹回本楼户数，避免界面出现「已清 75/70」
            idx = rooms.size
            save.cleared[key] = idx
            invalidateCleared()
        }
        val room = rooms.getOrNull(idx)
        if (room == null) {
            mob = null
            mobHp = 0.0
            mobHpCap = 0.0
            addLog(if (comm == NewbieVillage.NAME) "本区已全部清空。" else "本楼已全部清空。")
            return
        }
        enterRoom(room)
    }

    /** 每次进关（首次或失败重进）才按分布规则现抽一只怪，不预生成；失败不破防，怪永远满血 */
    private fun enterRoom(room: Room) {
        // 每次进关都用新的随机盐，怪按分布规则重新抽，不会永远同一只
        // 玩家锚只在进关时取一次：战斗中途升级/换装不影响当前这一关的血条，只影响下一关
        val m = Combat.mobOf(room, coef, save.season, diff.mult, rollBase + rollSeq++, anchor().total)
        mob = m
        mobHpCap = m.hpMax
        mobHp = m.hpMax
        mobTimer = 1.5
        atkTimer = 0.0
        if (m.boss) {
            addLog("终极关卡「[终] ${room.addr}」：${m.label} ${m.kind.iface} 守着这一户。")
        } else if (m.tier.mult >= 5.0) {
            addLog("遇到 ${m.label} ${m.kind.iface}，压力不小。")
        }
    }

    /**
     * 关卡失败：只把这个小区本轮进度归零（其他小区不动），
     * 然后从该小区第一个小地图（第一栋楼）的第一个关卡重新开始，界面层级保持用户原来看的那一层。
     */
    private suspend fun restartCommunity() {
        pendingRestart = false
        val c = comm
        if (c.isBlank()) return
        save.cleared.keys.removeIf { it.startsWith("$c|") }
        invalidateCleared()
        browseComm = c
        buildings = runCatching { repo.buildings(c) }.getOrDefault(emptyList())
        val first = buildings.firstOrNull()
        if (first == null) {
            mob = null; rooms = emptyList()
            addLog("$c 没有可打的楼栋。")
            bump(); persist(); return
        }
        val view = mapView
        openBuilding(first.name, first.households)
        mapView = view
        addLog("$c 从头重打：本轮已清归零，从 ${first.name} 第 1 ${unitWord(c)}开始。")
        bump(); persist()
    }

    // ─── 每帧 ──────────────────────────────────────────────────────

    fun tick(dt: Double) {
        if (dt <= 0.0) return
        save.points += idleRate() * dt
        val p = panel()
        if (playerHp <= 0.0) playerHp = p.hp

        // 关掉自动战斗＝整场暂停：我方不攻击、怪物也不再打，进度与冷却都冻住
        if (!auto) { bump(); return }

        var remain = dt
        if (cooldown > 0.0) {
            val step = min(cooldown, remain)
            cooldown -= step
            remain -= step
            if (cooldown > 1e-9) { bump(); return }
            cooldown = 0.0
            // 失败冷却走完：交给 autoAdvance 把这个小区从头重打
            if (pendingRestart) { bump(); return }
        }
        // 本轮已判负、还等着 autoAdvance 重开：这期间不能再出手
        if (pendingRestart) { bump(); return }
        if (mob == null) { bump(); return }

        // 一帧 dt 里可能有多刀 / 怪物多次出手（心跳被冻过后 dt 最大 10s，开了加速再乘倍率）：
        // 按「下一刀 / 下一掌」的事件时间逐段推进，帧再大也不会吞掉攻击次数；上限随倍率放宽
        var guard = 0
        while (remain > 1e-9 && guard++ < 240 * speed) {
            val m = mob ?: break
            val step = min(remain, min(atkTimer.coerceAtLeast(0.0), mobTimer.coerceAtLeast(0.0)))
            if (step > 0.0) {
                playerHp = min(p.hp, playerHp + p.hp * 0.02 * step)
                atkTimer -= step
                mobTimer -= step
                remain -= step
            }
            if (atkTimer <= 1e-9) {
                atkTimer = 1.0 / p.spd
                strike(p, m)
                if (mob == null) break
                if (mob !== m) {
                    // 换到下一户：新怪满血、独立计时，不把上一刀余下的冷却带进来连击
                    atkTimer = 1.0 / p.spd
                    continue
                }
            }
            if (mobTimer <= 1e-9) {
                mobTimer = 1.7
                // 防御减伤封顶 45%：装备防御再高也不会把怪物打成挠痒痒
                val cut = (p.def * 0.35 / m.atk).coerceIn(0.0, 0.45)
                // 护体神盾：承伤再 ×(1 − 5% × 等级)，10 级 50% 封顶；最低伤害 1 仍保底
                val shield = Skills.shieldRate(Skills.levelOf(save.skills, Skills.SHIELD))
                val raw = max(1.0, m.atk * (1.0 - cut) * (1.0 - shield))
                playerHp -= raw
                if (playerHp <= 0.0) {
                    playerHp = p.hp
                    // 失败：这个小区本轮白打，冷却 1 秒后回到第一个小地图（第一栋）的第一关卡重新开始
                    cooldown = 1.0
                    pendingRestart = true
                    val from = if (comm == NewbieVillage.NAME) "1区 第 1 关" else "第一栋的第一户"
                    addLog("被 ${m.label} ${m.kind.iface} 打倒，${comm} 本轮进度作废，1 秒后从${from}重新开始。")
                    break
                }
            }
        }
        bump()
    }

    /** 手动补一刀（点击） */
    fun tap() {
        val m = mob ?: return
        if (cooldown > 0.0 || pendingRestart) return
        strike(panel(), m)
        bump()
    }

    private fun strike(p: Panel, m: Mob) {
        val crit = rnd.nextDouble() * 100.0 < p.crit
        // 攻杀剑术：最终伤害 ×(1 + 10% × 等级)，在暴击之后乘
        val dmg = p.atk * (if (crit) 1.7 else 1.0) * Skills.finalMult(Skills.levelOf(save.skills, Skills.FINAL))
        val real = min(dmg, mobHp.coerceAtLeast(0.0))   // 吸血只按实际打掉的血算，溢出刀不虚增
        mobHp -= dmg
        var dealt = real
        // 追心刺：每次出手再打一击 = 主伤害 × 25% × 等级（跟随主伤害的暴击结果，不单独判暴击；能补刀）
        val extra = dmg * Skills.pursuitRate(Skills.levelOf(save.skills, Skills.PURSUIT))
        if (extra > 0.0 && mobHp > 0.0) {
            val realExtra = min(extra, mobHp)
            mobHp -= extra
            dealt += realExtra
        }
        if (p.lifesteal > 0.0 && playerHp > 0.0) playerHp = min(p.hp, playerHp + dealt * p.lifesteal)
        if (mobHp <= 0.0) win(m)
    }

    private fun win(m: Mob) {
        val key = "$comm|$bld"
        val idx = clearedCount()
        save.cleared[key] = idx + 1
        invalidateCleared()
        save.life++          // 累计通关：跨难度、跨季度
        save.seasonClear++   // 本季通关：交季时归零
        save.points += m.reward
        save.killed++
        save.battles++
        if (m.tier.mult >= 5.0 || m.variant.ordinal >= 3) {
            addLog("拿下 ${m.label} ${m.kind.iface}，+${fmt(m.reward)} 值班点。")
        }
        // 历史最高级别：按「级别档 → 变体」比大小，越打越高的才会刷新（以前只写第一次，永远是灰普通）
        if (m.rank > MobTable.rankOf(save.bestLabel)) save.bestLabel = m.label
        if (rnd.nextDouble() < m.itemChance) drop(m)
        spawnNext()
    }

    private fun drop(m: Mob) {
        val g = GearFactory.make(m.kind, m.tier, m.variant, m.scale, rnd, diff)
        addLog("掉落【${g.quality.label}】${g.name}")
        val old = save.equipped[g.slot.name]
        // 自动换装：把候选临时套进已装备，按整块面板（含套装凑齐/拆散）算综合战力，换后更高才换
        val better = old == null || Stats.combatPower(panelIfEquipped(g)) > Stats.combatPower(panel())
        if (better) {
            val oldHp = panel().hp
            val ratio = if (oldHp > 0.0) (playerHp / oldHp).coerceIn(0.0, 1.0) else 1.0
            if (old != null) pushBag(old)
            save.equipped[g.slot.name] = g
            invalidatePanel()
            // 换装不回满血：按换装前的血量比例换算到新上限（和 equip() 同口径）
            val newHp = panel().hp
            if (playerHp > 0.0) playerHp = (ratio * newHp).coerceIn(1.0, newHp)
            if (old != null) addLog("  换下 ${old.name}，已放进背包。")
        } else {
            pushBag(g)
        }
        if (save.bag.size > save.bagCap) {
            val worst = save.bag.minByOrNull { it.score() } ?: return
            save.bag.remove(worst)
            save.points += worst.score() * 0.04
            addLog("背包超重，自动熔掉 ${worst.name}。")
        }
    }

    /** 把候选装备临时套进已装备后算出的面板（不改存档，只用于自动换装对比） */
    private fun panelIfEquipped(g: Gear): Panel {
        val list = save.equipped.values.filter { it.slot != g.slot } + g
        return Stats.panel(
            save.level, list, save.prestiges, levelMult,
            Skills.atkMult(Skills.levelOf(save.skills, Skills.ATK))
        )
    }

    private fun pushBag(g: Gear) {
        if (save.bag.size >= save.bagCap) {
            val worst = save.bag.minByOrNull { it.score() }
            if (worst != null && worst.score() < g.score()) save.bag.remove(worst)
            else { save.points += g.score() * 0.04; return }
        }
        save.bag.add(g)
        runAutoSmelt()
    }

    // ─── 自动熔炼 / 自动换图 / 自动升难度 ─────────────────────────────

    /**
     * 按「品级 / 主属性」筛过一遍背包，命中的直接熔成值班点（不碰已装备的）。
     * 两个筛选条件是「且」关系，但某一边一个都没勾时那一边不参与判定：
     * 只勾品级＝只看品级，只勾属性＝只看属性，两边都勾＝两者同时命中，两边都不勾＝不熔。
     */
    fun runAutoSmelt() {
        if (!save.autoSmelt) return
        val qs = save.smeltQualities
        val attrs = save.smeltAttrs
        if (qs.isEmpty() && attrs.isEmpty()) return
        var count = 0
        var sum = 0.0
        val it = save.bag.iterator()
        while (it.hasNext()) {
            val g = it.next()
            if (SmeltRule.hit(g, qs, attrs)) {
                sum += max(10.0, g.score() * 0.05)
                it.remove()
                count++
            }
        }
        if (count > 0) {
            save.points += sum
            addLog("自动熔炼 $count 件（品级/属性命中），+${fmt(sum)} 值班点。")
            bump()
        }
    }

    fun setAutoSmelt(v: Boolean) {
        save.autoSmelt = v
        addLog(if (v) "自动熔炼：开。" else "自动熔炼：关。")
        if (v) runAutoSmelt()
        bump(); persist()
    }

    /** 改品级筛选：改完立刻按新条件扫一遍现有背包 */
    fun toggleSmeltQuality(q: Quality) {
        if (!save.smeltQualities.remove(q.name)) save.smeltQualities.add(q.name)
        runAutoSmelt()
        bump(); persist()
    }

    /** 改属性筛选：改完立刻按新条件扫一遍现有背包 */
    fun toggleSmeltAttr(a: Attr) {
        if (!save.smeltAttrs.remove(a.name)) save.smeltAttrs.add(a.name)
        runAutoSmelt()
        bump(); persist()
    }

    fun setAutoSwitch(v: Boolean) {
        save.autoSwitch = v
        addLog(if (v) "自动换图：开。" else "自动换图：关。")
        bump(); persist()
    }

    fun setAutoDifficulty(v: Boolean) {
        save.autoDifficulty = v
        addLog(if (v) "自动提升全局难度：开。" else "自动提升全局难度：关。")
        bump(); persist()
    }

    /** 所有普通大地图（小区）是否都已清空；内置的新手村不算进（纯新手练级区，不影响升档） */
    fun allMapsCleared(): Boolean {
        val maps = communities.filter { !it.newbie }
        if (maps.isEmpty()) return false
        var need = 0
        var done = 0
        for (c in maps) {
            need += c.households
            done += communityCleared(c)
        }
        return need > 0 && done >= need
    }

    /** 手动升一档难度（全部大地图清空后才允许） */
    fun raiseDifficulty(): Boolean {
        val next = diff.next() ?: return false
        if (!allMapsCleared()) return false
        applyDifficulty(next)
        return true
    }

    /**
     * 升档：全局难度变了，之前那一轮打的关卡全部作废，所有小区都要从第 1 户重新清。
     * 累计通关（[GameSave.life]）和本季通关（[GameSave.seasonClear]）不动。
     */
    private fun applyDifficulty(next: Difficulty) {
        save.difficulty = next.ordinal
        save.cleared.clear()
        invalidateCleared()
        addLog("全局难度升到「${next.label}」×${String.format("%.1f", next.mult)}，所有关卡从第 1 户重新清。")
        respawnMob()
        bump(); persist()
    }

    /** 难度变了，当前这一户的怪物按新难度重算 */
    private fun respawnMob() {
        if (comm.isBlank() || bld.isBlank() || rooms.isEmpty()) return
        spawnNext()
    }

    /**
     * 大地图排序（界面与自动换图共用）：
     * 新手村固定第一位（新手入口）；普通小区按难度从低到高；
     * 「有且仅有一个关卡、且它就是终极关卡」的小区排到所有大地图的最后面。
     */
    fun sortedCommunities(): List<CommunityInfo> =
        communities.sortedWith(compareBy(
            { if (it.newbie) 0 else if (it.bossOnly) 2 else 1 },
            { it.coef },
            { it.name }
        ))

    /** 自动换图的下一站：只在普通小区里找（新手村不进自动轮转） */
    private fun nextCommunity(): CommunityInfo? =
        sortedCommunities()
            .filter { !it.newbie && communityCleared(it) < it.households }
            .firstOrNull()

    private suspend fun openFirstBuilding() {
        val first = buildings.firstOrNull { buildingCleared(browseComm, it) < it.households } ?: return
        openBuilding(first.name, first.households)
    }

    /**
     * 自动推进（Compose 心跳里调）：
     *  - 小地图（楼）清空 → 自动换本小区下一栋；
     *  - 大地图（小区）清空 → 按难度从低到高自动换下一个小区，并直接开打；
     *  - 全部大地图清空且开了自动升难度 → 升一档。
     */
    suspend fun autoAdvance() {
        if (loading) return
        // 关闭自动战斗＝整场暂停，自动换图也跟着停，避免锁屏状态下乱切图
        if (!auto) return
        // 打输了：本小区进度归零，回到第一个小地图（第一栋）的第一关卡
        if (pendingRestart && cooldown <= 0.0) {
            restartCommunity()
            return
        }
        // 全部大地图清空 → 自动升难度
        if (save.autoDifficulty && diff.next() != null && allMapsCleared()) {
            applyDifficulty(diff.next()!!)
            return
        }
        if (!save.autoSwitch) return
        if (comm.isBlank() || bld.isBlank()) return
        if (rooms.isEmpty() || mob != null || clearedCount() < rooms.size) return

        // 自动换楼只认战斗所在地：用户可能正在别的图浏览，先把楼栋清单换回战斗小区
        if (browseComm != comm) {
            browseComm = comm
            buildings = runCatching { repo.buildings(comm) }.getOrDefault(emptyList())
        }

        val nextBld = buildings.firstOrNull { buildingCleared(comm, it) < it.households }
        if (nextBld != null) {
            // 自动换楼只换「打哪栋」，不把界面从大地图/小地图踢到关卡页：停在用户原来的层级
            val view = mapView
            addLog("${bld} 已清空，自动换到 ${nextBld.name}。")
            openBuilding(nextBld.name, nextBld.households)
            mapView = view
            return
        }
        val nextComm = nextCommunity()
        if (nextComm != null) {
            val view = mapView
            addLog("${comm} 已清空，自动切到 ${nextComm.name}（难度 ${String.format("%.1f", nextComm.coef)}×，用暖率 ${String.format("%.1f", nextComm.warmRate * 100)}%）。")
            loadBuildings(nextComm.name)
            openFirstBuilding()
            // 原来在大地图就留在大地图（小地图同理），关卡页不主动弹出
            mapView = view
            return
        }
        if (comm == NewbieVillage.NAME) addLog("新手村 10 区已全部清空。")
        else if (!allMapsCleared()) addLog("没有可自动切换的小区了，先回大地图看看。")
    }

    // ─── 操作 ──────────────────────────────────────────────────────

    /** 自动战斗开关：开着就挂常驻前台服务（锁屏/后台不暂停），关掉就收掉，通知栏不留残渣 */
    fun setAutoBattle(v: Boolean) {
        auto = v
        save.autoBattle = v
        runCatching { if (v) GamePushService.start(ctx) else GamePushService.stop(ctx) }
        addLog(if (v) "自动战斗：开（锁屏、切后台照打）。" else "自动战斗：关（整场暂停）。")
        bump(); persist()
    }

    fun levelUp(): Boolean {
        val cost = Stats.levelCost(save.level)
        if (save.points < cost) return false
        save.points -= cost
        save.level++
        invalidatePanel()
        playerHp = panel().hp
        addLog("值班等级提升到 Lv${save.level}。")
        // 每升 2 级 +1 技能点；到 5 / 10 / 15 / 20 级解锁对应技能（技能点 = floor(等级/2) 现算，不另存）
        val lv = save.level
        if (lv % Skills.POINT_EVERY == 0) addLog("升到 Lv$lv：获得 1 技能点（可用 ${Skills.available(lv, save.skills)} 点）。")
        for (d in Skills.LIST) if (d.unlockLevel == lv) addLog("解锁技能：${d.name}（成长页 · 技能 里学习）。")
        bump(); persist()
        return true
    }

    // ─── 技能 ──────────────────────────────────────────────────────

    /** 当前可用技能点（总点数按等级现算：每升 2 级 +1，已用 = 各技能等级之和） */
    fun skillPoints(): Int = Skills.available(save.level, save.skills)

    /**
     * 学习 / 升级技能：花 1 技能点 +1 级。
     * 需要已到解锁等级（5 / 10 / 15 / 20）、还有可用技能点、且没到上限（护体神盾 10 级 = 50% 封顶）。
     */
    fun upgradeSkill(def: SkillDef): Boolean {
        if (!Skills.canUpgrade(def, save.level, save.skills)) return false
        val next = Skills.levelOf(save.skills, def.name) + 1
        save.skills[def.name] = next
        // 基础剑术加的是面板攻（会带一点战力锚）→ 作废面板/锚缓存；其它三个在战斗结算里现读
        if (def.name == Skills.ATK) invalidatePanel()
        addLog("${def.name} 升到 Lv$next：${Skills.effectText(def.name, next)}。")
        bump(); persist()
        return true
    }

    fun upgrade(g: Gear): Boolean {
        if (g.level >= 15) return false
        val cost = g.upgradeCost()
        if (save.points < cost) return false
        save.points -= cost
        g.level++
        invalidatePanel()
        bump(); persist()
        return true
    }

    fun equip(g: Gear) {
        val oldHp = panel().hp
        val ratio = if (oldHp > 0.0) (playerHp / oldHp).coerceIn(0.0, 1.0) else 1.0
        val slot = g.slot.name
        val old = save.equipped[slot]
        save.equipped[slot] = g
        save.bag.remove(g)
        if (old != null) save.bag.add(old)
        invalidatePanel()
        // 换装不回满血：按换装前的血量百分比换算到新上限（和切 Key 档同口径，不能拿来回血）
        val newHp = panel().hp
        if (playerHp > 0.0) playerHp = (ratio * newHp).coerceIn(1.0, newHp)
        runAutoSmelt()
        bump(); persist()
    }

    fun unequip(slotName: String) {
        val g = save.equipped[slotName] ?: return
        val oldHp = panel().hp
        val ratio = if (oldHp > 0.0) (playerHp / oldHp).coerceIn(0.0, 1.0) else 1.0
        save.equipped.remove(slotName)
        if (save.bag.size >= save.bagCap) { save.points += g.score() * 0.04 } else save.bag.add(g)
        invalidatePanel()
        val newHp = panel().hp
        if (playerHp > 0.0) playerHp = (ratio * newHp).coerceIn(1.0, newHp)
        bump(); persist()
    }

    /** 背包扩容：+10 格，第一次 20、第二次 40、第三次 80……每次翻倍，最多 400 格 */
    fun expandBag(): Boolean {
        if (!save.canExpandBag()) return false
        val cost = save.bagExpandCost
        if (save.points < cost) return false
        save.points -= cost
        save.bagUp++
        addLog("背包扩容到 ${save.bagCap} 格（-${fmt(cost)} 值班点）。")
        bump(); persist()
        return true
    }

    fun salvage(g: Gear) {
        if (save.bag.remove(g)) save.points += max(10.0, g.score() * 0.05)
        bump(); persist()
    }

    fun salvageAll() {
        var sum = 0.0
        for (g in save.bag) sum += max(10.0, g.score() * 0.05)
        save.points += sum
        save.bag.clear()
        addLog("熔掉整包装备，+${fmt(sum)} 值班点。")
        bump(); persist()
    }

    fun prestige(): Boolean {
        val gain = Stats.prestigeGain(save.seasonCleared())
        if (gain <= 0) return false
        save.prestiges += gain
        save.level = 1
        save.points = 0.0
        save.season++
        save.seasonClear = 0
        save.difficulty = 0            // 换季回到「简单」，难度从头再爬
        save.cleared.clear()
        save.equipped.clear()
        save.bag.clear()
        save.skills.clear()            // 技能跟等级一起清零重练（等级回 Lv1，技能点自然归 0）
        save.killed = 0
        save.lastComm = ""
        save.lastBld = ""
        clearFightState()
        addLog("交季完成：进入第 ${save.season} 季，威望 +${gain}，全局属性 +${gain * 15}%；全局难度重置为「简单」，地图、装备与技能重新开始。")
        bump(); persist()
        return true
    }

    fun resetAll() {
        GameSave.reset(ctx, slot)
        // 内存里这份存档也要整体回到默认值，不然旧开关 / 旧战位 / 旧筛选会在下一次存盘时又写回去
        save.resetToDefaults()
        clearFightState()
        auto = save.autoBattle
        runCatching { if (auto) GamePushService.start(ctx) else GamePushService.stop(ctx) }
        logs = emptyList()
        addLog("存档已清空。")
        bump(); persist()
    }

    /** 清掉战斗运行态并把面板 / 进度缓存作废（换季、清档共用） */
    private fun clearFightState() {
        comm = ""; browseComm = ""; bld = ""; households = 0; coef = 1.0; commRate = 1.0
        mapView = 0
        rooms = emptyList(); mob = null; mobHp = 0.0; mobHpCap = 0.0
        playerHp = 0.0; cooldown = 0.0; atkTimer = 0.0; mobTimer = 0.0; pendingRestart = false
        invalidatePanel(); invalidateCleared()
    }

    private fun settleOffline() {
        val now = System.currentTimeMillis()
        val last = save.lastSeen
        if (last <= 0L || now <= last) return
        val gap = now - last
        if (gap < 60_000L) return
        val hours = min(gap / 3_600_000.0, 8.0)
        // 离线结算也按满倍率放大（用户口径：离线也乘满 N，不做 min(N,5) 之类的折半）
        val gain = idleRate() * hours * 3600.0 * 0.6 * speed
        if (gain <= 0.0) return
        save.points += gain
        val spTxt = if (speed > 1) "（×${speed} 加速）" else ""
        offlineNote = "离线 ${String.format("%.1f", hours)} 小时$spTxt，换热站值守收益 +${fmt(gain)} 值班点"
    }

    fun addLog(line: String) {
        val list = ArrayList(logs)
        list.add(0, line)
        logs = if (list.size > 12) list.subList(0, 12) else list
        bump()
    }

    fun persist() = GameSave.save(ctx, save, slot)

    companion object {
        @Volatile private var shared: GameEngine? = null

        /** 进程内共享实例：反复进出游戏页不会重建引擎，战斗也就不会被打断 */
        fun get(ctx: Context): GameEngine {
            shared?.let { return it }
            return synchronized(this) {
                shared ?: GameEngine(ctx.applicationContext).also {
                    it.startLoop()
                    shared = it
                }
            }
        }

        fun fmt(v: Double): String = when {
            v >= 1e12 -> String.format("%.2f万亿", v / 1e12)
            v >= 1e8 -> String.format("%.2f亿", v / 1e8)
            v >= 1e4 -> String.format("%.2f万", v / 1e4)
            v >= 1000 -> String.format("%.0f", v)
            else -> String.format("%.1f", v)
        }
    }
}
