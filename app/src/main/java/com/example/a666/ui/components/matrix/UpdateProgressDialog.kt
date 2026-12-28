package com.example.a666.ui.components.matrix

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.a666.logic.OnlineQueryRunner
import com.example.a666.ui.components.QueryProgressContent
import com.example.a666.ui.components.dialogMaxHeight
import kotlinx.coroutines.delay
import com.example.a666.ui.lock.overlayAllowed

/** 跑完之后停一会儿，让人看清最后的统计数字，再自动关掉 */
private const val AUTO_DISMISS_MS = 3000L

/**
 * 大楼查看页「更新」的进度小窗。
 *
 * 不再显示逐条日志：内容和在线查询页是同一套进度卡（[QueryProgressContent]），
 * 只换成弹窗外框。这一批收尾（running 从 true 变 false）后停 [AUTO_DISMISS_MS] 毫秒自动关掉，也能手动关。
 */
@Composable
fun UpdateProgressDialog(
    scopeText: String,
    onDismiss: () -> Unit
) {
    if (!overlayAllowed()) return
    val running by OnlineQueryRunner.running.collectAsStateWithLifecycle()
    val stats by OnlineQueryRunner.stats.collectAsStateWithLifecycle()

    // 有过一次「跑起来了」的标记：避免刚弹出、任务还没启动时就被误判为已完成
    var started by remember { mutableStateOf(false) }

    // token 失效是「要人工处理」的状态：不自动关窗，让提示留在屏幕上
    val tokenInvalid = stats.tokenInvalid

    LaunchedEffect(running, tokenInvalid) {
        if (running) {
            started = true
        } else if (started && !tokenInvalid) {
            delay(AUTO_DISMISS_MS)
            onDismiss()
        }
    }

    val finished = !running && started

    Dialog(
        onDismissRequest = onDismiss,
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
                        when {
                            tokenInvalid -> "Token 已失效"
                            finished -> "更新完成"
                            else -> "正在更新"
                        },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tokenInvalid) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("关闭", fontSize = 12.sp) }
                }
                Text(scopeText, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                QueryProgressContent(
                    stats = stats,
                    running = running,
                    hint = if (finished) "矩阵已刷新，窗口稍后自动关闭"
                    else "按上方选择的小区 / 大楼更新，完成后自动关闭"
                )
            }
        }
    }
}
