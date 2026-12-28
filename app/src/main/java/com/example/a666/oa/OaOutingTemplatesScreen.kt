package com.example.a666.oa

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.ui.components.TimeDialButton
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed
import java.time.LocalTime

/** 只保留工作日；周一到周五对应 weekdays 的 bit0..bit4。 */
private val TEMPLATE_DAY_LABELS = listOf("周一", "周二", "周三", "周四", "周五")
private const val WEEKDAY_MASK = 0x1F

/**
 * 模板管理：四选一编辑，点哪个模板哪个就成为「当前模板」。
 * 所有修改即时落盘；自动报外出单开着时同步重排闹钟。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun OaOutingTemplatesScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var slot by remember { mutableIntStateOf(OaOutingPrefs.slot(ctx)) }
    var template by remember { mutableStateOf(OaOutingTemplateStore.load(ctx, slot)) }
    var renaming by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }

    fun select(nextSlot: Int) {
        renaming = false
        slot = nextSlot
        OaOutingPrefs.setSlot(ctx, nextSlot)
        template = OaOutingTemplateStore.load(ctx, nextSlot)
    }

    fun patch(next: OaOutingTemplate) {
        val cleaned = next.copy(weekdays = next.weekdays and WEEKDAY_MASK)
        val needSchedule = template.scheduleSignature() != cleaned.scheduleSignature()
        template = cleaned
        OaOutingTemplateStore.save(ctx, cleaned)
        if (needSchedule && OaOutingPrefs.enabled(ctx)) OaOutingScheduler.scheduleAll(ctx)
    }

    fun togglePeriod(first: Boolean, on: Boolean) {
        val otherEnabled = if (first) template.out2Enabled else template.out1Enabled
        if (!on && !otherEnabled) {
            Toast.makeText(ctx, "至少保留一个时段", Toast.LENGTH_SHORT).show()
            return
        }
        patch(if (first) template.copy(out1Enabled = on) else template.copy(out2Enabled = on))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("模板管理") },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = Color.Transparent
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!OaDeviceCode.allowed(ctx)) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("本机未授权", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "机器码与正式包不匹配，OA 功能已隐藏。",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
                return@Column
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // 顶部 1–4 是模板槽位；下面是模板标题，长按改名
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            (1..OaOutingTemplateStore.SLOTS).forEach { i ->
                                val selected = slot == i
                                if (selected) {
                                    Button(
                                        onClick = { select(i) },
                                        modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                                        contentPadding = PaddingValues(0.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    ) { Text("$i", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                } else {
                                    OutlinedButton(
                                        onClick = { select(i) },
                                        modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                                        contentPadding = PaddingValues(0.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    ) { Text("$i", fontSize = 12.sp) }
                                }
                            }
                        }
                        Text(
                            "模板名称：${template.name.ifBlank { "模板 $slot" }}",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = if (isElderLayout()) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {},
                                    onLongClick = {
                                        nameDraft = template.name.ifBlank { "模板 $slot" }
                                        renaming = true
                                    }
                                )
                        )
                    }

                    HorizontalDivider()

                    // 只排周一至周五；法定节假日自动跳过
                    if (isElderLayout()) {
                        // 老花眼档：5 个切换按钮一行放不下，拆成 3 + 2 两行
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(TEMPLATE_DAY_LABELS.take(3), TEMPLATE_DAY_LABELS.drop(3)).forEach { chunk ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    chunk.forEach { label ->
                                        val index = TEMPLATE_DAY_LABELS.indexOf(label)
                                        TplDayToggle(
                                            label = label,
                                            selected = template.weekdays and (1 shl index) != 0,
                                            modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                                            onClick = {
                                                patch(template.copy(weekdays = template.weekdays xor (1 shl index)))
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            TEMPLATE_DAY_LABELS.forEachIndexed { index, label ->
                                TplDayToggle(
                                    label = label,
                                    selected = template.weekdays and (1 shl index) != 0,
                                    modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                                    onClick = {
                                        patch(template.copy(weekdays = template.weekdays xor (1 shl index)))
                                    }
                                )
                            }
                        }
                    }
                    Text(
                        "法定节假日自动跳过（内置 2026–2027 年放假安排）；调休补班日按工作日执行；一天只成功提报一次。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        lineHeight = 16.sp
                    )

                    HorizontalDivider()

                    // 两个独立时段：各有填报窗口和外出 / 回归时间，至少勾一个
                    Text("上报时段", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    TplPeriodBlock(
                        enabled = template.out1Enabled,
                        fillStart = template.fill1Start,
                        fillEnd = template.fill1End,
                        outStart = template.out1Start,
                        outEnd = template.out1End,
                        onToggle = { togglePeriod(true, it) },
                        onFillStart = { patch(template.copy(fill1Start = it)) },
                        onFillEnd = { patch(template.copy(fill1End = it)) },
                        onOutStart = { patch(template.copy(out1Start = it)) },
                        onOutEnd = { patch(template.copy(out1End = it)) }
                    )
                    TplPeriodBlock(
                        enabled = template.out2Enabled,
                        fillStart = template.fill2Start,
                        fillEnd = template.fill2End,
                        outStart = template.out2Start,
                        outEnd = template.out2End,
                        onToggle = { togglePeriod(false, it) },
                        onFillStart = { patch(template.copy(fill2Start = it)) },
                        onFillEnd = { patch(template.copy(fill2End = it)) },
                        onOutStart = { patch(template.copy(out2Start = it)) },
                        onOutEnd = { patch(template.copy(out2End = it)) }
                    )

                    HorizontalDivider()

                    Text("外出事由", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = template.reason,
                        onValueChange = { v ->
                            if (v.length <= 255) patch(template.copy(reason = v))
                        },
                        placeholder = { Text("处理用户反映问题", fontSize = 14.sp) },
                        textStyle = TextStyle(fontSize = 14.sp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp),
                        shape = RoundedCornerShape(10.dp)
                    )
                    Text(
                        "${template.reason.length} / 255",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.align(Alignment.End)
                    )
                }
            }
        }
    }

    if (renaming && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("模板名称") },
            text = {
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { if (it.length <= 20) nameDraft = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = nameDraft.trim().take(20).ifBlank { "模板 $slot" }
                    patch(template.copy(name = clean))
                    renaming = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun TplDayToggle(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) primary else Color.Transparent)
            .border(
                1.dp,
                if (selected) primary else MaterialTheme.colorScheme.outlineVariant,
                shape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun TplPeriodBlock(
    enabled: Boolean,
    fillStart: String,
    fillEnd: String,
    outStart: String,
    outEnd: String,
    onToggle: (Boolean) -> Unit,
    onFillStart: (String) -> Unit,
    onFillEnd: (String) -> Unit,
    onOutStart: (String) -> Unit,
    onOutEnd: (String) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = enabled,
            onCheckedChange = onToggle,
            modifier = Modifier.size(36.dp)
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TplTimeLine("填报", fillStart, fillEnd, enabled, onFillStart, onFillEnd)
            TplTimeLine("外出", outStart, outEnd, enabled, onOutStart, onOutEnd)
        }
    }
}

@Composable
private fun TplTimeLine(
    label: String,
    start: String,
    end: String,
    enabled: Boolean,
    onStart: (String) -> Unit,
    onEnd: (String) -> Unit
) {
    if (isElderLayout()) {
        // 老花眼档：30dp 定宽标签会截字，改成标签独占一行、两个时间按钮均分一行
        Column(Modifier.fillMaxWidth()) {
            Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TplTimeButton(start, Modifier.weight(1f).heightIn(min = 44.dp), enabled = enabled, onPick = onStart)
                Text("–", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                TplTimeButton(end, Modifier.weight(1f).heightIn(min = 44.dp), enabled = enabled, onPick = onEnd)
            }
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.width(30.dp)
        )
        TplTimeButton(
            start,
            Modifier.weight(1f).heightIn(min = 34.dp),
            enabled = enabled,
            onPick = onStart
        )
        Text("–", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
        TplTimeButton(
            end,
            Modifier.weight(1f).heightIn(min = 34.dp),
            enabled = enabled,
            onPick = onEnd
        )
    }
}

@Composable
private fun TplTimeButton(
    value: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onPick: (String) -> Unit
) {
    val parsed = runCatching { LocalTime.parse(value) }.getOrDefault(LocalTime.of(8, 30))
    TimeDialButton(
        hour = parsed.hour,
        minute = parsed.minute,
        modifier = modifier,
        enabled = enabled,
        textColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    ) { h, m -> onPick(String.format("%02d:%02d", h, m)) }
}
