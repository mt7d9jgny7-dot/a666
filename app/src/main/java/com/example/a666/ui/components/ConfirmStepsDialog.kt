package com.example.a666.ui.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.example.a666.ui.lock.overlayAllowed

@Composable
fun ConfirmStepsDialog(
    step: Int,
    totalSteps: Int,
    title: String,
    messages: List<String>,
    confirmLabel: String = "我确认，继续",
    finalConfirmLabel: String = "确认执行",
    onDismiss: () -> Unit,
    onAdvance: () -> Unit,
    onFinalConfirm: () -> Unit
) {
    if (step <= 0 || step > totalSteps) return
    if (!overlayAllowed()) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Text(
                "第 $step/$totalSteps 次确认：\n\n${messages.getOrElse(step - 1) { "" }}",
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            TextButton(onClick = { if (step < totalSteps) onAdvance() else onFinalConfirm() }) {
                Text(
                    if (step < totalSteps) confirmLabel else finalConfirmLabel,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}