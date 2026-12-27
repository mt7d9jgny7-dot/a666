package com.example.a666.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.oa.KeepAliveConfig
import com.example.a666.oa.OaAlarmScheduler
import com.example.a666.oa.OaCheckJob
import com.example.a666.oa.OaHoldService
import com.example.a666.oa.OaPersistService
import com.example.a666.oa.OaPrefs
import com.example.a666.oa.OaTime
import com.example.a666.oa.OaWindows
import com.example.a666.script.DslParser
import com.example.a666.script.ScriptEntry
import com.example.a666.script.ScriptScheduler
import com.example.a666.script.ScriptStore
import com.example.a666.ui.ha.IconButton
import kotlinx.coroutines.delay

/**
 * 后台保活向导（原「后台运行向导」）。
 *
 * 分四段把「能不能准点跑」摊开：
 * ① 基础：通知 / 精确闹钟 / 电池白名单；
 * ② 增强：系统闹钟级别唤醒 / 15 分钟核对补跑 / 打卡窗口常驻 —— 默认开，本页可关；
 * ③ 高权限：无障碍服务 / 通知监听 —— 默认关，只在本页可开，授权仍需去系统设置；
 * ④ 高代价：常驻 WakeLock / 静音音频 —— 默认关，带电量安全阀（5%–25%、可关）。
 *
 * 高权限与高代价两段刻意只出现在本页：首页、OA 页都不放，避免用户在没有上下文的地方误开。
 * 关于「精确闹钟」：本应用同时声明了 USE_EXACT_ALARM，Android 13+ 上系统把它当成永久授权
 * （安装即给、用户不能撤销），所以系统「闹钟和提醒」列表里反而找不到本应用，页面上直说。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundGuideScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // 本页内测及以上可见；OA 自动打卡属开发者功能，只在本级有权时列出，避免出现级别越权信息
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val showOa = AccessPolicy.allows(license.level, LicenseFeature.LAB_OA)

    var notiOk by remember { mutableStateOf(notiGranted(ctx)) }
    var exactOk by remember { mutableStateOf(ScriptScheduler.exactAllowed(ctx)) }
    var batteryOk by remember { mutableStateOf(batteryFree(ctx)) }
    var scripts by remember { mutableStateOf<List<ScriptEntry>>(emptyList()) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    var oaOn by remember { mutableStateOf(false) }
    var moreVendors by remember { mutableStateOf(false) }

    // 七个能力开关 + 安全阀（都从 KeepAliveConfig 读，改了立刻落盘）
    var alarmClock by remember { mutableStateOf(KeepAliveConfig.alarmClock(ctx)) }
    var checkJob by remember { mutableStateOf(KeepAliveConfig.checkJob(ctx)) }
    var holdWindow by remember { mutableStateOf(KeepAliveConfig.holdWindow(ctx)) }
    var accOn by remember { mutableStateOf(KeepAliveConfig.acc(ctx)) }
    var notifyOn by remember { mutableStateOf(KeepAliveConfig.notifyListener(ctx)) }
    var wakelockOn by remember { mutableStateOf(KeepAliveConfig.wakeLock(ctx)) }
    var silentOn by remember { mutableStateOf(KeepAliveConfig.silentAudio(ctx)) }
    var guardOn by remember { mutableStateOf(KeepAliveConfig.batteryGuard(ctx)) }
    var floor by remember { mutableStateOf(KeepAliveConfig.floor(ctx)) }

    // 系统侧的真实状态（开关打开 ≠ 已生效）
    var accGranted by remember { mutableStateOf(accGranted(ctx)) }
    var notifyGranted by remember { mutableStateOf(notifyGranted(ctx)) }
    var jobScheduled by remember { mutableStateOf(false) }
    var holdState by remember { mutableStateOf("") }
    var persistState by remember { mutableStateOf("") }

    fun reload() {
        notiOk = notiGranted(ctx)
        exactOk = ScriptScheduler.exactAllowed(ctx)
        batteryOk = batteryFree(ctx)
        runCatching { ScriptStore.load(ctx) }
        scripts = ScriptStore.scripts.value
        logs = ScriptStore.logs.value
        oaOn = runCatching { OaPrefs.enabled(ctx) }.getOrDefault(false)

        alarmClock = KeepAliveConfig.alarmClock(ctx)
        checkJob = KeepAliveConfig.checkJob(ctx)
        holdWindow = KeepAliveConfig.holdWindow(ctx)
        accOn = KeepAliveConfig.acc(ctx)
        notifyOn = KeepAliveConfig.notifyListener(ctx)
        wakelockOn = KeepAliveConfig.wakeLock(ctx)
        silentOn = KeepAliveConfig.silentAudio(ctx)
        guardOn = KeepAliveConfig.batteryGuard(ctx)
        floor = KeepAliveConfig.floor(ctx)

        accGranted = accGranted(ctx)
        notifyGranted = notifyGranted(ctx)
        // 「默认开」不能只是一句开关状态：开着 OA 自动打卡、但周期任务没登记（比如刚升级），这里补登记一次。
        // OA 关着时不登记——周期任务醒来也只会发现「没开自动打卡」然后立刻退出，白耗一次唤醒。
        if (oaOn && KeepAliveConfig.checkJob(ctx) && !OaCheckJob.scheduled(ctx)) OaCheckJob.schedule(ctx)
        jobScheduled = OaCheckJob.scheduled(ctx)
        holdState = holdStateText(ctx, holdWindow)
        persistState = persistStateText(ctx)
    }

    LaunchedEffect(Unit) { reload() }
    // 服务是异步起来的：开关点下去的那一瞬间可能还没 onStartCommand，这里每 3 秒重算一次读得到的状态，
    // 免得页面写着「未运行」而其实已经在跑（只有离开页面才停，代价是一次 prefs 读 + 一次系统查询）。
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            accGranted = accGranted(ctx)
            notifyGranted = notifyGranted(ctx)
            jobScheduled = OaCheckJob.scheduled(ctx)
            holdState = holdStateText(ctx, KeepAliveConfig.holdWindow(ctx))
            persistState = persistStateText(ctx)
        }
    }
    // 从系统设置页返回时重算：授权状态只有回到本页才读得到最新值
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) reload() }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val notiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { reload() }

    val vendor = remember { currentVendor() }
    // 可检测的 10 项：基础 3 + 七个开关（厂商自启读不到，单独标「需手动确认」）
    val togglesOn = listOf(alarmClock, checkJob, holdWindow, accOn, notifyOn, wakelockOn, silentOn).count { it }
    val passCount = listOf(notiOk, exactOk, batteryOk).count { it } + togglesOn
    val total = 10

    /** 能力开关落盘 + 顺手把相关调度重排一遍，避免「开了但没排上」 */
    fun applyToggle(key: String) {
        when (key) {
            KeepAliveConfig.KEY_ALARM_CLOCK, KeepAliveConfig.KEY_CHECK_JOB -> OaAlarmScheduler.scheduleAll(ctx)
            KeepAliveConfig.KEY_HOLD_WINDOW ->
                if (KeepAliveConfig.holdWindow(ctx)) OaAlarmScheduler.scheduleAll(ctx) else OaHoldService.stop(ctx)
            KeepAliveConfig.KEY_WAKELOCK, KeepAliveConfig.KEY_SILENT ->
                if (KeepAliveConfig.persistNeeded(ctx)) OaPersistService.start(ctx) else OaPersistService.stop(ctx)
        }
        reload()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("后台保活向导", fontSize = 22.sp, fontWeight = FontWeight.Bold) },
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(6.dp))

            // ── 概览 ──────────────────────────────────────────────
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "保活 $passCount / $total 项",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (passCount == total) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { reload() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                            Text("一键检测", fontSize = 11.5.sp)
                        }
                    }
                    Text(
                        if (passCount >= 3 + 3) "基础与增强已就绪；高权限、高代价默认关，可按需在本页打开。"
                        else "下面标红的一项没开，定时任务可能提前或延后几分钟，甚至被系统掐断。",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 基础三项 ─────────────────────────────────────────
            SectionTitle("基础 · 系统层面")
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    CheckRow(
                        title = "通知权限",
                        status = if (notiOk) "已允许" else "未允许",
                        ok = notiOk,
                        desc = if (notiOk)
                            "前台服务的通知已在通知栏放行，执行期间不会被系统当成后台进程结束。"
                        else "前台服务必须挂通知才能常驻；通知被关掉，执行到一半会被系统结束。",
                        action = if (notiOk) null else "去允许",
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notiLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else openNotificationSettings(ctx)
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    CheckRow(
                        title = "精确闹钟",
                        status = if (exactOk) "已允许（永久授权）" else "未允许",
                        ok = exactOk,
                        desc = if (exactOk)
                            "已具备准点唤醒能力。系统的「闹钟和提醒」列表里找不到本应用是正常现象：" +
                                "本应用申请的是安装即授予、用户不能撤销的那一种，所以系统不给开关。"
                        else "未允许时只能排非精确闹钟：系统会在目标时刻附近择机唤醒，可能提前、也可能延后几分钟。",
                        action = if (exactOk) null else "去允许",
                        onAction = { openExactAlarmSettings(ctx) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    CheckRow(
                        title = "电池优化白名单",
                        status = if (batteryOk) "已加入" else "未加入",
                        ok = batteryOk,
                        desc = if (batteryOk) "系统不会在息屏后因为省电把本应用掐掉。"
                        else "没加入白名单时，息屏一段时间后系统可能直接结束进程，闹钟到点也叫不醒。",
                        action = if (batteryOk) null else "去加入",
                        onAction = { openBatteryWhitelist(ctx) }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 增强三项 ─────────────────────────────────────────
            SectionTitle("增强 · 本应用实现（默认开）")
            Card(shape = RoundedCornerShape(16.dp)) {
                Column {
                    ToggleRow(
                        title = "系统闹钟级别唤醒",
                        desc = "用 setAlarmClock 排打卡点：优先级最高、Doze 下也准点，不受「每 9 分钟一次」的配额限制；锁屏会显示一个闹钟图标。",
                        checked = alarmClock,
                        status = if (alarmClock) "已启用" else "已关闭（退回普通精确闹钟）",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_ALARM_CLOCK, v)
                            applyToggle(KeepAliveConfig.KEY_ALARM_CLOCK)
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ToggleRow(
                        title = "定时核对补跑",
                        desc = "每 15 分钟核对当日四个时段是否已成功，漏掉的当场补跑；系统对周期任务的下限就是 15 分钟，Doze 中会被推迟。",
                        checked = checkJob,
                        status = when {
                            !checkJob -> "已关闭"
                            !oaOn -> "已启用（OA 自动打卡未开启，暂不登记）"
                            jobScheduled -> "已启用（任务已登记）"
                            else -> "已启用（任务未登记，保存后重排）"
                        },
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_CHECK_JOB, v)
                            if (v) OaCheckJob.schedule(ctx) else OaCheckJob.cancel(ctx)
                            applyToggle(KeepAliveConfig.KEY_CHECK_JOB)
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ToggleRow(
                        title = "打卡窗口常驻",
                        desc = "时段开始前 30 分钟、到时段结束，用 specialUse 前台服务把进程挂住；窗口外不常驻，跑完立即释放。",
                        checked = holdWindow,
                        status = if (!holdWindow) "已关闭" else "已开启 · $holdState",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_HOLD_WINDOW, v)
                            applyToggle(KeepAliveConfig.KEY_HOLD_WINDOW)
                        }
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 高权限两项 ───────────────────────────────────────
            SectionTitle("高权限 · 默认关闭（仅本页可开）")
            Card(shape = RoundedCornerShape(16.dp)) {
                Column {
                    ToggleRow(
                        title = "无障碍服务",
                        desc = if (accGranted) "系统已授权，正在当心跳用：被系统重新绑定时重排闹钟。" else "系统绑定、几乎不被清；需在系统「无障碍」里手动打开。",
                        checked = accOn,
                        status = if (accGranted) "已授权" else "未授权",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_ACC, v)
                            if (v && !accGranted) {
                                Toast.makeText(ctx, "需要到系统「无障碍」里打开本应用", Toast.LENGTH_LONG).show()
                                openAccessibilitySettings(ctx)
                            } else reload()
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ToggleRow(
                        title = "通知监听",
                        desc = if (notifyGranted) "已授权，同样只当心跳，不读取任何通知内容。" else "同样由系统绑定；该权限可以读取通知内容，隐私面更大。",
                        checked = notifyOn,
                        status = if (notifyGranted) "已授权" else "未授权",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_NOTIFY, v)
                            if (v && !notifyGranted) {
                                Toast.makeText(ctx, "需要到系统「通知使用权」里打开本应用", Toast.LENGTH_LONG).show()
                                openNotificationAccessSettings(ctx)
                            } else reload()
                        }
                    )
                    TipBox(
                        "风险：无障碍 = 能读屏 + 能代点，通知监听 = 能读通知正文。本应用两项都只当心跳——" +
                            "被系统重新绑定时重排闹钟，不读屏、不读通知、不代替点击。" +
                            "Android 13 起侧载应用要先在「应用信息 → 允许受限设置」放行才能开启。"
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 高代价两项 ───────────────────────────────────────
            SectionTitle("高代价 · 默认关闭（仅本页可开）")
            Card(shape = RoundedCornerShape(16.dp)) {
                Column {
                    ToggleRow(
                        title = "常驻 WakeLock",
                        desc = "保持 CPU 唤醒：10 分钟超时 + 每 9 分钟续期，不做无限期持锁。",
                        checked = wakelockOn,
                        status = if (wakelockOn) persistState else "已关闭",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_WAKELOCK, v)
                            applyToggle(KeepAliveConfig.KEY_WAKELOCK)
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ToggleRow(
                        title = "电量安全阀",
                        desc = "省电模式或电量低于阈值时，整体暂停上面两个高代价项并显示原因；关掉安全阀则一直保持。",
                        checked = guardOn,
                        status = if (guardOn) "阈值 ${floor}%" else "已关闭",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_GUARD, v)
                            if (KeepAliveConfig.persistNeeded(ctx)) OaPersistService.start(ctx)
                            reload()
                        }
                    )
                    if (guardOn) {
                        Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 6.dp)) {
                            Slider(
                                value = floor.toFloat(),
                                onValueChange = { v -> floor = (Math.round(v / 5f) * 5).coerceIn(5, 25) },
                                valueRange = 5f..25f,
                                steps = 3
                            )
                            Text(
                                "${KeepAliveConfig.FLOOR_MIN}% – ${KeepAliveConfig.FLOOR_MAX}%，按 5% 步进；当前 $floor%",
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    // 松手才落盘，避免拖动过程中反复起停服务
                    LaunchedEffect(floor) { KeepAliveConfig.setFloor(ctx, floor) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    ToggleRow(
                        title = "播放静音音频",
                        desc = "循环播放 30 秒全零静音（运行时生成 8 kHz 单声道 WAV，音量 0，不抢音频焦点）。部分 ROM 会因此降低回收概率，也可能完全无效。",
                        checked = silentOn,
                        status = if (silentOn) persistState else "已关闭",
                        onCheckedChange = { v ->
                            KeepAliveConfig.set(ctx, KeepAliveConfig.KEY_SILENT, v)
                            applyToggle(KeepAliveConfig.KEY_SILENT)
                        }
                    )
                    TipBox(
                        "代价：常驻 WakeLock 约每小时多耗 3–8% 电（因机型而异）；静音音频可能让系统出现媒体音量条、" +
                            "与其它播放器争抢音频通道，不少 ROM 还会提示「后台播放音频」。两项都不保证生效。"
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 自启动（读不到状态，只能跳设置） ─────────────────
            SectionTitle("厂商限制 · 需手动确认")
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    CheckRow(
                        title = "自启动 / 后台限制",
                        status = "请手动确认",
                        ok = null,
                        desc = "国产 ROM 的「自启动」「后台活动」「耗电管理」不在标准 Android 开关里，" +
                            "本应用读不到，需要你自己去系统设置里放开。",
                        action = "去设置",
                        onAction = { openVendor(ctx, vendor) }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    val big = isLargeFont()
                    if (big) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            Text(
                                "本机：${vendor?.label ?: "未识别的机型"}",
                                fontSize = 12.5.sp, fontWeight = FontWeight.Medium
                            )
                            Text(
                                "要放开的三项：自启动允许、后台活动设为「不限制」、最近任务里加锁。",
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                            )
                            TextButton(
                                onClick = { moreVendors = !moreVendors },
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)
                            ) {
                                Text(if (moreVendors) "收起" else "其它机型", fontSize = 11.5.sp)
                            }
                        }
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "本机：${vendor?.label ?: "未识别的机型"}",
                                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium
                                )
                                Text(
                                    "要放开的三项：自启动允许、后台活动设为「不限制」、最近任务里加锁。",
                                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                                )
                            }
                            TextButton(onClick = { moreVendors = !moreVendors }) {
                                Text(if (moreVendors) "收起" else "其它机型", fontSize = 11.5.sp)
                            }
                        }
                    }
                    if (moreVendors) {
                        VENDORS.forEach { v ->
                            TextButton(
                                onClick = { openVendor(ctx, v) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    (if (v == vendor) "● " else "○ ") + v.label + " 的设置页",
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        TextButton(onClick = { openAppDetails(ctx) }, modifier = Modifier.fillMaxWidth()) {
                            Text("打开本应用详情页", fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ── 定时任务现状 ─────────────────────────────────────
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("定时任务现状", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    if (scripts.isEmpty()) {
                        Text(
                            "还没有自动化脚本（实验室 → 自动化脚本）",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                        )
                    } else {
                        scripts.forEach { s ->
                            val trig = runCatching { DslParser.parse(s.body).trigger }.getOrNull()
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Text(
                                    "· ${s.name.ifBlank { "未命名" }}",
                                    fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                                    color = if (s.enabled) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    ScriptScheduler.describe(trig) + if (s.enabled) "" else "（已停用）",
                                    fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                    if (showOa) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "OA 自动打卡：" + if (oaOn) "已开启" else "未开启",
                            fontSize = 11.5.sp,
                            color = if (oaOn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
                        )
                    }

                    if (logs.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text("最近执行", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                .verticalScroll(rememberScrollState())
                                .padding(8.dp)
                        ) {
                            logs.takeLast(12).forEach { l ->
                                Text(
                                    l, fontSize = 9.5.sp, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        "看这几行能判断问题：日志里记了「计划时刻」和「实际时刻」，两者差几分钟以上，" +
                            "基本就是精确闹钟或电池白名单没生效；整个时段没有记录，多半是被系统清掉后没能重排。",
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

/** 分段小标题 */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
    )
}

/** 开关行：标题 + 说明 + 右侧开关，底下跟一行状态字 */
@Composable
private fun ToggleRow(
    title: String,
    desc: String,
    checked: Boolean,
    status: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Text(desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(3.dp))
            Text(
                status, fontSize = 10.sp,
                color = if (checked) Color(0xFF43A047) else MaterialTheme.colorScheme.outline
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 琥珀色提示块：风险 / 代价说明就放在对应分组里，不藏到二级页面 */
@Composable
private fun TipBox(text: String) {
    Box(
        Modifier
            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFFFDF6E8))
            .padding(10.dp)
    ) {
        Text(text, fontSize = 10.5.sp, color = Color(0xFF7A5A12), lineHeight = 15.sp)
    }
}

/** 一行检查项：标题 + 状态 + 说明 + 右侧按钮；ok = null 表示「读不到，需人工确认」 */
@Composable
private fun CheckRow(
    title: String,
    status: String,
    ok: Boolean?,
    desc: String,
    action: String?,
    onAction: () -> Unit,
) {
    val statusColor = when (ok) {
        true -> Color(0xFF43A047)
        false -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.outline
    }
    val big = isLargeFont()
    if (big) {
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                Text(status, fontSize = 11.5.sp, color = statusColor, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(3.dp))
            Text(desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
            if (action != null) {
                TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp)) {
                    Text(action, fontSize = 11.5.sp)
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(8.dp))
                    Text(status, fontSize = 10.5.sp, color = statusColor, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(2.dp))
                Text(desc, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
            }
            if (action != null) {
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(action, fontSize = 11.5.sp)
                }
            }
        }
    }
}

// ───────────────────────────── 状态读取与跳转 ─────────────────────────────

private fun notiGranted(ctx: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

private fun batteryFree(ctx: Context): Boolean = runCatching {
    ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: false
}.getOrDefault(false)

/** 无障碍是否已经授权给本应用（读系统设置里的启用列表，不需要额外权限） */
private fun accGranted(ctx: Context): Boolean = runCatching {
    val raw = Settings.Secure.getString(
        ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
    ).orEmpty()
    raw.split(':').any { it.contains(ctx.packageName) && it.contains("KeepAliveAccService") }
}.getOrDefault(false)

/** 通知监听是否已授权（API 27+ 有官方查询接口） */
private fun notifyGranted(ctx: Context): Boolean = runCatching {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
        val raw = Settings.Secure.getString(
            ctx.contentResolver, "enabled_notification_listeners"
        ).orEmpty()
        raw.split(':').any { it.contains(ctx.packageName) }
    } else {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        nm.isNotificationListenerAccessGranted(
            ComponentName(ctx, com.example.a666.oa.NotifyWatchService::class.java)
        )
    }
}.getOrDefault(false)

/** 高代价两项的当前状态：没开 → 未开启；开了但服务没跑 → 说明会被谁拉起；跑着 → 运行中或带暂停原因 */
private fun persistStateText(ctx: Context): String {
    if (!KeepAliveConfig.persistNeeded(ctx)) return "未开启"
    if (!OaPersistService.running) return "未运行（打开应用或等下次唤醒后拉起）"
    val why = KeepAliveConfig.pausedReason(ctx)
    return if (why.isBlank()) "运行中" else "已暂停（$why）"
}

/** 当前是否处在某个时段的「常驻窗口」里（时段开始前 30 分钟 → 时段结束） */
private fun holdStateText(ctx: Context, enabled: Boolean): String {
    if (!enabled) return "已关闭"
    val now = System.currentTimeMillis()
    val today = OaTime.today()
    OaWindows.all(ctx).forEach { w ->
        val start = OaTime.start(today, w) - OaHoldService.LEAD_MS
        val end = OaTime.end(today, w)
        if (now in start..end) return "窗口内（${w.label} ${OaTime.windowText(w)}）"
    }
    val next = OaWindows.all(ctx)
        .map { OaTime.start(today, it) - OaHoldService.LEAD_MS }
        .firstOrNull { it > now }
    return if (next != null) "等待 ${OaTime.format(next)} 进窗" else "今日窗口已过"
}

private fun openAccessibilitySettings(ctx: Context) {
    startFirst(
        ctx,
        listOf(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
        ),
        "没找到无障碍设置页，已打开本应用详情页"
    )
}

private fun openNotificationAccessSettings(ctx: Context) {
    startFirst(
        ctx,
        listOf(
            Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
        ),
        "没找到「通知使用权」设置页，已打开本应用详情页"
    )
}

private fun openNotificationSettings(ctx: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    )
    startFirst(ctx, intents, "没找到通知设置页，已打开本应用详情页")
}

/** 精确闹钟：Android 12 是一句系统弹窗，12L/13+ 是带开关的页面；个别 ROM 拦了这个 action */
private fun openExactAlarmSettings(ctx: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        Toast.makeText(ctx, "当前系统版本不需要单独允许精确闹钟", Toast.LENGTH_SHORT).show()
        return
    }
    val intents = listOf(
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    )
    startFirst(ctx, intents, "没找到「闹钟和提醒」页，已打开本应用详情页")
}

private fun openBatteryWhitelist(ctx: Context) {
    val intents = listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
    )
    startFirst(ctx, intents, "没找到电池优化页，已打开本应用详情页")
}

private fun openAppDetails(ctx: Context) {
    runCatching {
        ctx.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun startFirst(ctx: Context, intents: List<Intent>, fallbackToast: String) {
    for (i in intents) {
        val ok = runCatching {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        if (ok) return
    }
    Toast.makeText(ctx, fallbackToast, Toast.LENGTH_SHORT).show()
}

/** 一个厂商的自启动 / 后台管理页；components 按「先试最准的、失败再退下一个」排列 */
private class Vendor(val label: String, val keys: List<String>, val components: List<Pair<String, String>>)

private fun openVendor(ctx: Context, v: Vendor?) {
    if (v == null) {
        openAppDetails(ctx)
        Toast.makeText(ctx, "未识别的机型，已打开本应用详情页，请在「权限 / 后台」里放开", Toast.LENGTH_LONG).show()
        return
    }
    for ((pkg, cls) in v.components) {
        val ok = runCatching {
            ctx.startActivity(
                Intent().setComponent(ComponentName(pkg, cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
        if (ok) return
    }
    openAppDetails(ctx)
    Toast.makeText(ctx, "这台机型没找到「${v.label}」的自启动页，已打开本应用详情页", Toast.LENGTH_LONG).show()
}

private val VENDORS: List<Vendor> = listOf(
    Vendor(
        "小米 / 红米", listOf("xiaomi", "redmi", "poco"),
        listOf(
            "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.miui.securitycenter" to "com.miui.powercenter.PowerSettings"
        )
    ),
    Vendor(
        "华为", listOf("huawei"),
        listOf(
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity"
        )
    ),
    Vendor(
        "荣耀", listOf("honor", "hihonor"),
        listOf(
            "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
        )
    ),
    Vendor(
        "OPPO / 一加 / realme", listOf("oppo", "oneplus", "realme", "oplus"),
        listOf(
            "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
            "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
            "com.coloros.oppoguardelf" to "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
        )
    ),
    Vendor(
        "vivo / iQOO", listOf("vivo", "iqoo"),
        listOf(
            "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgUpAllowActivity",
            "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"
        )
    ),
    Vendor(
        "魅族", listOf("meizu"),
        listOf("com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity")
    ),
    Vendor(
        "三星", listOf("samsung"),
        listOf(
            "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.sm" to "com.samsung.android.sm.ui.battery.BatteryActivity"
        )
    )
)

private fun currentVendor(): Vendor? = runCatching {
    val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
    VENDORS.firstOrNull { v -> v.keys.any { brand.contains(it) } }
}.getOrNull()
