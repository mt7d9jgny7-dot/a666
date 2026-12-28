package com.example.a666.ui

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.data.AppDatabase
import com.example.a666.data.DbTarget
import com.example.a666.logic.FavStore
import com.example.a666.logic.PlatformAccountStore
import com.example.a666.logic.RoomTempBrowser
import com.example.a666.logic.RoomTempQueryRunner
import com.example.a666.logic.RoomTempScopeStore
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseStore
import com.example.a666.ui.appColors
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.Checkbox
import com.example.a666.ui.ha.DropdownMenuItem
import com.example.a666.ui.components.elderMaxLines
import com.example.a666.ui.lock.overlayAllowed

/**
 * 室温查询页（浏览 + 更新两件事）。
 *
 * 打开页面先读库：`room_temp` 里已有的室温记录全量列出来，可按「小区」「是否缴费」筛选；
 * 库里没有数据也照常显示（只是列表为空），不会自动登录平台。
 *
 * 「更新数据」点下去才连平台，顺序是：
 *   锁定按钮 → 登录并拉「有室温设备的小区」→ 弹出小区勾选框 → 勾选后点「查询」
 *   → 逐小区取数入库 → 解锁按钮 → 重新读库并把全部数据列出来。
 *
 * 真正的网络任务跑在 [RoomTempQueryRunner]（进程级后台任务）：勾选框关掉、退出本页、
 * 切页面、息屏、回桌面都会继续查；回到本页时订阅同一份状态，进度与结果都还在原处。
 *
 * 账号密码只有一份来源：设置 → 平台账号管理里选定的「室温」账号。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomTempQueryScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val dbTarget by DbTarget.active.collectAsState()
    val db = remember(dbTarget) { AppDatabase.get(ctx) }
    val scope = rememberCoroutineScope()
    val snap by RoomTempQueryRunner.state.collectAsState()
    val license by LicenseStore.state.collectAsState()
    // 专业及以上：全网名单；标准：账号可见范围
    val includeAll = AccessPolicy.seesAllData(license.level)
    val busy = snap.running

    // 双击卡号跳大楼矩阵前的列表位置：存下「第一可见项 + 偏移」，从矩阵返回时原样还原
    val listState = rememberLazyListState()
    var returnIndex by rememberSaveable { mutableIntStateOf(-1) }
    var returnOffset by rememberSaveable { mutableIntStateOf(0) }

    var account by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<List<RoomTempBrowser.Row>>(emptyList()) }
    // 筛选条件跨页面重建保留（枚举存 name，避免 Parcelable 依赖）
    var community by rememberSaveable { mutableStateOf("") }
    var payName by rememberSaveable { mutableStateOf(RoomTempBrowser.PayFilter.ALL.name) }
    val pay = RoomTempBrowser.PayFilter.valueOf(payName)

    // 更新数据的两段式：先拉小区（pendingPick），拉到了才弹勾选框
    var pendingPick by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pickFilter by remember { mutableStateOf("") }
    var communityMenu by remember { mutableStateOf(false) }
    var payMenu by remember { mutableStateOf(false) }

    // ── 重点关注（V1 方案）──
    // 关注集合按「室温账号 id」隔离存（换账号不会把 A 的关注带到 B）；
    // 「只看关注」这个筛选态也一起记住：退出页面、杀进程再进来都还是当时的样子。
    var roomAccountId by remember { mutableLongStateOf(0L) }
    var favs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var favMode by rememberSaveable { mutableStateOf(false) }
    var favLoaded by remember { mutableStateOf(false) }
    /** 关注态点「更新数据」：登录拉到小区后自动只查关注小区，不弹勾选框 */
    var favPickOnly by remember { mutableStateOf(false) }
    /** 长按卡片弹出的确认框目标 */
    var favTarget by remember { mutableStateOf<RoomTempBrowser.Row?>(null) }

    fun setFavMode(on: Boolean) {
        favMode = on
        FavStore.setMode(ctx, FavStore.KIND_RT, roomAccountId, on)
    }

    fun toggleFav(r: RoomTempBrowser.Row) {
        favs = FavStore.toggle(ctx, FavStore.KIND_RT, roomAccountId, r.cardNo)
    }

    // 进页面读账号 + 读库；每次查询结束（running 落回 false）再读一次库，新数据立刻出现。
    // 可见范围：专业及以上全量；标准只读本账号可见小区，没缓存时为空（不退化全量）。
    LaunchedEffect(snap.running, license.level) {
        if (!snap.running) {
            val acc = PlatformAccountStore.selected(ctx, PlatformAccountStore.ROOM)
            account = acc?.username.orEmpty()
            roomAccountId = acc?.id ?: 0L
            // 关注集合与筛选态每次进页面读一次（之后由界面自己维护并即时落盘）
            if (!favLoaded) {
                favs = FavStore.load(ctx, FavStore.KIND_RT, roomAccountId)
                favMode = FavStore.mode(ctx, FavStore.KIND_RT, roomAccountId)
                favLoaded = true
            }
            val visible = RoomTempScopeStore.visibleFor(ctx, license.level)
            rows = RoomTempBrowser.load(ctx, visible)
        }
    }

    // 拉小区这一段结束：拿到列表就弹勾选框，失败（红字）就什么都不做，按钮已解锁
    LaunchedEffect(snap.running, snap.picker, snap.error) {
        if (pendingPick && !snap.running && !snap.error) {
            if (snap.picker.isNotEmpty()) {
                if (favPickOnly) {
                    // 关注态：只把关注卡片所在的小区勾上，直接开查，不再弹勾选框
                    val targets = rows.filter { it.cardNo in favs }
                        .map { it.community.ifBlank { "（无小区）" } }
                        .toSet()
                    val keys = snap.picker.filter { it.name in targets && it.queryable }
                        .map { it.key }.toSet()
                    if (keys.isEmpty()) {
                        Toast.makeText(
                            ctx,
                            "关注的卡片所在的小区不在可查询列表里，这次没有查询",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        RoomTempQueryRunner.querySelected(ctx, keys)
                    }
                } else {
                    checked = emptySet()
                    pickFilter = ""
                    showPicker = true
                }
            }
            pendingPick = false
            favPickOnly = false
        }
    }

    val communities = remember(rows) { RoomTempBrowser.communities(rows) }
    // 关注态下参与更新的卡片（不受小区 / 缴费筛选影响，只认关注集合）
    val favRows = remember(rows, favs) { rows.filter { it.cardNo in favs } }
    val favCommunities = remember(favRows) {
        favRows.map { it.community.ifBlank { "（无小区）" } }.distinct()
    }
    val shown = remember(rows, community, pay, favMode, favs) {
        val base = RoomTempBrowser.apply(rows, RoomTempBrowser.Filter(community, pay))
        // 关注筛选与小区 / 缴费可叠加：先按关注收窄，再按小区、缴费过滤
        if (favMode) base.filter { it.cardNo in favs } else base
    }

    // 从矩阵返回：等列表读库完成（shown 有内容）再滚回双击的那一条，太早滚会因为还没有 item 而停在顶部。
    // 注意 key 里不放 returnIndex：刚双击时它刚被赋值，若作为 key 会立刻在本页滚一次并把值清掉，返回时就没目标了。
    LaunchedEffect(rows.size, shown.size) {
        val idx = returnIndex
        if (idx >= 0 && shown.isNotEmpty()) {
            // 还原到离开时的第一条可见卡片与滚动偏移，用户看到的还是双击前那一屏
            listState.scrollToItem(idx.coerceAtMost(shown.size - 1), returnOffset)
            returnIndex = -1
            returnOffset = 0
        }
    }

    /** 双击卡号：查这户在「用户信息」表里的小区/大楼，直接跳到大楼矩阵并定位到该房间 */
    fun openMatrix(r: RoomTempBrowser.Row) {
        val no = r.cardNo.trim()
        if (no.isEmpty()) return
        val index = shown.indexOfFirst { it.cardNo == r.cardNo }
        scope.launch {
            val u = withContext(Dispatchers.IO) {
                runCatching { db.userInfoDao().getByCardNo(no) }.getOrNull()
            }
            var targetComm = u?.community.orEmpty().trim()
            var targetBld = u?.building.orEmpty().trim()

            // 用户信息里没有这张卡（或整表还没导入这个小区）时，退一步从室温记录的地址里拆楼号
            if (targetComm.isEmpty() || targetBld.isEmpty()) {
                targetComm = r.community.trim()
                val buildings = withContext(Dispatchers.IO) {
                    runCatching { db.userInfoDao().getBuildings(targetComm) }.getOrDefault(emptyList())
                }
                if (buildings.isEmpty()) {
                    Toast.makeText(ctx, "本地用户信息里还没有「$targetComm」，先导入该小区再跳转", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val want = parseBuildingNo(targetComm, r.address)
                targetBld = buildings.firstOrNull { buildingNo(it) == want }.orEmpty()
                if (targetBld.isEmpty()) {
                    Toast.makeText(ctx, "大楼名称对不上：$targetComm $want", Toast.LENGTH_SHORT).show()
                    return@launch
                }
            }

            if (index >= 0) {
                returnIndex = listState.firstVisibleItemIndex
                returnOffset = listState.firstVisibleItemScrollOffset
            }
            nav.navigate(
                "matrix?c=${Uri.encode(targetComm)}&b=${Uri.encode(targetBld)}&f=${Uri.encode(no)}"
            )
        }
    }

    /** 更新数据：拉小区列表（登录 + 站点树）；关注态下自动只查关注卡片所在的小区 */
    fun startUpdate() {
        if (busy) return
        if (account.isBlank()) {
            Toast.makeText(ctx, "还没有可用的室温平台账号，请到「设置 → 平台账号管理」录入", Toast.LENGTH_SHORT).show()
            return
        }
        if (favMode) {
            if (favRows.isEmpty()) {
                Toast.makeText(ctx, "关注列表是空的，先长按卡片加入重点关注", Toast.LENGTH_SHORT).show()
                return
            }
            favPickOnly = true
        } else {
            favPickOnly = false
        }
        pendingPick = true
        RoomTempQueryRunner.login(ctx, includeAll = includeAll)
    }

    // 「★ 关注 N」胶囊：平时是描边，处于关注筛选态时变成实心主色。
    // 三颗胶囊均分一行宽度（各占 1/3），窄屏也不会把「关注」两个字裁成一个「关」。
    val favChip: @Composable (Modifier) -> Unit = { m ->
        OutlinedButton(
            onClick = { setFavMode(!favMode) },
            modifier = m,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            colors = if (favMode) ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White
            ) else ButtonDefaults.outlinedButtonColors()
        ) {
            Text(
                if (favMode) "★关注 ${favs.size}" else "★关注",
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    // 小区筛选胶囊（老花眼档单独占整行）
    val communityPicker: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            OutlinedButton(
                onClick = { communityMenu = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    if (community.isBlank()) "全部小区" else community,
                    fontSize = 12.sp,
                    maxLines = elderMaxLines(1, 2),
                    softWrap = isElderLayout(),
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(Icons.Default.ArrowDropDown, "", Modifier.size(18.dp))
            }
            DropdownMenu(expanded = communityMenu && overlayAllowed(), onDismissRequest = { communityMenu = false }) {
                DropdownMenuItem(text = { Text("全部小区", fontSize = 13.sp) },
                    onClick = { community = ""; communityMenu = false })
                communities.forEach { name ->
                    DropdownMenuItem(
                        text = { Text(name, fontSize = 13.sp) },
                        onClick = { community = name; communityMenu = false }
                    )
                }
            }
        }
    }
    // 是否缴费筛选胶囊
    val payPicker: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            OutlinedButton(
                onClick = { payMenu = true },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    when (pay) {
                        RoomTempBrowser.PayFilter.ALL -> "是否缴费"
                        RoomTempBrowser.PayFilter.PAID -> "已缴"
                        RoomTempBrowser.PayFilter.OWED -> "欠费"
                    },
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(Icons.Default.ArrowDropDown, "", Modifier.size(18.dp))
            }
            DropdownMenu(expanded = payMenu && overlayAllowed(), onDismissRequest = { payMenu = false }) {
                RoomTempBrowser.PayFilter.entries.forEach { p ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                when (p) {
                                    RoomTempBrowser.PayFilter.ALL -> "是否缴费（全部）"
                                    RoomTempBrowser.PayFilter.PAID -> "已缴"
                                    RoomTempBrowser.PayFilter.OWED -> "欠费"
                                },
                                fontSize = 13.sp
                            )
                        },
                        onClick = { payName = p.name; payMenu = false }
                    )
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("室温查询") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp)) {

            // 系统字体放大（老花眼）时头部信息区会吃掉列表空间：头部最多占约四成屏高、自身可滚，
            // 列表区仍保留独立滚动，两边都不至于「看不到、也滑不动」。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {

            // ── 用哪组账号 + 更新数据 ──
            Text(
                if (account.isBlank()) "还没有可用的室温平台账号，请到「设置 → 平台账号管理」录入"
                else "使用账号：$account 进行查询",
                fontSize = 13.sp,
                color = if (account.isBlank()) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { startUpdate() }, enabled = !busy) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (busy) "更新中…" else "更新数据")
                }
                if (busy) {
                    Spacer(Modifier.width(10.dp))
                    OutlinedButton(onClick = { RoomTempQueryRunner.stop() }) {
                        Text("停止", fontSize = 13.sp)
                    }
                }
                if (!isElderLayout()) {
                    Spacer(Modifier.width(10.dp))
                    if (rows.isNotEmpty()) {
                        Text("库内 ${rows.size} 户", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
            if (isElderLayout() && rows.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("库内 ${rows.size} 户", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            }

            // 关注态：把「这次更新只动关注那几户」直接写在按钮下面，点之前就知道范围
            if (favMode) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "只更新关注 ${favRows.size} 户 · 涉及 ${favCommunities.size} 个小区",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (snap.phase.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        snap.phase,
                        fontSize = 12.sp,
                        color = if (snap.error) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.outline
                    )
                }
                if (busy) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "查询在后台进行，可锁屏或切到别的页面，回来接着看进度",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
                if (snap.error) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "提示：平台对连续密码错误会锁定账号。新账号登录出错会先暂停，" +
                            "请核对账号密码（改密码可立即重试）；登录成功过的老账号不受限制。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            if (snap.summary.isNotBlank() && !busy) {
                Spacer(Modifier.height(4.dp))
                Text(snap.summary, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // ── 筛选：小区 + 是否缴费 + 关注（三颗胶囊均分一行，窄屏也不裁字） ──
            // 老花眼档：三颗胶囊各占一整行竖排，文字可换行不截断
            Spacer(Modifier.height(10.dp))
            if (isElderLayout()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    communityPicker(Modifier.fillMaxWidth())
                    payPicker(Modifier.fillMaxWidth())
                    favChip(Modifier.fillMaxWidth())
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    communityPicker(Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    payPicker(Modifier.weight(1f))
                    // 系统字体放大时三颗按钮挤不下：关注胶囊另起一行（见下面 isLargeFont 分支）
                    if (!isLargeFont()) {
                        Spacer(Modifier.width(8.dp))
                        favChip(Modifier.weight(1f))
                    }
                }
                if (isLargeFont()) {
                    favChip(Modifier.fillMaxWidth())
                }
            }

            // 「清空筛选」单独一行右对齐：三颗胶囊占满宽度时不再被挤成竖排
            if (community.isNotBlank() || pay != RoomTempBrowser.PayFilter.ALL || favMode) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = {
                            community = ""
                            payName = RoomTempBrowser.PayFilter.ALL.name
                            if (favMode) setFavMode(false)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) { Text("清空筛选", fontSize = 12.sp) }
                }
            }

            Text(
                when {
                    rows.isEmpty() -> "库里还没有室温记录，点「更新数据」从平台取一次"
                    favMode && shown.isEmpty() -> "还没有关注的卡片：长按卡片可加入重点关注"
                    favMode -> "显示 ${shown.size} 户（关注 ${favs.size} 户）· 双击卡号可看大楼房间"
                    else -> "显示 ${shown.size} 户 / 共 ${rows.size} 户（双击卡号可看大楼房间）"
                },
                fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
            )
            }

            // ── 数据卡片 ──
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f), state = listState) {
                itemsIndexed(shown, key = { _, r -> r.cardNo }) { _, r ->
                    TempCard(
                        r = r,
                        isFav = r.cardNo in favs,
                        onDoubleTapCardNo = { openMatrix(r) },
                        onLongPress = { favTarget = r }
                    )
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }

    // ── 小区勾选框（更新数据的第二步） ──
    if (showPicker && overlayAllowed()) {
        val pickList = remember(snap.picker, pickFilter) {
            val kw = pickFilter.trim()
            if (kw.isEmpty()) snap.picker
            else snap.picker.filter { it.name.contains(kw) }
        }
        val queryableCount = remember(snap.picker) { snap.picker.count { it.queryable } }
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("选择要更新数据的小区", fontSize = 16.sp) },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "共 ${snap.picker.size} 个小区，可查询 $queryableCount 个" +
                            if (includeAll) "（无数据项可勾选，查询时跳过）" else "",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
                    )
                    if (snap.pickerNote.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(snap.pickerNote, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = pickFilter,
                        onValueChange = { pickFilter = it },
                        label = { Text("筛选小区") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (isElderLayout()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("匹配 ${pickList.size} 个", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { checked = checked + pickList.map { it.key } }) {
                                    Text("全选", fontSize = 12.sp)
                                }
                                TextButton(onClick = { checked = emptySet() }) { Text("清空", fontSize = 12.sp) }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = {
                                    checked = checked + pickList.filter { it.queryable }.map { it.key }
                                }) { Text("全选可查询", fontSize = 12.sp) }
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("匹配 ${pickList.size} 个", fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { checked = checked + pickList.map { it.key } }) {
                                Text("全选", fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                checked = checked + pickList.filter { it.queryable }.map { it.key }
                            }) { Text("全选可查询", fontSize = 12.sp) }
                            TextButton(onClick = { checked = emptySet() }) { Text("清空", fontSize = 12.sp) }
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        items(pickList, key = { it.key }) { item ->
                            val on = item.key in checked
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    checked = if (on) checked - item.key else checked + item.key
                                }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = on, onCheckedChange = {
                                    checked = if (on) checked - item.key else checked + item.key
                                })
                                Text(item.name, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                Text(
                                    if (item.devices > 0) "${item.devices} 户" else item.note,
                                    fontSize = 12.sp,
                                    color = if (item.queryable) MaterialTheme.colorScheme.outline
                                    else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (checked.isEmpty()) {
                            Toast.makeText(ctx, "请先勾选小区", Toast.LENGTH_SHORT).show()
                            return@TextButton
                        }
                        showPicker = false
                        RoomTempQueryRunner.querySelected(ctx, checked)
                    }
                ) {
                    val selectedQueryable = snap.picker.count { it.key in checked && it.queryable }
                    Text("查询（$selectedQueryable）")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPicker = false }) { Text("取消") }
            }
        )
    }

    // ── 重点关注确认框（长按卡片触发；已关注的卡片问是否取消） ──
    favTarget?.let { r ->
        if (overlayAllowed()) {
            val on = r.cardNo in favs
            AlertDialog(
                onDismissRequest = { favTarget = null },
                title = { Text(if (on) "取消重点关注" else "重点关注", fontSize = 16.sp) },
                text = {
                    Text(
                        if (on) "${r.cardNo} 已在重点关注里，确定移出？\n移出后仍可在全部卡片里正常查看。"
                        else "把 ${r.cardNo} 加入重点关注？\n加入后可在筛选里只看重点关注，更新数据也只更新这些卡片。",
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        toggleFav(r)
                        favTarget = null
                    }) { Text(if (on) "取消关注" else "加入") }
                },
                dismissButton = {
                    TextButton(onClick = { favTarget = null }) { Text("取消") }
                }
            )
        }
    }
}

private val BUILDING_NO_HEAD = Regex("^[#＃]?\\s*(\\d+)")
private val DIGITS_ONLY = Regex("\\d+")

/** 从室温记录的地址里拆出楼号：`中央檀府7#  1单元  02001` → 7，`陶然美地#3 2单元 802` → 3 */
private fun parseBuildingNo(community: String, address: String): Int? {
    var rest = address.trim()
    if (community.isNotBlank() && rest.startsWith(community)) rest = rest.removePrefix(community).trim()
    return BUILDING_NO_HEAD.find(rest)?.groupValues?.get(1)?.toIntOrNull()
}

/** 楼名里的楼号：`中央檀府18#` / `陶然美地#3` / `3号楼` 都取最后一段数字 */
private fun buildingNo(name: String): Int? =
    DIGITS_ONLY.findAll(name).lastOrNull()?.value?.toIntOrNull()

/** 一条室温记录的用户卡片（卡号后带是否缴费，读数为设备上报时间） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TempCard(
    r: RoomTempBrowser.Row,
    isFav: Boolean = false,
    onDoubleTapCardNo: () -> Unit = {},
    onLongPress: () -> Unit = {}
) {
    val c = appColors()
    val tempText = if (r.temp > 0) String.format("%.1f℃", r.temp) else "—"
    // 长按整张卡片 → 加入 / 取消重点关注；卡号上的双击跳矩阵仍然留在里面那层
    Card(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .combinedClickable(onClick = {}, onLongClick = onLongPress)
    ) {
        Column(Modifier.padding(12.dp)) {
            if (isElderLayout()) {
                // 老花眼档：第一行卡号 + 缴费状态；第二行右侧室温，避免 6 段字挤一条
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            r.cardNo,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f).pointerInput(r.cardNo) {
                                detectTapGestures(onDoubleTap = { onDoubleTapCardNo() })
                            }
                        )
                        Text(
                            if (r.paid) "已缴" else "欠费",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (r.paid) c.ok else c.bad
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (isFav) {
                            Text("★", fontSize = 14.sp, color = Color(0xFFE8A33D))
                            Spacer(Modifier.width(4.dp))
                        }
                        Spacer(Modifier.weight(1f))
                        Text(
                            tempText,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (r.online.contains("在线") && !r.online.contains("离线"))
                                c.ok else MaterialTheme.colorScheme.outline
                        )
                    }
                }
            } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 1.3.49 起不再显示户名（库里也不存），卡号就是这一户的唯一标识；
                // 双击卡号 → 跳到大楼矩阵里这户的房间。
                Text(
                    r.cardNo,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.pointerInput(r.cardNo) {
                        detectTapGestures(onDoubleTap = { onDoubleTapCardNo() })
                    }
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (r.paid) "已缴" else "欠费",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (r.paid) c.ok else c.bad
                )
                Spacer(Modifier.weight(1f))
                if (isFav) {
                    Text("★", fontSize = 14.sp, color = Color(0xFFE8A33D))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    tempText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (r.online.contains("在线") && !r.online.contains("离线"))
                        c.ok else MaterialTheme.colorScheme.outline
                )
            }
            }
            Spacer(Modifier.height(6.dp))
            Text(r.address.ifBlank { r.community }, fontSize = 13.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                "上报时间 ${r.dataTime.ifBlank { "—" }} · ${r.online.ifBlank { "—" }}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
            )
        }
    }
}
