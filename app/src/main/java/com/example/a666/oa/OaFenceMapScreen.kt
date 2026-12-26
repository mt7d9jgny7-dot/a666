package com.example.a666.oa

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color as AndroidColor
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavHostController
import com.example.a666.ui.Haptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * 电子围栏绘制：高德底图（GCJ-02）+ Canvas 叠多边形。
 * 点击地图加顶点，顶点以 WGS-84 回传；保存时交给 [OaFenceStore] 校验面积/自交/最多三个。
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OaFenceMapScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val id = nav.currentBackStackEntry?.arguments?.getString("fence_id")?.toLongOrNull() ?: 0L
    val appCtx = ctx.applicationContext

    var fence by remember(id) { mutableStateOf<OaFence?>(null) }
    var name by rememberSaveable(id) { mutableStateOf("") }
    var address by rememberSaveable(id) { mutableStateOf("") }
    var points by remember { mutableStateOf<List<OaPoint>>(emptyList()) }
    var initialJson by remember { mutableStateOf("[]") }
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var geoBusy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var autoAddress by remember { mutableStateOf("") }
    var addressByUser by remember { mutableStateOf(false) }

    // 没有围栏点时给个与业务无关的视野占位点，用户自己在地图上选点
    val start = points.firstOrNull() ?: OaPoint(39.9087, 116.3975)
    // WebView 的 onPageFinished 闭包只创建一次，必须读最新状态，否则围栏从库里读出来
    // 晚于页面加载完成时，仍然用空多边形和默认点初始化
    val startNow = rememberUpdatedState(start)
    val initialJsonNow = rememberUpdatedState(initialJson)

    LaunchedEffect(id) {
        val f = OaFenceStore.byId(appCtx, id)
        fence = f
        name = f?.name.orEmpty()
        address = f?.address.orEmpty()
        autoAddress = ""
        addressByUser = false
        points = f?.points.orEmpty()
        initialJson = toJson(points)
        if (loaded) web?.evaluateJavascript("Fence.load($initialJson)", null)
    }

    // 只认「省+市+区…」这种完整格式。老围栏里手填的“星月绿城”会在
    // 编辑页打开后自动补全；用户自己改过的内容不会被覆盖。
    fun looksFormatted(value: String): Boolean =
        value.contains("省") && (value.contains("市") || value.contains("区"))

    /** 老围栏可能存成“…丹阳街道长江东路辅路”，末尾是道路，不是小区。 */
    fun looksRoadTail(value: String): Boolean {
        val v = value.trim().trimEnd('。', '.', '，', ',')
        return listOf("路", "街", "道", "巷", "大道", "辅路").any { v.endsWith(it) }
    }

    fun resolveAddress(showToast: Boolean, force: Boolean = false) {
        val pts = points
        if (pts.size < 3) {
            if (showToast) Toast.makeText(ctx, "先画三个顶点，才能按围栏范围取地址", Toast.LENGTH_SHORT).show()
            return
        }
        if (geoBusy || saving) return
        geoBusy = true
        scope.launch {
            val center = OaGeo.centroid(pts)
            val r = OaAddress.resolve(appCtx, center.lat, center.lon, name)
            if (r.address.isNotBlank() && (force || !addressByUser)) {
                address = r.address
                autoAddress = r.address
                addressByUser = false
            }
            if (showToast || r.address.isBlank()) {
                val msg = when {
                    r.address.isBlank() -> r.warning.ifBlank { "地址获取失败，请手动填写" }
                    r.warning.isNotBlank() -> r.warning
                    else -> "已按「省+市+区+街道+小区」填入"
                }
                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
            }
            geoBusy = false
        }
    }

    // 画完至少三个点后，等用户停手 800ms 再请求，避免每加一个顶点都打一次接口。
    LaunchedEffect(points) {
        if (points.size < 3) return@LaunchedEffect
        if (addressByUser) return@LaunchedEffect
        if (!address.isBlank() && address != autoAddress && looksFormatted(address) && !looksRoadTail(address)) return@LaunchedEffect
        delay(800)
        if (!geoBusy && !saving) resolveAddress(false)
    }

    fun save() {
        if (points.size < 3) {
            Toast.makeText(ctx, "至少画三个顶点", Toast.LENGTH_SHORT).show()
            return
        }
        if (saving || geoBusy) return
        saving = true
        scope.launch {
            var finalAddress = address.trim()
            val needAuto = finalAddress.isBlank() ||
                (!addressByUser && (!looksFormatted(finalAddress) || looksRoadTail(finalAddress)))
            if (needAuto && points.size >= 3) {
                geoBusy = true
                Toast.makeText(ctx, "正在自动获取打卡地址…", Toast.LENGTH_SHORT).show()
                val center = OaGeo.centroid(points)
                val r = OaAddress.resolve(appCtx, center.lat, center.lon, name)
                if (r.address.isNotBlank()) {
                    finalAddress = r.address
                    address = r.address
                    autoAddress = r.address
                    addressByUser = false
                }
                geoBusy = false
            }
            val ok = OaFenceStore.save(
                appCtx, id, name, finalAddress, points, fence?.enabled ?: true
            )
            saving = false
            if (ok > 0L) {
                Haptics.confirm(view)
                Toast.makeText(ctx, "围栏已保存", Toast.LENGTH_SHORT).show()
                OaAlarmScheduler.scheduleAll(appCtx)
                nav.popBackStack()
            } else {
                Haptics.reject(view)
                Toast.makeText(ctx, "保存失败：最多三个围栏，区域需不小于 50㎡ 且不能自交", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun pushToWeb(js: String) {
        web?.evaluateJavascript(js, null)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (id > 0) "编辑围栏" else "新建围栏") },
                navigationIcon = {
                    IconButton(onClick = { Haptics.key(view); nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { Haptics.key(view); pushToWeb("zoomBy(1)") }) { Text("放大") }
                    TextButton(onClick = { Haptics.key(view); pushToWeb("zoomBy(-1)") }) { Text("缩小") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("围栏名称", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        addressByUser = true
                    },
                    label = { Text("打卡地址（提交给 OA 的 sign_address）", fontSize = 12.sp) },
                    placeholder = { Text("省+市+区+街道+小区", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "自动格式：省+市+区+街道+小区",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        enabled = !geoBusy && !saving,
                        onClick = {
                            Haptics.key(view)
                            resolveAddress(true, true)
                        }
                    ) {
                        Text(if (geoBusy) "获取中…" else "自动获取", fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "已画 ${points.size} 个顶点；点击地图加点，完成后至少 3 个点。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        WebView(c).apply {
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = true
                            settings.loadsImagesAutomatically = true
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(w: WebView?, url: String?) {
                                    loaded = true
                                    val s = startNow.value
                                    w?.evaluateJavascript(
                                        "Fence.init(${s.lat},${s.lon});Fence.load(${initialJsonNow.value});",
                                        null
                                    )
                                }
                            }
                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun onPolygonChanged(json: String) {
                                    val list = parse(json)
                                    (ctx as? Activity)?.runOnUiThread {
                                        points = list
                                    }
                                }

                                @JavascriptInterface
                                fun onPolygonDone(json: String) {
                                    val list = parse(json)
                                    (ctx as? Activity)?.runOnUiThread {
                                        points = list
                                        save()
                                    }
                                }

                                @JavascriptInterface
                                fun onPolygonError(msg: String) {
                                    (ctx as? Activity)?.runOnUiThread {
                                        Haptics.reject(view)
                                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }

                                @JavascriptInterface
                                fun onTap() {
                                    (ctx as? Activity)?.runOnUiThread { Haptics.key(view) }
                                }
                            }, "Android")
                            loadUrl("file:///android_asset/fence.html")
                            web = this
                        }
                    }
                )
            }

            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { Haptics.key(view); pushToWeb("undo()") },
                    modifier = Modifier.weight(1f)
                ) { Text("撤销") }
                OutlinedButton(
                    onClick = { Haptics.key(view); pushToWeb("clear()") },
                    modifier = Modifier.weight(1f)
                ) { Text("清空") }
                Button(
                    onClick = { Haptics.key(view); pushToWeb("finish()") },
                    modifier = Modifier.weight(1.4f)
                ) { Text("完成围栏") }
            }
        }
    }
}

private fun toJson(points: List<OaPoint>): String {
    val arr = JSONArray()
    points.forEach { p -> arr.put(JSONArray().put(p.lat).put(p.lon)) }
    return arr.toString()
}

private fun parse(json: String): List<OaPoint> = runCatching {
    val arr = JSONArray(json)
    (0 until arr.length()).mapNotNull { i ->
        val p = arr.optJSONArray(i) ?: return@mapNotNull null
        if (p.length() < 2) null else OaPoint(p.getDouble(0), p.getDouble(1))
    }
}.getOrDefault(emptyList())
