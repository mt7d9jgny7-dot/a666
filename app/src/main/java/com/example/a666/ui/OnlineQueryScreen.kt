package com.example.a666.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavHostController
import com.example.a666.PrefsManager
import com.example.a666.data.AppDatabase
import com.example.a666.data.DbTarget
import com.example.a666.data.TokenCapture
import com.example.a666.logic.OnlineQueryRunner
import com.example.a666.logic.QueryStats
import com.example.a666.network.WeChatTokenHelper
import com.example.a666.ui.components.QueryProgressCard
import com.example.a666.ui.components.dialogMaxHeight
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.Checkbox
import com.example.a666.ui.lock.overlayAllowed

/**
 * 在线查询（独立页面）。
 *
 * 查询本身跑在 [OnlineQueryRunner] 里，属于进程级后台任务：
 * 本页只是它的“显示器”，随时退出、去别的页面都不会中断，再回来接着看日志。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnlineQueryScreen(nav: NavHostController, prefsManager: PrefsManager) {
    val ctx = LocalContext.current

    var token by remember { mutableStateOf(prefsManager.token) }
    val running by OnlineQueryRunner.running.collectAsState()
    val paused by OnlineQueryRunner.paused.collectAsState()
    // 只订阅统计（250ms 一次）。日志照常在后台记录（大楼更新小窗、排查都还要用），
    // 但本页不再显示日志列表：用户要看的是「正在查哪一户」，日志只在需要时去 Token 库/小窗看。
    val stats = OnlineQueryRunner.stats.collectAsState()

    // 查询范围：勾选的小区 + （大楼查看页跑批时）楼栋，一起持久化在 prefs 里
    var scope by remember {
        val saved = OnlineQueryRunner.decodeScope(prefsManager.queryCommunities)
        mutableStateOf(saved.first)
    }
    // 恢复用：上次是不是「按某几栋楼」跑的（大楼查看页的更新按钮），决定「继续」要不要带上楼栋范围
    val scopedBuildings = remember {
        OnlineQueryRunner.decodeScope(prefsManager.queryCommunities).second
    }
    val dbTarget by DbTarget.active.collectAsState()
    val db = remember(dbTarget) { AppDatabase.get(ctx) }
    val communities by remember(db) { db.userInfoDao().observeCommunities() }
        .collectAsState(initial = emptyList())
    var showScopeDialog by remember { mutableStateOf(false) }

    // 进页面恢复上次暂停 / 被系统杀掉的进度
    LaunchedEffect(Unit) { OnlineQueryRunner.restoreState(prefsManager) }

    // token 失效：卡片里有红色提示，这里再补一次 Toast（从别的页面/后台回来时第一时间就能注意到）。
    // 用 derivedStateOf 只取这一个布尔值，避免统计每 250ms 刷新时把整页重组一遍。
    var tokenWarnShown by remember { mutableStateOf(false) }
    val tokenInvalidNow by remember { derivedStateOf { stats.value.tokenInvalid } }
    LaunchedEffect(tokenInvalidNow) {
        if (tokenInvalidNow && !tokenWarnShown) {
            tokenWarnShown = true
            Toast.makeText(
                ctx,
                "Token 已失效：在微信里选「文件传输助手」发送 → 点开链接 → 右上角「…」复制链接 → 返回本页自动填入",
                Toast.LENGTH_LONG
            ).show()
        } else if (!tokenInvalidNow) {
            tokenWarnShown = false
        }
    }

    // 日志追加后自动滚到底部由 LogLines 内置处理，这里不再自己滚

    // 回到前台时自动从剪贴板捡 token（微信里「复制链接」后切回来即可自动填好）
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(resumeTick) {
        if (resumeTick == 0) return@LaunchedEffect
        delay(600) // 等窗口拿到焦点：Android 10+ 无焦点时读剪贴板返回空
        // 捡到就顺手记进 Token 库（加密存，重复的自动跳过，后台探测存活状态）
        val picked = TokenCapture.pickFromClipboard(ctx, TokenCapture.SOURCE_CLIPBOARD_AUTO)
            ?: return@LaunchedEffect
        if (picked != token) {
            token = picked
            Toast.makeText(ctx, "已从剪贴板读取 token", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("在线查询") },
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
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                // 系统字体放大（老花眼）时内容会超出一屏，整页可上下滑动
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // token 输入 + 查询 / 暂停 / 继续
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("token") },
                    placeholder = { Text("粘贴微信授权后的 token") },
                    singleLine = true,
                    // 屏幕上一律打码，避免截图 / 旁人看到 32 位 token
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    enabled = !running
                )
                when {
                    // 跑着：给「暂停」，暂停会保存进度，之后能从这儿接着查
                    running -> OutlinedButton(
                        onClick = { OnlineQueryRunner.pause() },
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) { Text("暂停") }

                    // 有没跑完的一批：给「继续」，从暂停处接着查（可先换新 token）
                    paused -> Button(
                        onClick = {
                            if (TokenCapture.recordManual(ctx, token)) {
                                OnlineQueryRunner.resume(
                                    ctx, prefsManager, token.trim(), scope, scopedBuildings
                                )
                            } else {
                                Toast.makeText(ctx, "请先填写 token", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) { Text("继续") }

                    else -> Button(
                        onClick = {
                            if (TokenCapture.recordManual(ctx, token)) {
                                // 点「查询」先弹勾选小区，确认后再开跑
                                showScopeDialog = true
                            } else {
                                Toast.makeText(ctx, "请先填写 token", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) { Text("查询") }
                }
            }

            // 并发数（原在设置页「在线查询并行数」，移到这儿；查询开始时读取一次，改动只影响下一批）
            ConcurrencyRow(
                prefs = prefsManager,
                running = running,
                paused = paused,
                onStop = { OnlineQueryRunner.stop(prefsManager) },
                onDiscard = { OnlineQueryRunner.discardPaused(prefsManager) }
            )

            // 微信授权取 token / 从剪贴板取：大字体时并排会把「微信授权取 token」折成两行，
            // 改成上下两条按钮，字都放得下。
            val onWechat: () -> Unit = {
                val ok = WeChatTokenHelper.shareAuthLinkToWeChat(ctx)
                if (ok) {
                    Toast.makeText(
                        ctx,
                        "在微信里选「文件传输助手」发送 → 点开链接 → 右上角「…」复制链接 → 返回本页自动填入",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    WeChatTokenHelper.copyAuthLink(ctx)
                    Toast.makeText(
                        ctx,
                        "未检测到微信，授权链接已复制，请手动粘贴到微信里发给自己",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            val onClip: () -> Unit = {
                val picked = TokenCapture.pickFromClipboard(ctx)
                if (picked != null) {
                    token = picked
                    Toast.makeText(ctx, "已填入 token", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, "剪贴板里没有可用的 token", Toast.LENGTH_SHORT).show()
                }
            }
            val bigBtn = isLargeFont()
            if (bigBtn) {
                OutlinedButton(
                    onClick = onWechat,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("微信授权取 token", fontSize = 12.sp) }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onClip,
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("从剪贴板取", fontSize = 12.sp) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onWechat,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    ) { Text("微信授权取 token", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = onClip,
                        enabled = !running,
                        modifier = Modifier.weight(1f)
                    ) { Text("从剪贴板取", fontSize = 12.sp) }
                }
            }

            // 进度（含「正在查询：某户 · 结果」一行）
            ProgressCard(stats = stats, running = running, paused = paused)
            Spacer(Modifier.weight(1f))
        }
    }

    if (showScopeDialog) {
        QueryScopeDialog(
            all = communities,
            selected = scope,
            onDismiss = { showScopeDialog = false },
            onConfirm = { picked ->
                scope = picked
                showScopeDialog = false
                val tk = token.trim()
                if (tk.isBlank()) {
                    Toast.makeText(ctx, "请先填写 token", Toast.LENGTH_SHORT).show()
                } else {
                    OnlineQueryRunner.start(ctx, prefsManager, tk, picked)
                }
            }
        )
    }
}

/**
 * 并发数一行：8–256 路、按 8 递增。
 * 拖动过程中就把新值交给查询引擎，正在跑的批次立刻按新并发派发（实时生效）；
 * 松手再落盘，防止拖动时反复写配置。
 * 右侧在跑 / 暂停时分别是「停止」「放弃本批」。
 */
@Composable
private fun ConcurrencyRow(
    prefs: PrefsManager,
    running: Boolean,
    paused: Boolean,
    onStop: () -> Unit,
    onDiscard: () -> Unit
) {
    val min = OnlineQueryRunner.MIN_CONCURRENCY
    val max = OnlineQueryRunner.MAX_CONCURRENCY
    val step = 8
    var raw by remember { mutableFloatStateOf(prefs.concurrency.toFloat()) }
    val shown = snapConcurrency(raw, min, max, step)

    if (isElderLayout()) {
        // 老花眼档：标题与数值一行、滑杆独占一行、操作按钮另起一行
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("并发数", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.weight(1f))
                Text("$shown 路", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                when {
                    running -> TextButton(onClick = onStop) {
                        Text("停止", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                    paused -> TextButton(onClick = onDiscard) {
                        Text("放弃本批", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Slider(
                value = raw,
                onValueChange = {
                    raw = it
                    OnlineQueryRunner.setConcurrency(snapConcurrency(it, min, max, step))
                },
                onValueChangeFinished = {
                    val v = snapConcurrency(raw, min, max, step)
                    raw = v.toFloat()
                    prefs.concurrency = v
                    prefs.updateInt("query_concurrency", v)
                    OnlineQueryRunner.setConcurrency(v)
                },
                valueRange = min.toFloat()..max.toFloat(),
                steps = (max - min) / step - 1,
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("并发数", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
        Slider(
            value = raw,
            onValueChange = {
                raw = it
                // 拖动即生效：正在跑的批次按新并发继续派发
                OnlineQueryRunner.setConcurrency(snapConcurrency(it, min, max, step))
            },
            onValueChangeFinished = {
                val v = snapConcurrency(raw, min, max, step)
                raw = v.toFloat()
                prefs.concurrency = v
                prefs.updateInt("query_concurrency", v)
                OnlineQueryRunner.setConcurrency(v)
            },
            valueRange = min.toFloat()..max.toFloat(),
            steps = (max - min) / step - 1,
            modifier = Modifier.weight(1f)
        )
        Text("$shown 路", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
        when {
            running -> TextButton(onClick = onStop) {
                Text("停止", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            paused -> TextButton(onClick = onDiscard) {
                Text("放弃本批", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 吸附到 step 的整数倍并夹在 [min, max] 内 */
private fun snapConcurrency(value: Float, min: Int, max: Int, step: Int): Int {
    val v = (value / step).roundToInt() * step
    return v.coerceIn(min, max)
}

/** 选择查询范围：勾选小区后只查这些小区，一个都不勾 = 全部小区 */
@Composable
private fun QueryScopeDialog(
    all: List<String>,
    selected: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit
) {
    if (!overlayAllowed()) return
    val draft = remember { mutableStateListOf<String>().also { it.addAll(selected) } }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).heightIn(max = dialogMaxHeight(620.dp)),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("选择要查询的小区", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "勾选后点「开始查询」，只查勾选的小区；不勾选 = 查全部小区（${all.size} 个）",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            draft.clear()
                            draft.addAll(all)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("全选", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = { draft.clear() },
                        modifier = Modifier.weight(1f)
                    ) { Text("清空", fontSize = 12.sp) }
                }

                Spacer(Modifier.height(8.dp))
                if (all.isEmpty()) {
                    Text("数据库里还没有小区，请先导入初始数据", fontSize = 13.sp)
                    Spacer(Modifier.height(48.dp))
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(min = 120.dp, max = 380.dp)
                    ) {
                        items(all) { name ->
                            val checked = draft.contains(name)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (checked) draft.remove(name) else draft.add(name)
                                    }
                                    .background(
                                        if (checked) MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
                                        else Color.Transparent,
                                        RoundedCornerShape(6.dp)
                                    ),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null
                                )
                                Text(name, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                // 老花眼档：「开始查询（N 个小区）」整行按钮，避免和「取消」挤一条
                if (isElderLayout()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("取消") }
                        Spacer(Modifier.height(6.dp))
                        Button(
                            onClick = { onConfirm(draft.toSet()) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (draft.isEmpty()) "开始查询（全部）" else "开始查询（${draft.size} 个小区）",
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { onConfirm(draft.toSet()) }) {
                            Text(if (draft.isEmpty()) "开始查询（全部）" else "开始查询（${draft.size} 个小区）")
                        }
                    }
                }
            }
        }
    }
}

/**
 * 进度卡片：内容排布统一在 [QueryProgressCard]（大楼更新小窗共用同一套），
 * 这里只负责把 State 的读取点收在本函数内，让 250ms 一次的统计刷新只重组这张卡片。
 */
@Composable
private fun ProgressCard(stats: State<QueryStats>, running: Boolean, paused: Boolean) {
    QueryProgressCard(
        stats = stats.value,
        running = running,
        hint = when {
            running -> "查询在后台运行，可返回其他页面；点「暂停」保存进度，之后接着查"
            paused -> "已暂停：进度已保存，点「继续」接着查（退出页面 / 重启 App 都不丢）"
            else -> "退出本页不会影响后台任务"
        }
    )
}

