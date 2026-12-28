package com.example.a666.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.PrefsManager
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.components.elderMaxLines
import com.example.a666.ui.components.elderOverflow
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.Switch
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 显示设置 - 状态配色。
 *
 * 六个状态（交 / 新 / 未 / 欠 / 违 / 禁）各占一块卡片，每块内部：
 *
 *   [标题]                                       开 [开关]
 *   ┌──────────────┐ ┌──────┐ ┌──────────────┐
 *   │ 单元格背景    │ │      │ │ 卡片背景      │
 *   │  色块 / 开关  │ │ 标识 │ │  色块 / 开关  │
 *   │ 房间号颜色    │ │色块  │ │ 卡片字体      │
 *   │  色块 / 开关  │ │开关  │ │  色块 / 开关  │
 *   └──────────────┘ └──────┘ └──────────────┘
 *   ──────────────────────────────────────────
 *   用户卡片  大楼矩阵  用户卡片标识  大楼矩阵标识
 *                                         恢复默认
 *
 * 五个颜色各自独立保存、各带分项开关；项目总开关关闭 = 该状态回到内置默认配色。
 */
@Composable
fun StateColorSection(prefs: PrefsManager) {
    Text("状态配色", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(
        "交 / 新 / 未 / 欠 / 违 / 禁 每个状态一套：单元格背景与房间号颜色管大楼矩阵，卡片背景与卡片字体管用户卡片，标识管两边角标。",
        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, lineHeight = 15.sp
    )
    if (!prefs.displayMasterEnabled) {
        Text("显示设置总开关已关闭，以下配置暂不生效", fontSize = 11.sp, color = Color(0xFFC0504D))
    }

    PrefsManager.StateColorKey.values().forEach { key ->
        Spacer(Modifier.height(8.dp))
        StateColorCard(prefs, key)
    }
}

@Composable
private fun StateColorCard(prefs: PrefsManager, key: PrefsManager.StateColorKey) {
    val spec = prefs.specOf(key)
    var showTitle by remember { mutableStateOf(false) }
    // 0 无 / 1 单元格背景 / 2 房间号颜色 / 3 标识 / 4 卡片背景 / 5 卡片字体
    var pick by remember { mutableStateOf(0) }
    val dim = if (spec.enabled) 1f else 0.45f
    val elder = isElderLayout()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {

            // ── 标题行：标题（点击改）+ 项目总开关 ──
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    spec.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = elderMaxLines(1, 2),
                    overflow = elderOverflow(),
                    modifier = Modifier.weight(1f).clickable { showTitle = true }
                )
                Text(if (spec.enabled) "开" else "关", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.width(4.dp))
                Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
                    Switch(
                        checked = spec.enabled,
                        onCheckedChange = { prefs.updateSpec(key) { s -> s.copy(enabled = it) } },
                        modifier = Modifier.scale(0.72f)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            // ── 三框横排、五色并排：左框（单元格背景 + 房间号颜色）／中框（标识）／右框（卡片背景 + 卡片字体）──
            // 老花眼档：五色并排放不下（标题与十六进制值都会截断），改为两列网格。
            if (elder) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ColorGroup(Modifier.weight(1f)) {
                            ColorItem("单元格背景", spec.cellBg, spec.cellBgOn, spec.enabled, dim, Modifier.weight(1f), onPick = { pick = 1 }, onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cellBgOn = on) } })
                        }
                        ColorGroup(Modifier.weight(1f)) {
                            ColorItem("房间号颜色", spec.roomFont, spec.roomFontOn, spec.enabled, dim, Modifier.weight(1f), onPick = { pick = 2 }, onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(roomFontOn = on) } })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ColorGroup(Modifier.weight(1f)) {
                            ColorItem("标识", spec.tag, spec.tagOn, spec.enabled, dim, Modifier.weight(1f), onPick = { pick = 3 }, onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(tagOn = on) } })
                        }
                        ColorGroup(Modifier.weight(1f)) {
                            ColorItem("卡片背景", spec.cardBg, spec.cardBgOn, spec.enabled, dim, Modifier.weight(1f), onPick = { pick = 4 }, onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cardBgOn = on) } })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ColorGroup(Modifier.weight(1f)) {
                            ColorItem("卡片字体", spec.cardFont, spec.cardFontOn, spec.enabled, dim, Modifier.weight(1f), onPick = { pick = 5 }, onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cardFontOn = on) } })
                        }
                        Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ColorGroup(Modifier.weight(2f)) {
                        ColorItem(
                            "单元格背景", spec.cellBg, spec.cellBgOn, spec.enabled, dim,
                            Modifier.weight(1f),
                            onPick = { pick = 1 },
                            onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cellBgOn = on) } }
                        )
                        ColorItem(
                            "房间号颜色", spec.roomFont, spec.roomFontOn, spec.enabled, dim,
                            Modifier.weight(1f),
                            onPick = { pick = 2 },
                            onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(roomFontOn = on) } }
                        )
                    }
                    ColorGroup(Modifier.weight(1f)) {
                        ColorItem(
                            "标识", spec.tag, spec.tagOn, spec.enabled, dim,
                            Modifier.weight(1f),
                            onPick = { pick = 3 },
                            onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(tagOn = on) } }
                        )
                    }
                    ColorGroup(Modifier.weight(2f)) {
                        ColorItem(
                            "卡片背景", spec.cardBg, spec.cardBgOn, spec.enabled, dim,
                            Modifier.weight(1f),
                            onPick = { pick = 4 },
                            onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cardBgOn = on) } }
                        )
                        ColorItem(
                            "卡片字体", spec.cardFont, spec.cardFontOn, spec.enabled, dim,
                            Modifier.weight(1f),
                            onPick = { pick = 5 },
                            onToggle = { on -> prefs.updateSpec(key) { s -> s.copy(cardFontOn = on) } }
                        )
                    }
                }
            }

            HorizontalDivider(Modifier.padding(top = 10.dp, bottom = 4.dp))

            // ── 四列一行：标签在上、开关在下（老花眼档改两列两行）──
            if (elder) {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth()) {
                        ScopeCell("用户卡片", spec.inCard, spec.enabled, Modifier.weight(1f)) {
                            prefs.updateSpec(key) { s -> s.copy(inCard = it) }
                        }
                        ScopeCell("大楼矩阵", spec.inMatrix, spec.enabled, Modifier.weight(1f)) {
                            prefs.updateSpec(key) { s -> s.copy(inMatrix = it) }
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        ScopeCell("用户卡片标识", spec.tagInCard, spec.enabled, Modifier.weight(1f)) {
                            prefs.updateSpec(key) { s -> s.copy(tagInCard = it) }
                        }
                        ScopeCell("大楼矩阵标识", spec.tagInMatrix, spec.enabled, Modifier.weight(1f)) {
                            prefs.updateSpec(key) { s -> s.copy(tagInMatrix = it) }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth()) {
                    ScopeCell("用户卡片", spec.inCard, spec.enabled, Modifier.weight(1f)) {
                        prefs.updateSpec(key) { s -> s.copy(inCard = it) }
                    }
                    ScopeCell("大楼矩阵", spec.inMatrix, spec.enabled, Modifier.weight(1f)) {
                        prefs.updateSpec(key) { s -> s.copy(inMatrix = it) }
                    }
                    ScopeCell("用户卡片标识", spec.tagInCard, spec.enabled, Modifier.weight(1f)) {
                        prefs.updateSpec(key) { s -> s.copy(tagInCard = it) }
                    }
                    ScopeCell("大楼矩阵标识", spec.tagInMatrix, spec.enabled, Modifier.weight(1f)) {
                        prefs.updateSpec(key) { s -> s.copy(tagInMatrix = it) }
                    }
                }
            }

            // ── 底部：恢复默认右对齐 ──
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = { prefs.resetSpec(key) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("恢复默认", fontSize = 11.sp) }
            }
        }
    }

    if (showTitle && overlayAllowed()) {
        var text by remember { mutableStateOf(spec.title) }
        AlertDialog(
            onDismissRequest = { showTitle = false },
            title = { Text("自定义颜色项目标题") },
            text = {
                OutlinedTextField(
                    value = text, onValueChange = { if (it.length <= 16) text = it },
                    singleLine = true, label = { Text("标题") },
                    supportingText = { Text("${text.length}/16，留空恢复「${key.defTitle}」", fontSize = 11.sp) }
                )
            },
            confirmButton = {
                TextButton(onClick = { prefs.updateSpecTitle(key, text); showTitle = false }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showTitle = false }) { Text("取消") } }
        )
    }

    if (pick != 0) {
        val init = when (pick) {
            1 -> spec.cellBg
            2 -> spec.roomFont
            3 -> spec.tag
            4 -> spec.cardBg
            else -> spec.cardFont
        }
        ColorPickerDialog(
            initialColor = init,
            onDismiss = { pick = 0 },
            onConfirm = { c ->
                prefs.updateSpec(key) { s ->
                    when (pick) {
                        1 -> s.copy(cellBg = c, cellBgOn = true)
                        2 -> s.copy(roomFont = c, roomFontOn = true)
                        3 -> s.copy(tag = c, tagOn = true)
                        4 -> s.copy(cardBg = c, cardBgOn = true)
                        else -> s.copy(cardFont = c, cardFontOn = true)
                    }
                }
                pick = 0
            }
        )
    }
}

/** 灰色细线分组框：框内横向并排若干颜色项（左框两项、中框一项、右框两项）。 */
@Composable
private fun ColorGroup(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f), RoundedCornerShape(10.dp))
            .padding(horizontal = 3.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        content = content
    )
}

/** 一个颜色项：标题 / 色块 / 十六进制 / 分项开关，纵向居中，五列同高同行。 */
@Composable
private fun ColorItem(
    title: String,
    color: Int,
    on: Boolean,
    projectEnabled: Boolean,
    dim: Float,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
    onToggle: (Boolean) -> Unit
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            title, fontSize = elderFont(10f, 12f), maxLines = elderMaxLines(1, 2),
            softWrap = elderMaxLines(1, 2) > 1,
            overflow = elderOverflow(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.size(30.dp)
                .alpha(dim)
                .background(Color(color), RoundedCornerShape(8.dp))
                .clickable(enabled = projectEnabled, onClick = onPick)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            hexOf(color), fontSize = elderFont(8f, 11f),
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.outline.copy(alpha = dim),
            maxLines = 1
        )
        Box(Modifier.height(22.dp), contentAlignment = Alignment.Center) {
            Switch(
                checked = on,
                onCheckedChange = onToggle,
                enabled = projectEnabled,
                modifier = Modifier.scale(0.55f)
            )
        }
    }
}

/** 四列之一：标签在上、开关在下，列内水平居中。 */
@Composable
private fun ScopeCell(
    name: String,
    on: Boolean,
    projectEnabled: Boolean,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            name, fontSize = elderFont(11f, 12f), maxLines = elderMaxLines(1, 2),
            softWrap = elderMaxLines(1, 2) > 1,
            overflow = elderOverflow()
        )
        Box(Modifier.heightIn(min = 26.dp), contentAlignment = Alignment.Center) {
            Switch(
                checked = on,
                onCheckedChange = onToggle,
                enabled = projectEnabled,
                modifier = Modifier.scale(0.62f)
            )
        }
    }
}

private fun hexOf(argb: Int): String = com.example.a666.logic.Fmt.hex(argb)
