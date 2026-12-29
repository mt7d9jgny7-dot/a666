package com.example.a666.game

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.a666.data.AppDatabase
import com.example.a666.data.Sec
import com.example.a666.data.SeasonStack
import com.example.a666.license.LicenseStore
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/** 大地图一项：一个小区 */
data class CommunityInfo(val name: String, val households: Int, val buildings: Int)

/** 小地图一项：一栋楼 */
data class BuildingInfo(val name: String, val households: Int)

/** 只读的数据源：地图与怪物全部从本机用户库现算，不写库 */
class GameRepo(ctx: Context) {
    private val dao = AppDatabase.get(ctx).userInfoDao()

    suspend fun communities(): List<CommunityInfo> =
        dao.commStatsRaw()
            .map { CommunityInfo(Sec.dec(it.name), it.n, it.b) }
            .filter { it.name.isNotBlank() }
            .sortedBy { it.name }

    suspend fun buildings(community: String): List<BuildingInfo> =
        dao.bldStatsRaw(Sec.loc(community))
            .map { BuildingInfo(Sec.dec(it.name), it.n) }
            .filter { it.name.isNotBlank() }
            .sortedBy { it.name }

    /** 一栋楼里的全部户 → 关卡列表（按单元/楼层/房号排好，进度就是「打到第几户」） */
    suspend fun rooms(community: String, building: String): List<Room> =
        dao.getRooms(community, building).map { e ->
            val kind = Combat.kindOf(
                e.stateCode,
                SeasonStack.bitAt(e.season, 1),
                runCatching { Sec.dec(e.curStatus) }.getOrDefault("")
            )
            val area = if (e.heatArea > 0.0) e.heatArea else e.buildArea
            Room(
                roomKey = "$community|$building|${e.unit}|${e.roomNo}",
                unit = e.unit,
                floor = e.floor,
                roomNo = e.roomNo,
                area = area,
                kind = kind
            )
        }
}

/**
 * 游戏运行时：战斗、掉落、增量产出、存档。
 *
 * Compose 侧每 0.25s 调一次 [tick]；界面通过读 [rev] 感知变化。
 * 所有数值都从 [save] 现算，不缓存面板，避免升级/换装后忘了刷新。
 */
class GameEngine(private val ctx: Context) {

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

    /** Key 级别带来的角色属性倍率：基础 1.0、标准 1.2、专业 1.5、内测 2.0、开发者 3.0、所有者 5.0 */
    val levelMult: Double = LicenseStore.state.value.level.statMultiplier()
    val levelLabel: String = LicenseStore.state.value.level.label

    /** 变化计数器：界面读它来触发重组（内部写，外部只读） */
    var rev by mutableStateOf(0)

    var communities by mutableStateOf<List<CommunityInfo>>(emptyList())
    var buildings by mutableStateOf<List<BuildingInfo>>(emptyList())
    var rooms by mutableStateOf<List<Room>>(emptyList())
    var comm by mutableStateOf("")
    var bld by mutableStateOf("")
    var households by mutableStateOf(0)
    var coef by mutableStateOf(1.0)
    var mob by mutableStateOf<Mob?>(null)
    var mobHp by mutableStateOf(0.0)
    /** 当前这一户的有效血量上限：连败会逐次破防，最低到原上限的 50% */
    var mobHpCap by mutableStateOf(0.0)
    var playerHp by mutableStateOf(0.0)
    var cooldown by mutableStateOf(0.0)
    var auto by mutableStateOf(true)
    var logs by mutableStateOf<List<String>>(emptyList())
    var offlineNote by mutableStateOf("")
    var loading by mutableStateOf(false)

    private var atkTimer = 0.0
    private var mobTimer = 0.0

    private fun bump() { rev++ }

    init {
        settleOffline()
        save.lastSeen = System.currentTimeMillis()
        GameSave.save(ctx, save, slot)
    }

    // ─── 面板 / 进度 ───────────────────────────────────────────────

    fun panel(): Panel = Stats.panel(save.level, save.equipped.values.toList(), save.prestiges, levelMult)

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

    fun buildingCleared(b: BuildingInfo): Int = save.clearedOf("${comm}|${b.name}")

    // ─── 载入地图 ──────────────────────────────────────────────────

    suspend fun loadCommunities() {
        loading = true; bump()
        communities = runCatching { repo.communities() }.getOrDefault(emptyList())
        loading = false; bump()
    }

    suspend fun loadBuildings(community: String) {
        comm = community; bld = ""; mob = null; rooms = emptyList()
        loading = true; bump()
        buildings = runCatching { repo.buildings(community) }.getOrDefault(emptyList())
        loading = false; bump()
    }

    suspend fun openBuilding(building: String, total: Int) {
        bld = building
        households = total
        coef = Combat.communityCoef(total)
        loading = true; bump()
        rooms = runCatching { repo.rooms(comm, building) }.getOrDefault(emptyList())
        loading = false
        playerHp = panel().hp
        cooldown = 0.0
        atkTimer = 0.0
        mobTimer = 1.5
        addLog("进入 ${comm} · ${building}，共 ${rooms.size} 户。")
        spawnNext()
        bump()
    }

    /** 出楼：回到小地图 */
    fun leaveBuilding() {
        bld = ""; rooms = emptyList(); mob = null; mobHp = 0.0; mobHpCap = 0.0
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
        val m = Combat.mobOf(room, coef, save.season)
        mob = m
        mobHpCap = m.hpMax
        mobHp = m.hpMax
        mobTimer = 1.5
        atkTimer = 0.0
        if (m.tier.mult >= 5.0) addLog("遇到 ${m.label} ${m.kind.iface}，压力不小。")
    }

    // ─── 每帧 ──────────────────────────────────────────────────────

    fun tick(dt: Double) {
        if (dt <= 0.0) return
        save.points += idleRate() * dt
        val p = panel()
        if (playerHp <= 0.0) playerHp = p.hp

        if (cooldown > 0.0) { cooldown = max(0.0, cooldown - dt); bump(); return }
        val m = mob ?: run { bump(); return }

        playerHp = min(p.hp, playerHp + p.hp * 0.02 * dt)

        atkTimer -= dt
        if (auto && atkTimer <= 0.0) {
            atkTimer = 1.0 / p.spd
            strike(p, m)
        }
        if (mob == null) { bump(); return }

        mobTimer -= dt
        if (mobTimer <= 0.0) {
            mobTimer = 1.7
            val raw = max(1.0, m.atk - p.def * 0.35)
            playerHp -= raw
            if (playerHp <= 0.0) {
                playerHp = p.hp
                // 连败破防：这一户每被打倒一次，有效血量降到 85%，最低到原上限的 50%
                val capped = max(m.hpMax * 0.5, mobHpCap * 0.85)
                val broken = mobHpCap > m.hpMax * 0.5 + 1e-6
                mobHpCap = capped
                mobHp = capped
                cooldown = 6.0
                addLog(if (broken) "被 ${m.label} ${m.kind.iface} 打倒，6 秒后重来（破防，这户血量降到 ${fmt(capped)}）。"
                else "被 ${m.label} ${m.kind.iface} 打倒，6 秒后重来（这户已破防到底，换个户或升级再来）。")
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
        val g = GearFactory.make(m.kind, m.tier, m.variant, m.scale, rnd)
        addLog("掉落【${g.quality.label}】${g.name}")
        val old = save.equipped[g.slot.name]
        if (old == null || g.score() > old.score()) {
            if (old != null) pushBag(old)
            save.equipped[g.slot.name] = g
            if (old != null) addLog("  换下 ${old.name}，已放进背包。")
        } else {
            pushBag(g)
        }
        if (save.bag.size > 60) {
            val worst = save.bag.minByOrNull { it.score() } ?: return
            save.bag.remove(worst)
            save.points += worst.score() * 0.04
            addLog("背包超重，自动熔掉 ${worst.name}。")
        }
    }

    private fun pushBag(g: Gear) {
        if (save.bag.size >= 60) {
            val worst = save.bag.minByOrNull { it.score() }
            if (worst != null && worst.score() < g.score()) save.bag.remove(worst)
            else { save.points += g.score() * 0.04; return }
        }
        save.bag.add(g)
    }

    // ─── 操作 ──────────────────────────────────────────────────────

    fun setAutoBattle(v: Boolean) { auto = v; bump() }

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
        bump(); persist()
    }

    fun unequip(slotName: String) {
        val g = save.equipped.remove(slotName) ?: return
        if (save.bag.size >= 60) { save.points += g.score() * 0.04 } else save.bag.add(g)
        bump(); persist()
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
        val gain = Stats.prestigeGain(save.totalCleared())
        if (gain <= 0) return false
        save.prestiges += gain
        save.level = 1
        save.points = 0.0
        save.season++
        save.cleared.clear()
        save.equipped.clear()
        save.bag.clear()
        save.killed = 0
        rooms = emptyList(); mob = null; bld = ""
        addLog("交季完成：威望 +${gain}，全局属性 +${gain * 15}%，地图与装备重新开始。")
        bump(); persist()
        return true
    }

    fun resetAll() {
        GameSave.reset(ctx, slot)
        save.points = 0.0; save.level = 1; save.season = 1; save.prestiges = 0
        save.killed = 0; save.battles = 0; save.bestLabel = ""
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
        fun fmt(v: Double): String = when {
            v >= 1e12 -> String.format("%.2f万亿", v / 1e12)
            v >= 1e8 -> String.format("%.2f亿", v / 1e8)
            v >= 1e4 -> String.format("%.2f万", v / 1e4)
            v >= 1000 -> String.format("%.0f", v)
            else -> String.format("%.1f", v)
        }
    }
}
