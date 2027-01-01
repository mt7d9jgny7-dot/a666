package com.example.a666.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseLevel
import com.example.a666.license.LicenseStore
import com.example.a666.ui.components.HeatCard
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.ha.hapticPress

/**
 * 主页面：热源卡 + 功能入口。
 *
 * 结构（自上而下）：
 *  1. 热源卡：9 项全网 / 热源指标，只在首页可见时每 5 秒刷新；
 *  2. 查询：违规查询 / 大楼查看（基础）；室温查询 / 全网小区（标准及以上）；
 *  3. 工具：数据导入（基础）；在线查询（基础）；实验室（内测及以上）；
 *  4. 小游戏：供暖大冒险（基础及以上）；
 *  5. 开发者模式（按级别）；
 *  6. 设置 / 关于。
 *
 * 1.9.10：用户扫描入口与「主数据库」状态条随扫描库一起下线，工具区首行改为「数据导入」。
 * 1.9.41：热源卡改成叠在入口列表之上的一层，内容从卡片底下滚过去、由卡片自己的圆角裁边，
 *         不再是「卡片占位上沿、视口直角裁切」的接缝。
 * 2.0.29：Token 库、后台保活向导移至设置页；工具分类下方新增「小游戏」分类，供暖大冒险移入该分类。
 * 2.0.30：实验室归入工具分类（在线查询下方）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(nav: NavHostController) {
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val level = license.level

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("小区缴费查询", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) { pad ->
        // 系统字体调大（老花眼）后，热源卡自己就要占大半屏，钉死顶部会把下面的入口挤成一条缝：
        // 这种时候让它跟着整页一起滚，宁可指标往上翻，也不让入口看不见。
        val bigFont = isLargeFont()
        // 1.9.41：热源卡由「排在内容上方、把内容按直线裁断」改成「压」在内容之上的一层：
        // 内容整条从卡片底下滚过去，被切掉的部分由卡片自己的 12dp 圆角来盖，
        // 页面下沿不会再出现「卡片圆角 + 视口圆角」两道弧线夹一条缝的接缝。
        val pinnedCard = AccessPolicy.allows(level, LicenseFeature.HEAT_CARD) && !bigFont
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            if (pinnedCard) {
                // 内容顶部要让出卡片的高度，所以先把卡片量一次；数据/文案变了高度跟着更新。
                var cardHeight by remember { mutableStateOf(0.dp) }
                val density = LocalDensity.current
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    MainMenuColumn(
                        nav = nav,
                        level = level,
                        bigFont = false,
                        topInset = cardHeight,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                    )
                    // 卡片画在内容之上：内容从它底下滑过，圆角由卡片自己裁。
                    // 卡片底下盖着的是已经滚过去的入口，所以落在卡片上的触摸在 Initial 阶段全部吞掉，
                    // 不让它穿透过去点中看不见的条目。
                    HeatCard(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(horizontal = 16.dp)
                            .onSizeChanged { cardHeight = with(density) { it.height.toDp() } }
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            }
                    )
                }
            } else {
                MainMenuColumn(
                    nav = nav,
                    level = level,
                    bigFont = bigFont,
                    topInset = 0.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                )
            }
        }
    }
}

/** 首页下半段的可滚入口列表；热源卡压在它上面时，topInset 把首项让到卡片下沿。 */
@Composable
private fun MainMenuColumn(
    nav: NavHostController,
    level: LicenseLevel,
    bigFont: Boolean,
    topInset: Dp,
    modifier: Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (topInset > 0.dp) Spacer(Modifier.height(topInset))
        if (AccessPolicy.allows(level, LicenseFeature.HEAT_CARD) && bigFont) {
            HeatCard(Modifier.fillMaxWidth())
        }
        // 点过「跳过」的话，这里留一行提示条，一键回向导（点「知道了」就不再出现）
        com.example.a666.ui.onboard.OnboardHintStrip(onOpen = { nav.navigate("onboard") })
        SectionLabel("查询")
        // 系统字体调大（老花眼）后，两列并排只剩半屏宽，标题和说明都挤成两三行；
        // 这种时候直接改成一条一行，宽度全给文字。
        if (bigFont) {
            MenuTile("违规查询", "欠费 / 违规名册", Modifier.fillMaxWidth()) {
                nav.navigate("violation_query")
            }
            MenuTile("大楼查看", "按楼看缴费情况", Modifier.fillMaxWidth()) {
                nav.navigate("matrix")
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MenuTile("违规查询", "欠费 / 违规名册", Modifier.weight(1f)) {
                    nav.navigate("violation_query")
                }
                MenuTile("大楼查看", "按楼看缴费情况", Modifier.weight(1f)) {
                    nav.navigate("matrix")
                }
            }
        }
        run {
            val canRoomTemp = AccessPolicy.allows(level, LicenseFeature.ROOM_TEMP)
            val canQuanwang = AccessPolicy.allows(level, LicenseFeature.QUANWANG_STATIONS)
            if (canRoomTemp && canQuanwang) {
                if (bigFont) {
                    MenuTile("室温查询", "登录平台按小区查", Modifier.fillMaxWidth()) {
                        nav.navigate("room_temp_query")
                    }
                    MenuTile("全网小区", "全网平衡实时数据", Modifier.fillMaxWidth()) {
                        nav.navigate("quanwang_stations")
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MenuTile("室温查询", "登录平台按小区查", Modifier.weight(1f)) {
                            nav.navigate("room_temp_query")
                        }
                        MenuTile("全网小区", "全网平衡实时数据", Modifier.weight(1f)) {
                            nav.navigate("quanwang_stations")
                        }
                    }
                }
            } else {
                // 两项权限独立判断：即便未来级别门槛调整，只满足其中一项也只显示该项
                if (canRoomTemp) {
                    MenuTile("室温查询", "登录平台按小区查", Modifier.fillMaxWidth()) {
                        nav.navigate("room_temp_query")
                    }
                }
                if (canQuanwang) {
                    MenuTile("全网小区", "全网平衡实时数据", Modifier.fillMaxWidth()) {
                        nav.navigate("quanwang_stations")
                    }
                }
            }
        }

        SectionLabel("工具")
        RowEntry("导入中心", "采暖用户信息表 / 往年欠费表 · 导入记录") { nav.navigate("data_import") }
        RowEntry("在线查询", "批量查询缴费，可后台运行") { nav.navigate("online_query") }
        // 实验室：内测及以上可见，归在工具分类内（数据库 / 脚本 / 位置模拟 / OA 都从这里进）
        if (AccessPolicy.allows(level, LicenseFeature.LAB_ENTRY)) {
            val labSub = buildString {
                append("数据库查看 / 自动化脚本 / 位置模拟")
                if (AccessPolicy.allows(level, LicenseFeature.LAB_OA)) append(" / OA 打卡")
            }
            RowEntry("实验室", labSub) { nav.navigate("lab") }
        }
        // Token 库已移至「设置」页（专业及以上可见）

        // 小游戏：位于工具分类下方；供暖大冒险基础级可见，热力公司模拟器标准级及以上可见
        val showAdventure = AccessPolicy.allows(level, LicenseFeature.GAME_ENTRY)
        val showThermal = AccessPolicy.allows(level, LicenseFeature.THERMAL_ENTRY)
        if (showAdventure || showThermal) {
            SectionLabel("小游戏")
            if (showAdventure) {
                RowEntry("供暖大冒险", "纯文字冒险 · 小区大地图 / 大楼小地图 / 一户一关 · 离线挂机") { nav.navigate("dev_game") }
            }
            if (showThermal) {
                RowEntry("热力公司模拟器", "纯文字经营 · 600 小区 / 10 片区 / 热源调度 · 自建与收购 · 离线挂机") { nav.navigate("dev_thermal") }
            }
        }

        // 后台保活向导已移至「设置」页（内测及以上，OA 页里还有第二个入口）

        // 开发者模式入口：开发者 / 所有者 + 开关打开才出现
        val devEnabled by com.example.a666.dev.DevState.enabled.collectAsState()
        if (AccessPolicy.allows(level, LicenseFeature.DEV_MODE) && devEnabled) {
            RowEntry("开发者模式", "配色 / 参数 / 状态配色") { nav.navigate("dev") }
        }

        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("设置", Modifier.weight(1f)) { nav.navigate("settings") }
            // 自动检查更新查到新版本时，「关于」左边挂一个红点
            val pendingVersion by com.example.a666.update.AutoUpdate.pending.collectAsStateWithLifecycle()
            SmallButton("关于", Modifier.weight(1f), dot = pendingVersion != null) {
                nav.navigate("about")
            }
        }

        Spacer(Modifier.height(8.dp))
    }
}


@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        fontSize = elderFont(10.5f, 12f),
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(start = 3.dp, top = 4.dp)
    )
}

/** 查询区入口卡：标题 + 一句话说明，右侧箭头 */
@Composable
private fun MenuTile(title: String, subtitle: String, modifier: Modifier, onClick: () -> Unit) {
    // Card(onClick) 走的是 Material3 自带 ripple，不吃全站 HapticIndication，
    // 所以这里单独挂一层按下触觉（力度/时长仍由系统触感设置决定）
    Card(onClick = onClick, modifier = modifier.hapticPress()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("›", fontSize = 15.sp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
            }
            Spacer(Modifier.height(4.dp))
            Text(subtitle, fontSize = elderFont(10.5f, 12f), color = MaterialTheme.colorScheme.outline)
        }
    }
}

/** 工具区行式入口 */
@Composable
private fun RowEntry(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, fontSize = elderFont(10.5f, 12f), color = MaterialTheme.colorScheme.outline)
        }
        Text("›", fontSize = 15.sp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    }
}

@Composable
private fun SmallButton(text: String, modifier: Modifier, dot: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            // 大字体下 42dp 高度装不下 13sp×2 的文字，用 heightIn 让按钮自己长高
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (dot) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE53935))
                )
                Spacer(Modifier.width(5.dp))
            }
            Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

