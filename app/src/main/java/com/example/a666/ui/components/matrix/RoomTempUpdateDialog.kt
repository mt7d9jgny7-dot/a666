package com.example.a666.ui.components.matrix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.a666.ui.components.dialogMaxHeight
import com.example.a666.ui.lock.overlayAllowed

/**
 * 大楼查看页「更新室温」的进度小窗（在线取数）。
 *
 * 平台温度表是一次聚合查询，通常要等 30 秒左右，所以这里边等边把日志滚出来；
 * 完成后停在汇总上，手动关掉。
 *
 * @param running 是否还在更新
 * @param status 当前阶段文字（登录 / 拉取 / 入库）
 * @param logs 逐条日志（最多留最近若干条）
 * @param summary 完成后的汇总文字（运行中为空）
 */
@Composable
fun RoomTempUpdateDialog(
    running: Boolean,
    status: String,
    logs: List<String>,
    summary: String,
    onDismiss: () -> Unit
) {
    if (!overlayAllowed()) return
    Dialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.92f).heightIn(max = dialogMaxHeight(800.dp)),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                Modifier.padding(14.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (running) "正在更新室温" else "室温已更新",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, enabled = !running) { Text("关闭", fontSize = 12.sp) }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (running) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        if (running) status.ifBlank { "连接供热平台…" } else summary.ifBlank { "没有取到室温数据" },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }

                if (logs.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                        items(logs) { line ->
                            Text(
                                line,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
