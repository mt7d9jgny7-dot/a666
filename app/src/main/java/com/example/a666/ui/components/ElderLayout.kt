package com.example.a666.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 老花眼适配（1.9.48）的公共小件。
 * 判定口径统一在 ui/FontAdapt.kt：isLargeFont() 大字号档、isElderLayout() 老花眼极限档。
 */

/**
 * 普通档：横排等分；老花眼档：纵向铺满（每项全宽一行）。
 * item 拿到的是该项应该用的 Modifier（Row 里带 weight(1f)，Column 里带 fillMaxWidth()）。
 */
@Composable
fun AdaptiveColumns(
    count: Int,
    elder: Boolean = isElderLayout(),
    spacing: Dp = 10.dp,
    item: @Composable (index: Int, modifier: Modifier) -> Unit
) {
    if (elder) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            repeat(count) { i -> item(i, Modifier.fillMaxWidth()) }
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            repeat(count) { i -> item(i, Modifier.weight(1f)) }
        }
    }
}

/** 行数上限：老花眼档放开到 [elder] 行，其余档保持 [normal] 行 */
@Composable
@ReadOnlyComposable
fun elderMaxLines(normal: Int = 1, elder: Int = 3): Int =
    if (isElderLayout()) elder else normal

/** 溢出策略：老花眼档不省略（配合换行完整显示），其余档保持省略号 */
@Composable
@ReadOnlyComposable
fun elderOverflow(): TextOverflow =
    if (isElderLayout()) TextOverflow.Visible else TextOverflow.Ellipsis

/**
 * 小标注字号：普通档用原值；老花眼档抬到不低于 [elderMin]（默认 11sp）。
 * 用于 8~10sp 的辅助标注——2 倍非线性放大下它们会翻倍，但普通档外观要求零变化，所以只在极限档抬。
 */
@Composable
@ReadOnlyComposable
fun elderFont(base: Float, elderMin: Float = 11f): TextUnit =
    (if (isElderLayout()) maxOf(base, elderMin) else base).sp

/** 对话框最大高度：老花眼档最多占屏高 86%，普通档沿用原上限 */
@Composable
@ReadOnlyComposable
fun dialogMaxHeight(normal: Dp = 640.dp, elderFraction: Float = 0.86f): Dp =
    if (isElderLayout()) (LocalConfiguration.current.screenHeightDp * elderFraction).dp else normal

/**
 * 统一对话框外壳：宽度上限 480dp/94%、内容区可滚（极限档最多 86% 屏高）、标题 + 可选副标题 + 右上角关闭。
 * 底部按钮由调用方放在 [content] 末尾，建议用 `if (isElderLayout()) Column(...) else Row(...)` 竖排。
 */
@Composable
fun ElderDialogFrame(
    onDismiss: () -> Unit,
    title: String,
    subtitle: String? = null,
    maxHeightNormal: Dp = 640.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!overlayAllowed()) return
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 480.dp)
                .heightIn(max = dialogMaxHeight(maxHeightNormal)),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 12.dp
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        title,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(8.dp)) {
                        Text("✕", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                Spacer(Modifier.heightIn(min = 2.dp))
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    content = content
                )
            }
        }
    }
}
