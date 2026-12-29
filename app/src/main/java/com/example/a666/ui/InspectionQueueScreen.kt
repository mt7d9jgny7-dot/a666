package com.example.a666.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.audit.AuditSubmitter
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.InspectionSubmitEntity
import com.example.a666.data.entity.shortAddressOf
import com.example.a666.ui.ha.IconButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 待上报队列：提交失败的单子在这儿重试，成功的单子在这儿留记录号。
 * 照片已按「不留本地」的策略清掉后，重试会提示重拍（不偷偷拿旧图再传）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectionQueueScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val db = remember { ViolationDatabase.get(ctx) }
    val dao = remember { db.inspectionSubmitDao() }
    val items by dao.observeQueue().collectAsStateWithLifecycle(emptyList())
    val pendingCount by dao.observePendingCount().collectAsStateWithLifecycle(0)
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf<Long?>(null) }
    var step by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (pendingCount > 0) "待上报（$pendingCount）" else "上报记录") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        if (items.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("还没有上报记录", color = MaterialTheme.colorScheme.outline)
            }
            return@Scaffold
        }
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(items, key = { it.id }) { item ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                queueAddressOf(item),
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f)
                            )
                            StateBadge(item.state)
                        }
                        Text(
                            "卡号 ${item.cardNo} · ${heatLabel(item.heatState)} · 阀门${if (item.valveState == 1) "开" else "关"}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "拍摄 ${timeText(item.capturedAt)} · ${item.photoCount} 张" +
                                (item.hwCodes.split(';').firstOrNull { it.isNotBlank() }?.let { " · 码 $it" } ?: ""),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        when {
                            item.state == InspectionSubmitEntity.STATE_SUCCESS && !item.serverId.isNullOrBlank() ->
                                Text("公司记录号 ${item.serverId}", fontSize = 12.sp, color = Color(0xFF2E7D32))
                            item.state == InspectionSubmitEntity.STATE_SUCCESS ->
                                Text("已提交，公司记录号待核对", fontSize = 12.sp, color = Color(0xFFF57F17))
                            !item.lastError.isNullOrBlank() ->
                                Text("失败原因：${item.lastError}", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                        if (item.state == InspectionSubmitEntity.STATE_PENDING || item.state == InspectionSubmitEntity.STATE_FAILED) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        if (item.photos.isBlank()) {
                                            Toast.makeText(ctx, "取证图已清除，请回登记页重拍", Toast.LENGTH_SHORT).show()
                                            return@OutlinedButton
                                        }
                                        scope.launch {
                                            working = item.id
                                            step = "提交中…"
                                            val r = AuditSubmitter.submit(ctx, db, item) { step = it }
                                            working = null
                                            step = ""
                                            Toast.makeText(ctx, r.message, Toast.LENGTH_LONG).show()
                                        }
                                    },
                                    enabled = working == null
                                ) { Text("重试") }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            dao.delete(item.id)
                                            Toast.makeText(ctx, "已从队列移除", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    enabled = working == null
                                ) { Text("移除", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
            if (working != null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp)) }
                item { Text(step, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline) }
            }
        }
    }
}

@Composable
private fun StateBadge(state: Int) {
    val (text, bg) = when (state) {
        InspectionSubmitEntity.STATE_SUCCESS -> "已上报" to Color(0xFF2E7D32)
        InspectionSubmitEntity.STATE_SUBMITTING -> "提交中" to Color(0xFF1565C0)
        InspectionSubmitEntity.STATE_FAILED -> "失败" to Color(0xFFC62828)
        InspectionSubmitEntity.STATE_ABANDONED -> "已放弃" to Color(0xFF757575)
        else -> "待提交" to Color(0xFFEF6C00)
    }
    Box(
        Modifier.clip(RoundedCornerShape(4.dp)).background(bg).padding(horizontal = 6.dp, vertical = 2.dp)
    ) { Text(text, color = Color.White, fontSize = 11.sp) }
}

/**
 * 队列行也用用户卡片那套「详细地址」口径（短横线连接），
 * 小区名只在地址里没带时补前缀，避免「领将帅府 领将帅府8## 1 2」这种重复拼接。
 */
private fun queueAddressOf(item: InspectionSubmitEntity): String {
    val addr = shortAddressOf(item.building, item.unit, null, item.roomNo)
    val body = addr.ifBlank { item.community }
    return if (item.community.isBlank() || body.contains(item.community)) body else "${item.community} $body"
}

private fun heatLabel(heat: String): String = when (heat) {
    "1" -> "违规用热"
    "2" -> "正常供热"
    "3" -> "正常停供"
    else -> "供热未知"
}

private fun timeText(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ts))
