package com.example.a666.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import com.example.a666.ui.ha.Button
import com.example.a666.ui.components.dialogMaxHeight
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 导入进度弹窗。
 *
 * 历史坑：这里原来是 fillMaxSize 的全屏 Dialog，配合 enableEdgeToEdge，
 * 底部「返回」按钮会跑到屏幕下沿之外（只露出几像素，点不到）。
 * 现在改成高度封顶的对话框：日志区用 weight 自适应，底部按钮固定 48dp 高，
 * 整套布局的高度永远小于屏幕，按钮不会再被挤出屏幕。
 */
@Composable
fun ImportProgressDialog(
    totalProgress: Float,
    stepProgress: Float,
    stepName: String,
    logMessages: List<String>,
    isImportFinished: Boolean,
    onDismiss: () -> Unit,
    title: String = "正在导入数据"
) {
    if (!overlayAllowed()) return
    val elder = isElderLayout()
    Dialog(
        onDismissRequest = { },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).heightIn(max = dialogMaxHeight(560.dp)),
            shape = MaterialTheme.shapes.large
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    if (isImportFinished) "导入完成" else title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(16.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("总进度：", fontSize = 14.sp)
                    Text("${(totalProgress * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { totalProgress },
                    modifier = Modifier.fillMaxWidth().height(10.dp)
                )

                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("$stepName：", fontSize = 14.sp)
                    Text("${(stepProgress * 100).roundToInt()}%", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { stepProgress },
                    modifier = Modifier.fillMaxWidth().height(10.dp)
                )

                Spacer(Modifier.height(16.dp))
                Text("执行日志：", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))

                // 日志区：吃掉剩余空间，最多 240dp，不会把下面的按钮挤出去
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 120.dp, max = 240.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(8.dp)
                ) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(logMessages) { msg -> Text(msg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().then(
                        if (elder) Modifier.heightIn(min = 48.dp) else Modifier.height(48.dp)
                    ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Spacer(Modifier.weight(1f))
                    if (isImportFinished) {
                        Button(
                            onClick = onDismiss,
                            modifier = if (elder) Modifier.heightIn(min = 48.dp).widthIn(min = 120.dp)
                            else Modifier.fillMaxHeight().width(120.dp)
                        ) {
                            Text("完成")
                        }
                    }
                }
            }
        }
    }
}
