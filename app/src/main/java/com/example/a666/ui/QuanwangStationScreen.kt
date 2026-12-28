package com.example.a666.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import android.widget.Toast
import com.example.a666.logic.FavStore
import com.example.a666.logic.PlatformAccountStore
import com.example.a666.logic.QuanwangStationReader
import com.example.a666.logic.RezhanStore
import com.example.a666.logic.SystemConfigStore
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseStore
import com.example.a666.network.QuanwangClient
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.lock.overlayAllowed

/** 缓存时间戳 → 「12:31」；跨天的显示「12-14 12:31」 */
private fun stamp(ts: Long): String {
    val now = System.currentTimeMillis()
    val fmt = SimpleDateFormat(
        if (now - ts > 24L * 60 * 60 * 1000) "MM-dd HH:mm" else "HH:mm",
        Locale.getDefault()
    )
    return fmt.format(Date(ts))
}

/**
 * 关注用的稳定 key：平台系统名（tree 的 code，含低区 / 高区，一卡一值）；
 * 万一没有系统名，退回「站码 + 显示名」，保证同一张卡前后算同一个关注项。
 */
private fun cardKey(c: QuanwangStationReader.Card): String =
    c.sysName.ifBlank { "st:" + c.stationCode + "|" + c.title + "|" + c.zone }

/**
 * 全网小区页：一个换热系统（低区 / 高区分开）一张卡片，按模板版式展示 15 个点位。
 *
 * 数据实时从全网平衡平台取，**每次刷新成功就把整份结果写进 all_rezhan.db（[RezhanStore]）**：
 * 进页面先读快照秒开，再在后台刷新，刷新成功覆盖快照；刷新失败（断网 / 平台拒绝）时
 * 页面上仍是上一次的快照，不会变成空白。
 * 账号只认「设置 → 平台账号管理」里选定的全网账号，登录凭证沿用 [QuanwangClient] 的缓存，
 * 被别的设备顶掉（1005）会自动重登一次；平台拒绝密码时把平台原话显示出来，不重试。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuanwangStationScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val license by LicenseStore.state.collectAsState()
    // 专业及以上：all 版全量 + 全量快照；标准：有权限版，只列本账号可见小区，不碰全量快照
    val includeAll = AccessPolicy.seesAllData(license.level)

    var account by remember { mutableStateOf<PlatformAccountStore.Account?>(null) }
    var loading by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0) }
    // 5300 泵频率复核进度（8543 反馈全 0 的那批卡片）
    var pumpDone by remember { mutableStateOf(0) }
    var pumpTotal by remember { mutableStateOf(0) }
    // 权限外系统的「采暖类型 / 温度加权」按系统单查进度（首次刷新才走）
    var cfgDone by remember { mutableStateOf(0) }
    var cfgTotal by remember { mutableStateOf(0) }
    var cards by remember { mutableStateOf<List<QuanwangStationReader.Card>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    /** 当前显示的是不是本地快照、快照是什么时候写的（0 表示还没有快照） */
    var snapAt by remember { mutableStateOf(0L) }

    // 筛选：只留一个「小区名模糊搜索」输入框（原来的小区 / 分区两个下拉已去掉）
    var query by rememberSaveable { mutableStateOf("") }

    // ── 重点关注（V1 方案）──
    // 关注集合按「全网账号 id」隔离存；「只看关注」筛选态也记忆（退出页面、杀进程都保持）。
    var accId by remember { mutableLongStateOf(0L) }
    var favs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var favMode by rememberSaveable { mutableStateOf(false) }
    var favLoaded by remember { mutableStateOf(false) }
    var favTarget by remember { mutableStateOf<QuanwangStationReader.Card?>(null) }

    fun setFavMode(on: Boolean) {
        favMode = on
        FavStore.setMode(ctx, FavStore.KIND_QW, accId, on)
    }

    fun toggleFav(card: QuanwangStationReader.Card) {
        favs = FavStore.toggle(ctx, FavStore.KIND_QW, accId, cardKey(card))
    }

    // 先按关注收窄，再按小区名模糊搜索
    val base = remember(cards, favMode, favs) {
        if (favMode) cards.filter { cardKey(it) in favs } else cards
    }

    // 模糊匹配：小区名（不含低区/高区后缀）或完整显示名里包含关键字即命中
    val shown = remember(base, query) {
        val q = query.trim()
        if (q.isEmpty()) base
        else base.filter {
            it.title.contains(q, ignoreCase = true) || (it.title + it.zone).contains(q, ignoreCase = true)
        }
    }

    fun refresh(acc: PlatformAccountStore.Account, onlyFav: Boolean = false) {
        if (loading) return
        if (onlyFav && favs.isEmpty()) {
            Toast.makeText(ctx, "关注列表是空的，先长按卡片加入重点关注", Toast.LENGTH_SHORT).show()
            return
        }
        loading = true
        error = ""
        done = 0
        total = 0
        pumpDone = 0
        pumpTotal = 0
        cfgDone = 0
        cfgTotal = 0
        scope.launch {
            try {
                val snap = QuanwangStationReader.load(
                    ctx, acc,
                    onProgress = { d, t ->
                        done = d
                        total = t
                    },
                    onPump = { d, t ->
                        pumpDone = d
                        pumpTotal = t
                    },
                    onCfg = { d, t ->
                        cfgDone = d
                        cfgTotal = t
                    },
                    allSystems = includeAll,
                    // 关注态：只请求关注的那几个系统（几百个系统里只取关注的）
                    onlySystems = if (onlyFav) favs else null
                )
                // 刷新出来的卡片同样要补上采暖类型 / 温度加权（这两项来自平台配置缓存）
                val fresh = SystemConfigStore.enrichAsync(ctx, snap.cards)
                if (onlyFav) {
                    // 只刷了关注小区：把刷到的结果合并回现有列表，其余卡片保持原样不动。
                    // 这一轮**不写 all_rezhan 快照**——快照只能由全量刷新写，只刷一部分写下去会变成残缺的一份。
                    val merged = LinkedHashMap<String, QuanwangStationReader.Card>()
                    cards.forEach { merged[cardKey(it)] = it }
                    fresh.forEach { merged[cardKey(it)] = it }
                    cards = merged.values.toList()
                    if (snap.cards.isEmpty()) error = "关注的小区这次没取到数据（平台可能暂无上报）"
                } else {
                    cards = fresh
                    // 只有专业及以上才写全量快照；标准不能把全量结果落盘，也不能读它
                    if (includeAll) {
                        val at = runCatching { RezhanStore.save(ctx, snap.cards) }.getOrDefault(0L)
                        if (at > 0) snapAt = at
                    }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: QuanwangClient.CredentialError) {
                // 平台明确拒绝：只显示原话，不自动重试（连续错密码会锁号）
                error = "登录失败：${e.message}"
            } catch (e: Exception) {
                error = e.message ?: "刷新失败"
            } finally {
                loading = false
            }
        }
    }

    // 进页面：① 专业及以上先读 all_rezhan.db 快照秒开；② 有账号再立刻刷新一次覆盖它
    // 标准不读也不写这份全量快照，只走有权限接口实时取。
    // key 绑定 includeAll：停留在本页期间授权降级时立即清掉内存中的全量快照卡片，
    // 绝不把专业级的权限外小区继续展示给标准账号；升级时也会切到对应口径。
    LaunchedEffect(includeAll) {
        if (includeAll) {
            val cached = runCatching { RezhanStore.read(ctx) }.getOrNull()
            if (cached != null) {
                // 快照里没有采暖类型 / 温度加权（这两项是配置，不进快照），用本地配置缓存补上
                cards = SystemConfigStore.enrichAsync(ctx, cached.cards)
                snapAt = cached.savedAt
            }
        } else {
            cards = emptyList()
            snapAt = 0L
        }
        val acc = PlatformAccountStore.selected(ctx, PlatformAccountStore.ALL_NET)
        account = acc
        accId = acc?.id ?: 0L
        favs = FavStore.load(ctx, FavStore.KIND_QW, accId)
        favMode = FavStore.mode(ctx, FavStore.KIND_QW, accId)
        favLoaded = true
        // 关注筛选态会记忆：进来就只刷关注的那几个小区，不再整站跑一遍
        if (acc != null) refresh(acc, onlyFav = favMode)
    }

    // 「★ 关注 N」胶囊：平时描边，处于关注筛选态时实心主色；和搜索框同一行，不单独占一行
    val favChip: @Composable (Modifier) -> Unit = { m ->
        androidx.compose.material3.OutlinedButton(
            onClick = { setFavMode(!favMode) },
            modifier = m,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            colors = if (favMode) androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White
            ) else androidx.compose.material3.ButtonDefaults.outlinedButtonColors()
        ) {
            Text(
                if (favMode) "★关注 ${favs.size}" else "★关注",
                fontSize = 12.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("全网小区", fontSize = 22.sp, fontWeight = FontWeight.Bold) },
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
        // 顶部功能区（账号 / 刷新 / 快照时间 / 进度 / 搜索）固定在顶部、不随卡片滚动；
        // 下面只把小区卡片放进 LazyColumn —— 全网小区有几百个，卡片必须保持 lazy 组合，
        // 不能改成 verticalScroll + forEach（一次性全部组合会堵住主线程）。
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
        Column(Modifier.fillMaxWidth()) {

            // 系统字体放大后，提示文字和「刷新」按钮各占一段宽度会把整句挤成三四行窄条，
            // 大字体时提示单独占一整行，按钮落到下面。
            val bigTop = isLargeFont()
            if (bigTop) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        account?.let { "使用账号：${it.username}" }
                            ?: "还没有可用的全网账号，请到「设置 → 平台账号管理」录入",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { account?.let { refresh(it, onlyFav = favMode) } },
                    enabled = !loading && account != null
                ) {
                    Text(if (loading) "刷新中…" else "刷新")
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        account?.let { "使用账号：${it.username}" }
                            ?: "还没有可用的全网账号，请到「设置 → 平台账号管理」录入",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = { account?.let { refresh(it, onlyFav = favMode) } },
                        enabled = !loading && account != null
                    ) {
                        Text(if (loading) "刷新中…" else "刷新")
                    }
                }
            }

            // 快照时间：先显示上次成功刷新的样子，加载/刷新都是在这一份上做的
            if (snapAt > 0) {
                Text(
                    "快照 " + stamp(snapAt) + if (loading) " · 正在刷新…" else "",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }

            // 进度 / 结果 / 错误
            if (loading) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            // 三条线同时跑，按「谁还没收口」轮着报：数据 → 采暖配置 → 泵频率
                            total > 0 && done < total -> "读取中… $done / $total"
                            cfgTotal > 0 && cfgDone < cfgTotal -> "补采暖配置… $cfgDone / $cfgTotal"
                            pumpTotal > 0 && pumpDone < pumpTotal -> "复核泵频率… $pumpDone / $pumpTotal"
                            cfgTotal > 0 -> "补采暖配置… $cfgDone / $cfgTotal"
                            pumpTotal > 0 -> "复核泵频率… $pumpDone / $pumpTotal"
                            total > 0 -> "读取中… $done / $total"
                            else -> "正在登录全网平台…"
                        },
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            } else if (error.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(error, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(8.dp))

            // ── 筛选：小区名搜索 + 关注胶囊同一行 ──
            if (account != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (cards.isNotEmpty()) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            placeholder = { Text("搜索小区名", fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, "", Modifier.size(18.dp)) },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(Icons.Default.Close, "", Modifier.size(16.dp))
                                    }
                                }
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.width(8.dp))
                    favChip(Modifier)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    if (favMode) "只刷新关注 ${favs.size} 个 · 不写快照"
                    else "共 ${shown.size} 个小区",
                    fontSize = 11.sp,
                    color = if (favMode) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(6.dp))
            }
        }   // 顶部功能区（固定）

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
        if (cards.isEmpty() && !loading) {
            item(key = "empty") {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (error.isBlank()) "还没有数据，点右上角「刷新」" else "没有取到小区数据",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        } else if (shown.isEmpty()) {
            item(key = "no_match") {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text("没有符合条件的小区", fontSize = 14.sp, color = MaterialTheme.colorScheme.outline)
                }
            }
        } else {
            // 只有屏幕内几张卡片参与组合：几百个小区也能秒开，滚动不卡
            items(shown) { card ->
                val isFav = cardKey(card) in favs
                val onLong: () -> Unit = { favTarget = card }
                if (card.source == QuanwangStationReader.Card.SRC_RT) {
                    RoomTempCard(card, isFav = isFav, onLongPress = onLong)
                } else {
                    StationCard(card, isFav = isFav, onLongPress = onLong)
                }
            }
        }
        item(key = "tail") { Spacer(Modifier.height(6.dp)) }
        }   // LazyColumn
        }   // 外层 Column（顶部功能区 + 列表）
    }

    // ── 重点关注确认框（长按小区卡片；已关注问是否取消） ──
    favTarget?.let { card ->
        if (overlayAllowed()) {
            val on = cardKey(card) in favs
            val label = (card.title + card.zone).trim()
            AlertDialog(
                onDismissRequest = { favTarget = null },
                title = { Text(if (on) "取消重点关注" else "重点关注", fontSize = 16.sp) },
                text = {
                    Text(
                        if (on) "「$label」已在重点关注里，确定移出？\n移出后仍可在全部小区里正常查看。"
                        else "把「$label」加入重点关注？\n加入后可在筛选里只看重点关注，刷新也只刷新关注的小区。",
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        toggleFav(card)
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

/**
 * 卡片配色与主页统一（方案 B）：
 * 卡片=surface（浅色纯白 / 深色 #1C1F24）、圆角 12dp；
 * 正文=onSurface，弱化文字=outline，分隔线=outlineVariant。
 */
private val cardBg: Color
    @Composable get() = MaterialTheme.colorScheme.surface
private val ink: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface
private val inkDim: Color
    @Composable get() = MaterialTheme.colorScheme.outline

/** 阀门两行共用的标签文字：GD 行显示它，FK 行用同字同字号的透明占位，两行数值起始 x 因此必然一致。 */
private const val VALVE_LABEL = "电调阀："

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StationCard(
    card: QuanwangStationReader.Card,
    isFav: Boolean = false,
    onLongPress: () -> Unit = {}
) {
    val elder = isElderLayout()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = {}, onLongClick = onLongPress),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            // 标题：小区名 + 分区（居中，同方案 B 图）
            // 老花眼档：标题可换行、居中对齐，分区与 ★ 另起一行，不再左右硬挤
            if (elder) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(card.title, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    if (card.zone.isNotEmpty() || isFav) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (card.zone.isNotEmpty()) Text(card.zone, fontSize = elderFont(10.5f, 12f), color = inkDim)
                            if (isFav) {
                                if (card.zone.isNotEmpty()) Spacer(Modifier.width(6.dp))
                                Text("★", fontSize = 12.sp, color = Color(0xFFE8A33D))
                            }
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(card.title, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = ink)
                    if (card.zone.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(card.zone, fontSize = 10.5.sp, color = inkDim, modifier = Modifier.padding(bottom = 3.dp))
                    }
                    if (isFav) {
                        Spacer(Modifier.width(6.dp))
                        Text("★", fontSize = 12.sp, color = Color(0xFFE8A33D), modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Hairline()
            Spacer(Modifier.height(8.dp))

            // 上半区按模板：右列两行（电调阀 GD / FK）同起点，左列两行（全网平衡 / 目标温度）
            //   全网平衡 | 电调阀 GD
            //   目标温度 | FK
            //   实际温度 | 瞬时流量 | 水箱液位（整行三格）
            // 老花眼档：全部改单列、每项占整行，名字一行、数值另起一行（见 MetricLine）。
            if (elder) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricLine("全网平衡", v(card, "shifoupingheng"))
                    MetricLine("目标温度", v(card, "benzhanmubiaowendu"))
                    MetricLine(VALVE_LABEL, "GD " + v(card, "famensheding"), suffix = "")
                    MetricLine(VALVE_LABEL, "FK " + v(card, "famenfankui"), suffix = "")
                    MetricLine("实际温度", v(card, "pingjunwendu"), fontSize = 11f)
                    MetricLine("瞬时流量", v(card, "shunshiliuliang"), fontSize = 11f)
                    MetricLine("水箱液位", v(card, "yewei"), fontSize = 11f)
                    MetricLine("采暖类型", card.heatType.ifBlank { "未标注" }, fontSize = 11f)
                    MetricLine("温度加权", card.tempWeight.ifBlank { "--" }, fontSize = 11f)
                }
            } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1.05f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetricLine("全网平衡", v(card, "shifoupingheng"))
                        MetricLine("目标温度", v(card, "benzhanmubiaowendu"))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetricLine(VALVE_LABEL, "GD " + v(card, "famensheding"), suffix = "")
                        Row {
                            // 透明占位与上面的标签字符、字号完全相同 → 宽度相同 → FK 与 GD 数值左边缘对齐
                            Text(
                                VALVE_LABEL,
                                fontSize = 12.sp,
                                color = Color.Transparent,
                                maxLines = 1
                            )
                            Text(
                                "FK " + v(card, "famenfankui"),
                                fontSize = 12.sp,
                                color = ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    MetricLine("实际温度", v(card, "pingjunwendu"), Modifier.weight(1.05f), 10.5f)
                    MetricLine("瞬时流量", v(card, "shunshiliuliang"), Modifier.weight(1.15f), 10.5f)
                    MetricLine("水箱液位", v(card, "yewei"), Modifier.weight(1f), 10.5f)
                }
                // 平台配置项：采暖类型 + 温度加权（固定占两行，平台没配就显示「未标注 / --」）
                MetricLine("采暖类型", card.heatType.ifBlank { "未标注" }, fontSize = 11f)
                MetricLine("温度加权", card.tempWeight.ifBlank { "--" }, fontSize = 11f)
            }
            }

            Spacer(Modifier.height(8.dp))
            Hairline()
            Spacer(Modifier.height(8.dp))

            // 下半区：两列四行（一网 / 二网 的供回水压力与温度）；老花眼档改单列八行
            if (elder) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricLine("一网供水压力", v(card, "yigongyali"))
                    MetricLine("一网回水压力", v(card, "yihuiyali"))
                    MetricLine("二网供水压力", v(card, "ergongyali"))
                    MetricLine("二网回水压力", v(card, "erhuiyali"))
                    MetricLine("一网供水温度", v(card, "yigongwendu"))
                    MetricLine("一网回水温度", v(card, "yihuiwendu"))
                    MetricLine("二网供水温度", v(card, "ergongwendu"))
                    MetricLine("二网回水温度", v(card, "erhuiwendu"))
                }
            } else {
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MetricLine("一网供水压力", v(card, "yigongyali"))
                    MetricLine("一网回水压力", v(card, "yihuiyali"))
                    MetricLine("二网供水压力", v(card, "ergongyali"))
                    MetricLine("二网回水压力", v(card, "erhuiyali"))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MetricLine("一网供水温度", v(card, "yigongwendu"))
                    MetricLine("一网回水温度", v(card, "yihuiwendu"))
                    MetricLine("二网供水温度", v(card, "ergongwendu"))
                    MetricLine("二网回水温度", v(card, "erhuiwendu"))
                }
            }
            }

            if (card.pump.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                PumpLine(card)
            }

            if (card.dataTime.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "数据时间 ${card.dataTime}",
                    fontSize = 10.sp,
                    color = inkDim,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

@Composable
private fun MetricLine(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    fontSize: Float = 12f,
    suffix: String = "：",
) {
    if (isElderLayout()) {
        // 老花眼档：名字一行（可换行）、数值另起一行占满整行，绝不截断
        Column(modifier) {
            Text(
                "$label$suffix",
                fontSize = fontSize.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                value,
                fontSize = fontSize.sp,
                fontWeight = FontWeight.SemiBold,
                color = ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }
    Row(modifier) {
        // 单行 + 省略号：格子宽度不够时裁掉尾巴，不能让它溢出盖住右边那一格
        Text(
            "$label$suffix",
            fontSize = fontSize.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            value,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.SemiBold,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // 只吃标签剩下的宽度，绝不画到格子外面去
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

/** 5300 补来的卡片：没有 15 个点位，就按「有多少显示多少」两列排小字 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomTempCard(
    card: QuanwangStationReader.Card,
    isFav: Boolean = false,
    onLongPress: () -> Unit = {}
) {
    val elder = isElderLayout()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = {}, onLongClick = onLongPress),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = cardBg)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (elder) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(card.title, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = ink, textAlign = TextAlign.Center)
                    if (card.zone.isNotEmpty() || isFav) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (card.zone.isNotEmpty()) Text(card.zone, fontSize = elderFont(10.5f, 12f), color = inkDim)
                            if (isFav) {
                                if (card.zone.isNotEmpty()) Spacer(Modifier.width(6.dp))
                                Text("★", fontSize = 12.sp, color = Color(0xFFE8A33D))
                            }
                        }
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(card.title, fontSize = 16.5.sp, fontWeight = FontWeight.SemiBold, color = ink)
                    if (card.zone.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(card.zone, fontSize = 10.5.sp, color = inkDim, modifier = Modifier.padding(bottom = 3.dp))
                    }
                    if (isFav) {
                        Spacer(Modifier.width(6.dp))
                        Text("★", fontSize = 12.sp, color = Color(0xFFE8A33D), modifier = Modifier.padding(bottom = 3.dp))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Hairline()
            Spacer(Modifier.height(8.dp))
            MetricLine("采暖类型", card.heatType.ifBlank { "未标注" }, fontSize = 11f)
            MetricLine("温度加权", card.tempWeight.ifBlank { "--" }, fontSize = 11f)
            Spacer(Modifier.height(6.dp))
            if (card.pump.isNotEmpty()) {
                PumpLine(card)
                Spacer(Modifier.height(6.dp))
            }
            if (card.extra.isEmpty()) {
                Text(
                    card.note.ifBlank { "暂无数据" },
                    fontSize = 12.sp,
                    color = inkDim
                )
            } else {
                // 老花眼档：两列改单列整行
                if (elder) {
                    card.extra.forEach { (label, value) ->
                        MetricLine(label, value, Modifier.fillMaxWidth(), 11f)
                        Spacer(Modifier.height(6.dp))
                    }
                } else {
                    card.extra.chunked(2).forEach { row ->
                        Row(Modifier.fillMaxWidth()) {
                            row.forEach { (label, value) ->
                                MetricLine(label, value, Modifier.weight(1f), 11f)
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
                if (card.note.isNotBlank()) {
                    Text(card.note, fontSize = elderFont(10f, 12f), color = inkDim, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/**
 * 循环泵频率一行：「循环泵：1# 38.24  2# 42.96 Hz」，最右边小字标来源（8543 / 5300）。
 * 两台泵都停时显示「全停」——这时数值没有意义，不加单位。
 */
@Composable
private fun PumpLine(card: QuanwangStationReader.Card) {
    if (isElderLayout()) {
        // 老花眼档：泵频整句一行（可换行）、来源另起一行，不再单行截断
        Column(Modifier.fillMaxWidth()) {
            Text(
                "循环泵：" + card.pump + if (card.pump != "全停") " Hz" else "",
                fontSize = 11f.sp,
                color = ink
            )
            if (card.pumpSrc.isNotBlank()) {
                Text(card.pumpSrc, fontSize = elderFont(9f, 11f), color = inkDim)
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("循环泵：", fontSize = 11f.sp, color = inkDim, maxLines = 1)
        Text(
            card.pump,
            fontSize = 11f.sp,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (card.pump != "全停") {
            Spacer(Modifier.width(3.dp))
            Text("Hz", fontSize = 11f.sp, color = inkDim, maxLines = 1)
        }
        if (card.pumpSrc.isNotBlank()) {
            Spacer(Modifier.weight(1f))
            Text(card.pumpSrc, fontSize = 9f.sp, color = inkDim, maxLines = 1)
        }
    }
}

@Composable
private fun Hairline() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}

private fun v(card: QuanwangStationReader.Card, id: String): String = card.values[id] ?: "--"

