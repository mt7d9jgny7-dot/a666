package com.example.a666.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.example.a666.excel.ImportHistoryStore
import com.example.a666.excel.ImportMode
import com.example.a666.excel.ImportRecord
import com.example.a666.ui.ha.IconButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 导入中心（首页工具区「数据导入」进入）。
 *
 * 两种表是**同级任务卡**，副行直接写上次结果；点卡片进 [ImportTaskScreen]，
 * 两条流程同一个骨架（选文件 → 读取 → 勾小区 → 完成），不再一条弹小窗、一条跳二级页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportCenterScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    // 记录一变（别的页面导入完）就重读一遍；不依赖页面 resume，返回本页时列表已经是最新的
    val ver by ImportHistoryStore.version.collectAsStateWithLifecycle()
    val records = remember(ver) { ImportHistoryStore.all(ctx) }

    val lastUsers = records.firstOrNull { it.mode == ImportMode.USERS }
    val lastOwe = records.firstOrNull { it.mode == ImportMode.OWE }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("导入中心") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .padding(horizontal = 16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TaskCard(
                title = "采暖用户信息表",
                last = lastUsers,
                fallback = "按小区 / 大楼 / 房间 / 面积 / 金额写档案",
                onClick = { nav.navigate("import_users") { launchSingleTop = true } }
            )
            TaskCard(
                title = "往年欠费表",
                last = lastOwe,
                fallback = "按文件名或工作表名认季，只写那一季的用暖位",
                onClick = { nav.navigate("import_owe") { launchSingleTop = true } }
            )

            if (records.isNotEmpty()) {
                Text(
                    "最近记录",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(start = 2.dp, top = 2.dp)
                )
                records.take(4).forEach { r -> HistoryRow(r) }
            }

            Text(
                "两种表共用同一套步骤：选文件 → 读取 → 勾小区 → 完成；" +
                    "从微信 / QQ / 文件管理器分享进来的表会自动认类型并直接进对应的任务页。",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
            )
        }
    }
}

@Composable
private fun TaskCard(
    title: String,
    last: ImportRecord?,
    fallback: String,
    onClick: () -> Unit
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(3.dp))
                if (last == null) {
                    Text(fallback, fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (last.ok) "成功" else "失败",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (last.ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
                        )
                        Text(
                            " · " + summaryOf(last),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
            Text("›", fontSize = 18.sp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
        }
    }
}

@Composable
private fun HistoryRow(r: ImportRecord) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        if (r.ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
                    )
            )
            Spacer(Modifier.width(8.dp))
            if (isElderLayout()) {
                // 老花眼档：时间不再与摘要抢同一行，放到摘要下方
                Column(Modifier.weight(1f)) {
                    Text(
                        (if (r.mode == ImportMode.OWE) "往年欠费表 · " else "采暖用户信息表 · ") + summaryOf(r),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(timeOf(r.atMillis), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                }
            } else {
                Text(
                    (if (r.mode == ImportMode.OWE) "往年欠费表 · " else "采暖用户信息表 · ") + summaryOf(r),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(timeOf(r.atMillis), fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

/** 「12 个小区 · 4,218 条」/「2024-2025 · 11 个小区 · 3,986 户」 */
private fun summaryOf(r: ImportRecord): String = buildString {
    if (r.seasonLabel.isNotBlank()) { append(r.seasonLabel); append(" · ") }
    if (r.communities > 0) { append(r.communities); append(" 个小区") }
    if (r.count > 0) {
        if (isNotEmpty()) append(" · ")
        append(String.format(Locale.CHINA, "%,d", r.count))
        append(if (r.mode == ImportMode.OWE) " 户未缴" else " 条")
    }
    if (isEmpty()) append(if (r.ok) "已完成" else "未写入")
}

private fun timeOf(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))
