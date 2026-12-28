package com.example.a666.ui.components.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.a666.PrefsManager
import kotlin.math.roundToInt
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.isElderLayout

@Composable
fun BackgroundSettingsSection(prefs: PrefsManager) {
    val ctx = LocalContext.current
    val availableBgImages = remember { listOf("bg_main") }
    var tempBgImage by remember { mutableStateOf(prefs.bgImageName) }
    var tempBgAlpha by remember { mutableFloatStateOf(prefs.bgAlpha) }

    val bgImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
        tempBgImage = uri.toString()
    }

    Text("背景设置", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Column(Modifier.fillMaxWidth()) {
        if (availableBgImages.isEmpty()) {
            Text("未配置内置背景图", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BgImageDropdownSelector(options = availableBgImages, selected = tempBgImage, onSelect = { tempBgImage = it }, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    prefs.updateString("bg_image_name", tempBgImage); prefs.bgImageName = tempBgImage
                    prefs.updateFloat("bg_alpha", tempBgAlpha); prefs.bgAlpha = tempBgAlpha
                }) { Text("应用") }
            }
            Spacer(Modifier.height(8.dp))
        }
        OutlinedButton(onClick = { bgImagePicker.launch(arrayOf("image/*")) }, modifier = Modifier.fillMaxWidth()) { Text("选择本地自定义图片") }
        Spacer(Modifier.height(8.dp))
        if (isElderLayout()) {
            // 老花眼档：「背景透明度」五个字在 100dp 定宽里会折行/截断，改成标签一行、滑杆一行
            Column(Modifier.fillMaxWidth()) {
                Text("背景透明度", style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(value = tempBgAlpha, onValueChange = { tempBgAlpha = it }, valueRange = 0.2f..1f, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text("${(tempBgAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("背景透明度", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(100.dp))
                Slider(value = tempBgAlpha, onValueChange = { tempBgAlpha = it }, valueRange = 0.2f..1f, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(16.dp))
                Text("${(tempBgAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}