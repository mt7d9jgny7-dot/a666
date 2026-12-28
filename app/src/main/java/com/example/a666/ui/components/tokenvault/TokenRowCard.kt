package com.example.a666.ui.components.tokenvault

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.data.entity.TokenEntity
import com.example.a666.logic.TokenText
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.isElderLayout

/**
 * Token 库列表里的一行：备注名 + 存活时长 + 存活徽标 + 打码 Token + 添加时间 + 使用次数 + 检测/复制/删除。
 *
 * 存活时长口径：从入库（= 签发 / 添加）时间算到「现在」；已判定失效的算到最近一次检测时间为止，
 * 也就是这条票实际活到的那一天。签发时间缺失（老的抓包导入数据）时不显示。
 */
@Composable
internal fun TokenRow(
    row: TokenEntity,
    busy: Boolean,
    onCheck: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val aliveFor = aliveDuration(row)
    val elder = isElderLayout()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
            if (elder) {
                // 老花眼档：标题行只放标题 + 徽标，存活时长另起一行；标题允许换行不省略
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            row.note.ifBlank { row.mask },
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        AliveBadge(row.aliveStatus)
                    }
                    if (aliveFor.isNotEmpty()) {
                        Text(
                            "存活 $aliveFor",
                            fontSize = elderFont(9.5f, 12f),
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        // 标题：有备注就显示备注，没备注直接显示掩码（不再写「未命名」）
                        row.note.ifBlank { row.mask },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (aliveFor.isNotEmpty()) {
                        Text(
                            "存活 $aliveFor",
                            fontSize = 9.5.sp,
                            color = MaterialTheme.colorScheme.outline,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp, end = 6.dp)
                        )
                    }
                    AliveBadge(row.aliveStatus)
                }
            }

            // 没有备注时标题就是掩码，这行不再重复显示
            if (row.note.isNotBlank()) {
                Text(
                    row.mask,
                    fontFamily = FontFamily.Monospace,
                    fontSize = if (elder) 12.sp else 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (elder) {
                Text(
                    "添加 ${TokenText.time(row.signTime)}",
                    fontSize = elderFont(10f, 12f),
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCheck, enabled = !busy) {
                        Text(if (busy) "检测中" else "检测", fontSize = 12.sp)
                    }
                    TextButton(onClick = onCopy) { Text("复制", fontSize = 12.sp) }
                    TextButton(onClick = onDelete) { Text("删除", fontSize = 12.sp) }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "添加 ${TokenText.time(row.signTime)}",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onCheck, enabled = !busy) {
                            Text(if (busy) "检测中" else "检测", fontSize = 11.5.sp)
                        }
                        TextButton(onClick = onCopy) { Text("复制", fontSize = 11.5.sp) }
                        TextButton(onClick = onDelete) { Text("删除", fontSize = 11.5.sp) }
                    }
                }
            }
        }
    }
}

/** 存活时长：有效 / 未检测 → 算到现在；已失效 → 算到最近一次检测（票实际活到的时间） */
private fun aliveDuration(row: TokenEntity): String {
    if (row.signTime <= 0L) return ""
    val end = if (row.aliveStatus == TokenEntity.ALIVE_DEAD && row.lastCheckAt > row.signTime) {
        row.lastCheckAt
    } else {
        System.currentTimeMillis()
    }
    val span = end - row.signTime
    if (span < 0L) return ""
    return TokenText.duration(span)
}

/** 存活状态徽标：有效 / 已失效 / 未检测 */
@Composable
private fun AliveBadge(status: Int) {
    val (text, color) = when (status) {
        TokenEntity.ALIVE_OK -> "有效" to MaterialTheme.colorScheme.primary
        TokenEntity.ALIVE_DEAD -> "已失效" to MaterialTheme.colorScheme.error
        else -> "未检测" to MaterialTheme.colorScheme.outline
    }
    Text(
        text,
        fontSize = elderFont(9.5f, 11f),
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    )
}
