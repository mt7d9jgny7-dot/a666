package com.example.a666.ui.components.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.PrefsManager
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.isElderLayout

/**
 * 设置页 - 用暖率统计分组。
 * 「不参与排名的楼栋户数」：总户数不超过该值的楼栋不进名次，单列在排行末尾；
 * 0 表示全部参与排名，范围 0–50，改动立刻写进 SharedPreferences，返回排行页即生效。
 */
@Composable
fun WarmRankSettingsSection(prefs: PrefsManager) {
    val value = prefs.rankMinTotal
    val elder = isElderLayout()

    Text("用暖率统计", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

    Card(Modifier.fillMaxWidth()) {
        if (elder) {
            // 老花眼档：说明占整行，步进器另起一行靠右，避免文字与按钮相互挤压
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text("不参与排名的楼栋户数", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "总户数不超过该值的楼栋不计入排行，单独列在榜单下方",
                    fontSize = elderFont(11f, 12f), color = MaterialTheme.colorScheme.outline, lineHeight = 18.sp
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Stepper(
                        value = value,
                        canDec = value > 0,
                        canInc = value < 50,
                        onDec = { prefs.updateRankMinTotal(value - 1) },
                        onInc = { prefs.updateRankMinTotal(value + 1) }
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("不参与排名的楼栋户数", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "总户数不超过该值的楼栋不计入排行，单独列在榜单下方",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, lineHeight = 15.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Stepper(
                    value = value,
                    canDec = value > 0,
                    canInc = value < 50,
                    onDec = { prefs.updateRankMinTotal(value - 1) },
                    onInc = { prefs.updateRankMinTotal(value + 1) }
                )
            }
        }
    }
}

@Composable
private fun Stepper(
    value: Int,
    canDec: Boolean,
    canInc: Boolean,
    onDec: () -> Unit,
    onInc: () -> Unit
) {
    val elder = isElderLayout()
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepButton("−", canDec, onDec)
        Column(
            Modifier.width(if (elder) 64.dp else 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("$value", fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("户", fontSize = elderFont(9f, 11f), color = MaterialTheme.colorScheme.outline)
        }
        StepButton("＋", canInc, onInc)
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(if (isElderLayout()) 48.dp else 32.dp)
            .clip(CircleShape)
            .background(if (enabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = 17.sp, fontWeight = FontWeight.Medium,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    }
}
