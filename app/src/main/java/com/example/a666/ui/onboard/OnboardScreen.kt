package com.example.a666.ui.onboard

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.license.LicenseMachine
import com.example.a666.license.LicenseStore
import com.example.a666.ui.components.settings.LicenseEntry
import com.example.a666.ui.isElderLayout
import kotlinx.coroutines.delay

/**
 * 首次使用向导（六步）：①首启检查（无页面）→ ②授权 → ③导入中心 → ④平台账号 → ⑤OA 账号 → ⑥欢迎。
 *
 * 三条硬规则：
 *  - 级别不到的步骤整步不出现，进度段数与编号同步变化（基础级 4 段，标准 5，开发者 6）；
 *  - 每一步都能「整页跳过」或「下一步（稍后再配）」，不做硬闸门，否则拿不到 Key 的新机用户会被锁死；
 *  - 状态全部读真实存储，每 2 秒探一次：从「去操作」页面返回时自动打勾，不需要手动点「已完成」。
 */
@Composable
fun OnboardScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val level = license.level
    val steps = remember(level) { stepsFor(level) }

    var snap by remember { mutableStateOf(OnboardSnapshot()) }
    var cursor by remember { mutableIntStateOf(0) }
    val savedId = remember { OnboardPrefs.step(ctx) }

    // 首次落点 + 持续探测
    LaunchedEffect(Unit) {
        val first = kotlinx.coroutines.withTimeoutOrNull(5000L) { OnboardProbe.probe(ctx) }
            ?: OnboardSnapshot()
        snap = first
        cursor = resolveCursor(steps, savedId, first).coerceIn(0, steps.lastIndex)
        while (true) {
            delay(2000)
            snap = OnboardProbe.probe(ctx)
        }
    }

    // 级别变了（第 2 步导入更高 Key）：步骤集合跟着变，游标重算到第一件没做的事上
    LaunchedEffect(steps) {
        cursor = resolveCursor(steps, steps.getOrNull(cursor)?.id ?: savedId, snap).coerceIn(0, steps.lastIndex)
    }

    LaunchedEffect(cursor, steps) {
        steps.getOrNull(cursor)?.let { OnboardPrefs.saveStep(ctx, it.id) }
    }

    val step = steps.getOrNull(cursor) ?: OnboardStep.WELCOME
    val last = cursor >= steps.lastIndex

    fun goto(i: Int) {
        cursor = i.coerceIn(0, steps.lastIndex)
    }

    fun exitToMain() {
        steps.getOrNull(cursor)?.let { OnboardPrefs.saveStep(ctx, it.id) }
        nav.navigate("main") {
            popUpTo("onboard") { inclusive = true }
            launchSingleTop = true
        }
    }

    fun finish() {
        OnboardPrefs.markDone(ctx, level)
        OnboardPrefs.clearSkip(ctx)
        OnboardPrefs.saveStep(ctx, OnboardStep.WELCOME.id)
        Toast.makeText(ctx, "配置完成，开始使用", Toast.LENGTH_SHORT).show()
        nav.navigate("main") {
            popUpTo("onboard") { inclusive = true }
            launchSingleTop = true
        }
    }

    /** 右上「跳过」：整页跳过，记下跳过标记，主页顶部留一行「继续配置」的提示条 */
    fun skipAll() {
        steps.getOrNull(cursor)?.let { OnboardPrefs.saveStep(ctx, it.id) }
        OnboardPrefs.markSkipped(ctx, level)
        nav.navigate("main") {
            popUpTo("onboard") { inclusive = true }
            launchSingleTop = true
        }
    }

    // 走到最后一步（欢迎页）就等于流程走完：先把「已完成」落盘，不等用户点「进入主页」。
    // 这样无论点「进入主页」还是直接按系统返回键退出，下次打开都直接渲染主界面、不再弹向导。
    LaunchedEffect(step) {
        if (step == OnboardStep.WELCOME) {
            OnboardPrefs.markDone(ctx, level)
            OnboardPrefs.clearSkip(ctx)
        }
    }
    if (step == OnboardStep.WELCOME) {
        // 欢迎页没有「跳过」：返回键按「完成」处理，免得把已走完的流程当成中途退出
        BackHandler { finish() }
    }

    Scaffold(containerColor = Color.Transparent) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            // 顶部进度：N 段 + 「i / N」
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(steps.size) { i ->
                        Box(
                            Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (i <= cursor) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.surfaceVariant
                                )
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    "${cursor + 1} / ${steps.size}",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // 欢迎页没有「跳过」：那里就是最后一步，只有「进入主页」
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (step != OnboardStep.WELCOME) {
                    TextButton(onClick = { skipAll() }) { Text("跳过", fontSize = 12.sp) }
                }
            }

            when (step) {
                OnboardStep.LICENSE -> {
                    StepHeader(
                        tag = "第 ${cursor + 1} 步 · 获取授权",
                        title = "先把授权弄好",
                        desc = "没有 Key 只能用基础功能。导出申请文件发给管理员，拿到 .key 后导入即可。"
                    )
                    Spacer(Modifier.height(12.dp))
                    val machine = remember { runCatching { LicenseMachine.code(ctx) }.getOrDefault("") }
                    StatusCard(
                        label = "当前状态",
                        value = if (snap.licenseOk)
                            "已授权 · ${license.level.label} · ${license.name}"
                        else "未导入 Key",
                        ok = snap.licenseOk,
                        extra = "机器码 ${LicenseMachine.mask(license.machine.ifBlank { machine })}"
                    )
                    Spacer(Modifier.height(12.dp))
                    TutorialCard(
                        listOf(
                            "导出申请文件" to "点下面卡片里的「导出申请文件」，把生成的 .req 发给管理员（1 小时内有效）",
                            "拿到密钥" to "管理员用这份申请文件生成 .key 后回传给你",
                            "导入密钥" to "点「导入密钥」选中 .key；导入成功后，上面的状态会变成「已授权 · 级别」"
                        )
                    )
                    Spacer(Modifier.height(12.dp))
                    // 页内直接给真实的授权卡：授权没有独立页面，跳去设置再跳回来体验太割裂
                    LicenseEntry()
                    Spacer(Modifier.height(14.dp))
                    SecondaryButton(
                        if (last) "完成" else "下一步 · 稍后再配",
                        onClick = { if (last) exitToMain() else goto(cursor + 1) }
                    )
                    FootNote("完成条件：状态显示「已授权 · 级别」。导入更高 Key 后，后面的步骤会自动出现。")
                }

                OnboardStep.IMPORT -> {
                    StepHeader(
                        tag = "第 ${cursor + 1} 步 · 导入数据",
                        title = "导入用户和欠费数据",
                        desc = buildString {
                            append("在线查询")
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.ROOM_TEMP)) append("、室温查询")
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.QUANWANG_STATIONS)) append("、全网小区")
                            append("都要靠这两张表；没导入也能用，只是查不到人。")
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                    StatusCard(
                        label = "当前状态",
                        value = if (snap.importOk) "已导入 · 用户表 ${snap.users} 行" else "未导入",
                        ok = snap.importOk
                    )
                    Spacer(Modifier.height(12.dp))
                    TutorialCard(
                        listOf(
                            "准备两张表" to "采暖用户信息表、往年欠费表，.xls / .xlsx 均可（可只导其中一张）",
                            "进导入中心" to "点下面「去导入中心」，选文件后自动识别是哪种表并开导",
                            "也可以直接分享" to "在微信 / QQ 里把表格「分享到缴费查询」，会自动跳到对应导入页",
                            "确认结果" to "导入结束回到这里，行数会显示在上面的状态卡里"
                        )
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("去导入中心") { nav.navigate("data_import") }
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton(if (last) "完成" else "下一步 · 稍后再配") {
                        if (last) exitToMain() else goto(cursor + 1)
                    }
                    FootNote("完成条件：用户表行数大于 0。")
                }

                OnboardStep.PLATFORM -> {
                    StepHeader(
                        tag = "第 ${cursor + 1} 步 · 平台账号",
                        title = "录入平台登录账号",
                        desc = "在线查询、室温查询要用平台账号登录，密码加密保存在本机。"
                    )
                    Spacer(Modifier.height(12.dp))
                    StatusCard(
                        label = "当前状态",
                        value = if (snap.platformOk) "已录入 ${snap.platformAccounts} 个账号" else "未录入",
                        ok = snap.platformOk,
                        extra = null
                    )
                    Spacer(Modifier.height(12.dp))
                    TutorialCard(
                        listOf(
                            "两个平台各自一套" to "「智慧供热管理」和「全网平衡」的账号分别录入，互不共用",
                            "填用户名和密码" to "照平时登录网页平台的账号填；密码只在本机加密保存",
                            "选中在用的那一条" to "同平台有多条时，查询用的是被选中（打勾）的那一条"
                        )
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("去录入平台账号") { nav.navigate("platform_accounts") }
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton(if (last) "完成" else "下一步 · 稍后再配") {
                        if (last) exitToMain() else goto(cursor + 1)
                    }
                    FootNote("完成条件：至少录入 1 个平台账号。")
                }

                OnboardStep.OA -> {
                    StepHeader(
                        tag = "第 ${cursor + 1} 步 · OA 账号",
                        title = "录入 OA 打卡账号",
                        desc = "OA 自动打卡要用这台手机在 OA 里登录，登录信息只在本机。"
                    )
                    Spacer(Modifier.height(12.dp))
                    StatusCard(
                        label = "当前状态",
                        value = if (snap.oaOk) "已录入 ${snap.oaAccounts} 个 OA 账号" else "未录入",
                        ok = snap.oaOk,
                        extra = null
                    )
                    Spacer(Modifier.height(12.dp))
                    TutorialCard(
                        listOf(
                            "OA 账号和密码" to "公司 OA 的登录账号、密码，照平时登录 OA App 的填",
                            "设备名称和设备号" to "打开 OA App → 我 → 账号与安全 → 硬件绑定；页面上「设备号」那一行照抄（形如 3876b4b94f82cb2d），「设备名称」也照抄",
                            "保存并选中" to "保存后选中该账号，自动打卡才会用它登录；再回实验室打开「OA 自动打卡」开关"
                        )
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("去录入 OA 账号") { nav.navigate("dev_oa_accounts") }
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton(if (last) "完成" else "下一步 · 稍后再配") {
                        if (last) exitToMain() else goto(cursor + 1)
                    }
                    FootNote("完成条件：至少录入 1 个 OA 账号。")
                }

                OnboardStep.WELCOME -> {
                    StepHeader(
                        tag = "第 ${cursor + 1} 步 · 准备就绪",
                        title = "可以开始用了",
                        desc = "下面这些按当前真实状态列出；哪项没配好，随时可以回到对应页面补。"
                    )
                    Spacer(Modifier.height(12.dp))
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                            CheckRow("授权", if (snap.licenseOk) "已授权 · ${license.level.label}" else "未导入 Key", snap.licenseOk)
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.DATA_MANAGE)) {
                                CheckRow("初始数据", if (snap.importOk) "用户表 ${snap.users} 行" else "未导入", snap.importOk)
                            }
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.PLATFORM_ACCOUNTS)) {
                                CheckRow("平台账号", if (snap.platformOk) "${snap.platformAccounts} 个账号" else "未录入", snap.platformOk)
                            }
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.LAB_OA)) {
                                CheckRow("OA 账号", if (snap.oaOk) "${snap.oaAccounts} 个账号" else "未录入", snap.oaOk)
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    TutorialCard(
                        buildList {
                            add("首页能做什么" to "首页按你的授权级别列出可用功能；数据导入在首页工具区")
                            if (com.example.a666.license.AccessPolicy.allows(level, com.example.a666.license.LicenseFeature.LAB_OA)) {
                                add("OA 自动打卡在哪" to "实验室 → OA 自动打卡（四时段、窗口内只成功一次）")
                            }
                            add("以后想补配置" to "设置 → 授权 / 平台账号管理，首页工具区 → 导入中心，随时可改；本向导走完后不再出现在设置里")
                        }
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryButton("进入主页") { finish() }
                    Spacer(Modifier.height(8.dp))
                    SecondaryButton("返回上一步") { goto((cursor - 1).coerceAtLeast(0)) }
                    FootNote("进入主页后不会再自动弹这个向导。")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StepHeader(tag: String, title: String, desc: String) {
    Text(
        tag,
        fontSize = 10.5.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
    Spacer(Modifier.height(10.dp))
    Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
    Spacer(Modifier.height(6.dp))
    Text(desc, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 19.sp)
}

@Composable
private fun StatusCard(label: String, value: String, ok: Boolean, extra: String? = null) {
    val tone = if (ok) MaterialTheme.colorScheme.primary else Color(0xFFEF6C00)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(4.dp))
                    Text(value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(
                    if (ok) "已完成" else "未完成",
                    fontSize = 10.5.sp,
                    color = tone,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(tone.copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            if (!extra.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(extra, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 15.sp)
            }
        }
    }
}

@Composable
private fun TutorialCard(items: List<Pair<String, String>>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("怎么做", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            items.forEachIndexed { i, (title, body) ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${i + 1}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(3.dp))
                        Text(body, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, lineHeight = 17.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, value: String, ok: Boolean) {
    val tone = if (ok) MaterialTheme.colorScheme.primary else Color(0xFFEF6C00)
    if (isElderLayout()) {
        // 老花眼档：标签 84dp 定宽会折行，改成标签一行、值与徽标一行
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(label, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(
                    if (ok) "✓ 已完成" else "待配置",
                    fontSize = 10.5.sp,
                    color = tone,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(tone.copy(alpha = 0.12f))
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                )
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(84.dp))
        Text(value, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            if (ok) "✓ 已完成" else "待配置",
            fontSize = 10.5.sp,
            color = tone,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(tone.copy(alpha = 0.12f))
                .padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(14.dp)
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun SecondaryButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(14.dp)
    ) { Text(text, fontSize = 13.sp) }
}

@Composable
private fun FootNote(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(
        text,
        fontSize = 10.5.sp,
        color = MaterialTheme.colorScheme.outline,
        lineHeight = 15.sp,
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * 主页顶部那一行「向导没走完」的提示条。
 *
 * 只在「点过跳过」且没点「知道了」时出现：不整屏弹窗，也不挡住任何入口，
 * 想补配置点「继续配置」直接回向导；不想再看到就点「知道了」，设置页的入口永远留着。
 */
@Composable
fun OnboardHintStrip(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var show by remember { mutableStateOf(OnboardPrefs.showHint(ctx)) }
    if (!show) return
    Card(
        modifier.fillMaxWidth(),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
        )
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("首次使用向导还没走完", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "授权、数据、账号随时能补",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onOpen) { Text("继续配置", fontSize = 11.5.sp) }
            TextButton(onClick = {
                OnboardPrefs.setHintOff(ctx, true)
                show = false
            }) { Text("知道了", fontSize = 11.5.sp) }
        }
    }
}
