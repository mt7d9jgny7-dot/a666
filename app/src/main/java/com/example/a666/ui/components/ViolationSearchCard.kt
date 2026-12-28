package com.example.a666.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.a666.ui.ha.Button
import com.example.a666.ui.isElderLayout

@Composable
fun ViolationSearchCard(
    queryCardNo: String, onQueryCardNoChange: (String) -> Unit, onSearch: () -> Unit, loading: Boolean,
    communities: List<String>, selectedCommunity: String, onCommunitySelect: (String) -> Unit,
    buildings: List<String>, selectedBuilding: String, onBuildingSelect: (String) -> Unit
) {
    val elder = isElderLayout()
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 老花眼档：输入框与「查询」按钮、小区与大楼下拉都竖排，不再左右抢宽度
            if (elder) {
                OutlinedTextField(value = queryCardNo, onValueChange = onQueryCardNoChange, label = { Text("卡号精确查询") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Button(onClick = onSearch, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text("查询") }
                DropdownSelector(label = "小区", options = communities, selected = selectedCommunity, onSelect = onCommunitySelect, modifier = Modifier.fillMaxWidth(), includeAll = true)
                DropdownSelector(label = "大楼", options = buildings, selected = selectedBuilding, onSelect = onBuildingSelect, modifier = Modifier.fillMaxWidth(), includeAll = true)
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = queryCardNo, onValueChange = onQueryCardNoChange, label = { Text("卡号精确查询") }, modifier = Modifier.weight(1f), singleLine = true)
                    Button(onClick = onSearch, enabled = !loading) { Text("查询") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DropdownSelector(label = "小区", options = communities, selected = selectedCommunity, onSelect = onCommunitySelect, modifier = Modifier.weight(1f), includeAll = true)
                    DropdownSelector(label = "大楼", options = buildings, selected = selectedBuilding, onSelect = onBuildingSelect, modifier = Modifier.weight(1f), includeAll = true)
                }
            }
        }
    }
}