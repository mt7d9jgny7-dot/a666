package com.example.a666.oa

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.ui.Haptics
import com.example.a666.ui.components.TimeDialButton
import com.example.a666.ui.components.dialogMaxHeight
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed
import kotlinx.coroutines.launch

/** OA 自动打卡主页面：总开关、四时段、账号/围栏入口、当日记录。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OaCheckinScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(OaPrefs.enabled(ctx)) }
    var skipOuting by remember { mutableStateOf(OaPrefs.skipWhenOuting(ctx)) }
    var account by remember { mutableStateOf<OaAccountItem?>(null) }
    var fences by remember { mutableStateOf<List<OaFence>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf<List<OaLog>>(emptyList()) }
    var dbError by remember { mutableStateOf<String?>(null) }
    val today = OaTime.dateKey()
    // 四个时段可在弹窗里改，改完立刻按新时段重抽并重排闹钟
    var windows by remember { mutableStateOf(OaWindows.all(ctx)) }
    var editWindows by remember { mutableStateOf(false) }
    // 页面开着的时候时间在走：时段过去了但没成功，要能立刻显示成「未执行」，
    // 不能一直挂着「计划 13:08:14」让人以为还会打
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            kotlinx.coroutines.delay(20_000L)
        }
    }

    LaunchedEffect(Unit) {
        account = OaAccountStore.currentItem(ctx)
        fences = OaFenceStore.list(ctx)
        // 进页面先把前几天的记录清掉，只显示当天
        OaLogStore.pruneOtherDays(ctx)
    }

    // 打卡记录挪出组合期：开库是阻塞 IO（还是加密库），组合期做主线程会卡甚至崩
    LaunchedEffect(today) {
        OaLogStore.observeTodaySafe(ctx, 20).collect { list ->
            logs = list
            dbError = OaDbHealth.lastError
        }
    }

    val allowed = OaDeviceCode.allowed(ctx)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OA 自动打卡") },
                navigationIcon = {
                    IconButton(onClick = { Haptics.key(view); nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!allowed) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("本机未授权", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text("机器码与正式包不匹配，OA 功能已隐藏。", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
                return@Column
            }

            // 本机加密库打不开：页面照常可用，只把原因写在这里（不再整页闪退）
            dbError?.let { err ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("本地打卡记录读不出来", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text(err, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "定时提交本身不受影响；要彻底处理请到 设置 → 崩溃记录 复制这条错误。",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("自动打卡", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "后台按下面四个时段执行（时段可自定义）；与「自动报外出单」共用同一份 OA 登录会话，重叠执行也不会互相顶掉。",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Switch(
                            checked = enabled,
                            onCheckedChange = { on ->
                                Haptics.key(view)
                                enabled = on
                                OaPrefs.setEnabled(ctx, on)
                                if (on) OaAlarmScheduler.scheduleAll(ctx) else OaAlarmScheduler.cancelAll(ctx)
                                Toast.makeText(ctx, if (on) "已开启自动打卡" else "已停止自动打卡", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("外出报告单覆盖时跳过打卡", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "开启后，打卡前会在线核对今日外出报告单；当前时刻在外出时段内就不打卡。检测失败或读不到时段时按原流程打卡；主开关打开时生效。",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Switch(
                            checked = skipOuting,
                            onCheckedChange = { on ->
                                Haptics.key(view)
                                skipOuting = on
                                OaPrefs.setSkipWhenOuting(ctx, on)
                                Toast.makeText(
                                    ctx,
                                    if (on) "已开启：外出报告单覆盖时不打卡" else "已关闭外出报告单跳过",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    }
                }
            }

            OaAccountCard(account)

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("电子围栏", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (fences.isEmpty()) "还没有围栏" else "${fences.size} 个围栏 · ${fences.count { it.enabled }} 个启用",
                                fontSize = 15.sp, fontWeight = FontWeight.Bold
                            )
                            Text("每个时段固定选一个启用围栏、固定一个点，重试不换点；四个时段各自独立抽。", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        TextButton(onClick = {
                            Haptics.key(view)
                            nav.navigate("dev_oa_fences")
                        }) { Text("管理") }
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "今天四个时间段",
                            fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            Haptics.key(view)
                            editWindows = true
                        }) { Text(if (OaWindows.isCustom(ctx)) "自定义" else "改时段") }
                    }
                    Spacer(Modifier.height(4.dp))
                    // 口径说明：只在时段窗口内打，成功一次即止，窗口外一律不打
                    Text(
                        "每个时段只在窗口内打卡，成功一次即止；提交后会回查 OA 确认，最后 5 分钟再查一次、没记录才补打，窗口外（含提前）一律不打卡",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(4.dp))
                    val acctId = account?.id ?: 0L
                    val logByWindow = remember(logs, acctId, today) {
                        val m = HashMap<Int, OaLog>(8)
                        for (l in logs) {
                            if (l.date != today || l.accountId != acctId) continue
                            m.putIfAbsent(l.windowIndex, l)
                        }
                        m
                    }
                    // 各时段今天抽到的计划时刻：没执行前就显示出来，方便核对「计划 vs 实际」
                    val planTimes = remember(today, windows) {
                        windows.associate { it.index to OaPlanStore.plannedAt(ctx, it.index) }
                    }
                    windows.forEachIndexed { i, w ->
                        val log = logByWindow[w.index]
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f)) {
                                Text(w.label, fontSize = 13.sp)
                                Text(OaTime.windowText(w), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                            }
                            val windowEnded = nowMs > OaTime.end(OaTime.today(), w)
                            val skipped = log != null && log.errcode == OaLogStore.CODE_SKIPPED_OUTING
                            val state = when {
                                // 成功的时段直接带上 OA 确认的时间，和下面「当日执行记录」对得上
                                log != null && log.success ->
                                    if (log.oaTime.isNotBlank()) "成功 ${log.oaTime}"
                                    else if (log.successAt > 0) "成功 ${log.successText}" else "成功"
                                skipped -> "已跳过（外出单覆盖）"
                                // 时段已经过去、又没有任何成功记录：直说没打上，别再显示「计划 xx」
                                windowEnded -> "未执行（时段已过）"
                                log != null -> "失败：${log.errmsg}"
                                OaPlanStore.isFired(ctx, today, w.index) -> "已触发"
                                (planTimes[w.index] ?: 0L) > 0L -> "计划 ${OaTime.format(planTimes[w.index] ?: 0L)}"
                                else -> "等待执行"
                            }
                            Text(
                                state,
                                fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                color = when {
                                    log != null && log.success -> MaterialTheme.colorScheme.primary
                                    skipped -> MaterialTheme.colorScheme.secondary
                                    windowEnded -> MaterialTheme.colorScheme.error
                                    log != null -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.outline
                                }
                            )
                        }
                        if (i != windows.lastIndex) Spacer(Modifier.height(8.dp))
                    }
                }
            }

            // 到点准不准，先看系统给不给精确闹钟和电池白名单
            val exactOk = OaAlarmScheduler.exactAllowed(ctx)
            val batteryOk = runCatching {
                ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
            }.getOrDefault(true)
            if (!exactOk || !batteryOk) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("触发精度", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        if (!exactOk) {
                            Text(
                                "系统没允许「闹钟与提醒」，到点可能晚几分钟才触发。",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.error
                            )
                            TextButton(onClick = {
                                Haptics.key(view)
                                openExactAlarmSettings(ctx)
                            }) { Text("去开启精确闹钟") }
                        }
                        if (!batteryOk) {
                            Text(
                                "本应用还在电池优化限制里，锁屏久了会被压住唤醒。",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                            )
                            TextButton(onClick = {
                                Haptics.key(view)
                                runCatching {
                                    ctx.startActivity(
                                        Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${ctx.packageName}")
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }) { Text("去关闭电池优化") }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        if (busy) return@Button
                        if (account == null) {
                            Toast.makeText(ctx, "先录入 OA 账号", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        if (fences.none { it.enabled && it.points.size >= 3 }) {
                            Toast.makeText(ctx, "先画至少一个启用围栏", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            val r = OaCheckinRunner.run(ctx, -1, true)
                            busy = false
                            Haptics.confirm(view)
                            Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("立即测试打卡")
                }
                OutlinedButton(
                    onClick = {
                        Haptics.key(view)
                        OaPlanStore.clearFiredToday(ctx)
                        OaAlarmScheduler.scheduleAll(ctx)
                        Toast.makeText(ctx, "已重置今天的触发标记", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("重置今天") }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("当日执行记录", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text("只记今天，每天自动清空", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        TextButton(onClick = {
                            Haptics.key(view)
                            scope.launch { OaLogStore.clear(ctx) }
                        }) { Text("清空") }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (logs.isEmpty()) {
                        Text("今天还没有执行记录", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    logs.take(10).forEach { l ->
                        val label = windows.firstOrNull { it.index == l.windowIndex }?.label ?: "手动测试"
                        Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(label, fontSize = 12.sp)
                                // 计划 / 提交 / 成功三个时刻分开记：哪个环节拖了时间一眼能看出来
                                Text(
                                    "计划 ${l.plannedText} · 提交 ${l.submittedText}",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                                )
                                if (l.success) {
                                    val oa = if (l.oaTime.isNotBlank()) "（OA ${l.oaTime}）" else ""
                                    Text(
                                        "成功 ${l.successText}$oa",
                                        fontSize = 10.sp, color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                if (l.address.isNotBlank()) {
                                    Text("地点 ${l.address}", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                                }
                                // 偏得明显就直说偏了多少，方便判断是不是系统压住了闹钟 / 提前醒了
                                val devSec = if (l.firedAt > 0 && l.plannedAt > 0) (l.firedAt - l.plannedAt) / 1000L else 0L
                                if (devSec >= 30L || devSec <= -30L) {
                                    val abs = kotlin.math.abs(devSec)
                                    val m = abs / 60
                                    val s = abs % 60
                                    val amount = if (m > 0) "${m}分${s}秒" else "${s}秒"
                                    Text(
                                        if (devSec > 0) "比计划晚 $amount" else "比计划早 $amount",
                                        fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                                    )
                                }
                                val skipped = l.errcode == OaLogStore.CODE_SKIPPED_OUTING
                                if (!l.success) {
                                    Text(
                                        l.errmsg,
                                        fontSize = 10.sp,
                                        color = if (skipped) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            Text(
                                if (l.success) "成功" else if (l.errcode == OaLogStore.CODE_SKIPPED_OUTING) "跳过" else "失败",
                                fontSize = 11.sp,
                                color = when {
                                    l.success -> MaterialTheme.colorScheme.primary
                                    l.errcode == OaLogStore.CODE_SKIPPED_OUTING -> MaterialTheme.colorScheme.secondary
                                    else -> MaterialTheme.colorScheme.error
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (editWindows) {
        WindowEditDialog(
            initial = windows,
            onDismiss = { editWindows = false },
            onReset = {
                OaWindows.reset(ctx)
                OaPlanStore.clearPlans(ctx)
                windows = OaWindows.all(ctx)
                OaAlarmScheduler.scheduleAll(ctx)
                editWindows = false
                Toast.makeText(ctx, "已恢复默认时段", Toast.LENGTH_SHORT).show()
            },
            onSave = { _ ->
                OaPlanStore.clearPlans(ctx)
                windows = OaWindows.all(ctx)
                OaAlarmScheduler.scheduleAll(ctx)
                editWindows = false
                Toast.makeText(ctx, "已保存自定义时段", Toast.LENGTH_SHORT).show()
            }
        )
    }
}
/**
 * 打开系统的「闹钟与提醒」（精确闹钟）授权页。Android 12 起缺这个授权，
 * 只能退化成不精确闹钟，到点可能晚几分钟。
 */
private fun openExactAlarmSettings(ctx: Context) {
    runCatching {
        val i = Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.parse("package:${ctx.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
}
/**
 * 自定义时段弹窗：四行「名称 + 开始 + 结束」，时分**全部用圆形钟盘选**
 * （和 OA 时间模板页同一个 Material 表盘），不再提供手填框，
 * 所以不会出现 25:61 这类非法值；保存前仍校验「结束要晚于开始」，不通过只在行内提示、不落盘。
 *
 * 锁屏时整个弹窗收起：Compose / 平台 AlertDialog 都是独立窗口，会压在密码解锁页上面。
 */
@Composable
private fun WindowEditDialog(
    initial: List<OaWindow>,
    onDismiss: () -> Unit,
    onReset: () -> Unit,
    onSave: (List<OaWindow>) -> Unit
) {
    if (!overlayAllowed()) return
    val ctx = LocalContext.current
    var list by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义打卡时段") },
        text = {
            val elder = isElderLayout()
            Column(
                Modifier.heightIn(max = dialogMaxHeight()).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "每个时段只能在各自的边界内收窄，不能提前到更早、也不能延到更晚；结束要晚于开始。改完后今天与明天会按新时段重抽。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
                list.forEachIndexed { i, w ->
                    val b = OaWindows.boundOf(i) ?: w
                    val lo = b.startHour * 60 + b.startMinute
                    val hi = b.endHour * 60 + b.endMinute
                    val startBtn: @Composable (Modifier) -> Unit = { m ->
                        TimeDialButton(
                            hour = w.startHour,
                            minute = w.startMinute,
                            modifier = m
                        ) { h, m2 ->
                            // 表盘可以转到任意时刻，这里夹回本时段边界内，越界的选择直接落在边界上
                            val v = (h * 60 + m2).coerceIn(lo, hi - 1)
                            list = list.toMutableList().also {
                                it[i] = it[i].copy(startHour = v / 60, startMinute = v % 60)
                            }
                            error = ""
                        }
                    }
                    val endBtn: @Composable (Modifier) -> Unit = { m ->
                        TimeDialButton(
                            hour = w.endHour,
                            minute = w.endMinute,
                            modifier = m
                        ) { h, m2 ->
                            val v = (h * 60 + m2).coerceIn(lo + 1, hi)
                            list = list.toMutableList().also {
                                it[i] = it[i].copy(endHour = v / 60, endMinute = v % 60)
                            }
                            error = ""
                        }
                    }
                    if (elder) {
                        // 老花眼档：84dp 定宽按钮会和标题挤在一起，改成标题一行、两个按钮均分一行
                        Column(Modifier.fillMaxWidth()) {
                            Text(w.label, fontSize = 12.sp)
                            Text(
                                "限 ${OaTime.windowText(b)}",
                                fontSize = 9.sp, color = MaterialTheme.colorScheme.outline
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                startBtn(Modifier.weight(1f))
                                Text("–", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
                                endBtn(Modifier.weight(1f))
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(w.label, fontSize = 12.sp)
                                Text(
                                    "限 ${OaTime.windowText(b)}",
                                    fontSize = 9.sp, color = MaterialTheme.colorScheme.outline
                                )
                            }
                            startBtn(Modifier.width(84.dp))
                            Text("–", fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            endBtn(Modifier.width(84.dp))
                        }
                    }
                }
                if (error.isNotBlank()) {
                    Text(error, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onReset) { Text("恢复默认", fontSize = 11.sp) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // 逐行对边界再校验一次：起止超出边界、或结束不晚于开始，都当场指出来
                val bad = list.indexOfFirst { w ->
                    val b = OaWindows.boundOf(w.index) ?: return@indexOfFirst true
                    val lo = b.startHour * 60 + b.startMinute
                    val hi = b.endHour * 60 + b.endMinute
                    val s = w.startHour * 60 + w.startMinute
                    val e = w.endHour * 60 + w.endMinute
                    s < lo || e > hi || e <= s
                }
                if (bad >= 0) {
                    val b = OaWindows.boundOf(list[bad].index)
                    error = if (b != null) {
                        "${list[bad].label} 只能在 ${OaTime.windowText(b)} 之内，且结束要晚于开始"
                    } else {
                        "${list[bad].label} 的结束时间要晚于开始时间"
                    }
                    return@TextButton
                }
                if (!OaWindows.save(ctx, list)) {
                    error = "时段没保存成功，请再试一次"
                    return@TextButton
                }
                error = ""
                onSave(list)
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
