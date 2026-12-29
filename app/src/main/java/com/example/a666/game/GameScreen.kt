package com.example.a666.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 供暖大冒险（纯文字冒险 + 放置增量）。
 *
 * 地图来自本机用户库：小区 = 大地图、大楼 = 小地图、房间 = 关卡；
 * 关卡里的怪物就是这一户（用暖户 / 未用暖户 / 上年用今年未用 / 禁止缴费户），
 * 级别与变体按既定概率抽取，属性按级别倍率 × 小区规模系数放大，付了钱的户好打，禁缴户最难。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val engine = remember { GameEngine(ctx) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }

    // 首次进入拉小区清单（只做一次 GROUP BY，不读全表）
    LaunchedEffect(Unit) {
        if (engine.communities.isEmpty()) engine.loadCommunities()
    }
    // 战斗心跳：0.25s 一次；离开页面就停
    LaunchedEffect(Unit) {
        var last = System.currentTimeMillis()
        while (true) {
            delay(250)
            val now = System.currentTimeMillis()
            engine.tick((now - last) / 1000.0)
            engine.autoAdvance()
            last = now
        }
    }
    // 每 15s 落一次盘；退出页面再存一次
    LaunchedEffect(Unit) {
        while (true) { delay(15_000); engine.persist() }
    }
    DisposableEffect(Unit) {
        onDispose { engine.persist() }
    }
    // 返回键：先退楼层，再退小区，最后交还给导航
    BackHandler(enabled = engine.bld.isNotBlank() || engine.comm.isNotBlank()) {
        if (engine.bld.isNotBlank()) engine.leaveBuilding()
        else if (engine.comm.isNotBlank()) { engine.comm = ""; engine.buildings = emptyList() }
    }

    // 读一次 rev，让界面跟着引擎心跳重组
    val rev = engine.rev

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("供暖大冒险", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { engine.persist(); nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 10.dp)
        ) {
            StatusBar(engine)
            TabBar(tab) { tab = it }
            Spacer(Modifier.height(6.dp))
            when (tab) {
                0 -> MapTab(engine, scope)
                1 -> FightTab(engine)
                2 -> GearTab(engine)
                else -> GrowthTab(engine)
            }
        }
    }
}

// ─── 顶栏状态 ─────────────────────────────────────────────────────

@Composable
private fun StatusBar(engine: GameEngine) {
    val p = engine.panel()
    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(engine.playerName, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                Text("Lv${engine.save.level}", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(8.dp))
                Text(
                    "值班点 ${GameEngine.fmt(engine.save.points)}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Text("挂机 +${String.format("%.1f", engine.idleRate())}/s", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "攻 ${p.atk.roundToInt()}  ·  血 ${p.hp.roundToInt()}  ·  防 ${p.def.roundToInt()}  ·  暴击 ${String.format("%.1f", p.crit)}%  ·  攻速 ${String.format("%.2f", p.spd)}/s",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (engine.save.prestiges > 0) {
                Text(
                    "威望 ×${engine.save.prestiges}（全局 +${engine.save.prestiges * 15}%）· 第 ${engine.save.season} 季",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            if (engine.levelMult > 1.0) {
                Text(
                    "Key 级别加成 ×${String.format("%.1f", engine.levelMult)}（${engine.levelLabel}）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            Text(
                "全局难度 ${engine.diff.label} ×${String.format("%.1f", engine.diff.mult)}" +
                    " · 自动换图${if (engine.save.autoSwitch) "开" else "关"}" +
                    " · 自动熔炼${if (engine.save.autoSmelt) "开" else "关"}" +
                    " · 自动升难度${if (engine.save.autoDifficulty) "开" else "关"}",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
            )
            if (engine.offlineNote.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(engine.offlineNote, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun TabBar(current: Int, onPick: (Int) -> Unit) {
    val names = listOf("地图", "战斗", "装备", "成长")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        names.forEachIndexed { i, n ->
            val on = i == current
            Box(
                Modifier
                    .weight(1f)
                    .background(
                        if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(10.dp)
                    )
                    .clickable { onPick(i) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    n, fontSize = 13.sp,
                    color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
}

private fun progressColor(f: Double): Float = f.coerceIn(0.0, 1.0).toFloat()

@Composable
private fun MiniBar(fraction: Double, color: Color) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(5.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))
    ) {
        val f = progressColor(fraction)
        if (f > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(f)
                    .height(5.dp)
                    .background(color, RoundedCornerShape(3.dp))
            )
        }
    }
}

// ─── 小控件 ───────────────────────────────────────────────────────

/** 可点的小胶囊：选中用底色淡填充，未选用灰底 */
@Composable
private fun Chip(text: String, on: Boolean, tint: Color? = null, onClick: () -> Unit) {
    val base = tint ?: MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .background(
                if (on) base.copy(alpha = 0.20f) else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(9.dp)
            )
            .clickable { onClick() }
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = 12.sp,
            color = if (on) base else MaterialTheme.colorScheme.outline,
            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

/** 「开关」行：整行可点，右侧显示开/关 */
@Composable
private fun SwitchRow(label: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (sub.isNotBlank()) Text(sub, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
        }
        Box(
            Modifier
                .background(
                    if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(9.dp)
                )
                .padding(horizontal = 12.dp, vertical = 5.dp)
        ) {
            Text(
                if (checked) "开" else "关", fontSize = 12.sp,
                color = if (checked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ─── 地图 ─────────────────────────────────────────────────────────

@Composable
private fun MapTab(engine: GameEngine, scope: kotlinx.coroutines.CoroutineScope) {
    when {
        engine.comm.isBlank() -> CommunityList(engine, scope)
        engine.bld.isBlank() -> BuildingList(engine, scope)
        else -> RoomList(engine)
    }
}

@Composable
private fun CommunityList(engine: GameEngine, scope: kotlinx.coroutines.CoroutineScope) {
    if (engine.loading && engine.communities.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) {
            Text("正在读用户库…", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
        }
        return
    }
    if (engine.communities.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "用户库里还没有小区数据。\n先在「数据导入」导入采暖用户信息表，再回来开局。",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.outline
            )
        }
        return
    }
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            SwitchRow(
                "自动换图",
                "大楼清空自动换下一栋；小区清空按难度从低到高换下一个小区，并直接开打",
                engine.save.autoSwitch
            ) { engine.setAutoSwitch(it) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            SwitchRow(
                "自动提升全局难度",
                "所有小区都清空后自动升一档：简单 1.0 → 标准 1.5 → 一般 2.0 → 困难 3.0 → 噩梦 5.0 → 地狱 10.0",
                engine.save.autoDifficulty
            ) { engine.setAutoDifficulty(it) }
            Text(
                "当前难度 ${engine.diff.label} ×${String.format("%.1f", engine.diff.mult)}" +
                    if (engine.allMapsCleared()) " · 所有小区已清空" else "",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.primary
            )
        }
    }
    Text(
        "大地图 · ${engine.communities.size} 个小区 / ${engine.communities.sumOf { it.buildings }} 栋楼 / ${engine.communities.sumOf { it.households }} 户 · 按难度从低到高排列",
        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(bottom = 6.dp)
    )
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(engine.communities.sortedWith(compareBy({ it.coef }, { it.name })), key = { it.name }) { c ->
            val cleared = engine.communityCleared(c)
            val frac = if (c.households > 0) cleared.toDouble() / c.households else 0.0
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                .clickable { scope.launch { engine.loadBuildings(c.name) } }) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text("难度 ${String.format("%.1f", c.coef)}×",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Text("${c.buildings} 栋楼 · ${c.households} 户 · 已清 $cleared 户",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "用暖率 ${String.format("%.1f", c.warmRate * 100)}% · 户数 ${String.format("%.1f", Combat.sizeCoef(c.households))}× × 用暖率 ${String.format("%.1f", Combat.warmCoef(c.warmRate))}×",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(5.dp))
                    MiniBar(frac, MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun BuildingList(engine: GameEngine, scope: kotlinx.coroutines.CoroutineScope) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { engine.comm = ""; engine.buildings = emptyList() }) { Text("← 小区") }
        Text(engine.comm, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${engine.buildings.size} 栋", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(engine.buildings, key = { it.name }) { b ->
            val cleared = engine.buildingCleared(b)
            val frac = if (b.households > 0) cleared.toDouble() / b.households else 0.0
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                .clickable { scope.launch { engine.openBuilding(b.name, b.households) } }) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (cleared >= b.households) "已清空" else "$cleared/${b.households}",
                            fontSize = 11.sp,
                            color = if (cleared >= b.households) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline)
                    }
                    Spacer(Modifier.height(5.dp))
                    MiniBar(frac, MaterialTheme.colorScheme.secondary)
                }
            }
        }
    }
}

@Composable
private fun RoomList(engine: GameEngine) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { engine.leaveBuilding() }) { Text("← 楼栋") }
        Text("${engine.comm} · ${engine.bld}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${engine.clearedCount()}/${engine.rooms.size}", fontSize = 11.sp,
            color = MaterialTheme.colorScheme.outline)
    }
    val idx = engine.clearedCount()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(engine.rooms.withIndex().toList(), key = { it.index }) { (i, r) ->
            val done = i < idx
            val now = i == idx
            val m = remember(r.roomKey, engine.save.season, engine.save.difficulty) {
                Combat.mobOf(r, engine.coef, engine.save.season, engine.diff.mult)
            }
            Card(
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${if (r.unit.isBlank()) "" else r.unit + "单元 "}${if (r.floor.isBlank()) "" else r.floor + "层 "}${r.roomNo}",
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${r.kind.label} · ${if (r.area > 0.0) String.format("%.0f", r.area) + "㎡" else "面积未登记"}",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                    if (done) {
                        Text("已清", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    } else {
                        Text(
                            m.label, fontSize = 11.sp,
                            color = Color(m.tier.color.toInt()),
                            fontWeight = if (now) FontWeight.Bold else FontWeight.Normal
                        )
                        if (now) {
                            Spacer(Modifier.width(6.dp))
                            Text("进行中", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

// ─── 战斗 ─────────────────────────────────────────────────────────

@Composable
private fun FightTab(engine: GameEngine) {
    val mob = engine.mob
    if (mob == null) {
        Box(Modifier.fillMaxSize().padding(30.dp), contentAlignment = Alignment.Center) {
            Text(
                if (engine.bld.isBlank()) "先在地图里挑一栋楼，再进关卡。"
                else "这栋楼已经全部清空，换一栋吧。",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.outline
            )
        }
        return
    }
    val room = engine.currentRoom()
    val p = engine.panel()

    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    room?.let { "${it.unit}单元 ${it.floor}层 ${it.roomNo}" } ?: "",
                    fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
                )
                Text(
                    "${mob.tier.label}·${mob.tier.short}${mob.variant.suffix}",
                    fontSize = 12.sp, color = Color(mob.tier.color.toInt()), fontWeight = FontWeight.Bold
                )
            }
            val area = room?.area ?: 0.0
            Text("${mob.kind.iface}（${mob.kind.label}）· 面积 ${if (area > 0.0) String.format("%.0f", area) + "㎡" else "未登记"} · 强度 ${String.format("%.1f", mob.scale)}×",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            val cap = if (engine.mobHpCap > 0.0) engine.mobHpCap else mob.hpMax
            Text("怪物血量 ${GameEngine.fmt(max(0.0, engine.mobHp))} / ${GameEngine.fmt(cap)}", fontSize = 11.5.sp)
            Spacer(Modifier.height(4.dp))
            MiniBar(engine.mobHp / cap, Color(mob.tier.color.toInt()))
            Spacer(Modifier.height(10.dp))
            Text("我方血量 ${GameEngine.fmt(engine.playerHp)} / ${GameEngine.fmt(p.hp)}", fontSize = 11.5.sp)
            Spacer(Modifier.height(4.dp))
            MiniBar(engine.playerHp / p.hp, MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(10.dp))
            Text(
                "一击 ${GameEngine.fmt(p.atk)} 伤害 · 怪物一击 ${GameEngine.fmt(mob.atk)} · 掉落率 ${(mob.itemChance * 100).roundToInt()}% · 通关奖励 ${GameEngine.fmt(mob.reward)} 值班点",
                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
            )
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { engine.tap() },
            modifier = Modifier.weight(1f).heightIn(min = 44.dp)
        ) { Text(if (engine.cooldown > 0) "撤退中 ${engine.cooldown.roundToInt()}s" else "补一刀") }
        TextButton(
            onClick = { engine.setAutoBattle(!engine.auto) },
            modifier = Modifier.weight(1f).heightIn(min = 44.dp)
        ) { Text(if (engine.auto) "自动战斗：开" else "自动战斗：关") }
    }

    Spacer(Modifier.height(8.dp))
    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(200.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("战报", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                engine.logs.forEach { l ->
                    Text(l, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp))
                }
            }
        }
    }
}

// ─── 装备 ─────────────────────────────────────────────────────────

@Composable
private fun GearTab(engine: GameEngine) {
    var bagMode by remember { mutableStateOf(true) }
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("已装备 ${engine.save.equipped.size}/18", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f))
        TextButton(onClick = { bagMode = !bagMode }) { Text(if (bagMode) "看已装备" else "看背包(${engine.save.bag.size})") }
    }

    if (!bagMode) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(Slot.values().toList(), key = { it.name }) { slot ->
                val g = engine.save.equipped[slot.name]
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(slot.label, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.width(74.dp))
                            Text(g?.name ?: "空",
                                fontSize = 12.5.sp,
                                fontWeight = if (g == null) FontWeight.Normal else FontWeight.SemiBold,
                                color = if (g == null) MaterialTheme.colorScheme.outline else Color(g.quality.color.toInt()),
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (g != null) {
                            Text(
                                "攻 +${g.atkNow()} · 血 +${g.hpNow()} · 防 +${g.defNow()} · 暴 +${String.format("%.1f", g.critNow())}% · 速 +${String.format("%.1f", g.spdNow())}%  ${if (g.level > 0) "+${g.level}" else ""}",
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row {
                                TextButton(onClick = { engine.upgrade(g) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                    Text("强化 ${GameEngine.fmt(g.upgradeCost())}", fontSize = 11.sp)
                                }
                                TextButton(onClick = { engine.unequip(slot.name) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                    Text("卸下", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        SwitchRow(
                            "自动熔炼",
                            "掉进背包的装备只要命中下面的品级和属性，立刻熔成值班点",
                            engine.save.autoSmelt
                        ) { engine.setAutoSmelt(it) }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        Text("按品级参与", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                        // 高亮：灰/白/蓝/紫 一行，橙/金/绿 一行，均分宽度，避免单个胶囊折行
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                            Quality.values().take(4).forEach { q ->
                                Box(Modifier.weight(1f)) {
                                    Chip(q.label, q.name in engine.save.smeltQualities, Color(q.color.toInt())) {
                                        engine.toggleSmeltQuality(q)
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                            Quality.values().drop(4).forEach { q ->
                                Box(Modifier.weight(1f)) {
                                    Chip(q.label, q.name in engine.save.smeltQualities, Color(q.color.toInt())) {
                                        engine.toggleSmeltQuality(q)
                                    }
                                }
                            }
                            // 占位，保持后三项与上面四项同宽
                            Spacer(Modifier.weight(1f))
                        }
                        Text("按属性参与", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                            Attr.values().forEach { a ->
                                Box(Modifier.weight(1f)) {
                                    Chip(a.label, a.name in engine.save.smeltAttrs) { engine.toggleSmeltAttr(a) }
                                }
                            }
                        }
                        Text(
                            "属性按「这件装备最强的那一项」判定；已装备的不会被动。",
                            fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("背包 ${engine.save.bag.size}/${engine.save.bagCap}，点「装备」自动换到对应槽位", fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f))
                    if (engine.save.canExpandBag()) {
                        TextButton(onClick = { engine.expandBag() },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                            Text("扩容 +10（${GameEngine.fmt(engine.save.bagExpandCost)}）", fontSize = 11.sp)
                        }
                    } else {
                        Text("已满 ${engine.save.bagCap} 格", fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.outline)
                    }
                    TextButton(onClick = { engine.salvageAll() },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                        Text("全部熔掉", fontSize = 11.sp)
                    }
                }
            }
            items(engine.save.bag.toList(), key = { it.id }) { g ->
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(g.slot.label, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.width(70.dp))
                            Text(g.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                                color = Color(g.quality.color.toInt()),
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("【${g.quality.label}】", fontSize = 10.5.sp, color = Color(g.quality.color.toInt()))
                        }
                        Text(
                            "攻 +${g.atkNow()} · 血 +${g.hpNow()} · 防 +${g.defNow()} · 暴 +${String.format("%.1f", g.critNow())}%",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row {
                            TextButton(onClick = { engine.equip(g) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                Text("装备", fontSize = 11.sp)
                            }
                            TextButton(onClick = { engine.upgrade(g) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                Text("强化 ${GameEngine.fmt(g.upgradeCost())}", fontSize = 11.sp)
                            }
                            TextButton(onClick = { engine.salvage(g) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                Text("熔掉", fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─── 成长 ─────────────────────────────────────────────────────────

@Composable
private fun GrowthTab(engine: GameEngine) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val p = engine.panel()
        val cost = Stats.levelCost(engine.save.level)
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("值班等级", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Lv${engine.save.level} → Lv${engine.save.level + 1}：攻 +4、血 +26、防 +1",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { engine.levelUp() }, modifier = Modifier.heightIn(min = 44.dp)) {
                    Text("升级（${GameEngine.fmt(cost)} 值班点）", fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("本季档案", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("${engine.playerName} · 第 ${engine.save.season} 季 · Lv${engine.save.level} · Key 级别 ${engine.levelLabel} ×${String.format("%.1f", engine.levelMult)}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("累计通关 ${engine.save.totalCleared()} 户 · 击败 ${engine.save.killed} 只 · 最近级别 ${engine.save.bestLabel.ifBlank { "—" }}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("装备 ${engine.save.equipped.size}/18 · 背包 ${engine.save.bag.size}/${engine.save.bagCap} · 当前面板 攻 ${p.atk.roundToInt()} / 血 ${p.hp.roundToInt()}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(6.dp))
                Text("换季（重置地图与装备，换永久威望）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                val gain = Stats.prestigeGain(engine.save.totalCleared())
                Text(
                    if (gain > 0) "可获得威望 +$gain（全局 +${gain * 15}%）" else "需累计通关 ${Stats.prestigeNeed()} 户，当前 ${engine.save.totalCleared()} 户",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { engine.prestige() }, enabled = gain > 0,
                    modifier = Modifier.heightIn(min = 44.dp)) { Text("交季") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("全局难度", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "当前 ${engine.diff.label} ×${String.format("%.1f", engine.diff.mult)}" +
                        (engine.diff.next()?.let { " → 下一档 ${it.label} ×${String.format("%.1f", it.mult)}" } ?: "（已到顶）"),
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val done = engine.communities.sumOf { engine.communityCleared(it) }
                val need = engine.communities.sumOf { it.households }
                Text(
                    if (need > 0) "大地图清空进度 $done / $need 户（全部清空才会升档）" else "还没读到小区数据",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(4.dp))
                SwitchRow(
                    "自动提升全局难度",
                    "简单 1.0 / 标准 1.5 / 一般 2.0 / 困难 3.0 / 噩梦 5.0 / 地狱 10.0",
                    engine.save.autoDifficulty
                ) { engine.setAutoDifficulty(it) }
                val allDone = engine.allMapsCleared() && engine.diff.next() != null
                TextButton(onClick = { engine.raiseDifficulty() }, enabled = allDone,
                    modifier = Modifier.heightIn(min = 44.dp)) {
                    Text(if (allDone) "立即升一档难度" else "清空所有大地图后可升档", fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("说明", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "灰色/白色只有普通级；蓝色/紫色多一档「+」；橙色/金色有「+ / ++ / S / SS」四档，属性逐级翻倍。\n" +
                        "用暖户多为低级别；未用暖户从稀有起；上年用今年未用是高阶怪；禁止缴费户全是 SS，最难也最肥。\n" +
                        "自动熔炼按品级 + 主属性筛背包；自动换图先在小区内换楼，小区清空后按难度从低到高换下一个小区。\n" +
                        "挂机收益随击败数增长，离线最多结算 8 小时、按 6 折。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { engine.resetAll() }) { Text("清空游戏存档", fontSize = 11.sp) }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
