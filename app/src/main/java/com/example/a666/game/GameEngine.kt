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
    val boss: Boolean = false
) {
    /** 用暖率 0~1；没有户数据时按 100% 处理，不额外加惩罚 */
    val warmRate: Double get() = if (households > 0) (warm.toDouble() / households).coerceIn(0.0, 1.0) else 1.0

    /** 小区难度：户数系数 × 用暖率系数，再加每户禁缴户 +2.0× */
    val coef: Double get() = Combat.communityCoef(households, warmRate, blocked)

    /** 整个小区只有这一个关卡，而且它就是终极关卡 → 这个大地图排到所有大地图的最后面 */
    val bossOnly: Boolean get() = boss && households <= 1
}

/** 小地图一项：一栋楼（boss = 这栋楼里有终极关卡，排在小区里最后开打） */
data class BuildingInfo(val name: String, val households: Int, val boss: Boolean = false)

/** 只读的数据源：地图与怪物全部从本机用户库现算，不写库 */
class GameRepo(ctx: Context) {
    private val dao = AppDatabase.get(ctx).userInfoDao()

    suspend fun communities(): List<CommunityInfo> =
        dao.commStatsRaw()
            .map { CommunityInfo(Sec.dec(it.name), it.n, it.b, it.w, it.b10, it.bg != 0) }
            .filter { it.name.isNotBlank() }
            .sortedBy { it.name }

    suspend fun buildings(community: String): List<BuildingInfo> =
        dao.bldStatsRaw(Sec.loc(community))
            .map { BuildingInfo(Sec.dec(it.name), it.n, it.bg != 0) }
            .filter { it.name.isNotBlank() }
            // 有终极关卡的那栋楼排在最后：终极关卡就是该小区最后一关
            .sortedWith(compareBy({ if (it.boss) 1 else 0 }, { it.name }))

    /** 一栋楼里的全部户 → 关卡列表（按单元/楼层/房号排好，进度就是「打到第几户」） */
    suspend fun rooms(community: String, building: String): List<Room> =
        dao.getRooms(community, building).map { e ->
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

/**
 * 游戏运行时：战斗、掉落、增量产出、存档。
 *
 * 引擎是进程内单例（[GameEngine.get]），自带 0.25s 心跳：只要进过一次关卡，
 * 战斗就一直跑，退到小地图 / 大地图 / App 主页都不停，只有关掉「自动战斗」才暂停。
 * 界面通过读 [rev] 感知变化。
 * 所有数值都从 [save] 现算，不缓存面板，避免升级/换装后忘了刷新。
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

    /** 授权 Key 的真实级别：决定能看到哪些功能，玩家不能自己改 */
    val licenseLevel: LicenseLevel get() = LicenseStore.state.value.level

    /** 只有「所有者」能自选角色加成级别 */
    val canPickKeyLevel: Boolean get() = KeyLevelRule.canPick(licenseLevel)

    /** 当前生效的加成级别：所有者自选的优先，其它级别一律跟随授权级别 */
    val activeLevel: LicenseLevel get() = KeyLevelRule.active(licenseLevel, save.keyLevelCode)

    /** Key 级别带来的角色属性倍率：基础 1.0、标准 1.2、专业 1.5、内测 2.0、开发者 3.0、所有者 5.0 */
    val levelMult: Double get() = activeLevel.statMultiplier()
    val levelLabel: String get() = activeLevel.label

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
    var auto by mutableStateOf(true)
    var logs by mutableStateOf<List<String>>(emptyList())
    var offlineNote by mutableStateOf("")
    var loading by mutableStateOf(false)

    private var atkTimer = 0.0
    private var mobTimer = 0.0
    /** 冷却结束后要自动重进当前关 */
    private var pendingReenter = false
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
                runCatching { tick(dt); autoAdvance() }
                if (now - lastSave > 15_000) { lastSave = now; runCatching { persist() } }
            }
        }
    }

    /** 心跳缺席的那段时间：按离线挂机的六折收益补值班点，并记一条提示 */
    private fun catchUpIdle(seconds: Double) {
        if (seconds <= 0.0) return
        val gain = idleRate() * seconds * 0.6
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
        if (communities.isEmpty()) communities = runCatching { repo.communities() }.getOrDefault(emptyList())
        if (communities.none { it.name == c }) return
        loading = true; bump()
        val bl = runCatching { repo.buildings(c) }.getOrDefault(emptyList())
        val info = bl.firstOrNull { it.name == b } ?: return
        buildings = bl
        browseComm = c
        comm = c
        bld = b
        households = info.households
        val civ = communities.firstOrNull { it.name == c }
        commRate = civ?.warmRate ?: 1.0
        coef = Combat.communityCoef(info.households, commRate, civ?.blocked ?: 0)
        rooms = runCatching { repo.rooms(c, b) }.getOrDefault(emptyList())
        loading = false
        if (rooms.isEmpty()) return
        playerHp = panel().hp
        cooldown = 0.0
        atkTimer = 0.0
        mobTimer = 1.5
        pendingReenter = false; pendingRestart = false
        mapView = 2
        addLog("回到 ${c} · ${b}，接着打第 ${clearedCount() + 1} 户。")
        spawnNext()
        bump()
    }

    // ─── 面板 / 进度 ───────────────────────────────────────────────

    fun panel(): Panel = Stats.panel(save.level, save.equipped.values.toList(), save.prestiges, levelMult)

    /** 当前玩家锚（等级锚 × 战力锚），界面上展示用 */
    fun anchor(): Stats.Anchor = Stats.anchor(panel(), save.level, save.prestiges, levelMult)

    fun idleRate(): Double = 0.6 * (1.0 + save.killed * 0.8).pow(0.5)

    fun clearedCount(): Int = save.clearedOf("$comm|$bld")

    fun currentRoom(): Room? {
        val idx = clearedCount()
        return rooms.getOrNull(idx)
    }

    fun progressOf(community: String, building: String): Pair<Int, Int> =
        save.clearedOf("$community|$building") to 0

    fun communityCleared(c: CommunityInfo): Int =
        // 小区进度：该小区所有楼加起来（只算存档里有的键，避免读库）
        save.cleared.keys.filter { it.startsWith("${c.name}|") }.sumOf { save.cleared[it] ?: 0 }

    fun buildingCleared(community: String, b: BuildingInfo): Int = save.clearedOf("$community|${b.name}")

    // ─── 载入地图 ──────────────────────────────────────────────────

    suspend fun loadCommunities() {
        loading = true; bump()
        communities = runCatching { repo.communities() }.getOrDefault(emptyList())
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

    suspend fun openBuilding(building: String, total: Int) {
        if (browseComm.isNotBlank()) comm = browseComm
        bld = building
        households = total
        val civ = communities.firstOrNull { it.name == comm }
        commRate = civ?.warmRate ?: 1.0
        // 小区难度 = 户数系数 × 用暖率系数 + 每户禁缴户 +2.0×（用暖率越低、禁缴户越多越难）
        coef = Combat.communityCoef(total, commRate, civ?.blocked ?: 0)
        loading = true; bump()
        rooms = runCatching { repo.rooms(comm, building) }.getOrDefault(emptyList())
        loading = false
        playerHp = panel().hp
        cooldown = 0.0
        atkTimer = 0.0
        mobTimer = 1.5
        pendingReenter = false; pendingRestart = false
        mapView = 2
        save.lastComm = comm
        save.lastBld = building
        addLog("进入 ${comm} · ${building}，共 ${rooms.size} 户。")
        spawnNext()
        bump()
    }

    /** 出楼看小地图：只切界面层级，当前这一户的战斗继续跑 */
    fun leaveBuilding() {
        mapView = 1
        bump()
    }

    private fun spawnNext() {
        val idx = clearedCount()
        val room = rooms.getOrNull(idx)
        if (room == null) {
            mob = null
            mobHp = 0.0
            mobHpCap = 0.0
            addLog("本楼已全部清空。")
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

    /** 失败后自动重进当前关（怪物重新随机） */
    private fun reenterCurrent() {
        val room = rooms.getOrNull(clearedCount()) ?: return
        enterRoom(room)
    }

    /**
     * 关卡失败：只把这个小区本轮进度归零（其他小区不动），
     * 然后从该小区第一个小地图（第一栋楼）的第一个关卡重新开始，界面层级保持用户原来看的那一层。
     */
    private suspend fun restartCommunity() {
        pendingRestart = false
        pendingReenter = false
        val c = comm
        if (c.isBlank()) return
        save.cleared.keys.removeIf { it.startsWith("$c|") }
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
        addLog("$c 从头重打：本轮已清归零，从 ${first.name} 第 1 户开始。")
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

        if (cooldown > 0.0) {
            cooldown = max(0.0, cooldown - dt)
            if (cooldown <= 0.0 && pendingReenter) {
                pendingReenter = false
                // 失败要走「整个小区从头重打」，交给 autoAdvance（suspend，能读楼栋表）处理
                if (!pendingRestart) reenterCurrent()
            }
            bump(); return
        }
        val m = mob ?: run { bump(); return }

        playerHp = min(p.hp, playerHp + p.hp * 0.02 * dt)

        atkTimer -= dt
        if (atkTimer <= 0.0) {
            atkTimer = 1.0 / p.spd
            strike(p, m)
        }
        if (mob == null) { bump(); return }

        mobTimer -= dt
        if (mobTimer <= 0.0) {
            mobTimer = 1.7
            // 防御减伤封顶 45%：装备防御再高也不会把怪物打成挠痒痒
            val cut = (p.def * 0.35 / m.atk).coerceIn(0.0, 0.45)
            val raw = max(1.0, m.atk * (1.0 - cut))
            playerHp -= raw
            if (playerHp <= 0.0) {
                playerHp = p.hp
                // 失败：这个小区本轮白打，冷却 1 秒后回到第一个小地图（第一栋）的第一关卡重新开始
                cooldown = 1.0
                pendingReenter = true
                pendingRestart = true
                addLog("被 ${m.label} ${m.kind.iface} 打倒，${comm} 本轮进度作废，1 秒后从第一栋的第一户重新开始。")
            }
        }
        bump()
    }

    /** 手动补一刀（点击） */
    fun tap() {
        val m = mob ?: return
        if (cooldown > 0.0) return
        strike(panel(), m)
        bump()
    }

    private fun strike(p: Panel, m: Mob) {
        val crit = rnd.nextDouble() * 100.0 < p.crit
        val dmg = p.atk * (if (crit) 1.7 else 1.0)
        mobHp -= dmg
        if (mobHp <= 0.0) win(m)
    }

    private fun win(m: Mob) {
        val key = "$comm|$bld"
        val idx = clearedCount()
        save.cleared[key] = idx + 1
        save.life++          // 累计通关：跨难度、跨季度
        save.seasonClear++   // 本季通关：交季时归零
        save.points += m.reward
        save.killed++
        save.battles++
        if (m.tier.mult >= 5.0 || m.variant.ordinal >= 3) {
            addLog("拿下 ${m.label} ${m.kind.iface}，+${fmt(m.reward)} 值班点。")
        }
        if (save.bestLabel.isBlank()) save.bestLabel = m.label
        if (rnd.nextDouble() < m.itemChance) drop(m)
        spawnNext()
    }

    private fun drop(m: Mob) {
        val g = GearFactory.make(m.kind, m.tier, m.variant, m.scale, rnd, diff)
        addLog("掉落【${g.quality.label}】${g.name}")
        val old = save.equipped[g.slot.name]
        if (old == null || g.score() > old.score()) {
            if (old != null) pushBag(old)
            save.equipped[g.slot.name] = g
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

    /** 所有大地图（小区）是否都已清空 */
    fun allMapsCleared(): Boolean {
        if (communities.isEmpty()) return false
        val need = communities.sumOf { it.households }
        if (need <= 0) return false
        return communities.sumOf { communityCleared(it) } >= need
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
     * 普通小区按难度从低到高；「有且仅有一个关卡、且它就是终极关卡」的小区排到所有大地图的最后面。
     */
    fun sortedCommunities(): List<CommunityInfo> =
        communities.sortedWith(compareBy({ if (it.bossOnly) 1 else 0 }, { it.coef }, { it.name }))

    private fun nextCommunity(): CommunityInfo? =
        sortedCommunities()
            .filter { communityCleared(it) < it.households }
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
        if (!allMapsCleared()) addLog("没有可自动切换的小区了，先回大地图看看。")
    }

    // ─── 操作 ──────────────────────────────────────────────────────

    /** 自动战斗开关：开着就挂常驻前台服务（锁屏/后台不暂停），关掉就收掉，通知栏不留残渣 */
    fun setAutoBattle(v: Boolean) {
        auto = v
        runCatching { if (v) GamePushService.start(ctx) else GamePushService.stop(ctx) }
        addLog(if (v) "自动战斗：开（锁屏、切后台照打）。" else "自动战斗：关（整场暂停）。")
        bump()
    }

    fun levelUp(): Boolean {
        val cost = Stats.levelCost(save.level)
        if (save.points < cost) return false
        save.points -= cost
        save.level++
        playerHp = panel().hp
        addLog("值班等级提升到 Lv${save.level}。")
        bump(); persist()
        return true
    }

    fun upgrade(g: Gear): Boolean {
        if (g.level >= 15) return false
        val cost = g.upgradeCost()
        if (save.points < cost) return false
        save.points -= cost
        g.level++
        bump(); persist()
        return true
    }

    fun equip(g: Gear) {
        val slot = g.slot.name
        val old = save.equipped[slot]
        save.equipped[slot] = g
        save.bag.remove(g)
        if (old != null) save.bag.add(old)
        playerHp = panel().hp
        runAutoSmelt()
        bump(); persist()
    }

    fun unequip(slotName: String) {
        val g = save.equipped.remove(slotName) ?: return
        if (save.bag.size >= save.bagCap) { save.points += g.score() * 0.04 } else save.bag.add(g)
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
        save.killed = 0
        rooms = emptyList(); mob = null; bld = ""
        addLog("交季完成：进入第 ${save.season} 季，威望 +${gain}，全局属性 +${gain * 15}%；全局难度重置为「简单」，地图与装备重新开始。")
        bump(); persist()
        return true
    }

    fun resetAll() {
        GameSave.reset(ctx, slot)
        save.points = 0.0; save.level = 1; save.season = 1; save.prestiges = 0
        save.killed = 0; save.battles = 0; save.bestLabel = ""
        save.life = 0; save.seasonClear = 0
        save.difficulty = 0; save.bagUp = 0
        save.equipped.clear(); save.bag.clear(); save.cleared.clear()
        rooms = emptyList(); mob = null; bld = ""
        addLog("存档已清空。")
        bump(); persist()
    }

    private fun settleOffline() {
        val now = System.currentTimeMillis()
        val last = save.lastSeen
        if (last <= 0L || now <= last) return
        val gap = now - last
        if (gap < 60_000L) return
        val hours = min(gap / 3_600_000.0, 8.0)
        val gain = idleRate() * hours * 3600.0 * 0.6
        if (gain <= 0.0) return
        save.points += gain
        offlineNote = "离线 ${String.format("%.1f", hours)} 小时，换热站值守收益 +${fmt(gain)} 值班点"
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
