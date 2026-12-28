package com.example.a666.ui.components.matrix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import com.example.a666.ui.ha.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.a666.data.dao.WarmStatRow
import com.example.a666.logic.Fmt
import com.example.a666.ui.appColors
import com.example.a666.ui.components.dialogMaxHeight
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

private val CurColor: Color @Composable @ReadOnlyComposable get() = appColors().rankCurBar
private val CurTrack = Color(0xFFDDEBE2)
private val CurText: Color @Composable @ReadOnlyComposable get() = appColors().rankCurText
private val LastColor: Color @Composable @ReadOnlyComposable get() = appColors().rankLastBar
private val LastTrack = Color(0xFFE3E9F1)
private val LastText: Color @Composable @ReadOnlyComposable get() = appColors().rankLastText

private fun rateOf(warm: Int, total: Int): Double =
    if (total <= 0) 0.0 else (warm * 100.0 / total).coerceIn(0.0, 100.0)

private fun fmtRate(r: Double): String = Fmt.percent(r)

/**
 * 用暖率统计弹窗（A 方案 · 环形图版）
 * 小区整体 / 本楼整体 / 各单元，每个范围一行两个环：今年（绿）、上一年（灰蓝）
 */
@Composable
fun WarmRateDialog(
    community: String,
    building: String,
    communityStat: WarmStatRow?,
    buildingStat: WarmStatRow?,
    unitStats: List<WarmStatRow>,
    loading: Boolean = false,
    onDismiss: () -> Unit
) {
    if (!overlayAllowed()) return
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).heightIn(max = dialogMaxHeight(640.dp)),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 12.dp
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("用暖率统计", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(4.dp)) {
                        Text("✕", fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "$community · $building",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                ) {
                    if (loading) {
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(36.dp),
                                    strokeWidth = 3.dp,
                                    color = CurColor
                                )
                                Spacer(Modifier.height(12.dp))
                                Text("正在统计用暖率…", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        WarmSection(title = "小区整体", tag = community, stat = communityStat)
                        WarmSection(title = "本楼整体", tag = shortBuilding(community, building), stat = buildingStat)
                        if (unitStats.isEmpty()) {
                            WarmSection(title = "单元明细", tag = "无单元数据", stat = null)
                        } else {
                            unitStats.forEach { u ->
                                WarmSection(title = "单元明细", tag = u.unit.ifBlank { "未标注单元" }, stat = u)
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    Button(onClick = onDismiss, modifier = Modifier.heightIn(min = 40.dp)) {
                        Text("关闭", fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

/** 楼号显示：去掉小区名前缀，例如 "国府大院A区19#" -> "19#"，"城堡家园#01" -> "#01" */
private fun shortBuilding(community: String, building: String): String =
    if (building.startsWith(community) && building.length > community.length)
        building.substring(community.length) else building

@Composable
private fun WarmSection(title: String, tag: String, stat: WarmStatRow?) {
    val elder = isElderLayout()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        if (elder) {
            // 老花眼档：标题与小区标签分行，两个圆环（今年 / 上一年）竖排，各占整行宽度
            Column(Modifier.fillMaxWidth()) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(4.dp))
                Surface(color = Color(0xFF4C7FB8), shape = RoundedCornerShape(4.dp)) {
                    Text(
                        tag, fontSize = elderFont(9f, 11f), color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            RingColumn(
                modifier = Modifier.fillMaxWidth(),
                label = "今年",
                rate = rateOf(stat?.warmCur ?: 0, stat?.total ?: 0),
                warm = stat?.warmCur ?: 0,
                total = stat?.total ?: 0,
                isCurrent = true
            )
            Spacer(Modifier.height(10.dp))
            RingColumn(
                modifier = Modifier.fillMaxWidth(),
                label = "上一年",
                rate = rateOf(stat?.warmLast ?: 0, stat?.total ?: 0),
                warm = stat?.warmLast ?: 0,
                total = stat?.total ?: 0,
                isCurrent = false
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(8.dp))
                Surface(color = Color(0xFF4C7FB8), shape = RoundedCornerShape(4.dp)) {
                    Text(
                        tag, fontSize = 9.sp, color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth()) {
                RingColumn(
                    modifier = Modifier.weight(1f),
                    label = "今年",
                    rate = rateOf(stat?.warmCur ?: 0, stat?.total ?: 0),
                    warm = stat?.warmCur ?: 0,
                    total = stat?.total ?: 0,
                    isCurrent = true
                )
                RingColumn(
                    modifier = Modifier.weight(1f),
                    label = "上一年",
                    rate = rateOf(stat?.warmLast ?: 0, stat?.total ?: 0),
                    warm = stat?.warmLast ?: 0,
                    total = stat?.total ?: 0,
                    isCurrent = false
                )
            }
        }
    }
}

@Composable
private fun RingColumn(
    modifier: Modifier = Modifier,
    label: String,
    rate: Double,
    warm: Int,
    total: Int,
    isCurrent: Boolean
) {
    val color = if (isCurrent) CurColor else LastColor
    val dark = isSystemInDarkTheme()
    val track = when {
        dark -> MaterialTheme.colorScheme.surfaceVariant
        isCurrent -> CurTrack
        else -> LastTrack
    }
    // CurText / LastText 已经是语义色（深色模式自动取亮色），不再在这里分岔
    val textColor = if (isCurrent) CurText else LastText
    val unpaid = (total - warm).coerceAtLeast(0)
    val elder = isElderLayout()

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if (elder) 9.dp else 7.dp).background(textColor, CircleShape))
            Spacer(Modifier.width(4.dp))
            Text(label, fontSize = if (elder) 14.sp else 11.sp, fontWeight = FontWeight.Bold, color = textColor)
        }
        Spacer(Modifier.height(4.dp))
        Box(contentAlignment = Alignment.Center) {
            Ring(
                rate = rate,
                color = color,
                track = track,
                modifier = Modifier.size(if (elder) 112.dp else 86.dp)
            )
            Text(fmtRate(rate), fontSize = if (elder) 17.sp else 15.sp, fontWeight = FontWeight.ExtraBold, color = textColor)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "用暖户数：$warm",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium
        )
        Text(
            "未用暖 $unpaid　总户数 $total",
            fontSize = elderFont(10f, 12f), color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun Ring(rate: Double, color: Color, track: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val strokeWidth = 8.dp.toPx()
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = track, startAngle = -90f, sweepAngle = 360f, useCenter = false,
            topLeft = topLeft, size = arcSize,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
        )
        val sweep = (360.0 * rate / 100.0).toFloat()
        if (sweep > 0.6f) {
            drawArc(
                color = color, startAngle = -90f, sweepAngle = sweep, useCenter = false,
                topLeft = topLeft, size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}
