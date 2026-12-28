package com.example.a666.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.example.a666.ui.ha.DropdownMenuItem
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/** 窄框内的中间省略：保留头尾，以便仍能认出是哪个小区 */
private fun ellipsizeMiddle(s: String, head: Int = 5, tail: Int = 3): String =
    if (s.length <= head + tail + 1) s else s.take(head) + "…" + s.takeLast(tail)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DropdownSelector(
    label: String,
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    includeAll: Boolean = false,
    /** 只影响框内显示文本，点开后的候选项仍显示全名（未给 [optionLabel] 时生效） */
    displayName: (String) -> String = { it },
    /** 点开后候选项也用它显示（例如数据库列表要显示别称而不是文件名） */
    optionLabel: (String) -> String = { it }
) {
    var expanded by remember { mutableStateOf(false) }
    val elder = isElderLayout()
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = selected?.let {
                // 老花眼档框内字号更大，保留更多头尾字符，避免只剩前两三个字
                if (elder) ellipsizeMiddle(displayName(it), head = 8, tail = 5) else ellipsizeMiddle(displayName(it))
            } ?: "",
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            enabled = enabled,
            label = { Text(label) },
            textStyle = TextStyle(fontSize = if (elder) 14.sp else 12.sp),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded && overlayAllowed(), onDismissRequest = { expanded = false }) {
            if (includeAll) {
                DropdownMenuItem(
                    text = { Text("全部") },
                    onClick = { onSelect(""); expanded = false }
                )
            }
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(optionLabel(opt)) },
                    onClick = { onSelect(opt); expanded = false }
                )
            }
        }
    }
}
