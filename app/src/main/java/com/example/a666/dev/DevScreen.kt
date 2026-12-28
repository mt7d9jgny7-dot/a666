package com.example.a666.dev

import android.content.Context
import android.content.Intent
import android.os.Process
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.ui.ha.hapticPress
import com.example.a666.ui.lock.overlayAllowed
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.Switch
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.isElderLayout
import kotlinx.coroutines.flow.MutableStateFlow

/** 开发者模式总开关的进程内镜像：主页入口显隐跟着它，免得每次回来都要重启才看得到 */
object DevState {
    val enabled = MutableStateFlow(false)

    fun init(ctx: Context) {
        enabled.value = DevCfg.enabled(ctx)
    }

    fun set(ctx: Context, on: Boolean) {
        DevCfg.setEnabled(ctx, on)
        enabled.value = on
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DevScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val license by LicenseStore.state.collectAsState()
    val canScreenCapture = AccessPolicy.allows(license.level, LicenseFeature.DEV_SCREEN_CAPTURE)
    var enabled by remember { mutableStateOf(DevCfg.enabled(ctx)) }
    var confirmOff by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(Filter.ALL) }
    var sourceFilter by remember { mutableStateOf<String?>(null) }
    var showSourcePicker by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var draft by remember { mutableStateOf(mapOf<String, String>()) }
    var savedDialog by remember { mutableStateOf(false) }
    var editParam by remember { mutableStateOf<DevParam?>(null) }

    val readonly = remember { DevCatalog.readOnlyRows(ctx) }
    val total = DevCatalog.editable.size + 96 + readonly.size

    fun valueOf(p: DevParam): String = draft[p.id] ?: DevStore.display(ctx, p)

    fun putDraft(p: DevParam, v: String) {
        draft = draft + (p.id to v)
    }

    // 过滤后的待展示行（分组模式下按组折叠）
    val match: (DevParam) -> Boolean = { p ->
        val q = query.trim()
        (q.isEmpty() || p.name.contains(q, true) || p.key.contains(q, true) || p.source.contains(q, true)) &&
            (filter != Filter.EDITABLE || p.type != PType.READONLY) &&
            (filter != Filter.READONLY || p.type == PType.READONLY) &&
            (filter != Filter.CHANGED || draft.containsKey(p.id)) &&
            (sourceFilter == null || p.source == sourceFilter)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("开发者模式", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (enabled) "入口已显示" else "入口已隐藏", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.width(6.dp))
                        Switch(
                            checked = enabled,
                            onCheckedChange = { on ->
                                if (on) {
                                    DevState.set(ctx, true); enabled = true
                                    Toast.makeText(ctx, "开发者入口已显示", Toast.LENGTH_SHORT).show()
                                } else confirmOff = true
                            }
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        bottomBar = {
            if (draft.isNotEmpty()) {
                Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("已改 ${draft.size} 项 · 保存后重启生效", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { draft = emptyMap() }) { Text("放弃更改", fontSize = 13.sp) }
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = {
                            draft.forEach { (id, v) ->
                                DevCatalog.editable.firstOrNull { it.id == id }?.let { p ->
                                    when (p.type) {
                                        PType.BOOL -> DevStore.writeBool(ctx, p, v.toBoolean())
                                        PType.INT, PType.FLOAT -> v.toDoubleOrNull()?.let { DevStore.writeNumber(ctx, p, it) }
                                        PType.ENUM, PType.TEXT -> DevStore.writeText(ctx, p, v)
                                        PType.READONLY -> Unit
                                    }
                                }
                            }
                            draft = emptyMap()
                            savedDialog = true
                        }) { Text("保存", fontSize = 13.sp) }
                    }
                }
            }
        },
        containerColor = Color.Transparent
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ── 截屏 / 录屏（仅所有者可切换；其余级别强制 FLAG_SECURE）────
            if (canScreenCapture) {
                item {
                    var allow by remember { mutableStateOf(DevCfg.allowScreenBoth(ctx)) }
                    Card(shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                            ToggleRow("允许系统截屏 / 录屏", "关闭时整应用禁止截屏与录屏", allow) { on ->
                                allow = on
                                DevCfg.setAllowScreenBoth(ctx, on)
                                applyScreenFlag(ctx)
                            }
                            Text(
                                "Android 只有「是否允许系统截图/录屏」这一道系统开关，截屏与录屏同开同关；切换即时生效，不需要重启。",
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                    }
                }
            }

            // ── 配色大卡 ────────────────────────────────────────
            item {
                Card(shape = RoundedCornerShape(16.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) { Text("配", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("状态配色", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text("6 组 · 96 项", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        OutlinedButton(onClick = { nav.navigate("dev_colors") }, shape = RoundedCornerShape(20.dp)) {
                            Text("进入配色页面", fontSize = 12.5.sp)
                        }
                    }
                }
            }

            // ── 搜索与筛选 ───────────────────────────────────────
            item {
                Column {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("搜参数名 / 键名 / 文件名", fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip("可改", filter == Filter.EDITABLE) { filter = if (filter == Filter.EDITABLE) Filter.ALL else Filter.EDITABLE }
                        FilterChip("只读", filter == Filter.READONLY) { filter = if (filter == Filter.READONLY) Filter.ALL else Filter.READONLY }
                        FilterChip("已改", filter == Filter.CHANGED) { filter = if (filter == Filter.CHANGED) Filter.ALL else Filter.CHANGED }
                        FilterChip(sourceFilter?.let { "来源：$it" } ?: "按来源文件", sourceFilter != null) { showSourcePicker = true }
                    }
                    Text(
                        "共 $total 项" + if (sourceFilter != null) " · 已按来源过滤" else "",
                        fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                    )
                }
            }

            // ── 分组 ───────────────────────────────────────────
            val searching = query.isNotBlank() || filter != Filter.ALL || sourceFilter != null

            if (searching) {
                // 搜索结果：平铺（只列可改参数，CSV 只读行按文件名标签少量展示）
                val flat = DevCatalog.editable.filter(match)
                items(flat, key = { it.id }) { p ->
                    ParamRow(p, valueOf(p), draft.containsKey(p.id), onToggle = { putDraft(p, it.toString()) }, onClick = { editParam = p })
                }
                if (flat.isEmpty()) item {
                    Text("可改参数里没有匹配项；源码常量请用名称精确搜索", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(12.dp))
                }
            } else {
                DevCatalog.groups.forEach { g ->
                    if (g == "状态配色") {
                        stickyHeader { GroupHeader("状态配色", 96, false, isLink = true, onClick = { nav.navigate("dev_colors") }) }
                        return@forEach
                    }
                    if (g == DevCatalog.CSV_CONST || g == DevCatalog.CSV_VISUAL || g == DevCatalog.CSV_LEGACY) {
                        val rows = readonly.filter { it.group == g }
                        val isOpen = g in expanded
                        stickyHeader {
                            GroupHeader(g, rows.size, isOpen) {
                                expanded = if (isOpen) expanded - g else expanded + g
                            }
                        }
                        if (isOpen) {
                            items(rows) { r ->
                                ReadonlyRow(r.name, r.value, r.source)
                            }
                            item {
                                Text(
                                    "以上为只读项（来自源码 / 布局常量），不提供修改入口",
                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.padding(start = 14.dp, bottom = 4.dp)
                                )
                            }
                        }
                        return@forEach
                    }
                    val list = DevCatalog.ofGroup(g).filter(match)
                    val isOpen = g in expanded
                    stickyHeader {
                        GroupHeader(g, DevCatalog.ofGroup(g).size, isOpen) {
                            expanded = if (isOpen) expanded - g else expanded + g
                        }
                    }
                    if (isOpen) {
                        items(list, key = { it.id }) { p ->
                            ParamRow(p, valueOf(p), draft.containsKey(p.id), onToggle = { putDraft(p, it.toString()) }, onClick = { editParam = p })
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(20.dp)) }
        }
    }

    // 关闭开发者模式：二次确认
    if (confirmOff && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("关闭开发者模式？") },
            text = { Text("关闭后主页的「开发者模式」入口会隐藏；仍可在关于页连点图标 10 次重新进入。") },
            confirmButton = {
                TextButton(onClick = {
                    DevState.set(ctx, false); enabled = false; confirmOff = false
                    Toast.makeText(ctx, "开发者入口已隐藏", Toast.LENGTH_SHORT).show()
                }) { Text("确认关闭", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("取消") } }
        )
    }

    // 保存成功：提示重启
    if (savedDialog && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { savedDialog = false },
            title = { Text("已保存") },
            text = { Text("所有改动已落盘，需要重启 App 后生效。") },
            confirmButton = { TextButton(onClick = { savedDialog = false; restartApp(ctx) }) { Text("立即重启") } },
            dismissButton = { TextButton(onClick = { savedDialog = false }) { Text("稍后") } }
        )
    }

    // 数值 / 文本 / 枚举编辑
    editParam?.takeIf { overlayAllowed() }?.let { p ->
        ParamEditDialog(p, valueOf(p), onDismiss = { editParam = null }) { v ->
            putDraft(p, v); editParam = null
        }
    }

    // 按来源文件筛选
    if (showSourcePicker && overlayAllowed()) {
        val sources = remember { DevCatalog.editable.map { it.source }.filter { it.isNotBlank() }.distinct().sorted() }
        AlertDialog(
            onDismissRequest = { showSourcePicker = false },
            title = { Text("按来源文件过滤") },
            text = {
                Column {
                    TextButton(onClick = { sourceFilter = null; showSourcePicker = false }) { Text("全部来源") }
                    sources.forEach { s ->
                        TextButton(onClick = { sourceFilter = s; showSourcePicker = false }) { Text(s) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSourcePicker = false }) { Text("关闭") } }
        )
    }
}

private enum class Filter { ALL, EDITABLE, READONLY, CHANGED }

@Composable
private fun FilterChip(text: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            )
            .hapticPress().clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text, fontSize = 11.5.sp,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun GroupHeader(name: String, count: Int, open: Boolean, isLink: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            // 吸顶时必须有实底，否则下面的参数行会透过来叠字
            .background(MaterialTheme.colorScheme.background)
            .hapticPress().clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(if (isLink) "›" else if (open) "▾" else "▸", fontSize = 14.sp, color = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.width(8.dp))
        Text(name, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text("$count 项", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun ToggleRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ParamRow(p: DevParam, value: String, changed: Boolean, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val editable = p.type != PType.READONLY
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .hapticPress().clickable(enabled = editable && p.type != PType.BOOL, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(p.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                    color = if (editable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
                if (changed) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.size(5.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
            }
            if (p.key.isNotBlank()) {
                Text(p.key + if (p.source.isNotBlank()) " · ${p.source}" else "",
                    fontSize = 9.5.sp, color = MaterialTheme.colorScheme.outline,
                    maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        when (p.type) {
            PType.BOOL -> Switch(
                checked = value.toBoolean(),
                onCheckedChange = { onToggle(it) }
            )
            PType.INT, PType.FLOAT -> Text(
                value + if (p.unit.isNotBlank()) " ${p.unit}" else "",
                fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 4.dp)
            )
            PType.ENUM -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(enumLabel(value), fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                Icon(Icons.Filled.ArrowDropDown, null, tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(16.dp))
            }
            PType.TEXT -> Text(value.ifBlank { "—" }, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary,
                maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (isElderLayout()) 150.dp else 130.dp))
            PType.READONLY -> Text(value, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (isElderLayout()) 150.dp else 140.dp))
        }
        if (changed && editable) {
            Spacer(Modifier.width(2.dp))
            IconButton(onClick = { DevStore.reset(ctx, p); Toast.makeText(ctx, "已还原为默认值", Toast.LENGTH_SHORT).show() },
                modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Refresh, "还原", tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp))
            }
        }
    }
}

private fun enumLabel(v: String): String = when (v) {
    "delay" -> "延迟 30 秒"
    "immediate" -> "立即"
    "off" -> "关闭"
    else -> v
}

@Composable
private fun ReadonlyRow(name: String, value: String, source: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
            if (source.isNotBlank()) Text(source, fontSize = 9.sp, color = MaterialTheme.colorScheme.outline)
        }
        Text(
            value, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)
        )
    }
}

@Composable
private fun ParamEditDialog(p: DevParam, current: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    if (!overlayAllowed()) return
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(current) }
    when (p.type) {
        PType.ENUM -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(p.name) },
            text = {
                Column {
                    p.options.forEach { o ->
                        TextButton(onClick = { onConfirm(o) }) {
                            Text(enumLabel(o) + if (o == current) "  ✓" else "")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("取消") } }
        )
        PType.INT, PType.FLOAT -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(p.name) },
            text = {
                Column {
                    Text(p.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = text, onValueChange = { text = it.filter { c -> c.isDigit() || c == '.' || c == '-' } },
                        singleLine = true,
                        suffix = if (p.unit.isNotBlank()) ({ Text(p.unit) }) else null
                    )
                    Text("范围：${fmt(p.min)} – ${fmt(p.max)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = text.toDoubleOrNull()
                    if (v == null || v < p.min || v > p.max) {
                        Toast.makeText(ctx, "请输入 ${fmt(p.min)}–${fmt(p.max)} 之间的数值", Toast.LENGTH_SHORT).show()
                    } else onConfirm(if (p.type == PType.INT) v.toInt().toString() else v.toString())
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
        )
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(p.name) },
            text = {
                Column {
                    Text(p.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text("确定") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
        )
    }
}

private fun fmt(d: Double): String = if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()

/** 立即重启：先把改动落盘（调用方已保存），再冷启一次 */
fun restartApp(ctx: Context) {
    runCatching {
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return@runCatching
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
    }
    Process.killProcess(Process.myPid())
}

