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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavHostController
import com.example.a666.game.GameSave
import com.example.a666.license.LicenseStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 《热力公司模拟器》：纯文字经营放置游戏。
 * H 市 1000 小区 / 10 片区 / 24 热源（17 类热源）；后续城市 900–1300 小区；未接管与已接管、水电过户状态、稽查外包、自建/收购热源、扩城。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThermalScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val view = LocalView.current
    // 游戏页保持屏幕常亮，离开页面后恢复系统息屏策略
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    var resetKey by remember { mutableIntStateOf(0) }
    val engine = remember(resetKey) { ThermalGame.get(ctx) }
    var rev by remember(resetKey) { mutableIntStateOf(0) }
    var tab by remember(resetKey) { mutableIntStateOf(0) }
    var showSettings by remember(resetKey) { mutableStateOf(false) }
    var showGuide by remember(resetKey) { mutableStateOf(false) }

    LaunchedEffect(resetKey) {
        var lastSave = System.currentTimeMillis()
        while (isActive) {
            delay(100)
            val level = LicenseStore.currentLevel()
            if (engine.state.speed !in level.thermalSpeeds()) {
                engine.state.speed = level.clampThermalSpeed(engine.state.speed)
            }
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

    // 侧滑/系统返回：在设置页、说明页先回到上一级页面，而不是直接退回缴费查询主页面
    BackHandler(enabled = showSettings || showGuide) {
        if (showGuide) showGuide = false else showSettings = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(when { showGuide -> "游戏说明"; showSettings -> "设置"; else -> "热力公司模拟器" }, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = {
                        when {
                            showGuide -> showGuide = false
                            showSettings -> showSettings = false
                            else -> {
                                ThermalGame.persist(ctx); nav.popBackStack()
                            }
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, if (showSettings || showGuide) "返回" else "退出")
                    }
                },
                actions = {
                    if (!showSettings && !showGuide) {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "设置", modifier = Modifier.size(20.dp))
                        }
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
            if (showGuide) {
                GameGuidePage()
            } else if (showSettings) {
                SettingsPage(engine, rev, ctx) { showGuide = true }
            } else {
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
}

@Composable
private fun SettingsPage(engine: ThermalEngine, rev: Int, ctx: android.content.Context, onOpenGuide: () -> Unit) {
    if (rev < 0) return
    val st = engine.state
    var msg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TCard("全局加速") {
            val level = LicenseStore.currentLevel()
            val speeds = level.thermalSpeeds()
            val curSpeed = level.clampThermalSpeed(st.speed)
            if (st.speed != curSpeed) st.speed = curSpeed
            TRow("当前加速", "${curSpeed}x · 现实 1 秒 = 游戏 ${curSpeed} 小时${if (curSpeed >= 24) "（${"%.2f".format(curSpeed / 24.0)} 游戏日）" else ""}")
            for (row in speeds.chunked(4)) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    for (sp in row) {
                        Pill("${sp}x", curSpeed == sp, Modifier.weight(1f)) {
                            st.speed = sp
                            ThermalGame.persist(ctx)
                            msg = "全局加速已切换为 ${sp}x"
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("存盘") {
            ActionButton("立即存盘", Modifier.fillMaxWidth()) {
                ThermalGame.persist(ctx); msg = "已保存"
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("帮助") {
            TRow("游戏说明", "玩法、系统与数值规则详细介绍")
            Spacer(Modifier.height(4.dp))
            ActionButton("查看游戏说明", Modifier.fillMaxWidth()) { onOpenGuide() }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun GuideSection(title: String, vararg lines: String) {
    TCard(title) {
        for (line in lines) {
            Text(line, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 16.sp, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun GameGuidePage() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        GuideSection(
            "一、游戏目标",
            "你将经营 H 市永恒热力有限公司，从接管 3 个小区的小热力站起步，逐步签约更多小区、扩张到更多城市，管理热源、员工、福利、外包与资金，最终做成跨城供热集团。",
            "核心指标：现金/负债与净资产、在供小区与计费面积、本季与累计利润、口碑、员工与福利档位，以及报表页的成就。",
            "游戏没有强制结局，可长期放置经营；关掉 App 后的离线时间也会按规则结算。"
        )
        GuideSection(
            "二、时间与天气",
            "时间流速：基础倍率下现实 1 秒 = 游戏 1 小时，24 秒 = 1 游戏日；顶部时间显示到分钟，分钟随现实时间跳动。达到对应 Key 级别后可在设置页开启全局加速（1x/2x/4x/8x/16x/32x/64x/128x，仅显示自己 Key 可用档位）。",
            "供暖季：每年 11 月 15 日至次年 3 月 15 日，共 121 天；10 月 1 日进入收费期并重置本季账目与当季累计热量，其余时间为准备期/非供暖季。",
            "天气采用H市牡丹区多年历史气候均值叠加小幅随机波动：冬季寒冷、夏季炎热，日间 15 点左右最高、凌晨 3 点左右最低；11 月 20 日前后可能触发寒潮，气温骤降并持续数天，热负荷会明显上升。",
            "离线封顶：单次离线最多结算 86400 游戏小时（基础倍率下为 24 真实小时），加速倍率会同步放大离线结算速度。"
        )
        GuideSection(
            "三、小区与热费",
            "小区按片区和规模分布，接入需要缴纳并网/接管费用；小区分「未接管」与「已接管」：未接管由物业代收代缴，按物业上缴比例、户数与面积核定送热量；已接管由公司直接向居民收费，可享受更高收缴率，同时承担水电成本。",
            "房屋按电梯、步梯、平房、别墅四类构成，可单一类型成片，也可两两、三三混搭或四类全有；各类型按各自公摊率区间随机（电梯 15%–30%、步梯 5%–12%、平房 2%–6%、别墅 2%–10%），套内折算率 = 1 − 按户数加权的公摊率，计费供暖面积 = 总建筑面积 × 套内折算率。",
            "采暖模式：小区按暖气片、水地暖、风机盘管、热风与暖风机四类末端构成，可单一模式或混搭；综合热耗系数分别为 1.04、0.92、1.02、1.16，体感修正 0℃、+0.5℃、−0.3℃、−1.0℃。水地暖设计供水 35–45℃、暖气片 75/50℃；热风与暖风机只出现在非居民占比 ≥10% 的小区且单小区不超过 15%。旧档直接生效，不做末端改造。",
            "水电：可办理水、电过户（需等待办理天数），过户后执行居民价格；也可与物业或供电/供水方协商价格、申请增容，价格存在底价下限。",
            "热费收入按缴纳节奏入账：10/1–11/10 预收约 40%，11/11–12/1 集中缴费约 55%，12/2–12/20 约 4%，12/21–1/15 约 1%，1 月 16 日后不再自动确认收入；每日、每小时带可复现随机起伏。",
            "欠费可安排稽查（按欠费户计费等方案）或使用总经理「全员催收」，提高收缴率与回款；满意度低会滋生投诉并拖累口碑。"
        )
        GuideSection(
            "四、热源与供热",
            "热源分外部签约热源与自有热源：签约购热时按签约量 × 协商价立即付款，热量进入已预付合同余量，在调度时优先以 0 成本消耗；之后超出合同的部分按现货价结算。口碑越高、单笔签约量越大，议价折扣越大，但成交价不低于底价。",
            "调度按单位成本从低到高使用热源；热源能力需覆盖峰值需热，能力不足时供热达标率下降，居民满意度降低。热源可靠性会影响可用能力。",
            "可建设燃煤热电、垃圾焚烧、生物质热电、地热、光热、电极锅炉、水源热泵等 16 类热源（需满足口碑与在供面积门槛，建设期占用资金），也可在每年 1 月关注收购标的并收购现成热源。",
            "可选「建设热源」或「收购」增加自有供热能力，自有热源按单位成本计入购热/燃料支出。"
        )
        GuideSection(
            "五、经营总览与报表",
            "经营总览展示在供小区与计费面积、热负荷（需热/可供）、瞬时热量（本小时购热量折算平均 MW 与 GJ/h）、本季累计热量、员工编制、本季财务报表、今日实时收支与离线结算说明。",
            "累计热量只统计当季：每年 10 月 1 日清零，不再累计历史年份总量。",
            "今日收支实时累计热费收入、购热/燃料、水电、人工、外包、维修、折旧、税费、利息和其他支出；日终结算利润并进入当日流水，报表页保留最近 400 天账本并可查看阶段汇总。"
        )
        GuideSection(
            "六、员工、岗位与福利",
            "人员编制公式为 10 + 在供面积（万㎡）/30；缺员会降低居民满意度，季节工可在供暖季临时补员，按 12 人至 600 人分档（封顶 600 人），4500 元/人·月且仅在供暖季计费，并附带满意度加成。招聘 1 人收取招募费，裁员需支付 1 个月工资补偿。",
            "岗位加成（按在岗人数累加，不设上限）：在岗人员每 1000 元月薪先提供 +0.5% 热费收益（按薪基础收益，与岗位专项收益合计不设上限）；此外公司领导/市场开发/客服/收费/财务提高热费收益；调度/热源/采购降低购热成本；换热站/工程师降低热损与水电成本；维修/焊工/电工/安全/施工/后勤降低维修费；客服/工程师等提高满意度。具体每人加成见「公司 → 组织架构与岗位」展开项。",
            "福利待遇：五险 → 六险 → 六险一金 → 六险二金，档位越高企业缴费比例越高，但热费收益加成也越高：五险 +0%、六险 +2%、六险一金 +5%、六险二金 +8%；公积金比例每提高 1 点再加 0.5%，企业年金比例每提高 1 点再加 0.5%，总加成封顶 +15%。",
            "收益加成只放大热费收入（福利加成 + 岗位加成合计），不改变供热成本与居民应缴上限。"
        )
        GuideSection(
            "七、外包与资金",
            "外包类型包括智慧热网、管网建设维修改造、二次网调平、客服热线、季节工和稽查外包；外包可提供热损/水电节省、维修减费、满意度提升、追缴回款或临时用工，按固定月费、面积、按次、追缴佣金或欠费户计费。",
            "智慧热网签约后自动接入一次网水力调平，并按方案收取盈利分红：每日结算时仅在当日基础经营利润为正时按比例计提，计入当日外包支出；亏损不分红。二次网调平独立对购热量做节热折扣，电耗、维修费与满意度加成与其他外包叠加生效。",
            "客服热线除满意度加成外，还提供回访催缴加成：已接管小区加算到收缴率、未接管小区加算到上缴率（均封顶 98.5%，未接管再乘管理返还比例），按当年缴费节奏回款，季中签约按剩余缴费节奏兑现；客服共 5 家公司，其中联信呼叫、齐鲁热线、云听智能、民声管家各 3 档按面积计费方案，满意度已触顶时仍可靠催缴收益覆盖费用。",
            "资金不足时可使用银行授信（现金不足自动动用授信，产生负债与利息）；日终利润为负且现金不足时也会自动借款。可在公司页申请贷款、提前还款，关注现金、负债与净资产。",
            "突发事件（如寒潮预警、煤电气价格波动、物业纠纷等）会弹出 A/B 决策，选择后影响现金、口碑、热源成本或物业上缴比例。"
        )
        GuideSection(
            "八、设置、存档与重置",
            "主标题「热力公司模拟器」最右侧小齿轮进入设置页：可切换当前 Key 可见的全局加速档位、立即存盘、打开本游戏说明页面。",
            "全局加速只改变时间流速（在线与离线结算同倍率生效），不改变收益、成本、价格等数值；更换为更低级别 Key 时，存档倍率会自动回落到该级别可用的最高档。",
            "游戏每 15 秒自动存盘，退出时也会保存；存档按授权 Key 姓名分槽，不同姓名互不影响。可在报表页重置本局重新开始。"
        )
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun StatusStrip(engine: ThermalEngine) {
    val d = engine.date
    val st = engine.state
    Card(shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${d.dateText} ${engine.clockText()}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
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
private fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .background(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(8.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, fontSize = 11.sp, color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.Center)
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
            TRow("本季财务报表", "收入 ${fmtMoney(st.seasonIncome + st.seasonEnergySales)} · 利润 ${fmtMoney(engine.seasonProfit())}")
            val todayProfit = st.today.income + st.today.energySales - st.today.heatCost - st.today.utility - st.today.labor - st.today.outsource - st.today.repair - st.today.depreciation - st.today.tax - st.today.interest - st.today.other
            TRow("今日实时", "收入 ${fmtMoney(st.today.income + st.today.energySales)} · 利润 ${fmtMoney(todayProfit)}")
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
            TRow("售电/售汽收入", fmtMoney(t.energySales), MaterialTheme.colorScheme.primary)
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
            TRow("待稽查", if (d.isHeatingSeason) "$dueInspect 个小区到期（到期后供暖小时自动稽查）" else "非供暖季不自动稽查，进入供暖季后按计划执行")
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
    var showBatch by remember { mutableStateOf(false) }
    var cityFilter by remember { mutableStateOf(0) }
    var district by remember { mutableStateOf("全部") }
    var statusFilter by remember { mutableStateOf(0) } // 0全部 1在供 2未接管 3已接管 4未签约
    val statusNames = listOf("全部", "在供", "未接管", "已接管", "未签约")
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
            statusNames.forEachIndexed { i, n -> Pill(n, statusFilter == i) { statusFilter = i } }
            Spacer(Modifier.width(2.dp))
            Pill("批量操作", true) { showBatch = true }
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            item { Text("共 ${list.size} 个 · 点击查看详情/签约/稽查", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline) }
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
    if (showBatch) {
        CommunityBatchDialog(
            engine, rev,
            scopeIds = list.map { it.id },
            scopeLabel = "${city.name} · ${if (district == "全部") "全部片区" else district + "片区"} · ${statusNames[statusFilter]}",
            onDismiss = { showBatch = false }
        )
    }
}

private enum class BatchGroup(val label: String, val ops: List<CommunityBatchOp>) {
    SIGN("签约", listOf(CommunityBatchOp.SIGN)),
    TAKEOVER("接管", listOf(CommunityBatchOp.TAKEOVER)),
    PRICE("调价", listOf(CommunityBatchOp.WATER_PRICE, CommunityBatchOp.ELEC_PRICE, CommunityBatchOp.REBATE)),
    UTILITY("协商水电", listOf(CommunityBatchOp.WATER_ELIGIBILITY, CommunityBatchOp.ELEC_ELIGIBILITY, CommunityBatchOp.WATER_TRANSFER, CommunityBatchOp.ELEC_TRANSFER)),
    VOLTAGE("变压器扩容", listOf(CommunityBatchOp.VOLTAGE)),
    INSPECT("调整稽查方案", listOf(CommunityBatchOp.INSPECT_PLAN))
}

private fun batchOpRule(op: CommunityBatchOp, p: CommunityBatchParams): String = when (op) {
    CommunityBatchOp.SIGN -> "仅未签约小区；接入改造费 = 5 元/㎡ × 总建筑面积，签约后默认未接管"
    CommunityBatchOp.TAKEOVER -> "仅已签约且未接管小区；协商接管费 = 10 元/㎡ × 总建筑面积"
    CommunityBatchOp.WATER_ELIGIBILITY -> "仅已签约且水未过户小区；费用 6 万 + 面积×0.03 元，物业友好度 -2"
    CommunityBatchOp.ELEC_ELIGIBILITY -> "仅已签约且电未过户小区；费用 4 万 + 面积×0.02 元，物业友好度 -2"
    CommunityBatchOp.WATER_TRANSFER -> "仅水已具备过户资格且未在办理中的小区；费用 5 万 + 面积×0.15 元"
    CommunityBatchOp.ELEC_TRANSFER -> "仅电已具备过户资格且未在办理中的小区；费用 3 万 + 面积×0.08 元"
    CommunityBatchOp.WATER_PRICE -> "仅水未过户小区；目标 ${String.format("%.2f", p.waterTarget)} 元/m³，每步 -0.10、最低 3.20，友好度 -1/步"
    CommunityBatchOp.ELEC_PRICE -> "仅电未过户小区；目标 ${String.format("%.2f", p.elecTarget)} 元/kWh，每步 -0.02、最低 0.60，友好度 -1/步"
    CommunityBatchOp.REBATE -> "仅未接管小区；目标 ${p.rebateTargetPct}%（范围 3%–10%），每 1% 物业友好度 ±0.5"
    CommunityBatchOp.VOLTAGE -> "仅已电过户且未扩容小区；20 万元/个，扩容后电价 0.5010 元/kWh"
    CommunityBatchOp.INSPECT_PLAN -> "仅已签约小区；只调整稽查来源/频次，不包含立即稽查；外包未签时自动按自建稽查"
}

@Composable
private fun CommunityBatchDialog(
    engine: ThermalEngine,
    rev: Int,
    scopeIds: List<Int>,
    scopeLabel: String,
    onDismiss: () -> Unit
) {
    if (rev < 0) return
    val ctx = LocalContext.current
    var group by remember { mutableStateOf(BatchGroup.SIGN) }
    var op by remember { mutableStateOf(CommunityBatchOp.SIGN) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var waterTarget by remember { mutableStateOf(3.80) }
    var elecTarget by remember { mutableStateOf(0.68) }
    var rebatePct by remember { mutableStateOf(5) }
    var inspectSource by remember { mutableStateOf<Int?>(null) }
    var inspectFreq by remember { mutableStateOf<Int?>(null) }
    var result by remember { mutableStateOf<CommunityBatchResult?>(null) }
    val params = CommunityBatchParams(waterTarget, elecTarget, rebatePct, inspectSource, inspectFreq)
    val skipReasons = scopeIds.associateWith { engine.batchSkipReason(op, it, params) }
    val eligibleIds = scopeIds.filter { skipReasons[it] == null }
    val selectedIds = scopeIds.filter { it in selected }
    val selectedEligible = selectedIds.filter { skipReasons[it] == null }
    val selectedSkipped = selectedIds.filter { skipReasons[it] != null }
    val estCost = selectedEligible.sumOf { engine.batchCost(op, it, params) }
    val funds = engine.state.cash + engine.availableCredit()
    val short = estCost > funds + 1e-6
    val skipSummary = selectedSkipped.groupingBy { skipReasons[it] ?: "不符合条件" }.eachCount()
        .entries.joinToString("；") { "${it.key} ${it.value} 个" }
    val scopeDefs = remember(scopeLabel, scopeIds.size) { scopeIds.map { engine.catalog.community(it) } }

    Dialog(onDismissRequest = { onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(10.dp)) {
            Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("小区批量操作", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    ActionButton("关闭") { onDismiss() }
                }
                Text("范围：$scopeLabel（${scopeIds.size} 个小区）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)

                val r = result
                if (r != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(if (r.ok) "执行完成" else "未执行", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    Text(r.message, fontSize = 11.5.sp, color = if (r.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                    if (r.skipped.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text("跳过的小区（${r.skipped.size} 个）", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.outline)
                        val breakdown = r.skipped.groupingBy { it.second }.eachCount().entries.joinToString("；") { "${it.key} ${it.value} 个" }
                        Text(breakdown, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        if (!r.ok) ActionButton("返回修改", Modifier.weight(1f)) { result = null }
                        ActionButton(if (r.ok) "完成" else "关闭", Modifier.weight(1f)) { onDismiss() }
                    }
                } else {
                    Spacer(Modifier.height(5.dp))
                    Text("① 选择操作类型", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        BatchGroup.values().forEach { g ->
                            Pill(g.label, group == g) {
                                group = g; op = g.ops.first(); selected = emptySet()
                            }
                        }
                    }
                    if (group.ops.size > 1) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            group.ops.forEach { o ->
                                Pill(o.label, op == o) { op = o; selected = emptySet() }
                            }
                        }
                    }
                    Text(batchOpRule(op, params), fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))

                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("② 选择小区", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Text("已选 ${selectedIds.size} 个", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        ActionButton("全选本范围", Modifier.weight(1f)) { selected = scopeIds.toSet() }
                        ActionButton("仅选符合条件", Modifier.weight(1f)) { selected = eligibleIds.toSet() }
                        ActionButton("清空", Modifier.weight(1f)) { selected = emptySet() }
                    }
                    Spacer(Modifier.height(4.dp))
                    LazyColumn(Modifier.fillMaxWidth().height(166.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(scopeDefs, key = { it.id }) { d ->
                            val checked = d.id in selected
                            val reason = skipReasons[d.id]
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                                    .background(if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent, RoundedCornerShape(8.dp))
                                    .clickable { selected = if (checked) selected - d.id else selected + d.id }
                                    .padding(horizontal = 2.dp)
                            ) {
                                Checkbox(checked = checked, onCheckedChange = { selected = if (checked) selected - d.id else selected + d.id })
                                Column(Modifier.weight(1f)) {
                                    Text(d.name, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (reason == null) "${d.district} · ${d.sizeClass.label} ${fmtArea(d.totalArea)}" else "不符合：$reason",
                                        fontSize = 10.sp,
                                        color = if (reason == null) MaterialTheme.colorScheme.outline else Color(0xFFD08A2E),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    if (op == CommunityBatchOp.WATER_PRICE || op == CommunityBatchOp.ELEC_PRICE ||
                        op == CommunityBatchOp.REBATE || op == CommunityBatchOp.INSPECT_PLAN) {
                        Spacer(Modifier.height(5.dp))
                        Text("③ 设置参数", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                        when (op) {
                            CommunityBatchOp.WATER_PRICE -> {
                                Text("目标水价：${String.format("%.2f", waterTarget)} 元/m³（3.20–4.50，步进 0.10）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                Slider(
                                    value = waterTarget.toFloat(),
                                    onValueChange = { raw -> waterTarget = ((raw * 10).roundToInt() / 10.0).coerceIn(3.20, 4.50) },
                                    valueRange = 3.20f..4.50f, steps = 12, modifier = Modifier.fillMaxWidth()
                                )
                            }
                            CommunityBatchOp.ELEC_PRICE -> {
                                Text("目标电价：${String.format("%.2f", elecTarget)} 元/kWh（0.60–0.78，步进 0.02）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                Slider(
                                    value = elecTarget.toFloat(),
                                    onValueChange = { raw -> elecTarget = ((raw * 50).roundToInt() / 50.0).coerceIn(0.60, 0.78) },
                                    valueRange = 0.60f..0.78f, steps = 8, modifier = Modifier.fillMaxWidth()
                                )
                            }
                            CommunityBatchOp.REBATE -> {
                                Text("目标管理返还：${rebatePct}%（3%–10%，每 1% 物业友好度 ±0.5）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                Slider(
                                    value = rebatePct.toFloat(),
                                    onValueChange = { raw -> rebatePct = raw.roundToInt().coerceIn(3, 10) },
                                    valueRange = 3f..10f, steps = 6, modifier = Modifier.fillMaxWidth()
                                )
                            }
                            CommunityBatchOp.INSPECT_PLAN -> {
                                Text("稽查来源", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf<Pair<String, Int?>>("保持不变" to null, "自建稽查" to 0, "外包稽查" to 1, "不稽查" to 2).forEach { (label, v) ->
                                        Pill(label, inspectSource == v) { inspectSource = v }
                                    }
                                }
                                Text("稽查频次", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf<Pair<String, Int?>>("保持不变" to null, "关闭" to 0, "每月" to 1, "每半月" to 2, "每周" to 3).forEach { (label, v) ->
                                        Pill(label, inspectFreq == v) { inspectFreq = v }
                                    }
                                }
                                if (inspectSource == 1 && engine.outsourcePlan(OutsourceType.INSPECTION) == null) {
                                    Text("未签稽查外包方案，外包稽查执行时自动转为自建稽查", fontSize = 10.sp, color = Color(0xFFD08A2E), modifier = Modifier.padding(top = 3.dp))
                                }
                            }
                            else -> {}
                        }
                    } else {
                        Spacer(Modifier.height(5.dp))
                    }

                    SmallDivider()
                    Text("已选 ${selectedIds.size} 个 · 可执行 ${selectedEligible.size} 个 · 跳过 ${selectedSkipped.size} 个", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    if (selectedSkipped.isNotEmpty()) {
                        Text("跳过原因：$skipSummary", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    }
                    if (estCost > 0.0) {
                        Text("预计支出 ${fmtMoney(estCost)} · 当前可用资金 ${fmtMoney(funds)}（现金 ${fmtMoney(engine.state.cash)} + 授信 ${fmtMoney(engine.availableCredit())}）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
                        if (short) Text("可用资金不足，还差 ${fmtMoney(estCost - funds)}，整批不会执行", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp))
                    } else {
                        Text("本批操作不直接支出资金", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    ActionButton(
                        if (selectedEligible.isEmpty()) "没有可执行的小区" else if (short) "可用资金不足" else "确认执行（${selectedEligible.size} 个）",
                        Modifier.fillMaxWidth(),
                        enabled = selectedEligible.isNotEmpty() && !short
                    ) {
                        val r2 = engine.batchExecute(op, selectedIds, params)
                        if (r2.ok) ThermalGame.persist(ctx)
                        result = r2
                    }
                }
            }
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
            TRow("房屋形态", d.housingMixLabel)
            TRow("房屋构成", "电梯 ${d.elevatorHouseholds} 户 · 步梯 ${d.walkupHouseholds} 户\n平房 ${d.bungalowHouseholds} 户 · 别墅 ${d.villaHouseholds} 户")
            val commonParts = listOf(HouseType.ELEVATOR, HouseType.WALKUP, HouseType.BUNGALOW, HouseType.VILLA)
                .filter { d.householdsOf(it) > 0 }
                .joinToString(" · ") { "${it.label}${(d.commonRatioOf(it) * 100).roundToInt()}%" }
            TRow("公摊率加权", "$commonParts → 套内 ${(d.usableRatio * 100).roundToInt()}%")
            val comfortSign = if (d.modeComfortOffset >= 0) "+" else ""
            TRow("采暖模式", "${d.heatingModeMixLabel}\n主导 ${d.dominantHeatingMode.label} · 热耗系数 ${String.format("%.2f", d.modeHeatFactor)} · 体感 ${comfortSign}${String.format("%.1f", d.modeComfortOffset)}℃")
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
                    val ac = engine.arrearsCounts(d, s)
                    TRow("物业上缴率", "${(s.payRatio * 100).roundToInt()}%")
                    TRow("核定送热系数", String.format("%.2f", k) + "（0.8×上缴率 + 0.2×面积核验 ${(s.areaVerify * 100).roundToInt()}%）")
                    TRow("管理返还", "上缴热费 × ${(s.rebateRate * 100).roundToInt()}%（协商范围 3%–10%）")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        ActionButton("返还 -1%", Modifier.weight(1f), enabled = s.rebateRate > 0.0301) { opsMsg = engine.adjustRebate(id, -0.01) }
                        ActionButton("返还 +1%", Modifier.weight(1f), enabled = s.rebateRate < 0.0999) { opsMsg = engine.adjustRebate(id, 0.01) }
                    }
                    TRow("水电承担", "物业承担 · ${transferLabel(s.water, s.elec)}")
                    TRow("欠费户构成", "电梯 ${ac.elevator} 户 · 步梯 ${ac.walkup} 户 · 平房 ${ac.bungalow} 户 · 别墅 ${ac.villa} 户")
                    TRow("按欠费户稽查费", "电梯 ${ac.elevator}×0.30 + 步梯 ${ac.walkup}×0.50 + 平房 ${ac.bungalow}×0.80 + 别墅 ${ac.villa}×0.80 = ${String.format("%.2f", inspectionArrearsFee(ac.elevator, ac.walkup, ac.bungalow, ac.villa))} 元/轮（最高 0.8 元/户·次）")
                    TRow("年度应收热费", fmtMoney(engine.communityReceivable(d, s)))
                    Spacer(Modifier.height(5.dp))
                    ActionButton("协商接管（${fmtMoney(engine.takeoverFee(d))}）", Modifier.fillMaxWidth()) { opsMsg = engine.takeoverCommunity(id) }
                } else {
                    TRow("热费收缴率", "${(s.collectionRate * 100).roundToInt()}%")
                    TRow("水价", "${String.format("%.2f", engine.currentWaterPrice(s))} 元/m³ · " + when (s.water) {
                        2 -> "已过户（H市居民价 3.90）"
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
            TCard("稽查计划") {
                val plan = engine.outsourcePlan(OutsourceType.INSPECTION)
                TRow("稽查来源", engine.inspectSourceLabel(s.inspectSource) + "（点击切换）")
                TRow("稽查频次", engine.inspectFreqLabel(s.inspectFreq) + "（点击切换）")
                TRow("外包方案", plan?.let { "${it.vendor}·${it.planName}" } ?: "未签稽查外包，外包稽查时自动转为自建稽查")
                val nextTxt = when {
                    s.inspectSource == 2 || s.inspectFreq == 0 -> "未启用"
                    !engine.date.isHeatingSeason -> "非供暖季不自动稽查（进入供暖季后按计划执行）"
                    else -> {
                        val left = ceil((s.nextInspectHour - engine.state.gameHour) / 24.0).toInt()
                        if (left <= 0) "已到期，下次供暖小时自动执行" else "约 $left 天后"
                    }
                }
                TRow("下次稽查", nextTxt)
                TRow("效果", "上缴/收缴率提升、面积核验提升；物业友好度可能下降")
                Spacer(Modifier.height(5.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ActionButton("来源：${engine.inspectSourceLabel(s.inspectSource)}", Modifier.weight(1f)) { inspectMsg = engine.cycleInspectSource(id) }
                    ActionButton("频次：${engine.inspectFreqLabel(s.inspectFreq)}", Modifier.weight(1f)) { inspectMsg = engine.cycleInspectFreq(id) }
                }
                Spacer(Modifier.height(5.dp))
                ActionButton("立即稽查", Modifier.fillMaxWidth(), enabled = s.inspectSource != 2) { inspectMsg = engine.inspectCommunity(id, manual = true) }
                if (inspectMsg.isNotEmpty()) Text(inspectMsg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
            }
            Spacer(Modifier.height(7.dp))
            TCard("运行指标") {
                TRow("当前用暖率", "${(s.heatingRate * 100).roundToInt()}%")
                if (engine.date.isHeatingSeason) {
                    TRow("当前实际室温", String.format("%.1f", engine.communityRoomTemp(d, s)) + "℃")
                } else {
                    TRow("满供目标室温", String.format("%.1f", engine.state.roomTempMin + ROOM_TEMP_FULL_SUPPLY_MARGIN) + "℃（非供暖季）")
                }
                if (s.seasonHeatHours > 0) {
                    TRow("本季平均室温", String.format("%.1f", s.seasonTempSum / s.seasonHeatHours) + "℃（累计 ${s.seasonHeatHours} 小时）")
                }
                if (s.lastSeasonAvgTemp > 0) {
                    val deltaPp = s.lastSeasonRateDelta * 100.0
                    val deltaTxt = if (abs(deltaPp) < 0.05) "0.0" else String.format("%+.1f", deltaPp)
                    TRow("上季暖气效果", "均温 ${String.format("%.1f", s.lastSeasonAvgTemp)}℃ · 用暖率 ${deltaTxt} 个百分点")
                } else {
                    TRow("上季暖气效果", "暂无完整供暖季记录（累计满 30 天后次年结算）")
                }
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
    var selectedOwned by remember { mutableStateOf<Int?>(null) }
    var showBuild by remember { mutableStateOf(false) }
    var showOffers by remember { mutableStateOf(false) }
    if (showBuild) {
        BuildScreen(engine, rev) { showBuild = false }
        return
    }
    if (showOffers) {
        AcquireOffersDialog(engine, rev, onDismiss = { showOffers = false })
    }
    val sel = selected
    if (sel != null) {
        SourceDetail(engine, sel, rev) { selected = null }
        return
    }
    val ownedSel = selectedOwned
    if (ownedSel != null) {
        OwnedPlantDetail(engine, ownedSel, rev) { selectedOwned = null }
        return
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        TCard("热源总览") {
            val cap = engine.totalCapacityMW()
            val need = engine.peakDemandMW()
            TRow("全市热源能力", String.format("%.0f", cap) + " MW")
            TRow("当前峰值需热", String.format("%.0f", need) + " MW")
            val st = engine.state
            val qty = st.sourceStates.values.filter { it.contracted }.sumOf { it.contractQtyGJ }
            TRow("合同余量/自有", "${fmtGJ(qty)} · 自有热源 ${st.ownedPlants.size} 座")
            if (cap < need && need > 0) Text("热源能力不足，寒潮/检修时会出现限温，请签更多热源或建设/收购。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(5.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ActionButton("建设热源（全部类型）", Modifier.weight(1f)) { showBuild = true }
                ActionButton("收购标的 ${st.acquireOffers.size}", Modifier.weight(1f)) { showOffers = true }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text("初始热源（全部可议价签约；收购后从本列表移入「自有 / 在建 / 收购」）", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
        val srcList = engine.availableInitialSources()
        LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (srcList.isEmpty()) {
                item { Text("初始热源已全部收购，可在上方「收购标的」关注后续年度标的。", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(vertical = 6.dp)) }
            }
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
        Spacer(Modifier.height(7.dp))
        val plants = engine.state.ownedPlants
        val projects = engine.state.buildProjects
        val builtPlants = plants.filter { !it.acquired }
        val acquiredPlants = plants.filter { it.acquired }
        if (builtPlants.isNotEmpty() || projects.isNotEmpty() || acquiredPlants.isNotEmpty()) {
            TCard("自有 / 在建 / 收购") {
                if (builtPlants.isNotEmpty()) {
                    Text("自有 · 建设投产", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 2.dp))
                    for (p in builtPlants) {
                        OwnedPlantRow(engine, p) { selectedOwned = p.id }
                    }
                }
                if (projects.isNotEmpty()) {
                    if (builtPlants.isNotEmpty()) Spacer(Modifier.height(4.dp))
                    Text("在建", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 2.dp))
                    for (p in projects) {
                        val left = ceil((p.finishHour - engine.state.gameHour) / 24.0).toInt().coerceAtLeast(0)
                        Text("在建 · ${p.name.replace("自建", "建设")}｜投资 ${fmtMoney(p.capex)}｜剩余 $left 天", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
                if (acquiredPlants.isNotEmpty()) {
                    if (builtPlants.isNotEmpty() || projects.isNotEmpty()) Spacer(Modifier.height(4.dp))
                    Text("收购 · 已收购热源", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 2.dp))
                    for (p in acquiredPlants) {
                        OwnedPlantRow(engine, p) { selectedOwned = p.id }
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun OwnedPlantRow(engine: ThermalEngine, p: OwnedPlant, onClick: () -> Unit) {
    val offAnnual = engine.offseasonAnnualIncome(p.capacityMW, p.type)
    val statusTxt = if (p.enabled) "启用中" else "已停用"
    val offTxt = if (!p.enabled) "非供暖季收益暂停"
        else if (offAnnual > 0) "非供暖季约 ${fmtMoney(offAnnual)}/年"
        else "非供暖季无售电售汽"
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                engine.ownedPlantDisplayName(p) + if (p.enabled) "" else "（已停用）",
                fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                color = if (p.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
            )
            Text(
                "${p.type.label}｜${p.capacityMW.roundToInt()}MW｜成本 ${p.unitCost} 元/GJ｜$statusTxt｜$offTxt",
                fontSize = 10.sp,
                color = if (p.enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline
            )
        }
        Text("管理 ›", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun OwnedPlantDetail(engine: ThermalEngine, plantId: Int, rev: Int, onBack: () -> Unit) {
    if (rev < 0) return
    BackHandler { onBack() }
    val st = engine.state
    val p = st.ownedPlants.firstOrNull { it.id == plantId }
    val ctx = LocalContext.current
    var msg by remember(plantId) { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onBack() }.padding(vertical = 4.dp)) {
            Text("‹ 返回热源页", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        }
        if (p == null) {
            TCard { Text("该热源已不存在", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline) }
        } else {
            val name = engine.ownedPlantDisplayName(p)
            val sourceKind = if (p.acquired) "收购" else "建设"
            val builtDate = dateOf(p.builtHour)
            val runDays = ((st.gameHour - p.builtHour) / 24.0).coerceAtLeast(0.0)
            val remainYears = ((p.lifeYears * 365.0 - runDays) / 365.0).coerceAtLeast(0.0)
            val maxArea = engine.ownedPlantMaxAreaWan(p)
            val offAnnual = engine.offseasonAnnualIncome(p.capacityMW, p.type)
            val annualMaint = p.capex * 0.03
            val annualDep = p.capex / p.lifeYears.coerceAtLeast(1)
            TCard {
                Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text("$sourceKind · ${p.type.label} · ${catalogCityName(engine, p.cityIndex)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(4.dp))
                TRow(
                    "运行状态",
                    if (p.enabled) "启用中（自动参与调度）" else "已停用（不参与调度与售电售汽）",
                    if (p.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
                TRow("供热能力", "${p.capacityMW.roundToInt()} MW · 可带 ${maxArea.roundToInt()} 万㎡")
                TRow("单位成本", "${p.unitCost} 元/GJ")
                TRow("总投资/作价", fmtMoney(p.capex))
                TRow("投产时间", "${builtDate.year}-${String.format("%02d", builtDate.month)}-${String.format("%02d", builtDate.day)} · 已运行 ${runDays.roundToInt()} 天")
                TRow("设计寿命", "${p.lifeYears} 年 · 剩余约 ${String.format("%.1f", remainYears)} 年")
                TRow("年维护费", fmtMoney(annualMaint) + "（按总投资 3%/年）")
                TRow("年折旧", fmtMoney(annualDep) + "（按设计寿命直线折旧）")
            }
            Spacer(Modifier.height(7.dp))
            TCard("调度与收益") {
                TRow("调度顺序", "已预付合同 → 合同购热 → 自有热源与现货按单位成本排序")
                if (offAnnual > 0) {
                    TRow("非供暖季收益", "售电售汽约 ${fmtMoney(offAnnual)}/年（3/16–11/14 自动入账）")
                } else {
                    TRow("非供暖季收益", "该类型无售电售汽收益")
                }
                TRow("维护与折旧", if (p.enabled) "正常计提" else "停用期间仍继续计提")
                Text("供暖季启用时自动参与调度，无需手动设定出力；单位成本越低越优先被调度。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(7.dp))
            ActionButton(if (p.enabled) "停用热源" else "重新启用热源", Modifier.fillMaxWidth()) {
                msg = engine.setOwnedPlantEnabled(plantId, !p.enabled)
                ThermalGame.persist(ctx)
            }
            if (msg.isNotEmpty()) {
                Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 5.dp))
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private fun catalogCityName(engine: ThermalEngine, cityIndex: Int): String =
    engine.catalog.cities.firstOrNull { it.index == cityIndex }?.name ?: "H市"

@Composable
private fun AcquireOffersDialog(engine: ThermalEngine, rev: Int, onDismiss: () -> Unit) {
    if (rev < 0) return
    var msg by remember { mutableStateOf("") }
    val offers = engine.state.acquireOffers
    Dialog(onDismissRequest = { onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("收购标的（${offers.size}）", fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    ActionButton("关闭") { onDismiss() }
                }
                Spacer(Modifier.height(4.dp))
                Text("每年 1 月发布当年收购标的，当年有效；收购款一次性从现金（含可用授信）扣除，成交后成为自有热源并从初始热源列表移入「自有 / 在建 / 收购」卡片；若原签有外部购热合同将自动终止。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    if (offers.isEmpty()) {
                        Text("当前没有可收购的标的，请等待次年 1 月发布。", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    for (o in offers) {
                        Card(shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            Column(Modifier.padding(9.dp)) {
                                Text(o.sourceName, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(2.dp))
                                Text("${o.type.label} · ${o.capacityMW.roundToInt()}MW · 成本 ${o.unitCost} 元/GJ · ${o.year}年标的", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                                Text("作价 ${fmtMoney(o.price)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 3.dp))
                                Spacer(Modifier.height(5.dp))
                                ActionButton("收购 ${fmtMoney(o.price)}", Modifier.fillMaxWidth()) { msg = engine.buyOffer(o.id) }
                            }
                        }
                    }
                }
                if (msg.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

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
            val bt = BUILD_TYPES.firstOrNull { it.type == d.type }
            TRow("建设单位成本", "${bt?.unitCost ?: d.unitCost} 元/GJ · 寿命 ${bt?.lifeYears ?: d.lifeYears} 年")
            val offAnnual = engine.offseasonAnnualIncome(d.capacityMW, d.type)
            if (offAnnual > 0) TRow("非供暖季售电/售汽", "自有约 ${fmtMoney(offAnnual)}/年")
            TRow("特点", d.note)
            if (bt != null) {
                Text("该类型支持收购与建设：可在热源页「建设热源」立项，或关注每年 1 月发布的收购标的。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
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
            Text("议价规则：口碑越高、单笔签约量越大（10万GJ 优惠5%、30万GJ 优惠10%、80万GJ 优惠20%），折扣越大；成交价不低于折后底价。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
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
        Text("建设热源（16 类，含燃煤热电、核能与新能源）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 5.dp))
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
                    val offAnnual = engine.offseasonAnnualIncome(b.capacityMW, b.type)
                    Text(
                        if (offAnnual > 0) "非供暖季售电/售汽约 ${fmtMoney(offAnnual)}/年（净收益）" else "非供暖季无售电/售汽收益",
                        fontSize = 10.5.sp,
                        color = if (offAnnual > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    )
                    Text(b.note, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 2.dp))
                    if (reason != null) Text("未解锁：$reason", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.height(5.dp))
                    ActionButton(
                        if (reason == null) "立项建设（${fmtMoney(b.capex)}）" else "未解锁",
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
    var roomDraft by remember { mutableStateOf(st.roomTempMin) }
    var roomInput by remember { mutableStateOf(String.format("%.1f", st.roomTempMin)) }
    var roomMsg by remember { mutableStateOf("") }
    LaunchedEffect(st.roomTempMin) {
        roomDraft = st.roomTempMin
        roomInput = String.format("%.1f", st.roomTempMin)
    }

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
            Spacer(Modifier.height(5.dp))
            val reason = engine.welfareUpgradeReason()
            val nextName = WELFARE_STAGES.getOrNull(st.welfareStage + 1)?.name
            ActionButton(
                if (reason == null) "升级福利 → $nextName" else (if (nextName == null) "已达最高档" else "升级 $nextName：$reason"),
                Modifier.fillMaxWidth(),
                enabled = reason == null
            ) {
                msg = engine.upgradeWelfare()
            }
            Text("福利升级会提高企业缴费负担，但能提升士气、招聘吸引力与稳定性。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("供暖调控") {
            TRow("当前生效", String.format("%.1f", st.roomTempMin) + "℃（室温下限，可调 12.0–28.0℃，步进 0.1℃）")
            TRow("热负荷系数", String.format("%.3f", engine.roomTempHeatFactor()) + "（18℃ 基准，每 ±1℃ 约 ±4%）")
            val avgRoom = engine.seasonAvgRoomTemp()
            if (avgRoom != null) {
                TRow("本季平均室温", String.format("%.1f", avgRoom) + "℃")
                val estPp = engine.rateDeltaPpForTemp(avgRoom)
                val estTxt = if (abs(estPp) < 0.05) "0.0" else String.format("%+.1f", estPp)
                TRow("年度调整预估", "约 ${estTxt} 个百分点/年")
            } else {
                TRow("本季平均室温", "暂无供暖累计（11/15 起统计）")
            }
            SmallDivider()
            TRow("应用后预览", String.format("%.1f", roomDraft) + "℃ · 热负荷系数 " + String.format("%.3f", roomTempHeatFactor(roomDraft)) +
                " · 满供室温 " + String.format("%.1f", roomDraft + ROOM_TEMP_FULL_SUPPLY_MARGIN) + "℃")
            Slider(
                value = roomDraft.toFloat(),
                onValueChange = { raw ->
                    roomDraft = clampRoomTempMin((raw * 10f).roundToInt() / 10.0)
                    roomInput = String.format("%.1f", roomDraft)
                    roomMsg = ""
                },
                valueRange = ROOM_TEMP_MIN_LOW.toFloat()..ROOM_TEMP_MIN_HIGH.toFloat(),
                steps = 159,
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = roomInput,
                    onValueChange = { raw ->
                        val t = raw.trim()
                        if (t.isEmpty() || t.matches(Regex("^\\d{0,3}(\\.\\d*)?$"))) {
                            roomInput = t
                            val v = t.toDoubleOrNull()
                            if (v != null) roomDraft = clampRoomTempMin(v)
                            roomMsg = ""
                        }
                    },
                    modifier = Modifier.weight(1f).height(56.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    singleLine = true,
                    label = { Text("室温下限（℃）", fontSize = 11.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                ActionButton("应用", Modifier.width(78.dp).height(56.dp)) {
                    val v = roomInput.toDoubleOrNull()
                    if (v == null) {
                        roomMsg = "请输入 12.0–28.0 之间的数值"
                    } else {
                        val res = engine.setRoomTempMin(v)
                        roomDraft = clampRoomTempMin(v)
                        roomInput = String.format("%.1f", roomDraft)
                        roomMsg = res
                        ThermalGame.persist(ctx)
                    }
                }
            }
            if (roomMsg.isNotEmpty()) {
                Text(roomMsg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
            }
            Text("调整说明：提高室温下限会提升室温与满意度、利于用暖率逐年上调，但购热与供热能力压力增大；降低下限可省热，但室温偏低会降低满意度、增加投诉并使用暖率逐年下调。拖动或输入后需点击「应用」才生效，仅影响之后的供暖小时，不回算已发生小时。每季累计满 30 天后，按季均室温相对 19℃ 每 ±1℃ 调整次年用暖率 ±1 个百分点，每年最多 ±5 个百分点。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("组织架构与岗位（点击部门展开）") {
            Text("月薪基准（元/月），供暖期间工时不同；工资外另计企业福利、餐补/夜班/取暖补贴等约 700 元/人·月。在岗人员按每 1000 元月薪 +0.17% 提供热费收益，岗位专项收益按原值 1/3 计（合计不设上限）；购热、热损、水电、维修加成分别按 1.5/1.3/1.4/1.8 倍计，另可提供满意度加成，均不设上限。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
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
        TCard("外包公司（含稽查外包）") {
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
                                BillingMode.PER_ARREARS_HOUSEHOLD -> "电梯0.30/步梯0.50/平房0.80/别墅0.80 元/户·次"
                            }
                            val extraTxt = when {
                                plan.type == OutsourceType.SMART_NET && plan.dividendRate > 0.0 ->
                                    " · 一次网调平｜盈利分红 ${String.format("%.1f", plan.dividendRate * 100)}%"
                                plan.type == OutsourceType.SECONDARY_BALANCE -> " · 二次网水力调平"
                                plan.type == OutsourceType.SEASONAL ->
                                    " · 供暖季计费 ${plan.seasonalStaff.coerceIn(0, SEASONAL_STAFF_CAP)} 人"
                                plan.type == OutsourceType.CALL_CENTER ->
                                    if (plan.payBoost > 0.0)
                                        " · 回访催缴 +${fmtBoostPp(plan.payBoost)}pp｜满意 +${fmtTrim(plan.satisfactionBoost)}"
                                    else " · 满意 +${fmtTrim(plan.satisfactionBoost)}"
                                else -> ""
                            }
                            Text("${plan.vendor}·${plan.planName}｜$feeTxt$extraTxt", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    ActionButton(if (plan == null) "选方案" else "更换") { pickType = t }
                }
                if (t != OutsourceType.values().last()) SmallDivider()
            }
            Text("稽查外包按欠费户收费：电梯 0.30 元/户·次、步梯 0.50 元/户·次、平房 0.80 元/户·次、别墅 0.80 元/户·次，最高不超过 0.8 元/户·次。", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 4.dp))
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
                    Text("按欠费户收费：电梯 0.30 元/户·次 · 步梯 0.50 元/户·次 · 平房 0.80 元/户·次 · 别墅 0.80 元/户·次（最高不超过 0.8 元）", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(3.dp))
                } else if (type == OutsourceType.SMART_NET) {
                    Text("签约即接入一次网水力调平；日结时仅当日盈利为正才按方案比例收取盈利分红", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(3.dp))
                } else if (type == OutsourceType.SECONDARY_BALANCE) {
                    Text("调平二次网水力平衡：节热按购热量独立折扣，电耗、维修费与满意度加成与其他外包叠加生效", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(3.dp))
                } else if (type == OutsourceType.SEASONAL) {
                    Text("季节工 4500 元/人·月，仅供暖季计费；按 12–600 人分档，封顶 600 人", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(3.dp))
                } else if (type == OutsourceType.CALL_CENTER) {
                    Text("回访催缴加成已接管加算到收缴率、未接管加算到上缴率（封顶 98.5%），按当年缴费节奏回款；季中签约按剩余节奏兑现", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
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
                                    BillingMode.PER_ARREARS_HOUSEHOLD -> "按欠费户收费（电梯0.30 / 步梯0.50 / 平房0.80 / 别墅0.80 元/户·次，封顶0.8元）"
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
        TCard("本季损益（10/1 起累计）") {
            val profit = engine.seasonProfit()
            TRow("热费收入", fmtMoney(st.seasonIncome), MaterialTheme.colorScheme.primary)
            TRow("售电/售汽收入", fmtMoney(st.seasonEnergySales), MaterialTheme.colorScheme.primary)
            TRow("购热/燃料", fmtMoney(-st.seasonHeatCost))
            TRow("水电", fmtMoney(-st.seasonUtility))
            TRow("人工", fmtMoney(-st.seasonLabor))
            TRow("外包", fmtMoney(-st.seasonOutsource))
            TRow("维修", fmtMoney(-(st.seasonRepair)))
            TRow("折旧", fmtMoney(-st.seasonDepreciation))
            TRow("税费/利息/其他", fmtMoney(-(st.seasonTax + st.seasonInterest + st.seasonOther)))
            SmallDivider()
            TRow("本季利润", fmtMoney(profit), if (profit >= 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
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
            val modeShares = engine.activeHeatingModeShares()
            if (modeShares.sum() > 0.0) {
                TRow("采暖模式", "暖气片 ${(modeShares[0] * 100).roundToInt()}% · 水地暖 ${(modeShares[1] * 100).roundToInt()}%\n风机盘管 ${(modeShares[2] * 100).roundToInt()}% · 热风与暖风机 ${(modeShares[3] * 100).roundToInt()}%")
                TRow("地暖覆盖/热耗", "水地暖 ${(modeShares[1] * 100).roundToInt()}% · 平均热耗系数 ${String.format("%.2f", engine.activeModeHeatFactor())}")
            } else {
                TRow("采暖模式", "-")
            }
        }
        Spacer(Modifier.height(7.dp))
        TCard("最近日台账") {
            val rows = st.ledger.takeLast(10).reversed()
            if (rows.isEmpty()) Text("今日结算后生成首条台账", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            for (r in rows) {
                Text(
                    "${r.dayKey}  热费 ${fmtMoney(r.income)}${if (r.energySales > 0) "  售能 ${fmtMoney(r.energySales)}" else ""}  利润 ${fmtMoney(r.profit)}",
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
                val nextIdx = engine.state.cityCount
                val nextCount = CITY_COMMUNITY_COUNTS.getOrElse(nextIdx) { 1000 }
                val nextDistricts = nextCount / COMMUNITIES_PER_DISTRICT
                TRow("下一座城市", "$next · $nextDistricts 片区 $nextCount 小区 · 25 个热源")
                TRow("入驻费用", fmtMoney(engine.expandCost()))
                Spacer(Modifier.height(4.dp))
                ActionButton("入驻 $next（${fmtMoney(engine.expandCost())}）", Modifier.fillMaxWidth()) { msg = engine.expandCity() }
            }
            if (msg.isNotEmpty()) Text(msg, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(7.dp))
        TCard("存档") {
            TRow("存档槽位", "按授权 Key 姓名隔离：${ThermalGame.slotSummary()}")
            TRow("时间规则", "现实 1 秒 = 游戏 1 小时（24 秒 = 1 游戏日），分钟显示随现实时间跳动；离线封顶 24 小时")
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
