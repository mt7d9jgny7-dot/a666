package com.example.a666.ui.components.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.example.a666.PrefsManager
import com.example.a666.ui.AppIcons
import com.example.a666.logic.Fmt
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.components.elderMaxLines
import com.example.a666.ui.components.elderOverflow
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 配置存档下拉框（含自绘弹出菜单）与小部件。
 * 视觉约束：菜单与框严格同宽、同圆角、同描边，看起来是同一个控件。
 */

/** 存档下拉框：选中项为 null 时显示内置「默认」 */
@Composable
internal fun ProfileDropdownField(
    profiles: List<PrefsManager.DisplayProfile>,
    selected: PrefsManager.DisplayProfile?,
    full: Boolean,
    modifier: Modifier = Modifier,
    onSelect: (Long) -> Unit,
    onCreate: () -> Unit,
    onSave: (Long) -> Unit,
    onRename: (Long) -> Unit,
    onDelete: (Long) -> Unit
) {
    val isDefault = selected == null
    var expanded by remember { mutableStateOf(false) }
    val elder = isElderLayout()
    // 记录下拉框宽度，让弹出菜单与框严格同宽
    val density = LocalDensity.current
    var anchorWidthPx by remember { mutableStateOf(0) }
    var anchorHeightPx by remember { mutableStateOf(0) }

    Box(modifier.onSizeChanged { anchorWidthPx = it.width; anchorHeightPx = it.height }) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp)
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                    RoundedCornerShape(6.dp)
                )
                .clickable { expanded = true }
                .padding(start = if (isDefault) 12.dp else 3.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 「默认」是内置项，不带任何操作图标
            if (!isDefault) {
                BoxIconAction(AppIcons.Save, "保存") { onSave(selected!!.id) }
                BoxIconAction(Icons.Default.Edit, "重命名") { onRename(selected!!.id) }
                BoxIconAction(Icons.Default.Delete, "删除", danger = true) { onDelete(selected!!.id) }
                Spacer(Modifier.width(4.dp))
            }
            Text(
                if (isDefault) "默认" else selected!!.name, fontSize = 14.sp,
                modifier = Modifier.weight(1f),
                maxLines = elderMaxLines(1, 2), overflow = elderOverflow()
            )
            Icon(
                Icons.Default.ArrowDropDown, "",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded && overlayAllowed()) {
            Popup(
                alignment = Alignment.TopStart,
                offset = IntOffset(0, anchorHeightPx + with(density) { 3.dp.roundToPx() }),
                onDismissRequest = { expanded = false },
                properties = PopupProperties(focusable = true)
            ) {
                Surface(
                    modifier = Modifier
                        .width(if (anchorWidthPx > 0) with(density) { anchorWidthPx.toDp() } else 240.dp)
                        .heightIn(max = if (elder) 560.dp else 340.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                    ),
                    shadowElevation = 3.dp
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp)
                    ) {
                        ProfileMenuRow(
                            title = "默认",
                            subtitle = "内置六状态配色 · 字号 11",
                            checked = isDefault
                        ) { onSelect(0L); expanded = false }

                        if (profiles.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 3.dp))

                        profiles.forEach { p ->
                            ProfileMenuRow(
                                title = p.name,
                                subtitle = timeText(p.savedAt),
                                checked = p.id == selected?.id
                            ) { onSelect(p.id); expanded = false }
                        }

                        HorizontalDivider(Modifier.padding(vertical = 3.dp))
                        ProfileMenuRow(
                            title = if (full) "已达 ${PrefsManager.MAX_PROFILES} 份上限" else "新建存档…",
                            subtitle = if (full) null else "把当前配置存成新的一份",
                            checked = false,
                            enabled = !full,
                            titleColor = if (full) MaterialTheme.colorScheme.outline
                            else MaterialTheme.colorScheme.primary,
                            trailingIcon = Icons.Default.Add
                        ) { onCreate(); expanded = false }
                    }
                }
            }
        }
    }
}

/** 下拉框内左侧的小图标按钮（保存 / 重命名 / 删除） */
@Composable
private fun BoxIconAction(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        Modifier.size(if (isElderLayout()) 40.dp else 28.dp).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon, contentDescription = label,
            modifier = Modifier.size(if (isElderLayout()) 22.dp else 17.dp),
            tint = if (danger) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun timeText(ts: Long): String {
    if (ts <= 0L) return ""
    return Fmt.shortTime(ts)
}

/** 弹出菜单里的一行：标题 + 可选副标题，右侧可选「已选中」勾或图标 */
@Composable
private fun ProfileMenuRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean = true,
    titleColor: Color = Color.Unspecified,
    trailingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 14.sp,
                color = if (titleColor == Color.Unspecified) MaterialTheme.colorScheme.onSurface else titleColor,
                maxLines = elderMaxLines(1, 2), overflow = elderOverflow()
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = elderFont(10f, 12f), color = MaterialTheme.colorScheme.outline)
            }
        }
        when {
            checked -> Icon(
                Icons.Default.Check, "",
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)
            )
            trailingIcon != null -> Icon(
                trailingIcon, "",
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)
            )
        }
    }
}