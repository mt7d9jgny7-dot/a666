package com.example.a666.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.a666.logic.LogKind
import com.example.a666.logic.LogLine
import com.example.a666.ui.appColors
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 日志展示的公共实现。
 *
 * 在线查询页、Token 库导入弹窗、大楼更新小窗原来各写了一套「按级别着色 + 逐行 Text」，
 * 颜色值还不一致（同一个 ERROR 三个页面三种红）。这里收敛成唯一一份：
 * 颜色只有 logColorOf 一个来源，行渲染只有 LogLines 一个实现，弹窗外框只有 LogDialogCard 一个骨架。
 */

/** 日志级别 → 颜色（全 App 唯一来源；深色模式自动提亮） */
@Composable
fun logColorOf(kind: LogKind): Color {
    val c = appColors()
    return when (kind) {
        LogKind.OWED -> c.bad
        LogKind.PAID -> c.ok
        LogKind.ERROR -> c.bad
        LogKind.HINT -> MaterialTheme.colorScheme.primary
        LogKind.NORMAL -> MaterialTheme.colorScheme.onSurface
    }
}

/**
 * 日志列表：等宽小字、按级别着色，新行到来自动跟到底。
 *
 * 「追加一行就滚到底」原来在在线查询页、Token 库日志弹窗、大楼更新小窗各写了一遍
 * （各自 rememberLazyListState + LaunchedEffect(logs.size)），这里内置：
 * 不传 state 时自己建，传了就沿用调用方的滚动位置（比如页面重建后的恢复）。
 *
 * @param autoScroll 每来一行自动滚到最新；用户自己往上翻看历史时可传 false 关掉跟随
 * @param state 外部滚动状态，null 表示由本组件自建
 */
@Composable
fun LogLines(
    lines: List<LogLine>,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 11.sp,
    monospace: Boolean = true,
    autoScroll: Boolean = true,
    state: LazyListState? = null
) {
    val ownState = rememberLazyListState()
    val listState = state ?: ownState

    // LogBuffer 给每行分配了递增序号，用它做稳定 key：追加新行时旧行的 Composable
    // 节点会被复用，LazyColumn 只组合/布局新增的那几行。没有序号时退回按位置排布。
    val stableKeys = remember(lines) { lines.isNotEmpty() && lines.first().seq > 0L }

    // 用「行数 + 末行序号」做 key：日志超过窗口上限后行数不再变，只靠 size 会停在原地
    val tail = lines.lastOrNull()
    LaunchedEffect(lines.size, tail?.seq) {
        if (!autoScroll || tail == null) return@LaunchedEffect
        // 用 scrollToItem 而不是 animateScrollToItem：日志每 200ms 追一批，动画刚起步就被
        // 下一批打断重启，表现就是查询时列表一顿一顿地抽。瞬移到末项不带动画，也就不会被打断。
        listState.scrollToItem(lines.lastIndex)
    }

    LazyColumn(state = listState, modifier = modifier) {
        if (stableKeys) {
            items(count = lines.size, key = { lines[it].seq }) { i -> LogRow(lines[i], fontSize, monospace) }
        } else {
            items(count = lines.size) { i -> LogRow(lines[i], fontSize, monospace) }
        }
    }
}

/** 单行日志：等宽小字 + 按级别着色（列表里每行只做这一件事，便于按 key 复用） */
@Composable
private fun LogRow(line: LogLine, fontSize: TextUnit, monospace: Boolean) {
    Text(
        text = line.text,
        fontSize = fontSize,
        lineHeight = fontSize * 1.35f,
        fontFamily = if (monospace) FontFamily.Monospace else null,
        color = logColorOf(line.kind),
        modifier = Modifier.padding(vertical = 1.dp)
    )
}

/**
 * 日志弹窗外框：标题 + 转圈 + 标题右侧操作 + 自定义头部（进度条等） + 日志区 + 底部操作。
 * Token 库的导入/查询日志、大楼查看的更新日志都用这一套，改样式只改这里。
 */
@Composable
fun LogDialogCard(
    title: String,
    subtitle: String? = null,
    running: Boolean,
    onDismissRequest: () -> Unit,
    heightFraction: Float = 0.68f,
    header: @Composable ColumnScope.() -> Unit = {},
    titleTrailing: @Composable () -> Unit = {},
    footer: @Composable ColumnScope.() -> Unit = {},
    body: @Composable ColumnScope.() -> Unit
) {
    if (!overlayAllowed()) return
    val elder = isElderLayout()
    Dialog(onDismissRequest = { if (!running) onDismissRequest() }) {
        Card(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (elder) (heightFraction + 0.12f).coerceAtMost(0.92f) else heightFraction)
                .padding(horizontal = 10.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (elder) {
                    // 老花眼档：标题行独占、副标题另起一行，避免标题 + 转圈 + 副标题 + 右侧按钮挤成一条
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (running) {
                                Spacer(Modifier.width(8.dp))
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            }
                            titleTrailing()
                        }
                        if (subtitle != null) {
                            Text(subtitle, fontSize = elderFont(11f, 12f), color = MaterialTheme.colorScheme.outline)
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            if (running) {
                                Spacer(Modifier.width(8.dp))
                                CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp)
                            }
                            if (subtitle != null) {
                                Spacer(Modifier.width(8.dp))
                                Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                            }
                        }
                        titleTrailing()
                    }
                }

                header()
                HorizontalDivider()

                // 日志区：统一底色 + 内边距，撑满剩余高度
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            RoundedCornerShape(10.dp)
                        )
                        .padding(8.dp)
                ) {
                    Column(Modifier.fillMaxSize()) { body() }
                }

                footer()
            }
        }
    }
}
