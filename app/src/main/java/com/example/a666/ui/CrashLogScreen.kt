@file:Suppress("SpellCheckingInspection")

package com.example.a666.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.license.KeyShare
import com.example.a666.security.CrashLog
import java.io.File

/**
 * 「崩溃记录」页：把 [CrashLog] 落盘的最后一次崩溃摊开给用户看。
 *
 * 存在的理由：真机闪退时用户手里只有「应用已停止」，ColorOS 还会把 logcat 收走；有了这页，
 * 用户不用连电脑、不用开 USB 调试，点两下就能把栈复制或分享出来，定位不必再靠猜。
 * 只对开发者及以上开放（设置页入口同样按级别显隐）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrashLogScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("") }
    var exists by remember { mutableStateOf(false) }

    fun refresh() {
        text = CrashLog.read(ctx)
        exists = CrashLog.has(ctx)
    }

    LaunchedEffect(Unit) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("崩溃记录") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
            )
        },
        containerColor = androidx.compose.ui.graphics.Color.Transparent
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (exists) "最近一次崩溃" else "没有崩溃记录",
                                fontSize = 16.sp, fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (exists) "下面是崩溃时的栈，可长按选中、也可直接分享出去。"
                                else "应用自 1.9.34 起会记录崩溃：上一次闪退的栈会显示在这里。",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    if (exists) {
                        Spacer(Modifier.height(10.dp))
                        SelectionContainer {
                            Text(
                                text,
                                fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        val clip = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clip.setPrimaryClip(ClipData.newPlainText("crash", text))
                        Toast.makeText(ctx, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                    },
                    enabled = exists,
                    modifier = Modifier.weight(1f)
                ) { Text("复制") }

                OutlinedButton(
                    onClick = { share(ctx, text) },
                    enabled = exists,
                    modifier = Modifier.weight(1f)
                ) { Text("分享") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { refresh() }, modifier = Modifier.weight(1f)) { Text("刷新") }
                OutlinedButton(
                    onClick = {
                        CrashLog.clear(ctx)
                        refresh()
                        Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show()
                    },
                    enabled = exists,
                    modifier = Modifier.weight(1f)
                ) { Text("清空") }
            }

            Text(
                "记录只保留最后一次；同一进程连续崩溃会覆盖成最新的一条。文件位置：应用私有目录 crash-last.txt。",
                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

/** 把文本落进 cacheDir/share 再交给系统分享面板（与授权文件同一条 FileProvider 通道） */
private fun share(ctx: Context, text: String) {
    runCatching {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, "crash-last.txt")
        f.writeText(text)
        val uri = KeyShare.uriOf(ctx, f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "崩溃记录")
            clipData = ClipData.newRawUri("crash-last.txt", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享崩溃记录")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(chooser)
    }.onFailure { Toast.makeText(ctx, "分享失败：${it.message}", Toast.LENGTH_SHORT).show() }
}
