package com.example.a666.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.data.SeasonStack
import com.example.a666.data.entity.UserProfile
import com.example.a666.data.entity.shortAddressOf
import com.example.a666.logic.Fmt
import com.example.a666.logic.MatrixCellStatus
import com.example.a666.logic.SeasonNamer
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.lock.overlayAllowed

/**
 * 用户卡片。
 *
 * 地址显示「大楼-单元-房间」，如 东泰小区#2-1单元-1-101室；面积与应收来自在线查询结果；
 * 违规次数/记录只要存在历史就显示，**不受是否已缴费影响**（已缴户也可能有违规历史）。
 *
 * @param fixedHeight 非空时高度被固定（大楼查看的长按弹窗用：屏幕高度的 1/4），内容超高走滚动
 */
@Composable
fun UserCard(
    cardNo: String,
    status: MatrixCellStatus,
    building: String,
    unit: String,
    roomNo: String,
    room: String = "",
    violationCount: Int = 0,
    recordTimes: String = "",
    buildArea: Double = 0.0,
    heatArea: Double = 0.0,
    receivable: Double = 0.0,
    note: String = "",
    forbidden: Boolean = false,
    temp: Double = 0.0,
    tempTime: String = "",
    tempOnline: String = "",
    /** 用暖状态栈（user_info.season）：卡片下方显示最近用暖季 / 共计几季 / 完整用暖记录 */
    season: String = "",
    fixedHeight: Dp? = null,
    onCopy: () -> Unit,
    onMarkViolation: (() -> Unit)? = null,
    /** 非空才画「稽查上报」：调用方按授权级别决定传不传，级别不足时连按钮都不出现 */
    onAuditReport: (() -> Unit)? = null
) {
    // 二次确认状态
    var showConfirmDialog by remember { mutableStateOf(false) }
    var showAuditDialog by remember { mutableStateOf(false) }

    // 显示设置 → 六个状态各有一套配色（字体 / 背景 / 标识）：总开关 + 该项目开关 +
    // 「在用户卡片渲染」+ 分项开关全部成立才用自定义色，否则沿用下面的内置默认色。
    val cardPrefs = LocalPrefs.current
    val colorKey = cardPrefs?.let { it.stateKeyOf(status, forbidden) }
    val rawSpec = if (cardPrefs != null && colorKey != null) cardPrefs.specOf(colorKey) else null
    val colorSpec = if (cardPrefs != null && colorKey != null && rawSpec != null)
        cardPrefs.cardColorOf(colorKey, rawSpec) else null

    // 右上角状态标（交 / 新 / 未 / 欠 / 违）：默认显示，项目开启时由该模块的「用户卡片显示标识」决定
    val tagVisible = if (cardPrefs != null && rawSpec != null &&
        cardPrefs.displayMasterEnabled && rawSpec.enabled
    ) rawSpec.tagInCard else true

    // 卡片底色/字色的内置回退（与矩阵不同，是卡片的柔和色），收在 cardFallback 一处
    val fb = cardFallback(status)
    val bgColor = dimForDark(
        if (colorSpec?.cardBgOn == true) Color(colorSpec.cardBg) else fb.bg,
        isSystemInDarkTheme()
    )
    val textColor = if (colorSpec?.cardFontOn == true) Color(colorSpec.cardFont) else fb.font

    // 状态字回退色收在枚举 defTagColor（与显示设置默认值一致），不再自己维护一份 when
    val statusTextColor = if (colorSpec?.tagOn == true) Color(colorSpec.tag) else Color(status.defTagColor)

    // 角标短字与矩阵图例共用 MatrixCellStatus.shortName
    val shortStatusText = status.shortName

    val cardModifier = if (fixedHeight != null) Modifier.fillMaxWidth().height(fixedHeight)
    else Modifier.fillMaxWidth()
    val elder = isElderLayout()
    val cardNoText = buildAnnotatedString {
        append("卡号: $cardNo")
        if (forbidden) {
            withStyle(SpanStyle(color = Color(0xFFD32F2F), fontSize = 11.sp, fontWeight = FontWeight.Bold)) {
                append("[禁止缴费]")
            }
        }
    }

    Card(
        modifier = cardModifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        shape = RoundedCornerShape(8.dp)
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (fixedHeight != null) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(12.dp)
        ) {
            if (elder) {
                // 老花眼档：卡号一行、操作按钮一行，按钮不再定高 24dp（字号翻倍会裁字）
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            cardNoText,
                            fontSize = 14.sp, fontWeight = FontWeight.Bold, color = textColor,
                            modifier = Modifier.weight(1f)
                        )
                        if (tagVisible) Text(shortStatusText, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = statusTextColor)
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onCopy,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2196F3))
                        ) {
                            Text("复制卡号", fontSize = 12.sp, color = Color.White)
                        }
                        if (onMarkViolation != null) {
                            Button(
                                onClick = { showConfirmDialog = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                            ) {
                                Text("标记违规", fontSize = 12.sp, color = Color.White)
                            }
                        }
                        if (onAuditReport != null) {
                            Button(
                                onClick = { showAuditDialog = true },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00))
                            ) {
                                Text("稽查上报", fontSize = 12.sp, color = Color.White)
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        cardNoText,
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = textColor
                    )
                    Spacer(Modifier.width(8.dp))

                    Button(
                        onClick = onCopy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(24.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2196F3))
                    ) {
                        Text("复制卡号", fontSize = 10.sp, color = Color.White)
                    }

                    if (onMarkViolation != null) {
                        Spacer(Modifier.width(4.dp))
                        Button(
                            onClick = { showConfirmDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(24.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Red)
                        ) {
                            Text("标记违规", fontSize = 10.sp, color = Color.White)
                        }
                    }

                    if (onAuditReport != null) {
                        Spacer(Modifier.width(4.dp))
                        Button(
                            onClick = { showAuditDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(24.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF6C00))
                        ) {
                            Text("稽查上报", fontSize = 10.sp, color = Color.White)
                        }
                    }

                    Spacer(Modifier.weight(1f))
                    if (tagVisible) Text(shortStatusText, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = statusTextColor)
                }
            }

            Spacer(Modifier.height(4.dp))
            // 地址：大楼-单元-房间
            Text("详细地址: ${shortAddressOf(building, unit, room, roomNo)}", fontSize = 12.sp, color = textColor)

            Spacer(Modifier.height(2.dp))
            Text(
                "建筑面积: ${areaText(buildArea)} ㎡　供暖面积: ${areaText(heatArea)} ㎡",
                fontSize = 12.sp, color = textColor
            )
            Text("供暖应收: ${moneyText(receivable)} 元", fontSize = 12.sp, color = textColor)

            // 用暖状态（全级别可见）：最近一次用暖季 + 共计几季 + 完整用暖记录。
            // 数据与矩阵同源，都读 user_info.season；本季只认在线查询结果，这里不做推断。
            val seasonStart = remember { SeasonNamer.currentSeasonStart() }
            val warmOffsets = remember(season) { SeasonStack.warmOffsets(season) }
            val warmLabels = remember(season, seasonStart) {
                if (seasonStart == null || warmOffsets.isEmpty()) emptyList()
                else warmOffsets.map { SeasonNamer.labelOf(seasonStart - it) }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                if (warmLabels.isEmpty()) "用暖: 暂无记录"
                else "用暖: 最近 ${warmLabels.first()} · 共 ${warmLabels.size} 季",
                fontSize = 12.sp, color = textColor
            )
            if (warmLabels.isNotEmpty()) {
                Text("用暖记录: " + warmLabels.joinToString("、"), fontSize = 12.sp, color = textColor)
            }

            // 室温记录（温度抓包导入的最新一条）；没有记录就不显示这一行
            if (temp > 0.0 || tempTime.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                val onlineText = if (tempOnline.isNotBlank() && tempOnline != "在线") "（$tempOnline）" else ""
                Text(
                    "室温: ${Fmt.temp(temp)}　上报: ${Fmt.shortTimeOf(tempTime)}$onlineText",
                    fontSize = 12.sp, color = textColor
                )
            }

            if (forbidden) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "禁止缴费原因: ${note.ifBlank { "未返回原因" }}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (status == MatrixCellStatus.VIOLATION) textColor else Color(0xFFD32F2F)
                )
            } else if (note.isNotBlank()) {
                Text(
                    note,
                    fontSize = 11.sp,
                    color = if (status == MatrixCellStatus.VIOLATION) textColor else Color(0xFFEF6C00)
                )
            }

            // 违规：只要存在历史就显示，已缴户同样显示
            if (violationCount > 0) {
                Spacer(Modifier.height(4.dp))
                Text("违规次数: ${violationCount}次", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = textColor)
                Text("违规记录:", fontSize = 12.sp, color = textColor)
                recordTimes.split(",").filter { it.isNotBlank() }.forEachIndexed { index, time ->
                    Text("  第${index + 1}次: $time", fontSize = 12.sp, color = textColor)
                }
            }
        }
    }

    // 稽查上报二次确认：明确写清"会写进公司台账"，不做静默写入
    if (showAuditDialog && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { showAuditDialog = false },
            title = { Text("确认上报公司稽查？") },
            text = {
                Text(
                    "将把这一户的阀门/供热状态、稽查说明与现场照片提交到公司供热稽查台账，" +
                        "并计入本月稽查覆盖率。记录提交后不可在 App 内撤回。"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAuditDialog = false
                        onAuditReport?.invoke()
                    }
                ) { Text("去上报", color = Color(0xFFEF6C00)) }
            },
            dismissButton = {
                TextButton(onClick = { showAuditDialog = false }) { Text("取消") }
            }
        )
    }

    // 二次确认弹窗（锁屏时收起：AlertDialog 是独立窗口，会盖到密码锁上面）
    if (showConfirmDialog && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text("确认操作") },
            text = { Text("确定要将此用户标记为违规吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmDialog = false
                        onMarkViolation?.invoke()
                    }
                ) {
                    Text("确定", color = Color.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/** 直接传 UserProfile 的便捷重载 */
@Composable
fun UserCard(
    profile: UserProfile,
    fixedHeight: Dp? = null,
    onCopy: () -> Unit,
    onMarkViolation: (() -> Unit)? = null,
    onAuditReport: (() -> Unit)? = null
) {
    UserCard(
        cardNo = profile.cardNo,
        status = profile.status,
        building = profile.building,
        unit = profile.unit,
        roomNo = profile.roomNo,
        room = profile.room,
        violationCount = profile.violationCount,
        recordTimes = profile.recordTimes,
        buildArea = profile.buildArea,
        heatArea = profile.heatArea,
        receivable = profile.receivable,
        note = profile.note,
        forbidden = profile.forbidden,
        temp = profile.temp,
        tempTime = profile.tempTime,
        tempOnline = profile.tempOnline,
        season = profile.season,
        fixedHeight = fixedHeight,
        onCopy = onCopy,
        onMarkViolation = onMarkViolation,
        onAuditReport = onAuditReport
    )
}

/** 面积 / 应收：两位小数；没查到（0）显示「—」（实现收在 Fmt） */
private fun areaText(v: Double): String = com.example.a666.logic.Fmt.amountOrDash(v)

private fun moneyText(v: Double): String = areaText(v)

/** 卡片的内置默认配色（自定义配色没生效时的回退）；深色模式给一套低亮底色 + 浅字 */
private data class CardFallback(val bg: Color, val font: Color)

@Composable
private fun cardFallback(status: MatrixCellStatus): CardFallback {
    val dark = isSystemInDarkTheme()
    return when (status) {
        MatrixCellStatus.PAID_CURRENT, MatrixCellStatus.NEW_USER ->
            if (dark) CardFallback(Color(0xFF1E3326), Color(0xFFC8E6C9))
            else CardFallback(Color(0xFFE8F5E9), Color.Black)

        MatrixCellStatus.OWED_CURRENT ->
            if (dark) CardFallback(Color(0xFF262A31), Color(0xFFE6E9EE))
            else CardFallback(Color(0xFFF5F5F5), Color.Black)

        MatrixCellStatus.OWED_CURRENT_PAID_LAST ->
            if (dark) CardFallback(Color(0xFF33222A), Color(0xFFF8BBD0))
            else CardFallback(Color(0xFFFCE4EC), Color.Black)

        MatrixCellStatus.VIOLATION -> CardFallback(Color(0xFF000000), Color(0xFFFF5252))
    }
}
