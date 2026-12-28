package com.example.a666.ui.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.hapticPress
import com.example.a666.ui.isElderLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.ui.ha.hapticPress

/**
 * 全应用统一的密码输入件：6 个圆点 + 自绘数字键盘。
 *
 * 解锁页、首次设置、修改密码、关闭密码、绑定生物识别前的确认，
 * 全部复用这里，不再出现系统输入法或明文文本框。
 */

/** 6 个圆点；[error] 为真时用错误色描边，提示本次输入被否定 */
@Composable
fun PinDots(count: Int, enabled: Boolean = true, error: Boolean = false) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(6) { i ->
            val filled = i < count
            Box(
                Modifier
                    .size(if (isElderLayout()) 18.dp else 14.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            filled && error -> MaterialTheme.colorScheme.error
                            filled -> MaterialTheme.colorScheme.primary
                            error -> MaterialTheme.colorScheme.error.copy(alpha = 0.30f)
                            enabled -> MaterialTheme.colorScheme.outlineVariant
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                    )
            )
        }
    }
}

/** 自绘数字键盘：不弹系统输入法，避免联想 / 剪贴板泄露 */
@Composable
fun PinPad(
    enabled: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onBiometric: (() -> Unit)? = null,
    biometricEnabled: Boolean = false
) {
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { key ->
                    PinKey(key, Modifier.weight(1f), enabled) { onDigit(key) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onBiometric != null) {
                PinKey("识别", Modifier.weight(1f), biometricEnabled, fontSize = 15) { onBiometric() }
            } else {
                Spacer(Modifier.weight(1f))
            }
            PinKey("0", Modifier.weight(1f), enabled) { onDigit("0") }
            PinKey("⌫", Modifier.weight(1f), enabled, fontSize = 20) { onBackspace() }
        }
    }
}

@Composable
private fun PinKey(
    label: String,
    modifier: Modifier,
    enabled: Boolean,
    fontSize: Int = 26,
    onClick: () -> Unit
) {
    // 1.4.21：键位触觉交给全站 HapticIndication（按下即震），这里不再重复震一次
    Surface(
        // 老花眼档字号翻倍后固定 62dp 会裁字，改成 heightIn 让键位自己长高
        modifier = modifier.heightIn(min = 62.dp).hapticPress(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        onClick = {
            onClick()
        },
        enabled = enabled
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                label, fontSize = fontSize.sp, fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            )
        }
    }
}

/**
 * 独立的密码流程页：标题 + 说明 + 圆点 + 键盘。
 * 由调用方维护步骤（设置两遍 / 修改三遍 / 关闭一遍），这里只负责一次输入。
 *
 * @param stepKey 步骤变化时用它清空已输入的圆点
 */
@Composable
fun PinFlowPage(
    title: String,
    subtitle: String,
    note: String? = null,
    error: String? = null,
    busy: Boolean = false,
    stepKey: Any? = null,
    onCancel: () -> Unit,
    onSubmit: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    LaunchedEffect(stepKey) { pin = "" }

    val elder = isElderLayout()
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .then(if (elder) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onCancel, enabled = !busy) { Text("取消") }
            }
            Spacer(Modifier.height(if (elder) 14.dp else 30.dp))
            Text(
                title, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            Text(
                subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            if (!note.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    note, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(if (elder) 16.dp else 30.dp))
            PinDots(pin.length, enabled = !busy, error = !error.isNullOrBlank())
            Spacer(Modifier.height(10.dp))
            Text(
                error.orEmpty(), fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center, minLines = 1
            )
            Spacer(Modifier.height(if (elder) 12.dp else 28.dp))
            PinPad(
                enabled = !busy,
                onDigit = {
                    if (pin.length < 6 && !busy) {
                        pin += it
                        if (pin.length == 6) {
                            val v = pin
                            pin = ""
                            onSubmit(v)
                        }
                    }
                },
                onBackspace = { if (!busy) pin = pin.dropLast(1) }
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}
