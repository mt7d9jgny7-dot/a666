package com.example.a666.oa

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavHostController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * 自动报外出单：一个总开关 + 当前模板 + 模板管理入口。
 * 具体星期 / 两个时段各自的填报与外出回归时间 / 事由都在「模板管理」页维护。
 * 最下方的「测试」只跑校验不发送（[OaOuting.Request.send] = false）：会生成一张可删除的草稿，
 * 不会产生正式外出单，也不会占用当天的自动上报名额。
 * 一天最多成功提报一次（跨模板、跨时段全局生效）；法定节假日自动跳过（见 [OaHoliday]）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OaOutingScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(OaOutingPrefs.enabled(ctx)) }
    var slot by remember { mutableIntStateOf(OaOutingPrefs.slot(ctx)) }
    var template by remember { mutableStateOf(OaOutingTemplateStore.load(ctx, slot)) }

    var busy by remember { mutableStateOf(false) }
    var resultOk by remember { mutableStateOf<Boolean?>(null) }
    var resultMsg by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    // 当前 OA 登录账号（只显示脱敏值）；与「自动打卡」页同源，只读
    var account by remember { mutableStateOf<OaAccountItem?>(null) }

    fun reload() {
        slot = OaOutingPrefs.slot(ctx)
        template = OaOutingTemplateStore.load(ctx, slot)
    }

    LaunchedEffect(Unit) {
        reload()
        account = OaAccountStore.currentItem(ctx)
        OaOutingScheduler.scheduleAll(ctx)
        while (true) {
            delay(30_000)
            tick++
        }
    }

    // 从「模板管理」返回后，当前模板可能已经换了。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        reload()
        scope.launch { account = OaAccountStore.currentItem(ctx) }
    }

    fun runTest() {
        if (busy) return
        busy = true
        resultOk = null
        resultMsg = ""
        val date = OaTime.dateKey(OaTime.today())
        scope.launch {
            val acc = OaAccountStore.current(ctx)
            if (acc == null) {
                resultOk = false
                resultMsg = "未配置 OA 账号，请先到「OA → OA 账号管理」添加"
                busy = false
                return@launch
            }
            runCatching {
                val session = OaSessionKeeper.session(acc.account, acc.password)
                OaOuting.submit(
                    session,
                    OaOuting.Request(
                        start = "$date 07:30",
                        end = "$date 22:30",
                        reason = "处理用户反映问题",
                        // 只跑校验不发送：不生成正式外出单，不占用当天自动上报
                        send = false
                    )
                )
            }.onSuccess { out ->
                resultOk = out.success
                resultMsg = if (out.success) "校验通过（未发送）：${out.message}" else "校验失败：${out.message}"
            }.onFailure { e ->
                resultOk = false
                resultMsg = "校验异常：${e.message}"
            }
            busy = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("自动报外出单") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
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
            if (!OaDeviceCode.allowed(ctx)) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("本机未授权", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "机器码与正式包不匹配，OA 功能已隐藏。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                return@Column
            }

            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("自动报外出单", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Switch(
                        checked = enabled,
                        onCheckedChange = { on ->
                            enabled = on
                            OaOutingPrefs.setEnabled(ctx, on)
                            if (on) OaOutingScheduler.scheduleAll(ctx) else OaOutingScheduler.cancelAll(ctx)
                            Toast.makeText(
                                ctx,
                                if (on) "已开启自动报外出单" else "已停止自动报外出单",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }

            // 开关与「当前模板」之间：当前登录账号（脱敏，只读）
            OaAccountCard(account)

            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("当前模板", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            template.name.ifBlank { "模板 $slot" },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = { nav.navigate("dev_oa_templates") { launchSingleTop = true } }) {
                        Text("模板管理", fontSize = 13.sp)
                    }
                }
            }

            TodayPlanCard(template, enabled, tick)

            if (resultMsg.isNotBlank()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            if (resultOk == true) "已完成" else "未完成",
                            fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = if (resultOk == true) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(resultMsg, fontSize = 12.sp)
                    }
                }
            }

            OutlinedButton(
                onClick = { runTest() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
            ) { Text(if (busy) "校验中…" else "测试（仅校验，不发送）", fontSize = 14.sp) }
        }
    }
}

private data class OutingPlanRow(
    val period: OaOutingTemplate.Period,
    val run: OaOutingRunStore.State,
    val plannedAt: Long
)

private data class OutingPlanSnapshot(
    val day: OaOutingRunStore.DayState,
    val rows: List<OutingPlanRow>,
    val skipReason: String?
)

@Composable
private fun TodayPlanCard(template: OaOutingTemplate, enabled: Boolean, tick: Int) {
    val ctx = LocalContext.current
    val today = OaTime.today()
    val dateKey = OaTime.dateKey(today)
    val now = remember(tick) { System.currentTimeMillis() }
    // 计划/执行状态只在模板或计时跳动时读一次，避免每次重组都读盘、抽随机时间。
    val snapshot = remember(template, dateKey, tick, enabled) {
        OutingPlanSnapshot(
            day = OaOutingRunStore.dayState(ctx, dateKey),
            rows = template.periods().map { p ->
                OutingPlanRow(
                    period = p,
                    run = OaOutingRunStore.state(ctx, dateKey, template.slot, p.index),
                    plannedAt = if (template.active && template.on(today)) {
                        OaOutingPlanStore.plannedFillAt(ctx, template, p, today)
                    } else 0L
                )
            },
            skipReason = OaHoliday.skipReason(today)
        )
    }
    val day = snapshot.day
    val rows = snapshot.rows
    val skipReason = snapshot.skipReason

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("今日计划", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(dateKey, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            }

            // 天级总状态：一天只成功提报一次，其余时段/模板自动跳过
            val dayText = when {
                day.status == OaOutingRunStore.DayStatus.OK ->
                    "今日已成功提报一次（第${day.period + 1}段）· 其余时段自动跳过"
                day.status == OaOutingRunStore.DayStatus.UNCERTAIN ->
                    "今日上次提报结果未知 · 已停止自动重报，请到 OA 确认"
                day.status == OaOutingRunStore.DayStatus.SENDING -> "今日正在提报…"
                day.status == OaOutingRunStore.DayStatus.FAILED -> "今日上一次提报失败 · 后续时段仍会按计划尝试"
                skipReason != null -> "今日$skipReason · 不填报"
                else -> "今日尚未提报 · 一天只成功提报一次"
            }
            val dayColor = when (day.status) {
                OaOutingRunStore.DayStatus.OK -> MaterialTheme.colorScheme.primary
                OaOutingRunStore.DayStatus.UNCERTAIN, OaOutingRunStore.DayStatus.FAILED ->
                    MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.outline
            }
            Text(dayText, fontSize = 12.sp, color = dayColor, fontWeight = FontWeight.Medium, lineHeight = 17.sp)

            if (rows.isEmpty()) {
                Text("两个时段都未勾选", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            }

            rows.forEach { row ->
                val p = row.period
                val run = row.run
                val fillEnd = runCatching { LocalTime.parse(p.fillEnd) }.getOrNull()
                val passed = fillEnd != null &&
                    OaTime.at(today, fillEnd.hour, fillEnd.minute) <= now
                val isWinner = day.status == OaOutingRunStore.DayStatus.OK &&
                    day.slot == template.slot && day.period == p.index
                val status = when {
                    isWinner -> "已上报（今日唯一）"
                    day.status == OaOutingRunStore.DayStatus.OK -> "已跳过（今日已报）"
                    day.status == OaOutingRunStore.DayStatus.UNCERTAIN -> "已跳过（结果未知）"
                    run.ok == true -> "已上报"
                    run.ok == false -> "上报失败"
                    run.fired -> "执行中"
                    !enabled -> "未开启"
                    !template.active -> "模板未启用"
                    !template.on(today) -> if (skipReason != null) "${skipReason}不执行" else "今日不执行"
                    passed -> "未执行"
                    else -> "待执行"
                }
                val statusColor = when {
                    isWinner -> MaterialTheme.colorScheme.primary
                    day.status == OaOutingRunStore.DayStatus.OK -> MaterialTheme.colorScheme.outline
                    day.status == OaOutingRunStore.DayStatus.UNCERTAIN -> MaterialTheme.colorScheme.error
                    run.ok == true -> MaterialTheme.colorScheme.primary
                    run.ok == false -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.outline
                }

                val expected = if (row.plannedAt > 0) OaTime.format(row.plannedAt) else "未生成"
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "第${p.index + 1}段 · 填报 ${p.fillStart}–${p.fillEnd} · 预计填报时间：$expected",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 18.sp
                    )
                    Text(
                        "外出单：${p.outStart}–${p.outEnd} · ${template.reason.trim().ifBlank { "未填事由" }}",
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("执行状态：$status", fontSize = 12.sp, color = statusColor)
                        Text(
                            "执行时间：${OaTime.format(run.at)}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    // 偏得明显就写清偏了多少，用来判断是不是系统压住了闹钟
                    val drift = if (run.at > 0 && row.plannedAt > 0) run.at - row.plannedAt else 0L
                    if (kotlin.math.abs(drift) >= 20_000L) {
                        val abs = kotlin.math.abs(drift) / 1000L
                        Text(
                            if (drift > 0) "比计划晚 ${abs / 60}分${abs % 60}秒"
                            else "比计划早 ${abs / 60}分${abs % 60}秒",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    // 失败原因照原话贴出来（含 OA 服务端文案与本次字段映射），
                    // 现场不用再点「测试」重跑一遍才知道卡在哪一步。
                    if (run.msg.isNotBlank() && run.ok != true) {
                        Text(
                            run.msg,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 8,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
