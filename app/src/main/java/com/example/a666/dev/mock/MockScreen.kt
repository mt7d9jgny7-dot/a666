package com.example.a666.dev.mock

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import com.example.a666.script.ScriptEngine
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.Switch
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.hapticPress
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import com.example.a666.geo.Geo

/**
 * 开发者模式 → 位置模拟。
 *
 * 页面按「一屏一件事」排：授权黄条 → 运行状态 → 目标坐标 → 地图选点 → 步进微调 →
 * 轨迹巡航 → 自检 → 收藏 → 运行日志。所有可点控件都带按下触觉，深浅色跟随主题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MockScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { MockStore.load(ctx) }

    val running by MockEngine.running.collectAsState()
    val pos by MockEngine.position.collectAsState()
    val providers by MockEngine.activeProviders.collectAsState()
    val log by MockStore.log.collectAsState()
    val favs by MockStore.favorites.collectAsState()
    val err by MockEngine.lastError.collectAsState()
    val scriptRunning by ScriptEngine.running.collectAsState()

    var allowed by remember { mutableStateOf(MockEngine.isMockApp(ctx)) }
    var locationOn by remember { mutableStateOf(MockEngine.locationSwitchOn(ctx)) }
    var latText by remember { mutableStateOf("%.6f".format(MockStore.lat(ctx))) }
    var lonText by remember { mutableStateOf("%.6f".format(MockStore.lon(ctx))) }
    var accText by remember { mutableStateOf("%.0f".format(MockStore.accuracy(ctx))) }
    var altText by remember { mutableStateOf("%.0f".format(MockStore.altitude(ctx))) }
    var probe by remember { mutableStateOf<List<ProbeRow>?>(null) }
    var probing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var overlayOn by remember { mutableStateOf(MockStore.overlayCache(ctx) && MockOverlay.canDraw(ctx)) }
    var step by remember { mutableStateOf(MockStore.step(ctx)) }
    var speed by remember { mutableStateOf(MockStore.speed(ctx)) }
    var loop by remember { mutableStateOf(MockStore.loop(ctx)) }
    var fromPt by remember { mutableStateOf(MockStore.cruiseFrom(ctx)) }
    var toPt by remember { mutableStateOf(MockStore.cruiseTo(ctx)) }

    val locPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) readMyLocation(ctx) { la, lo ->
            latText = "%.6f".format(la); lonText = "%.6f".format(lo)
            MockStore.setTarget(ctx, la, lo)
            MockStore.appendLog(ctx, "取自「我的位置」：%.6f, %.6f".format(la, lo))
        } else Toast.makeText(ctx, "没有定位权限，读不到真实位置", Toast.LENGTH_SHORT).show()
    }

    fun refreshPerm() {
        allowed = MockEngine.isMockApp(ctx)
        locationOn = MockEngine.locationSwitchOn(ctx)
        overlayOn = MockStore.overlayCache(ctx) && MockOverlay.canDraw(ctx)
    }

    fun applyTarget() {
        val la = latText.toDoubleOrNull()
        val lo = lonText.toDoubleOrNull()
        if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) {
            Toast.makeText(ctx, "经纬度要写数字：纬度 -90~90，经度 -180~180", Toast.LENGTH_SHORT).show()
            return
        }
        MockStore.setTarget(ctx, la, lo)
        latText.toDoubleOrNull()?.let { MockStore.setAccuracy(ctx, accText.toFloatOrNull() ?: 8f) }
        MockStore.setAltitude(ctx, altText.toDoubleOrNull() ?: 30.0)
        MockEngine.retarget(ctx, la, lo)
        MockStore.appendLog(ctx, "目标坐标改为 %.6f, %.6f".format(la, lo))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Column { Text("位置模拟", fontWeight = FontWeight.Bold) } },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    TextButton(onClick = {
                        refreshPerm()
                        Toast.makeText(ctx, if (allowed) "已授权为模拟位置应用" else "还没授权，点上面的黄条去设置", Toast.LENGTH_SHORT).show()
                    }) { Text("检查授权", fontSize = 12.sp) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ── 授权黄条 ─────────────────────────────────────
            if (!allowed || !locationOn) {
                item {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3CD))
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                if (!allowed) "还没把本应用选为「模拟位置信息应用」，现在开始模拟一定失败"
                                else "系统定位总开关是关闭的，先打开定位",
                                fontSize = 12.5.sp, color = Color(0xFF6B5200), fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "设置 → 系统 → 开发者选项 → 选择模拟位置信息应用 → 选「缴费查询」；找不到就用设置里的搜索框搜「模拟」。",
                                fontSize = 11.sp, color = Color(0xFF7A6210)
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }.onFailure {
                                            runCatching {
                                                ctx.startActivity(
                                                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(20.dp)
                                ) { Text("去开发者选项", fontSize = 12.sp) }
                                OutlinedButton(
                                    onClick = {
                                        runCatching {
                                            ctx.startActivity(
                                                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                        refreshPerm()
                                    },
                                    shape = RoundedCornerShape(20.dp)
                                ) { Text("打开系统定位", fontSize = 12.sp) }
                                TextButton(onClick = { refreshPerm() }) { Text("我已授权", fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }

            // ── 运行状态 ─────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(8.dp).background(
                                    if (running) Color(0xFF2E9E5B) else MaterialTheme.colorScheme.outline,
                                    RoundedCornerShape(4.dp)
                                )
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (running) "模拟运行中" else "已停止（位置交还真实定位）",
                                fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.weight(1f))
                            Text(
                                providers.joinToString(", ").ifBlank { "—" },
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            pos?.let { "%.6f, %.6f · 精度 %.0fm · 速度 %.1fm/s".format(it.lat, it.lon, it.acc, it.speed) }
                                ?: "还没有注入，点下面的「开始模拟」",
                            fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        err?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, fontSize = 11.sp, color = Color(0xFFC0392B))
                        }
                        if (scriptRunning) {
                            Spacer(Modifier.height(4.dp))
                            Text("自动化脚本正在运行，位置模拟等脚本结束才能开（先开始的占住）",
                                fontSize = 11.sp, color = Color(0xFFC0392B))
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    if (!MockEngine.isMockApp(ctx)) {
                                        Toast.makeText(ctx, "先授权为模拟位置应用", Toast.LENGTH_SHORT).show()
                                        allowed = false
                                        return@Button
                                    }
                                    if (MockEngine.occupiedByScript()) {
                                        Toast.makeText(ctx, "自动化脚本正在运行，先停止脚本", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    val la = latText.toDoubleOrNull() ?: MockStore.lat(ctx)
                                    val lo = lonText.toDoubleOrNull() ?: MockStore.lon(ctx)
                                    MockStore.setAccuracy(ctx, accText.toFloatOrNull() ?: 8f)
                                    MockStore.setAltitude(ctx, altText.toDoubleOrNull() ?: 30.0)
                                    MockService.start(ctx, la, lo, null)
                                    if (overlayOn) MockOverlay.show(ctx)
                                },
                                modifier = Modifier.weight(1f), enabled = !running
                            ) { Text(if (running) "运行中" else "开始模拟", fontSize = 13.sp) }
                            OutlinedButton(
                                onClick = {
                                    MockService.stop(ctx)
                                    MockOverlay.hide()
                                },
                                modifier = Modifier.weight(1f), enabled = running
                            ) { Text("停止模拟", fontSize = 13.sp) }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text("和自动化脚本互斥：谁先开始谁占住，另一个要等它停下",
                            fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(4.dp))
                        Row(
                            Modifier.fillMaxWidth().hapticPress().clickable {
                                if (overlayOn) {
                                    MockOverlay.hide(); MockStore.setOverlayCache(ctx, false); overlayOn = false
                                } else if (!MockOverlay.canDraw(ctx)) {
                                    runCatching { ctx.startActivity(MockOverlay.permissionIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                    Toast.makeText(ctx, "授权「显示在其他应用上层」后，回来再点一次开关", Toast.LENGTH_LONG).show()
                                } else {
                                    MockStore.setOverlayCache(ctx, true)
                                    overlayOn = MockOverlay.show(ctx)
                                    if (!overlayOn) Toast.makeText(ctx, "悬浮按钮没起来，检查悬浮窗权限", Toast.LENGTH_SHORT).show()
                                }
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("悬浮微调按钮", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "App 图标浮在别的应用上面，点开是 3×3 方向键；长按连续走，中间换步长",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                                )
                            }
                            Switch(checked = overlayOn, onCheckedChange = null)
                        }
                    }
                }
            }

            // ── 目标坐标 ─────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("目标坐标（WGS-84）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("手动输入的坐标一律按 WGS-84 解释，和 GPS 芯片同一基准", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = latText, onValueChange = { latText = it },
                                label = { Text("纬度", fontSize = 11.sp) },
                                singleLine = true, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                shape = RoundedCornerShape(12.dp)
                            )
                            OutlinedTextField(
                                value = lonText, onValueChange = { lonText = it },
                                label = { Text("经度", fontSize = 11.sp) },
                                singleLine = true, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = accText, onValueChange = { accText = it },
                                label = { Text("精度 m", fontSize = 11.sp) },
                                singleLine = true, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(12.dp)
                            )
                            OutlinedTextField(
                                value = altText, onValueChange = { altText = it },
                                label = { Text("海拔 m", fontSize = 11.sp) },
                                singleLine = true, modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { applyTarget() }, shape = RoundedCornerShape(18.dp)) {
                                Text("应用坐标", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
                                        == PackageManager.PERMISSION_GRANTED
                                    ) readMyLocation(ctx) { la, lo ->
                                        latText = "%.6f".format(la); lonText = "%.6f".format(lo)
                                        MockStore.setTarget(ctx, la, lo)
                                        MockStore.appendLog(ctx, "取自「我的位置」：%.6f, %.6f".format(la, lo))
                                    }
                                    else locPerm.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text("我的位置", fontSize = 12.sp) }
                            OutlinedButton(onClick = { nav.navigate("dev_mock_map") }, shape = RoundedCornerShape(18.dp)) {
                                Text("地图选点", fontSize = 12.sp)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                                    val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)?.text?.toString().orEmpty()
                                    val nums = Regex("-?\\d+\\.\\d+").findAll(text).map { it.value }.toList()
                                    if (nums.size >= 2) {
                                        latText = nums[0]; lonText = nums[1]
                                        MockStore.appendLog(ctx, "粘贴坐标：${nums[0]}, ${nums[1]}")
                                    } else Toast.makeText(ctx, "剪贴板里没认出经纬度", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text("粘贴", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = {
                                    val cm = ctx.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("坐标", "$latText,$lonText"))
                                    Toast.makeText(ctx, "已复制 $latText,$lonText", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text("复制", fontSize = 12.sp) }
                            OutlinedButton(
                                onClick = {
                                    val la = latText.toDoubleOrNull() ?: return@OutlinedButton
                                    val lo = lonText.toDoubleOrNull() ?: return@OutlinedButton
                                    MockStore.addFav(ctx, "点 %.4f, %.4f".format(la, lo), la, lo)
                                    Toast.makeText(ctx, "已收藏", Toast.LENGTH_SHORT).show()
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text("收藏当前", fontSize = 12.sp) }
                        }
                    }
                }
            }

            // ── 微调 ─────────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("步进微调", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("单击走一格，长按连续移动；步长 ${stepLabel(step)}", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(1, 10, 100, 1000).forEach { m ->
                                FilterChip(
                                    selected = step == m,
                                    onClick = { step = m; MockStore.setStep(ctx, m) },
                                    label = { Text(if (m == 1000) "1km" else "${m}m", fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        StepPad { north, east ->
                            val curLat = latText.toDoubleOrNull() ?: MockStore.lat(ctx)
                            val curLon = lonText.toDoubleOrNull() ?: MockStore.lon(ctx)
                            val (la, lo) = Geo.offset(curLat, curLon, north * step.toDouble(), east * step.toDouble())
                            latText = "%.6f".format(la); lonText = "%.6f".format(lo)
                            MockStore.setTarget(ctx, la, lo)
                            MockEngine.retarget(ctx, la, lo)
                        }
                    }
                }
            }

            // ── 轨迹巡航 ─────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text("轨迹巡航", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text("起点到终点匀速走，速度 0.1–30 m/s（约 0.4–108 km/h）；循环开着就到终点再从头走",
                            fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        PointRow("起点", fromPt) {
                            val la = latText.toDoubleOrNull() ?: MockStore.lat(ctx)
                            val lo = lonText.toDoubleOrNull() ?: MockStore.lon(ctx)
                            fromPt = la to lo; MockStore.setCruiseFrom(ctx, la, lo)
                        }
                        PointRow("终点", toPt) {
                            val la = latText.toDoubleOrNull() ?: MockStore.lat(ctx)
                            val lo = lonText.toDoubleOrNull() ?: MockStore.lon(ctx)
                            toPt = la to lo; MockStore.setCruiseTo(ctx, la, lo)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("速度 ${"%.1f".format(speed)} m/s（约 ${(speed * 3.6).roundToInt()} km/h）", fontSize = 11.5.sp)
                        Slider(
                            value = speed.toFloat(),
                            onValueChange = { speed = it.toDouble(); MockStore.setSpeed(ctx, speed) },
                            valueRange = 0.1f..30f
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("循环巡航", fontSize = 12.5.sp)
                                Text("到终点后从起点重新走", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                            }
                            Switch(checked = loop, onCheckedChange = { loop = it; MockStore.setLoop(ctx, it) })
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    val f = fromPt; val t = toPt
                                    if (f == null || t == null) {
                                        Toast.makeText(ctx, "先设起点和终点", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    if (!MockEngine.isMockApp(ctx)) {
                                        Toast.makeText(ctx, "先授权为模拟位置应用", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    if (MockEngine.occupiedByScript()) {
                                        Toast.makeText(ctx, "自动化脚本正在运行，先停止脚本", Toast.LENGTH_SHORT).show()
                                        return@Button
                                    }
                                    MockService.start(
                                        ctx, f.first, f.second,
                                        Cruise(f.first, f.second, t.first, t.second, speed, loop)
                                    )
                                    if (overlayOn) MockOverlay.show(ctx)
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("开始巡航", fontSize = 13.sp) }
                            OutlinedButton(
                                onClick = { MockService.stop(ctx); MockOverlay.hide() },
                                modifier = Modifier.weight(1f)
                            ) { Text("停止", fontSize = 13.sp) }
                        }
                    }
                }
            }

            // ── 自检 ─────────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("自检", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text("按普通应用的方式向系统要一次位置，看回来的是不是模拟坐标",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                            }
                            OutlinedButton(
                                onClick = {
                                    if (probing) return@OutlinedButton
                                    probing = true
                                    probe = null
                                    scope.launch {
                                        val rows = MockEngine.probe(ctx)
                                        probe = rows
                                        probing = false
                                        MockStore.appendLog(ctx, "自检：" + rows.joinToString("；") {
                                            "${it.provider}=" + if (it.hasLocation) "%.5f,%.5f%s".format(
                                                it.lat, it.lon, if (it.isMock) "(模拟)" else "(真实)"
                                            ) else "无数据"
                                        })
                                    }
                                },
                                shape = RoundedCornerShape(18.dp)
                            ) { Text(if (probing) "检测中…" else "跑一次", fontSize = 12.sp) }
                        }
                        probe?.forEach { row ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "${row.provider}：" + if (!row.hasLocation) row.note
                                else "%.5f, %.5f · 精度 %.0fm · %s".format(
                                    row.lat, row.lon, row.acc,
                                    if (row.isMock) "带「模拟」标记" else "系统返回的是真实位置"
                                ),
                                fontSize = 11.sp,
                                color = if (!row.hasLocation) MaterialTheme.colorScheme.outline
                                else if (row.isMock) Color(0xFF2E9E5B) else Color(0xFFC0392B)
                            )
                        }
                        if (probe != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "如果这里显示「带模拟标记」但目标应用还是真实位置，那是应用侧做了反模拟（高德 SDK 6.5.1+ 就会直接拒用），普通应用没有非 root 的办法绕过。",
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            }

            // ── 收藏 ─────────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("收藏地点", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                val la = latText.toDoubleOrNull() ?: return@TextButton
                                val lo = lonText.toDoubleOrNull() ?: return@TextButton
                                MockStore.addFav(ctx, "点 ${"%.4f".format(la)}, ${"%.4f".format(lo)}", la, lo)
                            }) { Text("收藏当前", fontSize = 12.sp) }
                        }
                        if (favs.isEmpty()) {
                            Text("还没有收藏；收藏后一条就能切过去", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        favs.forEach { f ->
                            Row(
                                Modifier.fillMaxWidth().hapticPress().clickable {
                                    latText = "%.6f".format(f.lat); lonText = "%.6f".format(f.lon)
                                    MockStore.setTarget(ctx, f.lat, f.lon)
                                    MockEngine.retarget(ctx, f.lat, f.lon)
                                    Toast.makeText(ctx, "已切到 ${f.name}", Toast.LENGTH_SHORT).show()
                                }.padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                    Text("%.5f, %.5f".format(f.lat, f.lon), fontSize = 9.5.sp, color = MaterialTheme.colorScheme.outline)
                                }
                                TextButton(onClick = { fromPt = f.lat to f.lon; MockStore.setCruiseFrom(ctx, f.lat, f.lon) }) {
                                    Text("设为起点", fontSize = 10.5.sp)
                                }
                                TextButton(onClick = { toPt = f.lat to f.lon; MockStore.setCruiseTo(ctx, f.lat, f.lon) }) {
                                    Text("设为终点", fontSize = 10.5.sp)
                                }
                                TextButton(onClick = { MockStore.removeFav(ctx, f.name) }) {
                                    Text("删", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                                }
                            }
                        }
                    }
                }
            }

            // ── 日志 ─────────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("运行日志", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = { MockStore.clearLog(ctx) }) { Text("清空", fontSize = 12.sp) }
                        }
                        if (log.isEmpty()) {
                            Text("还没有记录", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        } else {
                            log.takeLast(12).reversed().forEach {
                                Text(it, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 1.dp))
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun stepLabel(v: Int): String = if (v >= 1000) "1km" else "${v}m"

@Composable
private fun PointRow(label: String, pt: Pair<Double, Double>?, onUseCurrent: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            Text(
                pt?.let { "%.5f, %.5f".format(it.first, it.second) } ?: "还没设",
                fontSize = 9.5.sp, color = MaterialTheme.colorScheme.outline
            )
        }
        TextButton(onClick = onUseCurrent) { Text("用当前坐标", fontSize = 10.5.sp) }
    }
}

/** 3×3 方向键：单击走一格，长按每 120ms 连续走一格，松手立即停 */
@Composable
private fun StepPad(onMove: (north: Int, east: Int) -> Unit) {
    val dirs = listOf(
        Triple("↖", 1, -1), Triple("↑", 1, 0), Triple("↗", 1, 1),
        Triple("←", 0, -1), Triple("", 0, 0), Triple("→", 0, 1),
        Triple("↙", -1, -1), Triple("↓", -1, 0), Triple("↘", -1, 1)
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        dirs.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (sym, n, e) ->
                    if (sym.isEmpty()) {
                        Box(Modifier.size(46.dp))
                    } else {
                        RepeatKey(sym) { onMove(n, e) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun RepeatKey(sym: String, action: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val view = androidx.compose.ui.platform.LocalView.current
    Box(
        Modifier.size(46.dp)
            .background(
                if (pressed) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surfaceVariant,
                RoundedCornerShape(10.dp)
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    com.example.a666.ui.Haptics.key(view)
                    action()
                    // 手指按住不放时每 120ms 走一格；抬起就退出
                    while (true) {
                        val ev = withTimeoutOrNull(120L) { awaitPointerEvent() }
                        if (ev != null && ev.changes.none { it.pressed }) break
                        if (ev == null) {
                            action()
                            com.example.a666.ui.Haptics.key(view)
                        }
                    }
                    pressed = false
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(sym, fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun readMyLocation(ctx: Context, onGot: (Double, Double) -> Unit) {
    val lm = runCatching { ctx.getSystemService(LocationManager::class.java) }.getOrNull()
    if (lm == null) {
        Toast.makeText(ctx, "系统没有定位服务", Toast.LENGTH_SHORT).show()
        return
    }
    val candidates = listOf("gps", "network", "fused").mapNotNull {
        runCatching { lm.getLastKnownLocation(it) }.getOrNull()
    }
    val best = candidates.maxByOrNull { it.time }
    if (best == null) {
        Toast.makeText(ctx, "系统还没有缓存定位，到空旷处等一会儿再试", Toast.LENGTH_SHORT).show()
    } else onGot(best.latitude, best.longitude)
}
