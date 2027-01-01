package com.example.a666.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
    val view = LocalView.current
    // 游戏页保持屏幕常亮，离开页面后恢复系统息屏策略
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // 进程内单例：离开本页战斗照跑，回来还是同一个进度
    val engine = remember { GameEngine.get(ctx) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }

    // 首次进入拉小区清单（只做一次 GROUP BY，不读全表）
    LaunchedEffect(Unit) {
        if (engine.communities.isEmpty()) engine.loadCommunities()
    }
    // 心跳与自动存盘都在引擎里跑（GameEngine.startLoop），页面只负责显示
    DisposableEffect(Unit) {
        onDispose { engine.persist() }
    }
    // 返回键：只在「地图」页签里按层级退（户列表 → 楼栋 → 小区），其它页签交还给导航
    BackHandler(enabled = tab == 0 && engine.mapView > 0) {
        when (engine.mapView) {
            2 -> engine.leaveBuilding()
            1 -> engine.backToCommunities()
        }
    }

    // 读一次 rev，让界面跟着引擎心跳重组
    @Suppress("UNUSED_VARIABLE")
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
            // 内容区：四个页签共用一块完整高度，页签条固定在屏幕最下端
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    // 地图页：标题下面直接是「大地图 · N 个小区…」+ 小区列表，不再有任何其它内容
                    0 -> MapTab(engine, scope)
                    1 -> FightTab(engine)
                    // 角色属性卡只出现在装备页
                    2 -> Column(Modifier.fillMaxSize()) {
                        StatusBar(engine)
                        Spacer(Modifier.height(8.dp))
                        GearTab(engine)
                    }
                    else -> GrowthTab(engine)
                }
            }
            TabBar(tab) { tab = it }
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
                    modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text("Lv${engine.save.level}", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline,
                    maxLines = 1, softWrap = false)
                Spacer(Modifier.width(8.dp))
                // 值班点必须整串一行显示（数字到千万级时会带「万」）：不换行、不吃弹性空间，宽度不够时让名字先缩
                Text(
                    "值班点 ${GameEngine.fmt(engine.save.points)}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
                Spacer(Modifier.width(8.dp))
                Text("挂机 +${String.format("%.1f", engine.idleRate())}/s", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "攻 ${p.atk.roundToInt()}  ·  血 ${p.hp.roundToInt()}  ·  防 ${p.def.roundToInt()}  ·  暴击 ${String.format("%.1f", p.crit)}%  ·  攻速 ${String.format("%.2f", p.spd)}/s" +
                    if (p.lifesteal > 0.0) "  ·  吸血 ${(p.lifesteal * 100).roundToInt()}%" else "",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (engine.save.prestiges > 0) {
                Text(
                    "威望 ×${engine.save.prestiges}（全局 +${engine.save.prestiges * 15}%）· 第 ${engine.save.season} 季",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            if (engine.levelMult > 1.0 || engine.canPickKeyLevel) {
                Text(
                    "Key 级别加成 ×${String.format("%.1f", engine.levelMult)}（${engine.levelLabel}" +
                        if (engine.canPickKeyLevel && engine.activeLevel != engine.licenseLevel) "· 所有者自调）" else "）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            Text(
                "全局难度 ${engine.diff.label} ×${String.format("%.1f", engine.diff.mult)}" +
                    " · 加速 ${engine.speed}×" +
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
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 10.dp),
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
                        .padding(vertical = 10.dp),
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

/**
 * 可点的小胶囊：统一宽高（4 列等分、高 34dp）。
 * 选中＝更实的底色 + 同色描边 + 加粗 + 前置「✓」，光靠颜色不灵也能看出勾没勾。
 * 近白色的品级（加强 #E8EAED）选中时改用中性冷灰底 + 深灰描边，否则和未选态撞脸
 * （淡色底叠白卡片约等于白，用户分不出「加强」到底选没选）。
 */
@Composable
private fun Chip(text: String, on: Boolean, tint: Color? = null, onClick: () -> Unit) {
    val base = tint ?: MaterialTheme.colorScheme.primary
    val pale = base.luminance() > 0.62f
    val fill = when {
        !on -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        pale -> Color(0xFFD5DDE7)
        else -> base.copy(alpha = 0.26f)
    }
    val stroke = when {
        !on -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.70f)
        pale -> Color(0xFF6C7A8A)
        else -> base.copy(alpha = 0.85f)
    }
    val label = when {
        !on -> MaterialTheme.colorScheme.onSurfaceVariant
        pale -> Color(0xFF16202B)
        else -> lerp(base, Color(0xFF0B1016), 0.35f)
    }
    // 长标签（如「开发者×3.0」）降一档字号，避免加「✓」后被挤成省略号
    val tight = text.length >= 6
    Box(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .background(fill, RoundedCornerShape(10.dp))
            .border(
                width = if (on) 1.5.dp else 1.dp,
                color = stroke,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 4.dp)
        ) {
            if (on) Text("✓", fontSize = if (tight) 9.sp else 10.sp, color = label, fontWeight = FontWeight.Bold)
            Text(
                text, fontSize = if (tight) 10.5.sp else 12.sp,
                color = label,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

/** 胶囊网格：默认固定 4 列，空位用 Spacer 占宽，保证同一网格里所有胶囊一样大；长标签的行可传 3 列 */
@Composable
private fun ChipGrid(
    labels: List<Triple<String, Boolean, Color?>>,
    columns: Int = 4,
    onClick: (Int) -> Unit
) {
    val cols = columns.coerceAtLeast(1)
    labels.chunked(cols).forEachIndexed { rowIdx, chunk ->
        if (rowIdx > 0) Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            chunk.forEachIndexed { i, item ->
                Box(Modifier.weight(1f)) {
                    Chip(item.first, item.second, item.third) { onClick(rowIdx * cols + i) }
                }
            }
            repeat(cols - chunk.size) { Spacer(Modifier.weight(1f)) }
        }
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
    // 标题下面只留地图本身：大地图页从「大地图 · N 个小区…」这一行开始，楼栋/户列表页从返回行开始
    Column(Modifier.fillMaxSize()) {
        when (engine.mapView) {
            1 -> BuildingList(engine, scope)
            2 -> RoomList(engine)
            else -> CommunityList(engine, scope)
        }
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
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "大地图 · ${engine.communities.size} 个（含新手村）/ ${engine.communities.sumOf { it.buildings }} 栋楼 / ${engine.communities.sumOf { it.households }} 户 · 新手村固定最上，其余按难度从低到高",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f)
        )
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(engine.sortedCommunities(), key = { it.name }) { c ->
            // 进度按本小区户数夹一下：用户库重导后旧进度超出户数时，别显示「已清 75 / 70 户」
            val cleared = engine.communityCleared(c).coerceAtMost(c.households)
            val frac = if (c.households > 0) cleared.toDouble() / c.households else 0.0
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                .clickable { scope.launch { engine.loadBuildings(c.name) } }) {
                Column(Modifier.padding(10.dp)) {
                    if (c.newbie) {
                        // 新手村：内置的练级区，不走「户数×用暖率」难度公式，每区单独 ×1~×10
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("难度 ×1 → ×10", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        Text("${c.buildings} 区 · 每区 ${NewbieVillage.ROOMS} 关 · 已清 $cleared / ${c.households} 关",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("每区独立难度 ×1~×10 · 灰~金 6 级别随机 · 70㎡ 标准户 · 不计入升档",
                            fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(5.dp))
                        MiniBar(frac, MaterialTheme.colorScheme.primary)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text("难度 ${String.format("%.1f", c.coef)}×",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        Text("${c.buildings} 栋楼 · ${c.households} 户 · 已清 $cleared 户 · 用暖 ${String.format("%.1f", c.warmRate * 100)}%",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth()) {
                            Text(
                                "难度 ${String.format("%.1f", c.coef)}× = 户数 ${String.format("%.1f", Combat.sizeCoef(c.households))} × 用暖 ${String.format("%.1f", Combat.warmCoef(c.warmRate))}",
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                            )
                            if (c.blocked > 0) Text(
                                " + 禁缴 ${String.format("%.1f", Combat.blockedCoef(c.blocked))}",
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        MiniBar(frac, MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun BuildingList(engine: GameEngine, scope: kotlinx.coroutines.CoroutineScope) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { engine.backToCommunities() }) { Text("← 小区") }
        Text(if (engine.browseComm.isBlank()) engine.comm else engine.browseComm,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (engine.browseComm == NewbieVillage.NAME) "${engine.buildings.size} 区" else "${engine.buildings.size} 栋",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
        )
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(engine.buildings, key = { it.name }) { b ->
            val cleared = engine.buildingCleared(engine.browseComm, b).coerceAtMost(b.households)
            val frac = if (b.households > 0) cleared.toDouble() / b.households else 0.0
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
                .clickable { scope.launch { engine.openBuilding(b.name, b.households) } }) {
                Column(Modifier.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (b.zone > 0) {
                            Text("难度 ×${b.zone}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.width(8.dp))
                        }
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
        TextButton(onClick = { engine.leaveBuilding() }) { Text(if (engine.comm == NewbieVillage.NAME) "← 区" else "← 楼栋") }
        Text("${engine.comm} · ${engine.bld}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${engine.clearedCount()}/${engine.rooms.size} · ${engine.diff.label} ×${String.format("%.1f", engine.diff.mult)}",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
    }
    val idx = engine.clearedCount()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(engine.rooms.withIndex().toList(), key = { it.index }) { (i, r) ->
            val done = i < idx
            val now = i == idx
            val cur = if (now) engine.mob else null
            Card(
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                r.addr.ifBlank {
                                    "${if (r.unit.isBlank()) "" else r.unit + "单元 "}${if (r.floor.isBlank()) "" else r.floor + "层 "}${r.roomNo}"
                                },
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            if (r.boss) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "[终]", fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    color = Color(MobTier.ORANGE.color.toInt())
                                )
                            }
                        }
                        val isNewbie = engine.comm == NewbieVillage.NAME
                        Text(
                            "${r.kind.label} · ${if (r.area > 0.0) String.format("%.0f", r.area) + "㎡" else "面积/金额为 0，按欠费计"}" +
                                if (isNewbie)
                                    " · 区难度 ×${String.format("%.1f", engine.coef)} · 全局 ${engine.diff.label}×${String.format("%.1f", engine.diff.mult)}"
                                else
                                    " · 难度 ${engine.diff.label}×${String.format("%.1f", engine.diff.mult)}",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                    if (done) {
                        Text("已清", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    } else if (now && cur != null) {
                        Text(
                            cur.label, fontSize = 11.sp,
                            color = Color(cur.tier.color.toInt()),
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("进行中", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    } else {
                        Text("未探索", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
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
    val an = engine.anchor()

    Column(Modifier.fillMaxSize()) {
        // 对战卡片：整张卡片就是「补一刀」按钮，点一下打一刀
        Card(
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().clickable { engine.tap() }
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            room?.let { it.addr.ifBlank { "${it.unit}单元 ${it.floor}层 ${it.roomNo}" } } ?: "",
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (room?.boss == true) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "[终]", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                color = Color(MobTier.ORANGE.color.toInt())
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${mob.tier.label}·${mob.tier.short}${mob.variant.suffix}",
                        fontSize = 12.sp, color = Color(mob.tier.color.toInt()), fontWeight = FontWeight.Bold
                    )
                }
                val area = room?.area ?: 0.0
                Text("${mob.kind.iface}（${mob.kind.label}）· 面积 ${if (area > 0.0) String.format("%.0f", area) + "㎡" else "未登记"} · 强度 ${String.format("%.1f", mob.scale)}×",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("怪物加成 ×${String.format("%.1f", mob.anchor)}（等级 ×${String.format("%.2f", an.levelBoost)} · 战力 ×${String.format("%.2f", an.gearAnchor)}）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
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

        Spacer(Modifier.height(6.dp))
        Text(
            if (engine.cooldown > 0.0) "重整中 ${engine.cooldown.roundToInt()}s，稍等再点卡片补刀"
            else "点卡片补一刀 · 自动战斗${if (engine.auto) "开" else "关"}（成长页切换）",
            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.fillMaxWidth().padding(start = 2.dp)
        )

        Spacer(Modifier.height(8.dp))
        // 战报吃掉剩下全部高度，并自动跟到最新一条
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.padding(12.dp)) {
                Text("战报", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                val scroll = rememberScrollState()
                // 战报最新一条在最上方，保持停留在顶部
                LaunchedEffect(engine.logs.firstOrNull()) {
                    if (scroll.value != 0) scroll.animateScrollTo(0)
                }
                Column(Modifier.weight(1f).verticalScroll(scroll)) {
                    engine.logs.forEach { l ->
                        Text(l, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
            }
        }
    }
}

// ─── 装备 ─────────────────────────────────────────────────────────

@Composable
private fun GearTab(engine: GameEngine) {
    var bagMode by remember { mutableStateOf(true) }
    var smeltDialog by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("已装备 ${engine.save.equipped.size}/18", fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f))
        TextButton(onClick = { bagMode = !bagMode }) { Text(if (bagMode) "看已装备" else "看背包(${engine.save.bag.size})") }
    }
    if (smeltDialog) SmeltDialog(engine) { smeltDialog = false }

    if (!bagMode) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { SetBonusCard(engine) }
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
                                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (g != null) {
                            val affix = Affixes.line(g.prefix, g.suffix, g.quality)
                            if (affix.isNotBlank()) {
                                Text("词缀：$affix", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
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
                Card(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().clickable { smeltDialog = true }
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "自动熔炼 · ${if (engine.save.autoSmelt) "已开" else "已关"}",
                                fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                smeltSummary(engine.save),
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "设置 ›", fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold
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
                                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("【${g.quality.label}】", fontSize = 10.5.sp, color = Color(g.quality.color.toInt()))
                        }
                        val bagAffix = Affixes.line(g.prefix, g.suffix, g.quality)
                        if (bagAffix.isNotBlank()) {
                            Text("词缀：$bagAffix", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 2.dp))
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

/**
 * 装备页「套装」卡：每套的件数、已生效加成、下一档还差几件（身上没有套装件时整张卡不显示）。
 * 同级别有 5 套（烈焰/磐石/鹰眼/疾风/血月），互不混搭，所以只在「凑到 2 件以上」的套上占一行，
 * 单件不成套的合并成一行提示。
 */
@Composable
private fun SetBonusCard(engine: GameEngine) {
    val counts = Stats.setCounts(engine.save.equipped.values)
    if (counts.isEmpty()) return
    val rows = counts.filterValues { it >= 2 }.entries.sortedBy { Sets.orderOf(it.key) }
    val lonely = counts.filterValues { it < 2 }.entries.sortedBy { Sets.orderOf(it.key) }
    Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text("套装（同名同套才计数，同级 5 套互不混搭）", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            for ((name, n) in rows) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF57C57A))
                    Text(" · $n 件", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    val next = Stats.SET_THRESHOLDS.firstOrNull { it > n }
                    Text(
                        if (next == null) "已满档" else "下一档 $next 件：${setBonusText(Stats.setTierBonus(name, next))}",
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
                val active = Stats.setBonusOf(name, n)
                if (!active.isZero) {
                    Text("已生效：${setBonusText(active)}", fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (lonely.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "另有 ${lonely.size} 套各 1 件（不成套）：" + lonely.joinToString("、") { it.key },
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}

/** 把套装加成写成一行短文案（数值为 0 的项不写） */
private fun setBonusText(b: SetBonus): String {
    val parts = ArrayList<String>()
    if (b.atk > 0.0) parts += "攻 +${(b.atk * 100).roundToInt()}%"
    if (b.hp > 0.0) parts += "血 +${(b.hp * 100).roundToInt()}%"
    if (b.crit > 0.0) parts += "暴击 +${b.crit.roundToInt()}"
    // 攻速档本身存的就是百分点（5.0 = +5%），不要再乘 100
    if (b.spd > 0.0) parts += "攻速 +${b.spd.roundToInt()}%"
    if (b.lifesteal > 0.0) parts += "吸血 ${(b.lifesteal * 100).roundToInt()}%"
    return parts.joinToString(" · ")
}

/** 自动熔炼设置弹窗：开关 + 品级/属性胶囊网格，胶囊统一尺寸 */
@Composable
private fun SmeltDialog(engine: GameEngine, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("自动熔炼", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("完成", fontSize = 12.sp) }
                }
                SwitchRow(
                    "开启自动熔炼",
                    "命中选中品级或主属性的掉落，立刻熔成值班点",
                    engine.save.autoSmelt
                ) { engine.setAutoSmelt(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Text("按品级参与（可多选）", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 8.dp, bottom = 6.dp))
                ChipGrid(
                    Quality.values().map {
                        Triple(it.label, it.name in engine.save.smeltQualities, Color(it.color.toInt()))
                    }
                ) { i -> engine.toggleSmeltQuality(Quality.values()[i]) }
                Text("按属性参与（按装备最强的那一项判定）", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                ChipGrid(
                    Attr.values().map { Triple(it.label, it.name in engine.save.smeltAttrs, null) },
                    columns = 3
                ) { i -> engine.toggleSmeltAttr(Attr.values()[i]) }
                Text(
                    if (engine.save.smeltAttrs.isEmpty())
                        "只勾品级＝这些品级的掉落全熔；属性一个不勾就不按属性筛。两边都勾＝要同时命中。"
                    else if (engine.save.smeltQualities.isEmpty())
                        "只勾属性＝主属性命中的掉落全熔；品级一个不勾就不按品级筛。"
                    else
                        "品级、属性都勾了＝两者要同时命中才熔；只勾一边就只看那一边。已装备的装备不动。",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 10.dp)
                )
                Text(
                    "已选：${smeltSummary(engine.save)}",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

/** 自动熔炼一行摘要 */
private fun smeltSummary(save: GameSave): String {
    val q = Quality.values().filter { it.name in save.smeltQualities }.map { it.label }
    val a = Attr.values().filter { it.name in save.smeltAttrs }.map { it.label }
    return "品级 ${if (q.isEmpty()) "未选" else q.joinToString("、")} · 属性 ${if (a.isEmpty()) "未选" else a.joinToString("、")}"}

/** 技能弹窗：四个被动技能，1 技能点升 1 级；未解锁 / 点数不够 / 已封顶的按钮置灰 */
@Composable
private fun SkillDialog(engine: GameEngine, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("技能", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("完成", fontSize = 12.sp) }
                }
                Text(
                    "可用技能点 ${engine.skillPoints()} / 共 ${Skills.totalPoints(engine.save.level)} 点（每升 2 级 +1；1 点升 1 级，手动点）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    modifier = Modifier.padding(vertical = 6.dp))
                for (d in Skills.LIST) {
                    val lv = Skills.levelOf(engine.save.skills, d.name)
                    val unlocked = Skills.unlocked(d, engine.save.level)
                    val maxed = Skills.maxed(d, lv)
                    val can = Skills.canUpgrade(d, engine.save.level, engine.save.skills)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (lv > 0) "${d.name}  Lv$lv" else d.name,
                                fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                color = if (unlocked) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
                            )
                            Text(
                                when {
                                    lv > 0 -> Skills.effectText(d.name, lv)
                                    unlocked -> "未学习 · 学 1 级：${Skills.effectText(d.name, 1)}"
                                    else -> "Lv${d.unlockLevel} 解锁 · 1 级：${Skills.effectText(d.name, 1)}"
                                },
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (lv > 0 && !maxed) {
                                Text("下一级：${Skills.effectText(d.name, lv + 1)}",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                            } else if (maxed) {
                                Text("已满级（50% 封顶）", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { engine.upgradeSkill(d) },
                            enabled = can,
                            modifier = Modifier.heightIn(min = 40.dp)
                        ) {
                            Text(
                                when {
                                    maxed -> "已满级"
                                    !unlocked -> "Lv${d.unlockLevel} 解锁"
                                    lv == 0 -> "学习 · 1 点"
                                    else -> "升级 · 1 点"
                                },
                                fontSize = 12.sp
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                }
                Text(
                    "基础剑术：面板攻 ×(1 + 10% × 等级)，计入面板攻与战力锚；攻杀剑术：主伤害 ×(1 + 10% × 等级)（暴击之后乘）；" +
                        "追心刺：每次出手再打一击 = 主伤害 × 25% × 等级（跟随暴击、计入吸血、能补刀）；" +
                        "护体神盾：承伤 ×(1 − 5% × 等级)，10 级 50% 封顶。前三个不设等级上限，只受技能点约束；交季 / 清空存档时技能清零重练。",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

// ─── 成长 ─────────────────────────────────────────────────────────

@Composable
private fun GrowthTab(engine: GameEngine) {
    var speedDialog by remember { mutableStateOf(false) }
    if (speedDialog) SpeedDialog(engine) { speedDialog = false }
    var skillDialog by remember { mutableStateOf(false) }
    if (skillDialog) SkillDialog(engine) { skillDialog = false }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val p = engine.panel()
        val cost = Stats.levelCost(engine.save.level)
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("值班等级", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                val lv = engine.save.level
                fun num(v: Double): String = when {
                    v >= 1000.0 -> GameEngine.fmt(v)
                    v >= 100.0 -> String.format("%.0f", v)
                    else -> String.format("%.1f", v)
                }
                val nextGain = Stats.levelGainRate(lv + 1) * 100.0
                val gainTxt = if (kotlin.math.abs(nextGain - nextGain.roundToInt()) < 1e-6) "${nextGain.roundToInt()}%"
                    else String.format("%.2f", nextGain).trimEnd('0').trimEnd('.') + "%"
                Text("Lv$lv → Lv${lv + 1}：基础属性 +$gainTxt · 攻 ${num(Stats.baseAtk(lv))} → ${num(Stats.baseAtk(lv + 1))} · 血 ${num(Stats.baseHp(lv))} → ${num(Stats.baseHp(lv + 1))} · 防 ${num(Stats.baseDef(lv))} → ${num(Stats.baseDef(lv + 1))}（每 5 级递减 20%，最低 1%；不含装备与 Key/威望加成）",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { engine.levelUp() }, modifier = Modifier.heightIn(min = 44.dp)) {
                    Text("升级（${GameEngine.fmt(cost)} 值班点）", fontSize = 12.sp)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { skillDialog = true }) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("技能", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "可用技能点 ${engine.skillPoints()} / 共 ${Skills.totalPoints(engine.save.level)} 点（每升 2 级 +1，1 点升 1 级）",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("查看 ›", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                Text(
                    Skills.LIST.joinToString(" · ") { d ->
                        val l = Skills.levelOf(engine.save.skills, d.name)
                        if (l > 0) "${d.name} Lv$l" else "${d.name}（Lv${d.unlockLevel} 解锁）"
                    },
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (engine.canPickKeyLevel) {
            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("角色加成（所有者可调）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("当前 ${engine.levelLabel} ×${String.format("%.1f", engine.levelMult)}：只改攻/血/防的 Key 倍率，暴击、攻速与玩家锚不变，点了立刻生效",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    val choices = engine.keyLevelChoices
                    ChipGrid(
                        choices.map {
                            Triple("${it.label}×${String.format("%.1f", it.statMultiplier())}", it == engine.activeLevel, null)
                        },
                        columns = 3
                    ) { i -> engine.setKeyLevel(choices[i]) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("本季档案", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("${engine.playerName} · 第 ${engine.save.season} 季 · Lv${engine.save.level} · Key 级别 ${engine.levelLabel} ×${String.format("%.1f", engine.levelMult)}" +
                        if (engine.canPickKeyLevel && engine.activeLevel != engine.licenseLevel) "（所有者自调）" else "",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("本季通关 ${engine.save.seasonCleared()} 户 · 累计通关 ${engine.save.totalCleared()} 户 · 击败 ${engine.save.killed} 只 · 最高级别 ${engine.save.bestLabel.ifBlank { "—" }}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("装备 ${engine.save.equipped.size}/18 · 背包 ${engine.save.bag.size}/${engine.save.bagCap} · 当前面板 攻 ${p.atk.roundToInt()} / 血 ${p.hp.roundToInt()}",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val an = engine.anchor()
                Text("玩家锚 ×${String.format("%.2f", an.total)}（等级 ×${String.format("%.2f", an.levelBoost)} · 战力 ×${String.format("%.2f", an.gearAnchor)}）：升级让基础属性每级 +40% 起、每 5 级递减 20% 最低 1%；怪物等级锚每级 ×1.35 起、每 5 级递减 21% 最低 ×1.008 且不封顶；装备膨胀按战力锚 (E/E0)^0.15 放大；授权级别与换季威望不计入",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(6.dp))
                Text("换季（重置地图与装备、全局难度回到简单，换永久威望）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("第 ${engine.save.season} 季 · 已交季 ${engine.save.seasonsDone()} 次", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline)
                val gain = Stats.prestigeGain(engine.save.seasonCleared())
                Text(
                    if (gain > 0) "可获得威望 +$gain（全局 +${gain * 15}%）" else "需本季通关 ${Stats.prestigeNeed()} 户，当前 ${engine.save.seasonCleared()} 户",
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
                val done = engine.communities.filter { !it.newbie }.sumOf { engine.communityCleared(it) }
                val need = engine.communities.filter { !it.newbie }.sumOf { it.households }
                Text(
                    if (need > 0) "本轮清空进度 $done / $need 户（全部清空才会升档；升档后所有关卡从第 1 户重清；新手村不计入）" else "还没读到小区数据",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(4.dp))
                SwitchRow(
                    "自动战斗",
                    "开着一直打，离开游戏页也不停；关掉＝整场暂停",
                    engine.auto
                ) { engine.setAutoBattle(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                SwitchRow(
                    "自动换图",
                    "大楼清空自动换下一栋；小区清空按难度从低到高换下一个小区，并直接开打（新手村不进自动轮转）",
                    engine.save.autoSwitch
                ) { engine.setAutoSwitch(it) }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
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
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().clickable { speedDialog = true }) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("全局加速", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "当前 ${engine.speed}× · ${engine.levelLabel}级可用 " +
                                engine.speedChoices.joinToString(" / ") { "${it}×" },
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("设置 ›", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                }
                Text("只压缩时间流速：战斗节奏、挂机收益、离线结算按同一倍率放大；不加攻/血/防，不改掉落与难度系数",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
            }
        }
        Spacer(Modifier.height(8.dp))
        Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("说明", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "灰色/白色只有普通级；蓝色/紫色多一档「+」；橙色/金色有「+ / ++ / S / SS」四档，属性逐级翻倍。\n" +
                        "用暖户多为低级别；未用暖户从稀有起；上年用今年未用是高阶怪；禁止缴费户全是 SS，最难也最肥。\n" +
                        "套装（绿色）：同级别 5 套（烈焰·攻 / 磐石·血 / 鹰眼·暴击 / 疾风·攻速 / 血月·吸血），侧重不同、互相不能混搭，同名同套才计数。档位 2/3/4/5/6 件：主打属性放 2 件档、按原基数翻倍，3~6 件档按「攻→血→暴击→攻速→吸血」补其余四条、各给一半。史诗基数是攻 10% / 血 12% / 暴击 6 / 攻速 5% / 吸血 5%，传奇每档 +5、远古每档 +10（例：史诗·烈焰 6 件＝攻 +20%、血 +6%、暴击 +3、攻速 +2.5%、吸血 +2.5%）。\n" +
                        "词缀：装备名＝前缀·基础名·后缀（套装件是【级别·主题】前缀·基础名·后缀，照样带词缀）。前缀 50 条只出攻/血/防，后缀 60 条只出暴击/攻速/吸血，吸血后缀只在袜子、鞋、裤子、护腕、4 枚戒指、2 个饰品这 10 个槽位出。\n" +
                        "词缀强度按品级递增：普通 2% / 加强 2.6% / 精英 3.4% / 稀有 4.4% / 史诗 6% / 传奇 8% / 套装 10%；每条词权重 0.6（弱）到 1.6（极品）。攻/血/防/暴击/攻速＝本件强化后数值 ×（1 + 品级系数 × 权重），吸血＝品级系数 × 10 × 权重 个百分点（例：套装件「回血」权重 1.2 → 吸血 +1.2%）。\n" +
                        "自动熔炼按品级 + 主属性筛背包（带吸血后缀的装备主属性直接算吸血）；自动换装按换上后的整块面板算战力（含套装凑齐/拆散与词缀），更高才换，换装按血量百分比折算；自动换图先在小区内换楼，小区清空后按难度从低到高换下一个小区。\n" +
                        "新手村：内置的新手大地图（不读用户库），固定排大地图最上。10 个区（1区~10区，区难度 ×1~×10），每区 1000 关（第 1 关~第 1000 关）、每关 70㎡ 标准户、不设终极关卡；每关进关现抽，级别占比 灰25/白20/蓝17/紫15/橙12/金11，同级变体 蓝紫 普通60%/+40%、橙金 普通50%/+25%/++15%/S7%/SS3%。难度＝级别×变体×区难度×全局难度；输一场整个新手村清 0 回 1区第 1 关；通关计入累计/本季通关与击败数；不计入升档、不进自动换图轮转（清完 10 区后若开着自动换图会接着去下一个普通小区）。\n" +
                        "技能：每升 2 级得 1 技能点（总点数 = 等级÷2 向下取整，老档按当前等级直接给）；1 点升 1 级，在成长页「技能」弹窗里手动学，不自动学。基础剑术（Lv5）每级面板攻 +10%；攻杀剑术（Lv10）每级最终伤害 +10%（暴击之后乘）；追心刺（Lv15）每次出手再追加主伤害 25% 的二次伤害（跟随暴击、计入吸血、能补刀）；护体神盾（Lv20）每级减伤 5%、10 级 50% 封顶；前三个不设等级上限、只受技能点约束。基础剑术计入面板攻，会按 (E/E0)^0.15 带一点战力锚；交季 / 清空存档时技能清零重练。\n" +
                        "挂机收益随击败数增长，离线最多结算 8 小时、按 6 折。\n" +
                        "全局加速只压缩时间流速（1× 到当前级别上限），挂机与离线结算同速放大，属性一点不加。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { engine.resetAll() }) { Text("清空游戏存档", fontSize = 11.sp) }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

/** 全局加速弹窗：只列「当前生效级别」可用的倍率（更高档位不出现），单选 */
@Composable
private fun SpeedDialog(engine: GameEngine, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("全局加速", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("完成", fontSize = 12.sp) }
                }
                Text(
                    "${engine.levelLabel}级可用 ${engine.speedChoices.size} 档（1× 到 ${engine.maxSpeed}×）；" +
                        "只压缩时间流速，战斗节奏、挂机收益、离线结算同速放大，不加属性、不改掉落与难度",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
                ChipGrid(engine.speedChoices.map { Triple("${it}×", it == engine.speed, null) }) { i ->
                    engine.setSpeed(engine.speedChoices[i])
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (engine.speed == 1) "当前 1×：原速。倍率越高，同一段时间里推进的战斗与挂机越多，耗电也越高。"
                    else "当前 ${engine.speed}×：1 分钟走 ${engine.speed} 分钟的进度；离线结算也按 ${engine.speed}× 放大（时长仍封顶 8 小时）。",
                    fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
