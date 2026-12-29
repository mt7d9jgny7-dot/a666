package com.example.a666.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.PrefsManager
import com.example.a666.data.AppDatabase
import com.example.a666.data.DbTarget
import com.example.a666.data.RtisDatabase
import com.example.a666.data.TokenVaultStore
import com.example.a666.data.UserTokenDatabase
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.dao.WarmStatRow
import com.example.a666.data.entity.TokenEntity
import com.example.a666.logic.OnlineQueryRunner
import com.example.a666.logic.RankSnapshot
import com.example.a666.logic.RoomTempUpdater
import com.example.a666.logic.RoomTempScopeStore
import com.example.a666.logic.WarmRankLoader
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.logic.WarmStatReader
import com.example.a666.ui.components.matrix.MatrixControlBar
import com.example.a666.ui.components.matrix.MatrixTable
import com.example.a666.ui.components.matrix.ProfilePopup
import com.example.a666.ui.components.matrix.RoomTempUpdateDialog
import com.example.a666.ui.components.matrix.UpdateProgressDialog
import com.example.a666.ui.components.matrix.WarmRankSection
import com.example.a666.ui.components.matrix.WarmRateDialog
import com.example.a666.ui.Haptics
import com.example.a666.ui.components.matrix.rememberMatrixViewModel
import kotlinx.coroutines.launch
import com.example.a666.ui.ha.IconButton

/**
 * 大楼查看。
 *
 * [initialCommunity] / [initialBuilding]：打开时直接定位到某小区/某大楼（室温查询页双击卡号传来）；
 * [focusCardNo]：要滚到视野中央并高亮的卡号，找到了会自己清空，找不到提示一句。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixScreen(
    nav: NavHostController,
    prefs: PrefsManager,
    initialCommunity: String = "",
    initialBuilding: String = "",
    focusCardNo: String = ""
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val dbTarget by DbTarget.active.collectAsStateWithLifecycle()
    val db = remember(dbTarget) { AppDatabase.get(ctx) }
    val violationDb = remember { ViolationDatabase.get(ctx) }
    val rtisDb = remember { RtisDatabase.get(ctx) }
    val tokenDb = remember { UserTokenDatabase.get(ctx) }
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val canUpdate = AccessPolicy.allows(license.level, LicenseFeature.MATRIX_UPDATE)
    // 初始 [温] 范围：专业及以上 = null（全量）；基础 / 标准先按空集合失败关闭，
    // 标准随后从 RoomTempScopeStore 读本账号可见小区，绝不在等待期间露出全量。
    val initialVisible = remember(license.level) {
        if (AccessPolicy.seesAllData(license.level)) null else emptySet<String>()
    }

    val vm = rememberMatrixViewModel(
        ctx, db, violationDb, rtisDb, scope, initialCommunity, initialBuilding, initialVisible
    )
    LaunchedEffect(license.level) {
        vm.visibleCommunities = RoomTempScopeStore.visibleFor(ctx, license.level)
    }

    // 待定位的卡号（只用来滚一次，定位完就清空）与要一直高亮的卡号
    var focusNo by remember { mutableStateOf(focusCardNo.trim().ifBlank { null }) }
    var pendingFocus by remember { mutableStateOf(focusNo) }

    // Token 独立库里只要还有一张「有效」的票，右上角才露出「更新」按钮；默认是隐藏的
    // 1.9.39：只有能「更新室温」的级别（专业及以上）才去订阅 token_vault；
    // 低级别连这条 Flow 都不起，页面里不留任何与 Token 库有关的数据流。
    val vaultRows by remember(tokenDb, canUpdate) {
        if (canUpdate) tokenDb.tokenVaultDao().observeAll() else kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val hasAliveToken = vaultRows.any { it.aliveStatus == TokenEntity.ALIVE_OK }

    var showUpdateDialog by remember { mutableStateOf(false) }
    var updateScopeText by remember { mutableStateOf("") }
    var warmRefreshKey by remember { mutableIntStateOf(0) }

    // 分层返回：已经选了大楼（正在看矩阵）时，侧滑 / 系统返回先退回「用暖率排行」，
    // 排行状态下再返回才退出本页；长按详情、用暖率、更新进度等弹窗是独立窗口，会先自己吃掉返回。
    val inMatrix = vm.community != null && vm.building != null
    BackHandler(enabled = inMatrix) {
        vm.onBuildingSelected("")
    }
    fun backOneLayer() {
        if (inMatrix) vm.onBuildingSelected("") else nav.popBackStack()
    }

    // 排行区状态上提到本屏：进过矩阵再返回排行时，直接用已加载好的快照和上一次的滚动位置，
    // 不闪「正在统计用暖率…」，也不会滚回顶部（从排行双击某栋楼进矩阵是主要入口）。
    // 小区 / 阈值 / 刷新 / 数据版本变化时才重新装载。
    val rankCommunity = vm.community
    val rankMinTotal = prefs.rankMinTotal
    var rankSnapshot by remember(rankCommunity, rankMinTotal, warmRefreshKey, vm.dataVer) {
        mutableStateOf<RankSnapshot?>(null)
    }
    var rankLoading by remember(rankCommunity, rankMinTotal, warmRefreshKey, vm.dataVer) {
        mutableStateOf(rankCommunity != null)
    }
    LaunchedEffect(rankCommunity, rankMinTotal, warmRefreshKey, vm.dataVer) {
        val c = rankCommunity ?: return@LaunchedEffect
        rankLoading = true
        rankSnapshot = runCatching { WarmRankLoader.load(db, c, rankMinTotal) }.getOrNull()
        rankLoading = false
    }
    val rankListState = rememberSaveable(rankCommunity, saver = LazyListState.Saver) { LazyListState() }

    // ── 更新室温：直接向供热运营平台在线取数（自动过滑块 + 登录），写入 room_temp ──
    var showTempDialog by remember { mutableStateOf(false) }
    var tempRunning by remember { mutableStateOf(false) }
    var tempStatus by remember { mutableStateOf("") }
    var tempSummary by remember { mutableStateOf("") }
    val tempLogs = remember { mutableStateListOf<String>() }

    fun updateRoomTempOnline() {
        if (!canUpdate) {
            Toast.makeText(ctx, "当前功能暂不可用", Toast.LENGTH_SHORT).show()
            return
        }
        if (tempRunning) return
        val c = vm.community
        if (c == null) {
            Toast.makeText(ctx, "请先在上方选择小区", Toast.LENGTH_SHORT).show()
            return
        }
        val b = vm.building
        tempLogs.clear()
        tempSummary = ""
        tempStatus = "连接供热平台…"
        showTempDialog = true
        tempRunning = true
        scope.launch {
            try {
                val sum = RoomTempUpdater.update(ctx, db, c, b) { line ->
                    tempLogs.add(line)
                    if (tempLogs.size > 200) tempLogs.removeAt(0)
                    tempStatus = line
                }
                tempSummary = sum.detailText()
                Toast.makeText(ctx, sum.toastText(), Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                if (e is java.util.concurrent.CancellationException) throw e
                android.util.Log.e("RoomTemp", "在线更新中断", e)
                tempLogs.add("更新中断：${e.message ?: e.javaClass.simpleName}")
                tempSummary = "更新中断，详见上方日志"
            } finally {
                tempRunning = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("大楼查看") },
                navigationIcon = { IconButton(onClick = { backOneLayer() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "") } },
                actions = {
                    // 更新室温：高级及以上才显示
                    if (canUpdate) {
                        IconButton(onClick = { updateRoomTempOnline() }, enabled = !tempRunning) {
                            Icon(AppIcons.Thermostat, contentDescription = "更新室温", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    // 更新：高级及以上 + Token 库有有效票才显示
                    if (canUpdate && hasAliveToken) {
                        IconButton(onClick = {
                            val c = vm.community
                            when {
                                c == null -> Toast.makeText(ctx, "请先在上方选择小区", Toast.LENGTH_SHORT).show()
                                OnlineQueryRunner.running.value ->
                                    Toast.makeText(ctx, "已有查询在跑，等它结束再更新", Toast.LENGTH_SHORT).show()
                                else -> {
                                    val b = vm.building
                                    // 楼名本身已带小区信息（如「中达尚城一品C3#」），再拼小区名就是重复，只显示楼名
                                    updateScopeText = if (b == null) "$c · 整个小区" else b
                                    scope.launch {
                                        val tk = TokenVaultStore.latestAlivePlain(ctx)
                                        if (tk == null) {
                                            Toast.makeText(ctx, "Token 库里没有可用的有效 token", Toast.LENGTH_SHORT).show()
                                        } else {
                                            val started = OnlineQueryRunner.refreshScope(
                                                ctx, prefs, tk,
                                                communities = setOf(c),
                                                buildings = if (b == null) emptySet() else setOf(b)
                                            )
                                            if (started) {
                                                showUpdateDialog = true
                                            } else {
                                                Toast.makeText(ctx, "已有查询在跑或启动失败，本次未开始更新", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                }
                            }
                        }) {
                            Icon(AppIcons.Update, contentDescription = "更新", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (vm.contentScale != 1f || vm.offsetX != 0f || vm.offsetY != 0f) {
                        IconButton(onClick = { vm.resetTransform() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "复位", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // 1. 顶部控制栏：系统字体放大（老花眼）时限高并可自身滚动，
            //    避免把下面的矩阵 / 用暖率排行挤成一条缝
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (isElderLayout()) 380.dp else 260.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                MatrixControlBar(
                    communities = vm.communitiesList, buildings = vm.buildingsList,
                    community = vm.community, building = vm.building,
                    onCommunitySelect = { vm.onCommunitySelected(it) },
                    onBuildingSelect = { vm.onBuildingSelected(it) },
                    isInspecting = vm.isInspecting, inspectionCount = vm.currentInspectionCount,
                    onInspectClick = { vm.toggleInspect() },
                    onWarmRateClick = { vm.showWarmRate = true }
                )
            }

            HorizontalDivider()

            // 2. 主体：只选小区 → 小区用暖率排行；选了大楼 → 房间矩阵
            val c = vm.community
            val b = vm.building
            when {
                c == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("请选择小区与大楼")
                }

                b == null -> WarmRankSection(
                    community = c,
                    minTotal = rankMinTotal,
                    snapshot = rankSnapshot,
                    loading = rankLoading,
                    listState = rankListState,
                    onDoubleClickBuilding = { vm.onRankBuildingDoubleClick(it) },
                    modifier = Modifier.weight(1f)
                )

                vm.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                vm.matrix != null -> vm.matrix!!.let { matrix ->
                    MatrixTable(
                        matrix = matrix, prefs = prefs,
                        contentScale = vm.contentScale, onScaleChange = { vm.contentScale = it },
                        offsetX = vm.offsetX, offsetY = vm.offsetY,
                        onOffsetChange = { dx, dy -> vm.offsetX = dx; vm.offsetY = dy },
                        onLongClickCell = {
                            Haptics.longPress(view)
                            vm.onCellLongClick(it)
                        },
                        focusCardNo = pendingFocus,
                        highlightCardNo = focusNo,
                        onFocusDone = { found ->
                            if (!found) {
                                Toast.makeText(ctx, "这栋楼里没找到卡号 $pendingFocus", Toast.LENGTH_SHORT).show()
                            }
                            pendingFocus = null
                        }
                    )
                }

                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("请选择小区与大楼")
                }
            }
        }
    }

    // 3. 更新进度小窗（查询一收尾自己关掉，关掉时让用暖率排行重新读一次）
    if (canUpdate && showUpdateDialog) {
        UpdateProgressDialog(
            scopeText = updateScopeText,
            onDismiss = {
                showUpdateDialog = false
                warmRefreshKey++
            }
        )
    }

    // 3.1 室温更新小窗（在线取数；矩阵自动跟着 room_temp 变化刷新 [温]）
    if (canUpdate && showTempDialog) {
        RoomTempUpdateDialog(
            running = tempRunning,
            status = tempStatus,
            logs = tempLogs,
            summary = tempSummary,
            onDismiss = { showTempDialog = false }
        )
    }

    // 4. 长按详情弹窗
    vm.selectedProfile?.let { profile ->
        ProfilePopup(
            profile = profile,
            onDismiss = { vm.selectedProfile = null },
            onCopy = { vm.copyCardNo(clipboardManager) },
            onMarkViolation = { vm.markViolation { } },
            // 稽查上报：级别不足时传 null，按钮不出现（不弹"需要更高权限"这类暴露门槛的提示）
            onAuditReport = if (AccessPolicy.allows(license.level, LicenseFeature.AUDIT_REPORT)) {
                { nav.navigate("audit_report/${profile.cardNo}") }
            } else null
        )
    }

    // 5. 用暖率弹窗（仅选了大楼时可用）
    if (vm.showWarmRate) {
        val c = vm.community
        val b = vm.building
        if (c != null && b != null) {
            // 用暖率：优先读预计算表 warm_stat（毫秒级），无缓存时补算一次并写回
            var communityWarm by remember(c) { mutableStateOf<WarmStatRow?>(null) }
            var buildingWarm by remember(c, b) { mutableStateOf<WarmStatRow?>(null) }
            var unitWarm by remember(c, b) { mutableStateOf<List<WarmStatRow>>(emptyList()) }
            var warmLoading by remember(c, b) { mutableStateOf(true) }
            LaunchedEffect(c, b, vm.dataVer) {
                warmLoading = true
                val snap = WarmStatReader.load(ctx, db, c, b)
                communityWarm = snap.community
                buildingWarm = snap.building
                unitWarm = snap.units
                warmLoading = false
            }

            WarmRateDialog(
                community = c, building = b,
                communityStat = communityWarm,
                buildingStat = buildingWarm,
                unitStats = unitWarm,
                loading = warmLoading,
                onDismiss = { vm.showWarmRate = false }
            )
        }
    }
}