package com.example.a666.ui.components.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import com.example.a666.ui.isLargeFont
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.a666.license.KeyShare
import com.example.a666.license.LicenseExporter
import com.example.a666.license.LicenseImporter
import com.example.a666.license.LicenseLevel
import com.example.a666.license.LicenseMachine
import com.example.a666.license.LicenseStore
import com.example.a666.ui.lock.overlayAllowed
import kotlinx.coroutines.launch

/**
 * 设置页「授权」卡片：
 *  - 显示当前级别、姓名、打码机器码；
 *  - 导出申请文件 `.req`（1 小时有效，每次内容不同）；
 *  - 导入密钥 `.key`，降级时二次确认。
 *
 * 不提供复制完整机器码的入口，机器码只以打码形式展示。
 */
@Composable
fun LicenseEntry() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var pendingDowngrade by remember { mutableStateOf<LicenseImporter.Parsed?>(null) }

    val machine = remember {
        runCatching { LicenseMachine.code(ctx) }.getOrDefault("")
    }
    val shownMachine = LicenseMachine.mask(license.machine.ifBlank { machine })

    fun toast(text: String) {
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    }

    fun commit(parsed: LicenseImporter.Parsed) {
        scope.launch {
            busy = true
            when (val r = LicenseImporter.commit(ctx, parsed)) {
                is LicenseImporter.Result.Ok -> toast("已导入 ${parsed.level.label} Key：${parsed.name}")
                is LicenseImporter.Result.Err -> toast(r.message)
            }
            busy = false
        }
    }

    /** 导出申请文件：直接弹系统分享面板（微信 / QQ / 豆包），不再落 Download 再让用户找文件 */
    fun shareRequest() {
        if (busy) return
        scope.launch {
            busy = true
            runCatching { LicenseExporter.exportToCache(ctx) }
                .onSuccess { shared ->
                    val intent = KeyShare.shareIntent(ctx, shared.file, "发送申请文件")
                    if (intent != null) {
                        runCatching { ctx.startActivity(intent) }
                            .onFailure { toast("无法打开分享面板：${it.message ?: it.javaClass.simpleName}") }
                    } else {
                        toast("没有可接收文件的应用，请先安装微信 / QQ 等应用")
                    }
                }
                .onFailure { toast("导出失败：${it.message ?: it.javaClass.simpleName}") }
            busy = false
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            when (val r = LicenseImporter.parse(ctx, uri)) {
                is LicenseImporter.Result.Ok -> {
                    val p = r.parsed
                    if (p.alreadySame) {
                        toast("这已经是当前 Key")
                    } else if (p.downgrade) {
                        pendingDowngrade = p
                    } else {
                        commit(p)
                    }
                }
                is LicenseImporter.Result.Err -> toast(r.message)
            }
            busy = false
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text("授权", fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                if (license.hasKey) "使用者：${license.name}" else "使用者：未导入 Key",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "机器码：$shownMachine",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (license.error.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(license.error, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(12.dp))
            // 系统字体放大后，两个按钮各占半屏时「导出申请文件」会被折成两行、按钮高度还不齐；
            // 大字体时改成上下各一条，字都放得下。
            if (isLargeFont()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { shareRequest() },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("导出申请文件", fontSize = 12.sp) }
                    Button(
                        onClick = { importLauncher.launch(arrayOf("application/octet-stream", "text/plain", "*/*")) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("导入密钥", fontSize = 12.sp) }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { shareRequest() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) { Text("导出申请文件", fontSize = 12.sp) }
                    Button(
                        onClick = { importLauncher.launch(arrayOf("application/octet-stream", "text/plain", "*/*")) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) { Text("导入密钥", fontSize = 12.sp) }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "申请文件 1 小时内有效",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }

    val pending = pendingDowngrade
    if (pending != null && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { pendingDowngrade = null },
            title = { Text("确认降级") },
            text = {
                Text("当前是「${license.level.label}」，新 Key 是「${pending.level.label}」。确定降级吗？")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDowngrade = null
                    commit(pending)
                }) { Text("确认降级") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDowngrade = null }) { Text("取消") }
            }
        )
    }
}
