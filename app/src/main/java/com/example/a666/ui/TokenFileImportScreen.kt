package com.example.a666.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.data.TokenVaultStore
import com.example.a666.logic.TokenFileImport
import com.example.a666.logic.TokenFileInbox
import com.example.a666.logic.TokenText
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.OutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 抓包文件导入 Token（开发者及以上）。
 *
 * 两条入口共用一个页面：
 *  - Token 库页里的「从抓包文件导入」→ 系统文件选择器；
 *  - 微信 / QQ / 文件管理器把文件「分享到缴费查询」→ Activity 已拷到缓存，
 *    经 [TokenFileInbox] 递进来，进页面即自动解析。
 *
 * 解析只做一件事：把 32 位十六进制全找出来；落库前一定先预览（掩码），
 * 用户点「导入」才写。落库来源标签是「在线查询 · 抓包文件」，存活状态统一「未检测」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenFileImportScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var parsed by remember { mutableStateOf<TokenFileImport.Parsed?>(null) }
    var existing by remember { mutableIntStateOf(0) }   // 库里已有的重复条数
    var error by remember { mutableStateOf<String?>(null) }

    fun toast(text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

    fun apply(p: TokenFileImport.Parsed) {
        parsed = p
        error = null
        // 库里已有的条数：取一次明文索引（解密全表），只在解析完点一次，不在列表滚动时反复算
        scope.launch {
            val known = runCatching { TokenVaultStore.plainIndex(ctx).keys }.getOrDefault(mutableSetOf())
            existing = p.tokens.count { it in known }
        }
    }

    fun loadUri(uri: android.net.Uri) {
        busy = true
        scope.launch {
            try {
                val name = TokenFileImport.displayNameOrNull(ctx, uri)
                // 拷文件 + 解析都放 IO：HAR 动辄几 MB，放主线程会卡
                val result = runCatching {
                    withContext(Dispatchers.IO) { TokenFileImport.parse(ctx, uri, name) }
                }
                result.onSuccess { apply(it) }
                    .onFailure {
                        parsed = null
                        error = it.message ?: "解析失败"
                    }
            } finally {
                busy = false
            }
        }
    }

    // 分享进来的文件（Activity 已经拷到 cacheDir，这里只解析，不再碰临时授权）
    LaunchedEffect(Unit) {
        val pending = TokenFileInbox.take() ?: return@LaunchedEffect
        busy = true
        try {
            val result = runCatching {
                withContext(Dispatchers.IO) { TokenFileImport.parseFile(pending.file, pending.name) }
            }
            result.onSuccess { apply(it) }
                .onFailure {
                    parsed = null
                    error = it.message ?: "解析失败"
                }
        } finally {
            busy = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadUri(uri)
    }

    fun doImport() {
        val p = parsed ?: return
        if (p.tokens.isEmpty()) return
        scope.launch {
            importing = true
            try {
                val outcome = withContext(Dispatchers.IO) { TokenFileImport.importAll(ctx, p) }
                val msg = buildString {
                    append("已导入 ${outcome.added} 条")
                    if (outcome.duplicate > 0) append("，库里已有 ${outcome.duplicate} 条")
                    if (outcome.failed > 0) append("，失败 ${outcome.failed} 条")
                    append("（存活状态为未检测）")
                }
                toast(msg)
                nav.popBackStack()
            } catch (e: Exception) {
                android.util.Log.e("a666", "capture token import failed", e)
                // 打日志拿栈，界面只给一句能看懂的话（老版本这里曾退化成「未知错误」）
                toast("导入失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                importing = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("抓包文件导入 Token") },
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
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("选择抓包文件", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                    Text(
                        "支持 .har / .json / .txt / .log / .hcy / .zip。" +
                            "文件里出现多少次 32 位十六进制都会被当成候选，先在下面预览，确认后才落库。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Button(
                            onClick = {
                                runCatching {
                                    picker.launch(arrayOf("*/*"))
                                }.onFailure { toast("打不开文件选择器") }
                            },
                            enabled = !busy && !importing,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (busy) "解析中…" else "选文件", fontSize = 12.sp) }

                        OutlinedButton(
                            onClick = {
                                parsed = null
                                existing = 0
                                error = null
                            },
                            enabled = !importing,
                            modifier = Modifier.weight(1f)
                        ) { Text("清空", fontSize = 12.sp) }
                    }
                    Text(
                        "也可以在微信 / QQ / 文件管理器里把文件「分享到缴费查询」，会直接进这一页。",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            error?.let { msg ->
                Card(Modifier.fillMaxWidth()) {
                    Text(
                        "没解析出来：$msg",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            val p = parsed
            if (p != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(p.name, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Text(
                            "识别 ${p.uniqueCount} 条 Token" +
                                if (p.dupInFile > 0) "（文件内重复 ${p.dupInFile} 条）" else "",
                            fontSize = 15.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
                        )
                        Text("形态：${p.format}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "签发时间：${TokenText.time(p.signTime)}（${p.timeSource}）",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (existing > 0) {
                            Text(
                                "其中 $existing 条库里已有，导入时会自动跳过",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (p.uniqueCount > 0) {
                            Spacer(Modifier.height(2.dp))
                            p.tokens.take(6).forEach { t ->
                                Text(
                                    TokenFileImport.mask(t),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (p.uniqueCount > 6) {
                                Text(
                                    "……另有 ${p.uniqueCount - 6} 条",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        } else {
                            Text("这个文件里没找到 32 位 Token", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                Button(
                    onClick = { doImport() },
                    enabled = !importing && p.uniqueCount > 0,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        when {
                            importing -> "导入中…"
                            p.uniqueCount > 0 -> "导入 ${p.uniqueCount} 条到 Token 库"
                            else -> "没有可导入的 Token"
                        },
                        fontSize = 12.sp
                    )
                }
            }

            Text(
                "提示：抓包文件里的 32 位十六进制不一定是 Token（比如 MD5 摘要也会命中），" +
                    "预览里对不上就先别导入；导入后可在 Token 库逐条「检测」或点「全部检测」确认有效。",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}
