package com.example.a666.game.thermal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavHostController
import com.example.a666.game.GameSave
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 《热力公司模拟器》：纯文字经营放置游戏。
 * 600 小区 / 10 片区 / 10 热源；未接管与已接管、水电过户状态、督察外包、自建/收购热源、扩城。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThermalScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var resetKey by remember { mutableIntStateOf(0) }
    val engine = remember(resetKey) { ThermalGame.get(ctx) }
    var rev by remember(resetKey) { mutableIntStateOf(0) }
    var tab by remember(resetKey) { mutableIntStateOf(0) }

    LaunchedEffect(resetKey) {
        var lastSave = System.currentTimeMillis()
        while (isActive) {
            delay(1000)
            runCatching { engine.advanceReal(System.currentTimeMillis()) }
            rev++
            val now = System.currentTimeMillis()
            if (now - lastSave > 15_000) { lastSave = now; ThermalGame.persist(ctx) }
        }
    }
    DisposableEffect(resetKey) {
        onDispose { ThermalGame.persist(ctx) }
    }

    // 读取 rev 让弹窗状态跟随引擎刷新，否则点击选项清空 pendingEvent 后弹窗不会消失
    val pending = remember(rev, resetKey) { engine.state.pendingEvent }
    if (pending != null) {
        EventDialog(engine, pending) { rev++ }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("热力公司模拟器", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { ThermalGame.persist(ctx); nav.popBackStack() }) {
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
            StatusStrip(engine)
            Spacer(Modifier.height(6.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> OperationTab(engine, rev, ctx)
                    1 -> CommunityTab(engine, rev)
                    2 -> SourceTab(engine, rev)
                    3 -> CompanyTab(engine, rev, ctx)
                    else -> ReportTab(engine, rev, onReset = {
                        ThermalGame.reset(ctx)
                        resetKey++
                    })
                }
            }
            ThermalTabBar(tab) { tab = it }
        }
    }
}

@Composable
private fun StatusStrip(engine: ThermalEngine) {
    val d = engine.date
    val st = engine.state
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${d.dateText} ${d.clockText}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(6.dp))
                Text(
                    d.phase.label + if (d.isHeatingSeason) " 第${d.seasonDay}/121天" else "",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                Text("${"%.1f".format(engine.temperature)}℃", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                "现金 ${fmtMoney(st.cash)} · 负债 ${fmtMoney(st.debt)} · 口碑 ${st.reputation.roundToInt()} · 在供 ${engine.activeCount()} 小区 / ${fmtArea(engine.activeWarmArea())}",
                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ThermalTabBar(current: Int, onPick: (Int) -> Unit) {
    val names = listOf("经营", "小区", "热源", "公司", "报表")
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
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

// ─── 通用小组件 ───────────────────────────────────────────────

@Composable
private fun TCard(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            if (title != null) {
                Text(title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(5.dp))
            }
            content()
        }
    }
}

@Composable
private fun TRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(0.42f))
        Text(value, fontSize = 11.5.sp, color = valueColor, modifier = Modifier.weight(0.58f))
    }
}

@Composable
private fun ActionButton(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit
) {
    val bg = if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    val fg = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        modifier
            .heightIn(min = 44.dp)
            .background(bg, RoundedCornerShape(9.dp))
            .border(1.dp, if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(9.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 7.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 11.5.sp, color = fg, textAlign = TextAlign.Center, lineHeight = 14.sp)
    }
}

@Composable
private fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .background(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(8.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Text(text, fontSize = 11.sp, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun SmallDivider() {
    HorizontalDivider(Modifier.padding(vertical = 5.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
}

// ─── 经营页 ───────────────────────────────────────────────────

@Composable
private fun OperationTab(engine: ThermalEngine, rev: Int, ctx: android.content.Context) {
    if (rev < 0) return
    var msg by remember { mutableStateOf("") }
    val st = engine.state
    val d = engine.date
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        TCard("经营总览") {
            val need = engine.peakDemandMW()
            val cap = engine.totalCapacityMW()
            TRow("在供", "${engine.activeCount()} 个小区 · 计费面积 ${fmtArea(engine.activeWarmArea())}")
            val heatBalance = when {
                need <= 0.0 -> "可供 ${String.format("%.1f", cap)} MW"
                cap < need -> "缺口 ${String.format("%.0f", (1 - cap / need) * 100)}%"
                cap / need >= 3.0 -> "余量充足（约 ${String.format("%.0f", cap / need)} 倍）"
                else -> "余量 ${String.format("%.0f", (cap / need - 1) * 100)}%"
            }
            TRow("热负荷", "需热 ${String.format("%.1f", need)} MW / 可供 ${String.format("%.1f", cap)} MW（$heatBalance）")
            TRow("瞬时热量", "${String.format("%.2f", st.lastHourHeatGJ / 3.6)} MW（${String.format("%.1f", st.lastHourHeatGJ)} GJ/h）")
            TRow("累计热量（本季）", fmtGJ(st.seasonHeatGJ))
            TRow("员工", "${engine.staffCount()} 人 / 需要 ${String.format("%.1f", engine.requiredStaff())} 人 · 季节工 ${engine.seasonalStaffCount()} 人 · 福利 ${WELFARE_STAGES[st.welfareStage].name}")
            TRow("本季财务报表", "收入 ${fmtMoney(st.seasonIncome)} · 利润 ${fmtMoney(engine.seasonProfit())}")
            val todayProfit = st.today.income - st.today.heatCost - st.today.utility - st.today.labor - st.today.outsource - st.today.repair - st.today.depreciation - st.today.tax - st.today.interest - st.today.other
            TRow("今日实时", "收入 ${fmtMoney(st.today.income)} · 利润 ${fmtMoney(todayProfit)}")
            if (st.offlineNote.isNotEmpty()) {
                SmallDivider()
                Text("离线结算：${st.offlineNote}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("总经理操作") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                ActionButton("全员催收\n-5万", Modifier.weight(1f).fillMaxHeight()) { msg = engine.collectArrears() }
                ActionButton("立即存盘", Modifier.weight(1f).fillMaxHeight()) { ThermalGame.persist(ctx); msg = "已保存" }
            }
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("今日收支（实时累计）") {
            val t = st.today
            TRow("热费收入", fmtMoney(t.income), MaterialTheme.colorScheme.primary)
            TRow("购热/燃料", fmtMoney(-t.heatCost))
            TRow("水电", fmtMoney(-t.utility))
            TRow("人工", fmtMoney(-t.labor))
            TRow("外包", fmtMoney(-t.outsource))
            TRow("维修", fmtMoney(-t.repair))
            TRow("折旧/税费/利息/其他", fmtMoney(-(t.depreciation + t.tax + t.interest + t.other)))
        }
        Spacer(Modifier.height(7.dp))
        TCard("待办与提醒") {
            val dueInspect = if (d.isHeatingSeason) st.communityStates.count { (_, s) -> s.inspectSource != 2 && s.inspectFreq > 0 && s.nextInspectHour > 0 && s.nextInspectHour <= st.gameHour } else 0
            val unread = st.communityStates.count { it.value.satisfied < 86.0 }
            val pendingBuild = st.buildProjects
            val payStage = if (paymentDayIndex(d) >= 0) {
                "${paymentStageLabel(d)} · 理论进度 ${(paymentCumulativeProgress(d) * 100).roundToInt()}%"
            } else paymentStageLabel(d)
            TRow("热费缴纳", payStage)
            TRow("待督察", if (d.isHeatingSeason) "$dueInspect 个小区到期（到期后供暖小时自动督察）" else "非供暖季不自动督察，进入供暖季后按计划执行")
            TRow("满意度预警", "$unread 个小区满意度低于 86")
            if (pendingBuild.isNotEmpty()) {
                for (p in pendingBuild) {
                    val left = ceil((p.finishHour - st.gameHour) / 24.0).toInt().coerceAtLeast(0)
                    TRow("在建热源", "${p.name} · 剩余 $left 天")
                }
            }
            if (st.pendingEvent != null) TRow("突发事件", "「${st.pendingEvent!!.title}」待决策", MaterialTheme.colorScheme.error)
            Text(
                "供暖季 11/15–3/15（121天）：未接管小区按物业上缴费用、户数、面积核定送热量；已接管小区由公司直接收费。",
                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 5.dp)
            )
        }
        Spacer(Modifier.height(7.dp))
        TCard("最近动态") {
            val logs = st.logs.takeLast(12).reversed()
            if (logs.isEmpty()) Text("暂无动态", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            for (l in logs) {
                val dd = dateOf(l.gameHour)
                Text(
                    "${dd.month}/${dd.day} ${"%02d".format(dd.hour)}:00  ${l.text}",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 14.sp,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

// ─── 小区页 ───────────────────────────────────────────────────

@Composable
private fun CommunityTab(engine: ThermalEngine, rev: Int) {
    if (rev < 0) return
    var selected by remember { mutableStateOf<Int?>(null) }
    var cityFilter by remember { mutableStateOf(0) }
    var district by remember { mutableStateOf("全部") }
    var statusFilter by remember { mutableStateOf(0) } // 0全部 1在供 2未接管 3已接管 4未签约
    val sel = selected
    if (sel != null) {
        CommunityDetail(engine, sel, rev) { selected = null }
        return
    }
    val city = engine.catalog.cities.getOrNull(cityFilter) ?: engine.catalog.cities.first()
    val list = engine.catalog.communities.filter { it.cityIndex == cityFilter }
        .filter { district == "全部" || it.district == district }
        .filter {
            val s = engine.state.communityStates[it.id]
            when (statusFilter) {
                1 -> s != null
                2 -> s != null && s.isUntaken
                3 -> s != null && s.isTaken
                4 -> s == null
                else -> true
            }
        }.sortedWith(compareBy({ if (engine.state.communityStates.containsKey(it.id)) 0 else 1 }, { it.id }))

    Column(Modifier.fillMaxSize()) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${city.name} ${engine.catalog.communitiesOfCity(cityFilter).size} 个小区 · 在供 ${engine.activeCount()}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(5.dp))
        if (engine.state.cityCount > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                engine.catalog.cities.forEach { c -> Pill(c.name, c.index == cityFilter) { cityFilter = c.index; district = "全部" } }
                Spacer(Modifier.width(2.dp))
            }
            Spacer(Modifier.height(5.dp))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Pill("全部片区", district == "全部") { district = "全部" }
            for (ds in city.districts) Pill(ds, district == ds) { district = ds }
            Spacer(Modifier.width(2.dp))
        }
        Spacer(Modifier.height(5.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val names = listOf("全部", "在供", "未接管", "已接管", "未签约")
            names.forEachIndexed { i, n -> Pill(n, statusFilter == i) { statusFilter = i } }
            Spacer(Modifier.width(2.dp))
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item { Text("共 ${list.size} 个 · 点击查看详情/签约/督察", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline) }
            items(list, key = { it.id }) { d ->
                val s = engine.state.communityStates[d.id]
                Card(
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().clickable { selected = d.id }
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                when {
                                    s == null -> "未签约"
                                    s.isUntaken -> "未接管"
                                    else -> "已接管"
                                },
                                fontSize = 10.5.sp,
                                color = when { s == null -> MaterialTheme.colorScheme.outline; s.isUntaken -> Color(0xFFD08A2E); else -> MaterialTheme.colorScheme.primary }
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${d.district} · ${d.sizeClass.label} ${fmtArea(d.totalArea)} / ${d.households}户" +
                                if (s != null) " · ${transferShort(s.water, s.elec)} · 用暖率 ${(s.heatingRate * 100).roundToInt()}%" else " · 点击签约接入",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun CommunityDetail(engine: ThermalEngine, id: Int, rev: Int, onBack: () -> Unit) {
    if (rev < 0) return
    BackHandler { onBack() }
    val d = engine.catalog.community(id)
    val s = engine.state.communityStates[id]
    var signMsg by remember(id) { mutableStateOf("") }
    var opsMsg by remember(id) { mutableStateOf("") }
    var inspectMsg by remember(id) { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onBack() }.padding(vertical = 4.dp)) {
            Text("‹ 返回小区列表", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        TCard {
            Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("${d.cityName} · ${d.district}片区 · ${d.sizeClass.label}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(4.dp))
            TRow("总建筑面积", fmtArea(d.totalArea) + "（${d.buildings} 栋 / ${d.households} 户）")
            TRow("计费供暖面积", fmtArea(d.heatingArea) + "（套内折算 ${(d.usableRatio * 100).roundToInt()}%）")
            TRow("房屋构成", "电梯 ${d.elevatorHouseholds} 户 · 步梯 ${d.walkupHouseholds} 户 · 独栋 ${d.detachedHouseholds} 户")
            TRow("建筑/收费", "${d.energyClass.label} · 非居民 ${(d.nonResRatio * 100).roundToInt()}% · 低保 ${(d.lowIncomeRatio * 100).roundToInt()}%")
            TRow("入住/基础用暖率", "${(d.occupancy * 100).roundToInt()}% / ${(d.heatingRate * 100).roundToInt()}%")
            TRow("换热站/管网", "站龄 ${d.stationAge} 年 · 一次网（热源→换热站）${d.pipeLengthKm} km")
            TRow("物业友好度", (s?.friendliness ?: d.propertyFriendliness).roundToInt().toString() + " / 100")
        }
        Spacer(Modifier.height(7.dp))
        if (s == null) {
            TCard("接入签约") {
                val fee = engine.connectionFee(d)
                TRow("接入改造费", "5 元/㎡ × ${String.format("%.1f", d.totalArea / 10000.0)}万㎡ = ${fmtMoney(fee)}")
                TRow("签约后默认", "未接管（物业代收代缴）· ${transferLabel(d.initWater, d.initElec)}")
                TRow("首个供暖季应收", fmtMoney(d.heatingArea * d.heatingRate * d.blendedHeatPrice))
                Spacer(Modifier.height(5.dp))
                ActionButton("签约接入（${fmtMoney(fee)}）", Modifier.fillMaxWidth()) { signMsg = engine.signCommunity(id) }
                if (signMsg.isNotEmpty()) Text(signMsg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
            }
        } else {
            TCard("接管与收费方式") {
                TRow("接管状态", if (s.isUntaken) "未接管（物业代收代缴）" else "已接管（公司直接收费）",
                    if (s.isUntaken) Color(0xFFD08A2E) else MaterialTheme.colorScheme.primary)
                if (s.isUntaken) {
                    val k = engine.planHeatFactor(s)
                    val (e, w, dt) = engine.arrearsCounts(d, s)
                    TRow("物业上缴率", "${(s.payRatio * 100).roundToInt()}%")
                    TRow("核定送热系数", String.format("%.2f", k) + "（0.8×上缴率 + 0.2×面积核验 ${(s.areaVerify * 100).roundToInt()}%）")
                    TRow("管理返还", "上缴热费 × ${(s.rebateRate * 100).roundToInt()}%（协商范围 3%–10%）")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        ActionButton("返还 -1%", Modifier.weight(1f), enabled = s.rebateRate > 0.0301) { opsMsg = engine.adjustRebate(id, -0.01) }
                        ActionButton("返还 +1%", Modifier.weight(1f), enabled = s.rebateRate < 0.0999) { opsMsg = engine.adjustRebate(id, 0.01) }
                    }
                    TRow("水电承担", "物业承担 · ${transferLabel(s.water, s.elec)}")
                    TRow("欠费户构成", "电梯 $e 户 · 步梯 $w 户 · 独栋 $dt 户")
                    TRow("按欠费户督察费", "电梯 $e×0.30 + 步梯 $w×0.50 + 独栋 $dt×0.80 = ${String.format("%.2f", inspectionArrearsFee(e, w, dt))} 元/轮（最高 0.8 元/户·次）")
                    TRow("年度应收热费", fmtMoney(engine.communityReceivable(d, s)))
                    Spacer(Modifier.height(5.dp))
                    ActionButton("协商接管（${fmtMoney(engine.takeoverFee(d))}）", Modifier.fillMaxWidth()) { opsMsg = engine.takeoverCommunity(id) }
                } else {
                    TRow("热费收缴率", "${(s.collectionRate * 100).roundToInt()}%")
                    TRow("水价", "${String.format("%.2f", engine.currentWaterPrice(s))} 元/m³ · " + when (s.water) {
                        2 -> "已过户（菏泽居民价 3.90）"
                        1 -> "未过户（可办理过户）"
                        else -> "未过户（需先与物业协商）"
                    })
                    TRow("电价", "${String.format("%.3f", engine.currentElecPrice(s))} 元/kWh · " + when (s.elec) {
                        2 -> if (s.hvUpgraded) "已过户·1kV+ 合表" else "已过户·居民合表"
                        1 -> "未过户（可办理过户）"
                        else -> "未过户（需先与物业协商）"
                    })
                    TRow("水电过户状态", transferLabel(s.water, s.elec))
                    if (s.waterPendingHour > 0) TRow("水过户办理中", "剩余 ${ceil((s.waterPendingHour - engine.state.gameHour) / 24.0).toInt().coerceAtLeast(0)} 天")
                    if (s.elecPendingHour > 0) TRow("电过户办理中", "剩余 ${ceil((s.elecPendingHour - engine.state.gameHour) / 24.0).toInt().coerceAtLeast(0)} 天")
                    TRow("年度应收热费", fmtMoney(engine.communityReceivable(d, s)))
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        val waterText = when {
                            s.water == 2 -> "水已过户"
                            s.waterPendingHour > 0 -> "水过户办理中"
                            s.water == 0 -> "协商水过户资格\n${fmtMoney(engine.negotiateWaterCost(d))}"
                            else -> "办理水过户\n${fmtMoney(engine.waterTransferCost(d))}"
                        }
                        ActionButton(waterText, Modifier.weight(1f), enabled = s.water < 2 && s.waterPendingHour <= 0) {
                            opsMsg = if (s.water == 0) engine.negotiateWaterEligibility(id) else engine.startWaterTransfer(id)
                        }
                        val elecText = when {
                            s.elec == 2 -> "电已过户"
                            s.elecPendingHour > 0 -> "电过户办理中"
                            s.elec == 0 -> "协商电过户资格\n${fmtMoney(engine.negotiateElecCost(d))}"
                            else -> "办理电过户\n${fmtMoney(engine.elecTransferCost(d))}"
                        }
                        ActionButton(elecText, Modifier.weight(1f), enabled = s.elec < 2 && s.elecPendingHour <= 0) {
                            opsMsg = if (s.elec == 0) engine.negotiateElecEligibility(id) else engine.startElecTransfer(id)
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        ActionButton("水价协商 -0.10", Modifier.weight(1f), enabled = s.water < 2 && s.waterPrice > 3.2 + 1e-6) { opsMsg = engine.bargainWaterPrice(id) }
                        ActionButton("电价协商 -0.02", Modifier.weight(1f), enabled = s.elec < 2 && s.elecPrice > 0.60 + 1e-6) { opsMsg = engine.bargainElecPrice(id) }
                    }
                    Spacer(Modifier.height(5.dp))
                    ActionButton("变压器增容至 1kV 以上（20 万，电价 0.5010 元/kWh）", Modifier.fillMaxWidth(), enabled = s.elec == 2 && !s.hvUpgraded) { opsMsg = engine.upgradeVoltage(id) }
                }
                val seasonCap = engine.communitySeasonCap(d, s)
                val paidPct = if (seasonCap > 0.0) (s.collectedThisSeason / seasonCap * 100.0).coerceIn(0.0, 100.0).roundToInt() else 0
                TRow("本季已收热费", "${fmtMoney(s.collectedThisSeason)} / ${fmtMoney(seasonCap)}（$paidPct%）")
                if (opsMsg.isNotEmpty()) Text(opsMsg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
            }
            Spacer(Modifier.height(7.dp))
            TCard("督察计划") {
                val plan = engine.outsourcePlan(OutsourceType.INSPECTION)
                TRow("督察来源", engine.inspectSourceLabel(s.inspectSource) + "（点击切换）")
                TRow("督察频次", engine.inspectFreqLabel(s.inspectFreq) + "（点击切换）")
                TRow("外包方案", plan?.let { "${it.vendor}·${it.planName}" } ?: "未签督察外包，外包督察时自动转为自建督察")
                val nextTxt = when {
                    s.inspectSource == 2 || s.inspectFreq == 0 -> "未启用"
                    !engine.date.isHeatingSeason -> "非供暖季不自动督察（进入供暖季后按计划执行）"
                    else -> {
                        val left = ceil((s.nextInspectHour - engine.state.gameHour) / 24.0).toInt()
                        if (left <= 0) "已到期，下次供暖小时自动执行" else "约 $left 天后"
                    }
                }
                TRow("下次督察", nextTxt)
                TRow("效果", "上缴/收缴率提升、面积核验提升；物业友好度可能下降")
                Spacer(Modifier.height(5.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ActionButton("来源：${engine.inspectSourceLabel(s.inspectSource)}", Modifier.weight(1f)) { inspectMsg = engine.cycleInspectSource(id) }
                    ActionButton("频次：${engine.inspectFreqLabel(s.inspectFreq)}", Modifier.weight(1f)) { inspectMsg = engine.cycleInspectFreq(id) }
                }
                Spacer(Modifier.height(5.dp))
                ActionButton("立即督察", Modifier.fillMaxWidth(), enabled = s.inspectSource != 2) { inspectMsg = engine.inspectCommunity(id, manual = true) }
                if (inspectMsg.isNotEmpty()) Text(inspectMsg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
            }
            Spacer(Modifier.height(7.dp))
            TCard("运行指标") {
                TRow("当前用暖率", "${(s.heatingRate * 100).roundToInt()}%")
                TRow("满意度", String.format("%.1f", s.satisfied) + " / 100")
                TRow("本季投诉", "${s.complaints} 件")
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

// ─── 热源页 ───────────────────────────────────────────────────

@Composable
private fun SourceTab(engine: ThermalEngine, rev: Int) {
    if (rev < 0) return
    var selected by remember { mutableStateOf<Int?>(null) }
    var showBuild by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    if (showBuild) {
        BuildScreen(engine, rev) { showBuild = false }
        return
    }
    val sel = selected
    if (sel != null) {
        SourceDetail(engine, sel, rev) { selected = null }
        return
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        TCard("热源总览") {
            val cap = engine.totalCapacityMW()
            val need = engine.peakDemandMW()
            TRow("全市热源能力", String.format("%.0f", cap) + " MW · 当前峰值需热 " + String.format("%.0f", need) + " MW")
            val st = engine.state
            val qty = st.sourceStates.values.filter { it.contracted }.sumOf { it.contractQtyGJ }
            TRow("合同余量/自有", "${fmtGJ(qty)} · 自有热源 ${st.ownedPlants.size} 座")
            if (cap < need && need > 0) Text("热源能力不足，寒潮/检修时会出现限温，请签更多热源或自建/收购。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ActionButton("自建热源（全部类型）", Modifier.weight(1f)) { showBuild = true }
                ActionButton("收购标的 ${st.acquireOffers.size}", Modifier.weight(1f)) { msg = "收购标的见下方列表" }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text("初始热源（全部可议价签约，燃煤热电与核能可收购、可自建）", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
        val citySel = 0 // 初始热源区默认展示 H 市；其他城市热源也在列表中按城市标注
        val srcList = engine.catalog.sources
        LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            items(srcList, key = { it.id }) { d ->
                val ss = engine.state.sourceStates[d.id]
                Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().clickable { selected = d.id }) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val tag = when {
                                ss?.contracted == true && ss.contractQtyGJ > 0 -> "合同余 ${fmtGJ(ss.contractQtyGJ)}"
                                ss?.contracted == true -> "合同已用完·现货"
                                else -> "挂牌 ${String.format("%.0f", d.listPrice * engine.state.fuelIndex)} 元/GJ"
                            }
                            Text(tag, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            "${d.type.label} · ${d.capacityMW.roundToInt()}MW / 可带${d.maxAreaWan.roundToInt()}万㎡ · ${catalogCityName(engine, d.cityIndex)} · ${d.note}",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (ss?.contracted == true && ss.contractQtyGJ > 0) {
                            Text("合同均价 ${String.format("%.1f", ss.contractPrice)} 元/GJ · 超出合同按现货 ${String.format("%.1f", d.listPrice * engine.state.fuelSpotIndex * 1.15)} 元/GJ", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        }
                    }
                }
            }
        }
        if (msg.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.height(7.dp))
        val plants = engine.state.ownedPlants
        val projects = engine.state.buildProjects
        val offers = engine.state.acquireOffers
        if (plants.isNotEmpty() || projects.isNotEmpty() || offers.isNotEmpty()) {
            TCard("自有/在建/收购") {
                for (p in plants) {
                    Text("自有 · ${p.name}｜${p.type.label}｜${p.capacityMW.roundToInt()}MW｜成本 ${p.unitCost} 元/GJ｜${if (p.acquired) "收购" else "自建"}", fontSize = 11.sp, modifier = Modifier.padding(vertical = 2.dp))
                }
                for (p in projects) {
                    val left = ceil((p.finishHour - engine.state.gameHour) / 24.0).toInt().coerceAtLeast(0)
                    Text("在建 · ${p.name}｜投资 ${fmtMoney(p.capex)}｜剩余 $left 天", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 2.dp))
                }
                for (o in offers) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(o.sourceName, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            Text("${o.type.label} · ${o.capacityMW.roundToInt()}MW · 成本 ${o.unitCost} 元/GJ · ${o.year}年标的", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        ActionButton("收购 ${fmtMoney(o.price)}") { msg = engine.buyOffer(o.id) }
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
        }
        Spacer(Modifier.height(8.dp))
    }
}

private fun catalogCityName(engine: ThermalEngine, cityIndex: Int): String =
    engine.catalog.cities.firstOrNull { it.index == cityIndex }?.name ?: "H市"

@Composable
private fun SourceDetail(engine: ThermalEngine, sourceId: Int, rev: Int, onBack: () -> Unit) {
    if (rev < 0) return
    BackHandler { onBack() }
    val d = engine.catalog.source(sourceId)
    val ss = engine.state.sourceStates[sourceId]
    var msg by remember(sourceId) { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onBack() }.padding(vertical = 4.dp)) {
            Text("‹ 返回热源列表", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        TCard {
            Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text("${d.type.label} · ${catalogCityName(engine, d.cityIndex)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(4.dp))
            TRow("供热能力", "${d.capacityMW.roundToInt()} MW · 可带 ${d.maxAreaWan.roundToInt()} 万㎡ · 可靠性 ${(d.reliability * 100).roundToInt()}%")
            TRow("挂牌价/底价", "${String.format("%.1f", d.listPrice)} / ${String.format("%.1f", d.floorPrice)} 元/GJ（×燃料指数 ${String.format("%.2f", engine.state.fuelIndex)}）")
            TRow("自建单位成本", "${d.unitCost} 元/GJ · 寿命 ${d.lifeYears} 年")
            TRow("特点", d.note)
            if (d.type == SourceType.COAL_CHP || d.type == SourceType.NUCLEAR) {
                Text("该类型支持收购与自建：可在热源页「自建热源」立项，或关注每年 1 月发布的收购标的。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("签约购热（与热源协商定价）") {
            if (ss?.contracted == true) {
                TRow("当前合同", "余量 ${fmtGJ(ss.contractQtyGJ)} · 均价 ${String.format("%.1f", ss.contractPrice)} 元/GJ")
                TRow("超出合同", "按现货价 ${String.format("%.1f", d.listPrice * engine.state.fuelSpotIndex * 1.15)} 元/GJ")
            } else {
                TRow("当前状态", "未签约（挂牌价 ${String.format("%.1f", d.listPrice * engine.state.fuelIndex)} 元/GJ）")
            }
            Spacer(Modifier.height(4.dp))
            for ((i, qty) in engine.sourceTiersGJ.withIndex()) {
                val label = when (i) { 0 -> "10万GJ"; 1 -> "30万GJ"; else -> "80万GJ" }
                val price = engine.quoteSourcePrice(sourceId, qty)
                ActionButton("签 $label @ ${String.format("%.1f", price)} 元/GJ", Modifier.fillMaxWidth()) {
                    msg = engine.signSource(sourceId, qty)
                }
                Spacer(Modifier.height(5.dp))
            }
            Text("议价规则：口碑越高、单笔签约量越大，折扣越大；成交价不低于底价。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BuildScreen(engine: ThermalEngine, rev: Int, onBack: () -> Unit) {
    if (rev < 0) return
    BackHandler { onBack() }
    var msg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onBack() }.padding(vertical = 4.dp)) {
            Text("‹ 返回热源页", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        Text("自建热源（全部类型，含燃煤热电与核能）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 5.dp))
        if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 5.dp))
        for (b in BUILD_TYPES) {
            val reason = engine.buildUnlockReason(b)
            Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(b.name, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("${b.capacityMW.roundToInt()}MW / ${b.maxAreaWan.roundToInt()}万㎡", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(3.dp))
                    Text("造价 ${fmtMoney(b.capex)} · 工期 ${b.days} 天 · 寿命 ${b.lifeYears} 年 · 单位成本 ${b.unitCost} 元/GJ", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(b.note, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 2.dp))
                    if (reason != null) Text("未解锁：$reason", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(5.dp))
                    ActionButton(
                        if (reason == null) "立项自建（${fmtMoney(b.capex)}）" else "未解锁",
                        Modifier.fillMaxWidth(), enabled = reason == null
                    ) { msg = engine.startBuild(b.id, 0) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ─── 公司页 ───────────────────────────────────────────────────

@Composable
private fun CompanyTab(engine: ThermalEngine, rev: Int, ctx: android.content.Context) {
    if (rev < 0) return
    val st = engine.state
    var msg by remember { mutableStateOf("") }
    var pickType by remember { mutableStateOf<OutsourceType?>(null) }
    var expandedDept by remember { mutableStateOf<String?>(null) }

    val level = when {
        engine.activeAreaWan() >= 4000 -> "上市能源集团"
        engine.activeAreaWan() >= 1500 -> "区域能源集团"
        engine.activeAreaWan() >= 300 -> "市级热力"
        engine.activeAreaWan() >= 50 -> "区级热力"
        else -> "街坊小站"
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        TCard("公司概况") {
            TRow("公司等级", level + "（在供 ${String.format("%.1f", engine.activeAreaWan())} 万㎡）")
            TRow("员工/编制", "${engine.staffCount()} 人 / 需要 ${String.format("%.1f", engine.requiredStaff())} 人 · 季节工 ${engine.seasonalStaffCount()} 人")
            TRow("福利档位", WELFARE_STAGES[st.welfareStage].name + " · 企业缴费比例 ${String.format("%.1f", welfareContributionRate(st.welfareStage, st.housingPct, st.annuityPct) * 100)}%")
            TRow("收益加成", "福利 +${String.format("%.1f", engine.welfareRevenueBonus() * 100)}% · 岗位 +${String.format("%.1f", engine.positionRevenueBonus() * 100)}% · 合计 +${String.format("%.1f", engine.totalRevenueBonus() * 100)}%")
            TRow("口碑", st.reputation.roundToInt().toString() + " / 100")
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("福利待遇") {
            val w = WELFARE_STAGES[st.welfareStage]
            TRow("当前", "${w.name} · ${w.costHint}")
            TRow("内容", w.desc)
            TRow("收益加成", "+${String.format("%.1f", engine.welfareRevenueBonus() * 100)}%（五险+0% / 六险+2% / 六险一金+5% / 六险二金+8%，公积金、年金比例提高可再增加）")
            if (st.welfareStage >= 2) {
                TRow("住房公积金", "${st.housingPct.roundToInt()}%（5%–12%）")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 3.dp)) {
                    ActionButton("公积金 -1%", Modifier.weight(1f), enabled = st.housingPct > 5) { msg = engine.setHousingPct(st.housingPct - 1); if (msg.startsWith("公积金")) { /* ok */ } }
                    ActionButton("公积金 +1%", Modifier.weight(1f), enabled = st.housingPct < 12) { msg = engine.setHousingPct(st.housingPct + 1) }
                }
            }
            if (st.welfareStage >= 3) {
                TRow("企业年金", "${st.annuityPct.roundToInt()}%（2%–8%）")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 3.dp)) {
                    ActionButton("年金 -1%", Modifier.weight(1f), enabled = st.annuityPct > 2) { msg = engine.setAnnuityPct(st.annuityPct - 1) }
                    ActionButton("年金 +1%", Modifier.weight(1f), enabled = st.annuityPct < 8) { msg = engine.setAnnuityPct(st.annuityPct + 1) }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("组织架构与岗位（点击部门展开）") {
            Text("月薪基准（元/月），供暖期间工时不同；工资外另计企业福利、餐补/夜班/取暖补贴等约 700 元/人·月。在岗人员按岗位提供收益、成本、热损、水电、维修或满意度加成。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(3.dp))
            TRow("当前岗位加成", engine.staffBonusSummary())
            Spacer(Modifier.height(2.dp))
            for (dept in DEPARTMENTS) {
                val cnt = POSITIONS.filter { it.dept == dept }.sumOf { st.staff[it.key] ?: 0 }
                Row(
                    Modifier.fillMaxWidth().clickable { expandedDept = if (expandedDept == dept) null else dept }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(dept, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("$cnt 人  ${if (expandedDept == dept) "▾" else "▸"}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (expandedDept == dept) {
                    for (p in POSITIONS.filter { it.dept == dept }) {
                        val n = st.staff[p.key] ?: 0
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${p.title}  ${p.salary.roundToInt()} 元/月", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                    val bonusTxt = positionBonusText(p.key)
                                    if (bonusTxt.isNotEmpty()) {
                                        Text("加成：$bonusTxt", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Text("供暖季：${p.heatingHours}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text("非供暖季：${p.offHours}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                ActionButton("−", Modifier.width(34.dp), enabled = n > 0) { msg = engine.fire(p.key) }
                                Spacer(Modifier.width(5.dp))
                                Text("$n", fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp), textAlign = TextAlign.Center)
                                Spacer(Modifier.width(5.dp))
                                ActionButton("+", Modifier.width(34.dp)) { msg = engine.hire(p.key) }
                            }
                        }
                        SmallDivider()
                    }
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("外包公司（含督察外包）") {
            for (t in OutsourceType.values()) {
                val plan = engine.outsourcePlan(t)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(t.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        if (plan == null) {
                            Text("未签约", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        } else {
                            val feeTxt = when (plan.billing) {
                                BillingMode.ANNUAL, BillingMode.MONTHLY -> fmtMoney(plan.monthlyFee) + "/月"
                                BillingMode.AREA -> "${plan.perSqmYear} 元/㎡·年 ≈ ${fmtMoney(engine.planMonthlyCost(plan))}/月"
                                BillingMode.PER_VISIT -> "${fmtMoney(plan.perVisitFee)}/次"
                                BillingMode.COMMISSION -> "追缴热费 ${(plan.commission * 100).roundToInt()}%"
                                BillingMode.PER_ARREARS_HOUSEHOLD -> "电梯0.30/步梯0.50/独栋0.80 元/户·次"
                            }
                            Text("${plan.vendor}·${plan.planName}｜$feeTxt", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    ActionButton(if (plan == null) "选方案" else "更换") { pickType = t }
                }
                if (t != OutsourceType.values().last()) SmallDivider()
            }
            Text("督察外包按欠费户收费：电梯 0.30 元/户·次、步梯 0.50 元/户·次、独栋 0.80 元/户·次，最高不超过 0.8 元/户·次。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("融资与现金") {
            TRow("现金", fmtMoney(st.cash), MaterialTheme.colorScheme.primary)
            TRow("银行贷款", "${fmtMoney(st.debt)} / 授信 ${fmtMoney(st.creditLimit)}（年利率约 5%）")
            TRow("净资产", fmtMoney(engine.netWorth()))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                ActionButton("贷款 500 万", Modifier.weight(1f)) { msg = if (engine.drawLoan(5_000_000.0)) "已到账 500 万" else "授信不足" }
                ActionButton("还款 500 万", Modifier.weight(1f)) { msg = if (engine.repayLoan(5_000_000.0)) "已还款 500 万" else "现金不足或未借款" }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    val pt = pickType
    if (pt != null) {
        OutsourceDialog(engine, pt, rev, onDismiss = { pickType = null }, onResult = { msg = it })
    }
}

@Composable
private fun OutsourceDialog(engine: ThermalEngine, type: OutsourceType, rev: Int, onDismiss: () -> Unit, onResult: (String) -> Unit) {
    if (rev < 0) return
    val current = engine.outsourcePlan(type)
    Dialog(onDismissRequest = { onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${type.label} · 选择外包方案", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    ActionButton("关闭") { onDismiss() }
                }
                Spacer(Modifier.height(6.dp))
                if (type == OutsourceType.INSPECTION) {
                    Text("按欠费户收费：电梯 0.30 元/户·次 · 步梯 0.50 元/户·次 · 独栋 0.80 元/户·次（最高不超过 0.8 元）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(3.dp))
                }
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    for (p in OUTSOURCE_PLANS_BY_TYPE[type].orEmpty()) {
                        Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            Column(Modifier.padding(9.dp)) {
                                Text("${p.vendor} · ${p.planName}" + if (current?.id == p.id) "（当前）" else "", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(2.dp))
                                val fee = when (p.billing) {
                                    BillingMode.ANNUAL, BillingMode.MONTHLY -> fmtMoney(p.monthlyFee) + "/月"
                                    BillingMode.AREA -> "${p.perSqmYear} 元/㎡·年（当前约 ${fmtMoney(engine.planMonthlyCost(p))}/月）"
                                    BillingMode.PER_VISIT -> "${fmtMoney(p.perVisitFee)}/小区·次"
                                    BillingMode.COMMISSION -> "按追缴热费 ${(p.commission * 100).roundToInt()}% 提成"
                                    BillingMode.PER_ARREARS_HOUSEHOLD -> "按欠费户收费（电梯0.30 / 步梯0.50 / 独栋0.80 元/户·次，封顶0.8元）"
                                }
                                Text(fee, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                                Text(p.desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                Spacer(Modifier.height(5.dp))
                                ActionButton(if (current?.id == p.id) "重新签约" else "签约", Modifier.fillMaxWidth()) {
                                    onResult(engine.signOutsource(p.id)); onDismiss()
                                }
                            }
                        }
                    }
                    if (current != null) {
                        ActionButton("取消当前外包", Modifier.fillMaxWidth()) {
                            onResult(engine.cancelOutsource(type.key)); onDismiss()
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

// ─── 报表页 ───────────────────────────────────────────────────

@Composable
private fun ReportTab(engine: ThermalEngine, rev: Int, onReset: () -> Unit) {
    if (rev < 0) return
    val st = engine.state
    var confirmReset by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TCard("本季损益（11/1 起累计）") {
            val profit = engine.seasonProfit()
            TRow("热费收入", fmtMoney(st.seasonIncome), MaterialTheme.colorScheme.primary)
            TRow("购热/燃料", fmtMoney(-st.seasonHeatCost))
            TRow("水电", fmtMoney(-st.seasonUtility))
            TRow("人工", fmtMoney(-st.seasonLabor))
            TRow("外包", fmtMoney(-st.seasonOutsource))
            TRow("维修", fmtMoney(-(st.seasonRepair)))
            TRow("折旧", fmtMoney(-st.seasonDepreciation))
            TRow("税费/利息/其他", fmtMoney(-(st.seasonTax + st.seasonInterest + st.seasonOther)))
            SmallDivider()
            TRow("供暖季利润", fmtMoney(profit), if (profit >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            TRow("累计收入/利润", "${fmtMoney(st.lifetimeIncome)} / ${fmtMoney(st.lifetimeProfit)}")
        }
        Spacer(Modifier.height(7.dp))
        TCard("运营指标") {
            val areaWan = engine.activeAreaWan()
            TRow("在供小区/面积", "${engine.activeCount()} 个 / ${fmtArea(engine.activeWarmArea())}")
            TRow("计费面积", fmtArea(engine.signedUsableArea()))
            TRow("人均在供面积", if (engine.staffCount() > 0) "${"%.1f".format(areaWan / engine.staffCount())} 万㎡/人" else "-")
            TRow("热源能力/峰值需热", "${String.format("%.0f", engine.totalCapacityMW())} MW / ${String.format("%.0f", engine.peakDemandMW())} MW")
            TRow("自有热源", "${st.ownedPlants.size} 座 · 在建 ${st.buildProjects.size} 个")
            TRow("对外供热合同余量", fmtGJ(st.sourceStates.values.filter { it.contracted }.sumOf { it.contractQtyGJ }))
            TRow("典型热耗目标", "普通建筑 0.36 GJ/㎡·季（节能 0.30 / 老旧 0.42）")
        }
        Spacer(Modifier.height(7.dp))
        TCard("最近日台账") {
            val rows = st.ledger.takeLast(10).reversed()
            if (rows.isEmpty()) Text("今日结算后生成首条台账", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            for (r in rows) {
                Text(
                    "${r.dayKey}  收入 ${fmtMoney(r.income)}  利润 ${fmtMoney(r.profit)}",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("成就") {
            for ((name, done) in engine.achievements()) {
                Text((if (done) "✓ " else "○ ") + name, fontSize = 11.5.sp, color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, modifier = Modifier.padding(vertical = 1.dp))
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("城市扩张") {
            val next = engine.nextCityName()
            if (next == null) {
                Text("已入驻全部城市（H市 + L市 + Q市 + Y市）。", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
            } else {
                TRow("下一座城市", "$next · 8 片区 480 小区 · 6 个热源")
                TRow("入驻费用", fmtMoney(engine.expandCost()))
                Spacer(Modifier.height(4.dp))
                ActionButton("入驻 $next（${fmtMoney(engine.expandCost())}）", Modifier.fillMaxWidth()) { msg = engine.expandCity() }
            }
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("存档") {
            TRow("存档槽位", "按授权 Key 姓名隔离：${ThermalGame.slotSummary()}")
            TRow("时间规则", "5 实际秒 = 1 游戏小时；离线封顶 24 小时")
            Spacer(Modifier.height(4.dp))
            ActionButton("清空本游戏存档", Modifier.fillMaxWidth()) { confirmReset = true }
        }
        Spacer(Modifier.height(10.dp))
    }
    if (confirmReset) {
        Dialog(onDismissRequest = { confirmReset = false }) {
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("清空《热力公司模拟器》存档？", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text("只清空本游戏（热力公司模拟器）的进度，不影响《供暖大冒险》和其他数据。", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        ActionButton("取消", Modifier.weight(1f)) { confirmReset = false }
                        ActionButton("确认清空", Modifier.weight(1f)) { confirmReset = false; onReset() }
                    }
                }
            }
        }
    }
}

// ─── 突发事件弹窗 ─────────────────────────────────────────────

@Composable
private fun EventDialog(engine: ThermalEngine, pe: PendingEvent, onDone: () -> Unit) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(8.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text("突发事件 · ${pe.title}", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(pe.body, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                Spacer(Modifier.height(10.dp))
                ActionButton("A. ${pe.optA}", Modifier.fillMaxWidth()) { engine.resolveEvent(true); onDone() }
                Spacer(Modifier.height(6.dp))
                ActionButton("B. ${pe.optB}", Modifier.fillMaxWidth()) { engine.resolveEvent(false); onDone() }
            }
        }
    }
}
