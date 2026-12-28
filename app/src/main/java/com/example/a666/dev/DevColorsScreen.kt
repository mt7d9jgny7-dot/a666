package com.example.a666.dev

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.PrefsManager
import com.example.a666.PrefsManager.StateColorKey
import com.example.a666.PrefsManager.StateColorSpec
import com.example.a666.ui.components.settings.ColorPickerDialog
import com.example.a666.ui.ha.hapticPress
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.Switch
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.isElderLayout

/**
 * 状态配色页：六组 × 16 项。
 *
 * 和显示设置里的配色分区同源（读写 [PrefsManager.StateColorSpec]），
 * 所以这里改完，矩阵 / 卡片立刻按新颜色画，不需要重启。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevColorsScreen(nav: NavHostController, prefs: PrefsManager) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(setOf(StateColorKey.PAID)) }
    var picking by remember { mutableStateOf<Pair<StateColorKey, String>?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("状态配色", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { StateColorKey.values().forEach { prefs.resetSpec(it) } }) {
                        Text("全部重置", fontSize = 12.5.sp)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent,
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("96 项 · 保存后重启生效", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { restartApp(ctx) }, shape = RoundedCornerShape(20.dp)) {
                        Text("保存并重启", fontSize = 13.sp)
                    }
                }
            }
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Text(
                    "改动实时预览；「显示设置总开关」打开时配色才生效，保存并重启后全页面统一按新配色重绘。",
                    fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            StateColorKey.values().forEach { k ->
                val spec = prefs.specOf(k)
                val isOpen = k in open
                item {
                    Card(shape = RoundedCornerShape(14.dp)) {
                        Column {
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    open = if (isOpen) open - k else open + k
                                }.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier.size(9.dp).clip(RoundedCornerShape(5.dp))
                                        .background(Color(spec.tag))
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(spec.title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                Text("16 项", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                                Spacer(Modifier.width(6.dp))
                                Text(if (isOpen) "▴" else "▾", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                            }
                            if (isOpen) {
                                Column(Modifier.padding(horizontal = 14.dp)) {
                                    ColorRow("底色", spec.cellBg) { picking = k to "cellBg" }
                                    ColorRow("房号字色", spec.roomFont) { picking = k to "roomFont" }
                                    ColorRow("角标底色", spec.tag) { picking = k to "tag" }
                                    ColorRow("卡片底色", spec.cardBg) { picking = k to "cardBg" }
                                    ColorRow("卡片字色", spec.cardFont) { picking = k to "cardFont" }
                                    SwitchRow("启用本组", spec.enabled) { v -> prefs.updateSpec(k) { it.copy(enabled = v) } }
                                    SwitchRow("矩阵底色生效", spec.cellBgOn) { v -> prefs.updateSpec(k) { it.copy(cellBgOn = v) } }
                                    SwitchRow("矩阵字色生效", spec.roomFontOn) { v -> prefs.updateSpec(k) { it.copy(roomFontOn = v) } }
                                    SwitchRow("角标生效", spec.tagOn) { v -> prefs.updateSpec(k) { it.copy(tagOn = v) } }
                                    SwitchRow("卡片底色生效", spec.cardBgOn) { v -> prefs.updateSpec(k) { it.copy(cardBgOn = v) } }
                                    SwitchRow("卡片字色生效", spec.cardFontOn) { v -> prefs.updateSpec(k) { it.copy(cardFontOn = v) } }
                                    SwitchRow("用于用户卡片", spec.inCard) { v -> prefs.updateSpec(k) { it.copy(inCard = v) } }
                                    SwitchRow("用于大楼矩阵", spec.inMatrix) { v -> prefs.updateSpec(k) { it.copy(inMatrix = v) } }
                                    SwitchRow("矩阵显示角标", spec.tagInMatrix) { v -> prefs.updateSpec(k) { it.copy(tagInMatrix = v) } }
                                    SwitchRow("卡片显示角标", spec.tagInCard) { v -> prefs.updateSpec(k) { it.copy(tagInCard = v) } }
                                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(onClick = { prefs.resetSpec(k) }) {
                                            Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("恢复本组默认", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    picking?.let { (k, field) ->
        val spec = prefs.specOf(k)
        val current = when (field) {
            "cellBg" -> spec.cellBg
            "roomFont" -> spec.roomFont
            "tag" -> spec.tag
            "cardBg" -> spec.cardBg
            else -> spec.cardFont
        }
        ColorPickerDialog(
            initialColor = current,
            onDismiss = { picking = null },
            onConfirm = { c ->
                prefs.updateSpec(k) { s: StateColorSpec ->
                    when (field) {
                        "cellBg" -> s.copy(cellBg = c)
                        "roomFont" -> s.copy(roomFont = c)
                        "tag" -> s.copy(tag = c)
                        "cardBg" -> s.copy(cardBg = c)
                        else -> s.copy(cardFont = c)
                    }
                }
                picking = null
            }
        )
    }
}

@Composable
private fun ColorRow(label: String, color: Int, onClick: () -> Unit) {
    if (isElderLayout()) {
        // 老花眼档：84dp 定宽标签会折行，标签放第一行、色块与色值放第二行
        Column(
            Modifier.fillMaxWidth().hapticPress().clickable(onClick = onClick).padding(vertical = 7.dp)
        ) {
            Text(label, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp, 22.dp).clip(RoundedCornerShape(5.dp))
                        .background(Color(color))
                )
                Spacer(Modifier.width(10.dp))
                Text(hex(color), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.weight(1f))
                Text("›", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
            }
        }
        return
    }
    Row(
        Modifier.fillMaxWidth().hapticPress().clickable(onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.width(84.dp))
        Box(
            Modifier.size(34.dp, 22.dp).clip(RoundedCornerShape(5.dp))
                .background(Color(color))
        )
        Spacer(Modifier.width(10.dp))
        Text(hex(color), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.weight(1f))
        Text("›", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun hex(c: Int): String = String.format("#%06X", 0xFFFFFF and c)
