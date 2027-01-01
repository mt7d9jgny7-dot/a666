package com.example.a666.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.a666.PrefsManager
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseEnforcer
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore

@Composable
fun AppNavigation(prefsManager: PrefsManager) {
    val nav = rememberNavController()
    val ctx = LocalContext.current
    // 先用 Keystore 镜像把级别定下来，再在后台从加密库校准
    remember { LicenseStore.bootstrap(ctx) }
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    // 首启分流：真·首次打开（无 Key / 库空 / 无平台账号 / 无 OA 账号）才进向导；
    // 中途跳过的从上次那步继续；有数据的老用户静默写 done 直接进主页，不弹全屏。
    // 老用户（向导已走完）直接进主页：不再等「本机配置探测」，启动不再卡加载圈。
    // 探测只在「没走完向导」时才需要，用来决定从哪一步接着走。
    var startRoute by remember {
        androidx.compose.runtime.mutableStateOf<String?>(
            if (runCatching { com.example.a666.ui.onboard.OnboardPrefs.done(ctx) }.getOrDefault(false)) "main" else null
        )
    }
    LaunchedEffect(Unit) {
        val level = runCatching { LicenseStore.currentLevel() }
            .getOrDefault(com.example.a666.license.LicenseLevel.BASIC)
        // 测试包（-PwithX86=true）专用：`setprop debug.a666.onboard 1` 强制回放向导，
        // 因为测试包里内置了 Key、hasKey 恒为 true，正常判定永远走「老用户静默放行」。
        // 正式包 BuildConfig.DEMO_LEVEL 恒为 false，这里整个判断不成立。
        val forceOnboard = com.example.a666.BuildConfig.DEMO_LEVEL && runCatching {
            Runtime.getRuntime().exec(arrayOf("getprop", "debug.a666.onboard"))
                .inputStream.bufferedReader().use { it.readText() }.trim()
        }.getOrNull() == "1"
        if (forceOnboard) {
            com.example.a666.ui.onboard.OnboardPrefs.reset(ctx)
            startRoute = "onboard"
            return@LaunchedEffect
        }
        // 已经判定为老用户（向导 done）了：探测要读平台账号、OA 账号、DB，
        // 只为分流而做，没必要每次都卡一下启动，直接放行
        if (startRoute == "main") return@LaunchedEffect
        // 探测加 3 秒上限：万一换钥线程还在跑（换钥会阻塞开库），也不能把启动卡在加载圈上
        val snap = kotlinx.coroutines.withTimeoutOrNull(3000L) {
            com.example.a666.ui.onboard.OnboardProbe.probe(ctx)
        } ?: com.example.a666.ui.onboard.OnboardSnapshot(
            hasKey = runCatching { LicenseStore.current().hasKey }.getOrDefault(false)
        )
        startRoute = if (com.example.a666.ui.onboard.OnboardPrefs.decide(ctx, snap, level)) "onboard" else "main"
        android.util.Log.i(
            "A666Onboard",
            "level=$level hasKey=${snap.hasKey} users=${snap.users} platform=${snap.platformAccounts} oa=${snap.oaAccounts} firstRun=${snap.firstRun} -> $startRoute"
        )
    }
    LaunchedEffect(Unit) {
        LicenseStore.refresh(ctx)
    }
    LaunchedEffect(license.level, license.hasKey) {
        LicenseEnforcer.apply(ctx, license.level)
    }
    // 分享进来的表格：按判定的类型直接跳到对应导入页（用户信息表 → 数据导入，欠费表 → 往年欠费表），
    // 由那一页的导入流程接手；判不出类型或拷不到文件时回数据导入页让用户自己选
    val pendingExcel by com.example.a666.excel.ExcelShareInbox.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingExcel) {
        val signal = pendingExcel ?: return@LaunchedEffect
        val route = when (val s = signal) {
            is com.example.a666.excel.ExcelShareInbox.Signal.FileReady ->
                if (s.kind == com.example.a666.excel.ImportKind.OWE) "import_owe" else "import_users"
            com.example.a666.excel.ExcelShareInbox.Signal.NeedPick -> "data_import"
        }
        // 冷启动分享进来时 startRoute 仍在探测、NavHost 未挂图，直接 navigate 会抛
        // 「Navigation graph has not been set」崩掉进程：与抓包导入共用同一等待保护。
        if (!nav.awaitGraphReady()) return@LaunchedEffect
        nav.navigate(route) { launchSingleTop = true }
        // NeedPick 落在导入中心（无页面消费该信号）：导航后清掉信号，
        // 避免旋转 / 切换深色模式重建后 LaunchedEffect 再次触发把用户强行拉回导入页。
        if (signal is com.example.a666.excel.ExcelShareInbox.Signal.NeedPick) {
            com.example.a666.excel.ExcelShareInbox.take()
        }
    }
    // 分享进来的抓包文件：直接进抓包导入页，页面自己取 [TokenFileInbox] 里的缓存文件解析
    val pendingTokenFile by com.example.a666.logic.TokenFileInbox.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingTokenFile) {
        if (pendingTokenFile == null) return@LaunchedEffect
        if (!AccessPolicy.allows(com.example.a666.license.LicenseStore.currentLevel(), LicenseFeature.TOKEN_FILE_IMPORT)) {
            // 级别不足时按「不支持的文件类型」中性处理：不进 Gate 页、不暴露抓包导入功能的存在，并清掉收件箱防残留
            com.example.a666.logic.TokenFileInbox.take()
            runCatching { android.widget.Toast.makeText(ctx, "不支持的文件类型", android.widget.Toast.LENGTH_SHORT).show() }
            return@LaunchedEffect
        }
        if (!nav.awaitGraphReady()) return@LaunchedEffect
        nav.navigate("token_file_import") { launchSingleTop = true }
    }
    CompositionLocalProvider(LocalPrefs provides prefsManager) {
        val start = startRoute
        if (start == null) {
            // 首启判定还没回来：短暂白屏 + 一行提示，比先画主页再跳走更稳（探测最多 3 秒）
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    androidx.compose.material3.CircularProgressIndicator()
                    Text(
                        "正在检查本机配置…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }
            return@CompositionLocalProvider
        }
        NavHost(
            navController = nav,
            startDestination = start,
            // 关闭页面切换的淡入淡出（默认 700ms）：转场期间旧页面还盖在新页面上面，
            // 点下去会被旧页面吃掉，看起来就是「已经返回了还能点到上一页的内容」。
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable("main") { MainScreen(nav) }
            // 首次使用向导：六步（授权 / 导入 / 平台账号 / OA / 欢迎，按级别裁剪），每步可整页跳过
            composable("onboard") { com.example.a666.ui.onboard.OnboardScreen(nav) }
            composable("violation_query") { ViolationQueryScreen(nav) }
            // 大楼查看支持从室温查询页直达：c=小区 b=大楼 f=要定位的卡号（都可省略，省略即原来的手动选择）
            composable(
                route = "matrix?c={c}&b={b}&f={f}",
                arguments = listOf(
                    navArgument("c") { type = NavType.StringType; defaultValue = "" },
                    navArgument("b") { type = NavType.StringType; defaultValue = "" },
                    navArgument("f") { type = NavType.StringType; defaultValue = "" }
                )
            ) { entry ->
                MatrixScreen(
                    nav = nav,
                    prefs = prefsManager,
                    initialCommunity = entry.arguments?.getString("c").orEmpty(),
                    initialBuilding = entry.arguments?.getString("b").orEmpty(),
                    focusCardNo = entry.arguments?.getString("f").orEmpty()
                )
            }
            composable("room_temp_query") {
                Gate(LicenseFeature.ROOM_TEMP, nav) { RoomTempQueryScreen(nav) }
            }
            composable("quanwang_stations") {
                Gate(LicenseFeature.QUANWANG_STATIONS, nav) { QuanwangStationScreen(nav) }
            }
            composable("settings") { SettingsScreen(nav, prefsManager) }
            composable("security") { com.example.a666.ui.security.SecurityScreen(nav) }
            composable("platform_accounts") { Gate(LicenseFeature.PLATFORM_ACCOUNTS, nav) { PlatformAccountScreen(nav) } }
            composable("display_settings") { DisplaySettingsScreen(nav, prefsManager) } // 显示设置独立页
            composable("online_query") { OnlineQueryScreen(nav, prefsManager) }
            // 导入中心（首页工具区第一行）：两张同级任务卡 → 同一套骨架的任务页
            composable("data_import") { ImportCenterScreen(nav) }
            composable("import_users") { ImportTaskScreen(nav, com.example.a666.excel.ImportMode.USERS) }
            composable("import_owe") { ImportTaskScreen(nav, com.example.a666.excel.ImportMode.OWE) }
            composable("database_edit") { DatabaseEditScreen(nav) }
            composable("about") { AboutScreen(nav) }
            // 崩溃记录：最后一次闪退的栈（真机不开 USB 调试也能取到），开发者及以上可见
            composable("crash_log") { Gate(LicenseFeature.DEV_MODE, nav) { CrashLogScreen(nav) } }
            // 后台保活向导：系统开关 + 增强/高权限/高代价保活项，内测及以上可见
            composable("bg_guide") { Gate(LicenseFeature.BG_GUIDE, nav) { BackgroundGuideScreen(nav) } }
        composable("update") { UpdateScreen(nav) } // 在线更新（GitHub Releases）
            // Token 库：首页「工具」区第三行进入（在线查询之下）
            composable("token_vault") { Gate(LicenseFeature.TOKEN_VAULT, nav) { TokenVaultScreen(nav) } }
            // 抓包文件导入 Token：开发者及以上（Token 库本身是专业及以上，这里再抬一档）
            composable("token_file_import") {
                Gate(LicenseFeature.TOKEN_FILE_IMPORT, nav) { TokenFileImportScreen(nav) }
            }

            // 实验室（内测及以上）：数据库查看 / 自动化脚本 / 位置模拟 / OA 打卡
            composable("lab") { Gate(LicenseFeature.LAB_ENTRY, nav) { LabScreen(nav) } }

            // 开发者模式（关于页连点图标 10 次进入）
            composable("dev") { Gate(LicenseFeature.DEV_MODE, nav) { com.example.a666.dev.DevScreen(nav) } }
            composable("dev_colors") { Gate(LicenseFeature.DEV_MODE, nav) { com.example.a666.dev.DevColorsScreen(nav, prefsManager) } }
            composable("dev_db") { Gate(LicenseFeature.LAB_DB, nav) { com.example.a666.dev.DevDbScreen(nav) } }
            composable("dev_script") { Gate(LicenseFeature.LAB_SCRIPT, nav) { com.example.a666.script.DevScriptScreen(nav) } }
            composable("dev_script_help") { Gate(LicenseFeature.LAB_SCRIPT, nav) { com.example.a666.script.ScriptHelpScreen(nav) } }
            // 位置模拟（实验室）：主页面 + 地图选点
            composable("dev_mock") { Gate(LicenseFeature.LAB_MOCK, nav) { com.example.a666.dev.mock.MockScreen(nav) } }
            composable("dev_mock_map") { Gate(LicenseFeature.LAB_MOCK, nav) { com.example.a666.dev.mock.MockMapScreen(nav) } }
            // 供暖大冒险（实验室，内测及以上）：地图与怪物读本机用户库，只读不写
            composable("dev_game") { Gate(LicenseFeature.GAME_ENTRY, nav) { com.example.a666.game.GameScreen(nav) } }
            composable("dev_thermal") { Gate(LicenseFeature.THERMAL_ENTRY, nav) { com.example.a666.game.thermal.ThermalScreen(nav) } }


            // OA（实验室，开发者及以上）：总页 + 自动打卡 + 账号管理 + 围栏 + 外出上报
            composable("dev_oa_home") { Gate(LicenseFeature.LAB_OA, nav) { OaHomeScreen(nav) } }
            composable("dev_oa") { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaCheckinScreen(nav) } }
            composable("dev_oa_outing") { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaOutingScreen(nav) } }
            composable("dev_oa_templates") { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaOutingTemplatesScreen(nav) } }
            composable("dev_oa_accounts") { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaAccountScreen(nav) } }
            composable("dev_oa_fences") { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaFenceListScreen(nav) } }
            composable(
                "dev_oa_fence_map/{fence_id}",
                arguments = listOf(navArgument("fence_id") {
                    type = NavType.StringType; defaultValue = "0"
                })
            ) { Gate(LicenseFeature.LAB_OA, nav) { com.example.a666.oa.OaFenceMapScreen(nav) } }

            // 稽查登记（标准及以上）：单户取证上报 + 待上报队列。
            // 入口只在大楼查看的用户弹窗里出现（级别不足时连按钮都不画），这里再兜一层门禁。
            composable(
                "audit_report/{cardNo}",
                arguments = listOf(navArgument("cardNo") { type = NavType.StringType })
            ) { entry ->
                val cardNo = entry.arguments?.getString("cardNo").orEmpty()
                Gate(LicenseFeature.AUDIT_REPORT, nav) { InspectionReportScreen(nav, cardNo) }
            }
            composable("audit_queue") {
                Gate(LicenseFeature.AUDIT_REPORT, nav) { InspectionQueueScreen(nav) }
            }
        }
    }
}

/** 等 NavHost 挂上导航图（首启路由探测期间 currentDestination 为空，最多等 5 秒） */
private suspend fun androidx.navigation.NavHostController.awaitGraphReady(timeoutMs: Long = 5_000L): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (currentDestination == null && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(50)
    }
    return currentDestination != null
}

/**
 * 路由级门禁：隐藏入口只是第一层，直接记住路由也进不来。
 * 当前级别不够时停在提示页，用户可返回；不会自动弹栈，避免刚进来就被踢回。
 */
@Composable
private fun Gate(feature: LicenseFeature, nav: NavHostController, content: @Composable () -> Unit) {
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    if (AccessPolicy.allows(license.level, feature)) {
        content()
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("当前功能暂不可用", style = MaterialTheme.typography.titleMedium)
                Text("你可以返回上一页继续使用其他功能", color = MaterialTheme.colorScheme.outline)
                Button(onClick = { nav.popBackStack() }) { Text("返回") }
            }
        }
    }
}



