package com.example.a666.ui.components

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.a666.logic.QueryStats
import com.example.a666.ui.appColors
import com.example.a666.ui.isElderLayout
import kotlinx.coroutines.delay

/**
 * 跑批进度卡：在线查询页和大楼更新小窗共用这一套，全 App 只此一种排布。
 *
 * 第一行三段 `查询中 132 / 376`、`35%`、`剩余时间：0小时0分7秒`，
 * 下面细进度条、欠费/已缴/禁缴/失败四格、一句提示、分隔线，最后一行「正在查询：某楼某单元某室 + 结果」。
 *
 * 只订阅本卡片用到的统计数据，重组范围限制在卡片内部。
 */
@Composable
fun QueryProgressContent(
    stats: QueryStats,
    running: Boolean,
    hint: String,
    modifier: Modifier = Modifier
) {
    val c = appColors()
    val elder = isElderLayout()
    val phaseText = if (stats.total == 0) (if (running) "准备中…" else "未开始")
        else "${stats.phase} ${stats.done} / ${stats.total}"
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (elder) {
            // 老花眼档：原来一行的三段（进度 / 百分比 / 剩余时间）竖排，避免互相挤压
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    phaseText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stats.tokenInvalid) MaterialTheme.colorScheme.error else Color.Unspecified,
                    fontWeight = if (stats.tokenInvalid) FontWeight.Bold else null
                )
                Text(
                    "${stats.percentInt}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    etaText(stats),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    phaseText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stats.tokenInvalid) MaterialTheme.colorScheme.error else Color.Unspecified,
                    fontWeight = if (stats.tokenInvalid) FontWeight.Bold else null
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "${stats.percentInt}%",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    etaText(stats),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        LinearProgressIndicator(
            progress = { stats.percent },
            modifier = Modifier.fillMaxWidth().height(3.dp),
            color = c.ok,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
        // 3.7 万户时数字是五位数，横排一行会挤在一起，改成等宽分组；
        // 老花眼档四格并排更放不下，改成两列网格。
        if (elder) {
            val cells = buildList {
                add(Triple("欠费", stats.owed, c.bad))
                add(Triple("已缴", stats.paid, c.ok))
                if (stats.blocked > 0) add(Triple("禁缴", stats.blocked, c.warn))
                add(Triple("失败", stats.failed, if (stats.failed > 0) c.bad else MaterialTheme.colorScheme.onSurface))
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                cells.chunked(2).forEach { line ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        line.forEach { (label, value, color) ->
                            Box(Modifier.weight(1f)) { StatCell(label, value, color) }
                        }
                        if (line.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                StatCell("欠费", stats.owed, c.bad)
                StatCell("已缴", stats.paid, c.ok)
                if (stats.blocked > 0) StatCell("禁缴", stats.blocked, c.warn)
                StatCell(
                    "失败", stats.failed,
                    if (stats.failed > 0) c.bad else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        if (stats.tokenInvalid) {
            // token 失效是「必须人工处理才能继续」的状态，单独用错误色块提示，别混在灰色说明里
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "⚠ Token 已失效：在微信里选「文件传输助手」发送 → 点开链接 → 右上角「…」复制链接 → 返回本页自动填入",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        } else {
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
        HorizontalDivider()
        CurrentQueryRow(stats, running)
    }
}

/** 带卡片外框的版本：在线查询页直接放在页面上用这个 */
@Composable
fun QueryProgressCard(
    stats: QueryStats,
    running: Boolean,
    hint: String,
    modifier: Modifier = Modifier
) {
    Card(modifier.fillMaxWidth()) {
        QueryProgressContent(stats, running, hint, Modifier.padding(12.dp))
    }
}

/** 预计剩余时间：`剩余时间：0小时0分7秒`；还没算出速度、或这批已被手动停止时用 `--` 占位 */
private fun etaText(s: QueryStats): String {
    if (s.phase == "已停止" || s.tokenInvalid) return "剩余时间：--"
    val eta = s.etaSeconds
    if (eta < 0L) return "剩余时间：--"
    return "剩余时间：${eta / 3600}小时${(eta % 3600) / 60}分${eta % 60}秒"
}

/**
 * 「正在查询：某小区#某楼-某单元-某室」。
 *
 * 只显示门牌、不带结果：88 路并发时结果每秒变几十次，跟着结果改字改色会让这一行
 * 不停地重排，实测整页会明显卡顿，所以这里刻意保持静止的单一文本。
 * 某户超过 8 秒还没返回时补一句「已等待 x 秒」，用来区分「在等服务端」和「程序卡死」。
 * 这一行自己每秒刷新计时，不影响卡片其他部分。
 */
@Composable
private fun CurrentQueryRow(s: QueryStats, running: Boolean) {
    var nowMs by remember(running) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(running) {
        while (running) {
            nowMs = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    val waited = if (running && s.currentPlace.isNotEmpty() && s.currentSinceMs > 0L)
        ((nowMs - s.currentSinceMs) / 1000L).coerceAtLeast(0L) else -1L

    Text(
        text = when {
            s.currentPlace.isEmpty() -> "正在查询：--"
            waited >= 8L -> "正在查询：${s.currentPlace}（已等待 $waited 秒）"
            else -> "正在查询：${s.currentPlace}"
        },
        style = MaterialTheme.typography.bodySmall,
        maxLines = elderMaxLines(1, 3),
        overflow = elderOverflow(),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun StatCell(label: String, value: Int, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.titleSmall, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
    }
}
