package com.example.a666.ui.components.matrix

import androidx.compose.foundation.layout.*
import com.example.a666.ui.ha.Button
import androidx.compose.material3.MaterialTheme
import com.example.a666.ui.ha.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.logic.WarmRankLoader
import com.example.a666.ui.components.DropdownSelector
import com.example.a666.ui.isElderLayout

@Composable
fun MatrixControlBar(
    communities: List<String>, buildings: List<String>,
    community: String?, building: String?,
    onCommunitySelect: (String) -> Unit, onBuildingSelect: (String) -> Unit,
    isInspecting: Boolean, inspectionCount: Int, onInspectClick: () -> Unit,
    onWarmRateClick: () -> Unit
) {
    val elder = isElderLayout()
    if (elder) {
        // 老花眼档：小区 / 大楼下拉框各占一整行
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            DropdownSelector(
                label = "小区", options = communities, selected = community,
                onSelect = onCommunitySelect, modifier = Modifier.fillMaxWidth(), enabled = !isInspecting
            )
            DropdownSelector(
                label = "大楼", options = buildings, selected = building,
                onSelect = onBuildingSelect, modifier = Modifier.fillMaxWidth(), enabled = !isInspecting,
                includeAll = true,
                displayName = { WarmRankLoader.buildingLabel(community.orEmpty(), it) }
            )
        }
    } else {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DropdownSelector(
                label = "小区", options = communities, selected = community,
                onSelect = onCommunitySelect, modifier = Modifier.weight(1.25f), enabled = !isInspecting
            )
            DropdownSelector(
                label = "大楼", options = buildings, selected = building,
                onSelect = onBuildingSelect, modifier = Modifier.weight(1f), enabled = !isInspecting,
                // 选「全部」就回到只选小区的状态（这时候右上角「更新」= 更新整个小区）
                includeAll = true,
                // 楼名往往带小区前缀，框内只显示楼号本身
                displayName = { WarmRankLoader.buildingLabel(community.orEmpty(), it) }
            )
        }
    }

    // 系统字体放大后，右侧那句「该大楼已核查次数」会把两个按钮挤到几乎没有宽度，
    // 固定 32dp 高的按钮还会把字裁掉半截：状态改到按钮下面单独一行，按钮高度改成「至少 32dp」。
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onInspectClick,
                enabled = community != null && building != null,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 32.dp)
            ) {
                Text(if (isInspecting) "标记已查" else "开始查暖", fontSize = 12.sp)
            }
            // 用暖率弹窗：选了大楼才给按钮；只选小区时改成下方直接铺排行区
            if (community != null && building != null) {
                OutlinedButton(
                    onClick = onWarmRateClick,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 32.dp)
                ) {
                    Text("查看用暖率", fontSize = 12.sp)
                }
            }
        }
        Text(
            if (community != null && building == null) "已选小区，未选大楼 · 下方显示用暖率排行"
            else "该大楼已核查次数：$inspectionCount",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
