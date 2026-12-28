package com.example.a666.ui

import android.content.Intent
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.example.a666.data.AppDatabase
import com.example.a666.excel.ExcelImporter
import com.example.a666.excel.ExcelShareInbox
import com.example.a666.excel.ImportCache
import com.example.a666.excel.ImportHistoryStore
import com.example.a666.excel.ImportKind
import com.example.a666.excel.ImportMode
import com.example.a666.excel.ImportRecord
import com.example.a666.logic.SeasonNamer
import com.example.a666.logic.WarmStatBuilder
import com.example.a666.logic.WhMaterializer
import com.example.a666.ui.components.settings.ImportProgressDialog
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.Checkbox
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.lock.overlayAllowed
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * 导入任务页（导入中心点卡片进来），两种表同一套骨架。
 *
 * 四步一样：**选文件 → 读取 → 勾小区 → 完成**。
 * 只有往年欠费表多一张「识别到供暖季」卡（多一行条件，不是一个独立页面），
 * 用户信息表则直接进入读取；两张表的进度、小区勾选、结果留痕完全共用。
 *
 * 口径不变：
 *  - [ImportMode.USERS]：只覆盖档案字段，已攒的用暖记录与本季结论保留；
 *  - [ImportMode.OWE]：只写所认那一季的 `season` 位，本季与未来季不接受导入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportTaskScreen(nav: NavHostController, mode: ImportMode) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.get(ctx) }
    val isOwe = mode == ImportMode.OWE
    val title = if (isOwe) "导入往年欠费表" else "导入采暖用户信息表"
    val currentStart = remember { SeasonNamer.currentSeasonStart() }

    var loading by remember { mutableStateOf(false) }
    var loadingText by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }

    var picked by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var cache by remember { mutableStateOf<ImportCache?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var fileInfo by remember { mutableStateOf("") }

    // 往年欠费表：季识别
    var detect by remember { mutableStateOf(SeasonNamer.Result()) }
    var manualStart by remember { mutableIntStateOf(0) }
    var showPickSeason by remember { mutableStateOf(false) }
    var oweSheet by remember { mutableStateOf<String?>(null) }

    // 进度
    var showProgress by remember { mutableStateOf(false) }
    var runToken by remember { mutableIntStateOf(0) }
    var totalProgress by remember { mutableFloatStateOf(0f) }
    var stepProgress by remember { mutableFloatStateOf(0f) }
    var stepName by remember { mutableStateOf("") }
    var finished by remember { mutableStateOf(false) }
    val logs = remember { mutableStateListOf<String>() }

    // 结果留痕
    var result by remember { mutableStateOf<ImportRecord?>(null) }
    var elapsedMs by remember { mutableLongStateOf(0L) }

    val targetStart = if (manualStart > 0) manualStart else detect.startYear
    val targetLabel = if (targetStart > 0) SeasonNamer.labelOf(targetStart) else ""
    val fromTop = if (targetStart > 0) SeasonNamer.offsetOf(targetStart, currentStart) else null
    val basisText = when {
        manualStart > 0 -> "依据：手动选择"
        detect.source == SeasonNamer.Source.SHEET -> "依据：工作表名「${detect.sheetName}」"
        detect.source == SeasonNamer.Source.FILE -> "依据：文件名「${detect.sheetName}」"
        else -> "还没认出来源，选完文件后按文件名 / 工作表名自动认季"
    }
    val step = when {
        result != null -> 4
        cache != null -> 3
        picked != null -> 2
        else -> 1
    }

    fun dropPending() {
        cache?.close()
        cache = null
        selected = emptySet()
        fileInfo = ""
    }

    fun offsetNow(): Int? {
        val start = if (manualStart > 0) manualStart else detect.startYear
        return if (start > 0) SeasonNamer.offsetOf(start, currentStart) else null
    }

    /** 选到文件后统一入口：认季（仅欠费表）→ 扫表建缓存 → 出小区清单 */
    fun ingest(file: File, rawName: String, origin: String = "") {
        scope.launch {
            loading = true
            loadingText = "正在读取文件…"
            statusText = ""
            errorText = ""
            result = null
            dropPending()
            picked = file
            fileName = rawName.ifBlank { file.name }
            val head = if (origin.isNotBlank()) "$origin；" else ""
            try {
                val importer = ExcelImporter(db)
                if (isOwe) {
                    loadingText = "正在识别供暖季…"
                    val sheets = runCatching { importer.sheetNames(file) }.getOrDefault(emptyList())
                    // 文件名兜底识别必须用**原文件名**，缓存副本名认不出季
                    detect = SeasonNamer.sniff(fileName, sheets)
                    manualStart = 0
                    oweSheet = if (detect.source == SeasonNamer.Source.SHEET) detect.sheetName else null
                    if (!detect.ok) statusText = "${head}没认出来是哪个供暖季，请在「供暖季」里手动改季"
                }
                loadingText = if (isOwe) "正在读取欠费表…" else "正在扫描采暖用户信息表…"
                val cacheDir = File(
                    ctx.cacheDir,
                    (if (isOwe) "import_owe_" else "import_users_") + System.currentTimeMillis()
                )
                val built = if (isOwe)
                    importer.prepareOwe(file, cacheDir, oweSheet) { m, p -> loadingText = "$m ($p%)" }
                else
                    importer.prepareUsers(file, cacheDir) { m, p -> loadingText = "$m ($p%)" }

                if (built.communities.isEmpty()) {
                    // 判型判错时给明确出口，别让人对着空表发呆
                    errorText = if (isOwe)
                        "没从【${built.sheetName.ifBlank { "-" }}】解析到小区 —— 这份表更像采暖用户信息表，" +
                            "请回导入中心用「采暖用户信息表」那一项"
                    else {
                        val season = runCatching { SeasonNamer.sniff(fileName, importer.sheetNames(file)) }.getOrNull()
                        if (season != null && season.ok)
                            "没解析到小区 —— 这份表更像 ${season.label} 的往年欠费表，请回导入中心用「往年欠费表」那一项"
                        else "文件里没有解析到任何小区，请检查表头（小区 / 大楼 / 楼层 / 卡号）"
                    }
                    built.close()
                } else {
                    val mb = file.length() / 1048576.0
                    cache = built
                    selected = built.communities.map { it.name }.toSet()
                    fileInfo = String.format(
                        Locale.CHINA, "文件 %.1f MB · 扫描 %d 行 · 共 %d 个小区", mb, built.scannedRows, built.communities.size
                    )
                    statusText = head + if (isOwe)
                        "已读工作表【${built.sheetName}】，目标季 $targetLabel"
                    else
                        "已读工作表【${built.sheetName}】" +
                            if (built.skippedRows > 0) "（${built.skippedRows} 行缺小区/大楼/楼层，已跳过）" else ""
                }
            } catch (e: Exception) {
                errorText = "读取失败：${e.message}"
                dropPending()
            } finally {
                loading = false
                loadingText = ""
            }
        }
    }

    /** 手选季之后按新的目标季重读（欠费表表名可能与手选季不符，交给用户在表名里挑） */
    fun reseason(start: Int?) {
        manualStart = if (start == null) 0 else start
        oweSheet = null
        val f = picked
        if (f != null) ingest(f, fileName) else {
            statusText = if (manualStart > 0) "已手动选择 $targetLabel，选完文件即可导入" else ""
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || loading) return@rememberLauncherForActivityResult
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        scope.launch {
            loading = true
            loadingText = "正在读取文件…"
            try {
                val file = ExcelImporter(db).cacheFile(ctx, uri)
                loading = false
                loadingText = ""
                // 原文件名用于欠费表认季
                val rawName = runCatching {
                    ctx.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
                    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull().orEmpty()
                ingest(file, rawName.ifBlank { file.name })
            } catch (e: Exception) {
                errorText = "读取失败：${e.message}"
                loading = false
                loadingText = ""
            }
        }
    }

    // 分享进来的表：导航已按判定类型跳到本页，只要类型对得上就接手（先 peek 再 take，免得吃掉别页的信号）
    val shared by ExcelShareInbox.pending.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        when (val s = ExcelShareInbox.peek()) {
            null -> return@LaunchedEffect
            ExcelShareInbox.Signal.NeedPick -> {
                ExcelShareInbox.take()
                errorText = "没有读取分享文件的权限，请点「选择文件」重新选它"
            }
            is ExcelShareInbox.Signal.FileReady -> {
                val want = if (isOwe) ImportKind.OWE else ImportKind.USERS
                if (s.kind != want) return@LaunchedEffect
                ExcelShareInbox.take()
                ingest(
                    s.file,
                    s.name.ifBlank { s.file.name },
                    origin = if (s.note.isNotBlank()) "分享导入·${s.note}" else "分享导入"
                )
            }
        }
    }

    fun startImport() {
        if (cache == null || selected.isEmpty() || loading) return
        totalProgress = 0f; stepProgress = 0f; stepName = "准备中..."
        logs.clear()
        logs.add("开始导入，已选 ${selected.size} 个小区")
        finished = false
        result = null
        elapsedMs = 0L
        runToken++
        showProgress = true
    }

    fun resetForAgain() {
        dropPending()
        picked = null
        fileName = ""
        detect = SeasonNamer.Result()
        manualStart = 0
        oweSheet = null
        result = null
        errorText = ""
        statusText = ""
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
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
                // 系统字体放大时内容会超出一屏，整页可上下滑动
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StepBar(step, Modifier.padding(horizontal = 2.dp, vertical = 2.dp))

            if (result != null) {
                ResultCard(result!!, elapsedMs, isOwe)
                FileCardReadOnly(fileName, fileInfo)
                Spacer(Modifier.height(2.dp))
                Button(onClick = { resetForAgain() }, modifier = Modifier.fillMaxWidth()) { Text("再导入一次") }
                OutlinedButton(
                    onClick = { nav.popBackStack() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("返回导入中心") }
            } else {
                // ── 欠费表专属：供暖季 ──
                if (isOwe) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            if (isLargeFont()) {
                                Text("识别到供暖季", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(8.dp))
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!isLargeFont()) {
                                    Text("识别到供暖季", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    Spacer(Modifier.weight(1f))
                                }
                                TextButton(onClick = { showPickSeason = true }) { Text("改季", fontSize = 12.sp) }
                            }
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        if (targetLabel.isNotBlank()) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        else MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
                                    )
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    targetLabel.ifBlank { "未识别" },
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (targetLabel.isNotBlank()) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(basisText, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                            if (targetLabel.isNotBlank()) {
                                if (fromTop != null) {
                                    Text(
                                        "写入位置：第 $fromTop 季（栈顶为本季，越往后越早）",
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                } else {
                                    Text(
                                        "本季与未来季不接受导入：本季只认在线查询结果。",
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                // ── 第 1 步：文件 ──
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("选择文件", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (picked == null)
                                "还没有选文件。选完会自动扫描并列出小区，勾选后才写库。"
                            else
                                "文件已选好，读取结果在下面；换一份文件请点「重新选择文件」。",
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        if (picked != null && fileName.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(fileName, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (picked != null && fileInfo.isNotBlank()) {
                            Text(fileInfo, fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                picker.launch(arrayOf("application/vnd.ms-excel", "application/octet-stream"))
                            },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (picked == null) "选择文件（.xls）" else "重新选择文件") }
                    }
                }

                // ── 第 3 步：勾小区 ──
                if (cache == null) {
                    Card(Modifier.fillMaxWidth()) { // 置灰待办
                        Column(Modifier.padding(14.dp)) {
                            Text("勾选小区", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "选完文件后可勾选要导入的小区",
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                } else {
                    CommunityCard(
                        communities = cache!!.communities.map { it.name to it.rows },
                        selected = selected,
                        onToggle = { name ->
                            selected = if (name in selected) selected - name else selected + name
                        },
                        onSelectAll = { selected = cache!!.communities.map { it.name }.toSet() },
                        onClearAll = { selected = emptySet() },
                        onImport = { startImport() },
                        enabled = !loading && (fromTop != null || !isOwe)
                    )
                }

                if (isOwe) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text("这次导入会怎么记", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "• 欠费表里出现的卡号 → 该季记作「未缴费」\n" +
                                    "• 勾选小区里档案有、表里没有的卡号 → 记作已缴费（用暖）\n" +
                                    "• 表里有、档案里没有的卡号 → 不建户，只统计数量\n" +
                                    "• 其余季的用暖位一个都不动",
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }

                if (loading) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(loadingText.ifBlank { "处理中…" }, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                    }
                }
                if (statusText.isNotBlank()) {
                    Text(statusText, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                }
                if (errorText.isNotBlank()) {
                    Text(errorText, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "也可以从微信 / QQ / 文件管理器把表格分享到本应用：会自动认出是哪种表，直接进对应的任务页。",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // 手动选季：本季之前的 1..29 季
    if (showPickSeason && overlayAllowed()) {
        Dialog(
            onDismissRequest = { showPickSeason = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(Modifier.fillMaxWidth(0.9f).heightIn(max = 560.dp), shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(18.dp)) {
                    Text("这份欠费表属于哪个供暖季", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "栈顶是当前季（${if (currentStart != null) SeasonNamer.labelOf(currentStart) else "未知"}），" +
                            "只能导入它之前的季；本季只认在线查询结果。",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items((1 until 30).toList()) { off ->
                            val label = if (currentStart != null) SeasonNamer.labelOf(currentStart - off) else ""
                            val isSel = fromTop == off && targetLabel.isNotBlank()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (currentStart != null) {
                                            showPickSeason = false
                                            reseason(currentStart - off)
                                        }
                                    }
                                    .padding(vertical = 11.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.width(8.dp))
                                Text("第 $off 季", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                                Spacer(Modifier.weight(1f))
                                if (isSel) Text("当前", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    if (showProgress) {
        LaunchedEffect(runToken) {
            val data = cache
            if (runToken == 0 || data == null) return@LaunchedEffect
            val sel = selected.toSet()
            val off = offsetNow()
            if (isOwe && off == null) {
                logs.add("❌ 目标供暖季不在可写入范围")
                stepName = "导入失败"
                finished = true
                return@LaunchedEffect
            }
            val startedAt = System.currentTimeMillis()
            var count = 0
            var ok = true
            var errMsg = ""
            var lastStep = ""
            fun pushLog(msg: String, progress: Int) {
                totalProgress = progress.toFloat() / 100f
                if (msg != lastStep) { stepProgress = 0f; lastStep = msg }
                stepName = msg
                stepProgress = if (stepProgress < 0.9f) stepProgress + 0.1f else 1f
                logs.add("[$progress%] $msg")
            }
            try {
                val report = if (isOwe)
                    ExcelImporter(db).importOweSeason(data, sel, off!!) { m, p -> pushLog(m, p) }
                else
                    ExcelImporter(db).importUsers(data, sel) { m, p -> pushLog(m, p) }

                count = if (isOwe) report.oweLastYearCount else report.userInfoCount
                totalProgress = 1f; stepProgress = 1f; stepName = "数据写入完成"
                logs.add(
                    if (isOwe) "✅ 导入完成：${targetLabel} 记未缴 ${report.oweLastYearCount} 户"
                    else "✅ 导入完成：用户信息 ${report.userInfoCount} 条"
                )
                runCatching { WarmStatBuilder.rebuildAll(db) }
                    .onSuccess { if (!isOwe) logs.add("✅ 用暖率汇总表已重建") }
                    .onFailure { logs.add("⚠️ 用暖率汇总表重建失败：${it.message}") }
                runCatching {
                    WhMaterializer.rebuildAllSummaries(ctx, db)
                    WhMaterializer.invalidate(ctx)
                    logs.add("✅ 物化库已更新")
                }.onFailure { logs.add("⚠️ 物化库更新失败：${it.message}") }
                report.warnings.forEach { logs.add("⚠️ $it") }
            } catch (e: Exception) {
                ok = false
                errMsg = e.message ?: "未知错误"
                logs.add("❌ 失败：$errMsg")
                stepName = "导入失败"
            } finally {
                finished = true
                dropPending()
                elapsedMs = System.currentTimeMillis() - startedAt
                val rec = ImportRecord(
                    mode = mode,
                    atMillis = System.currentTimeMillis(),
                    ok = ok,
                    communities = sel.size,
                    count = count,
                    seasonLabel = if (isOwe) targetLabel else "",
                    sheetName = data.sheetName,
                    message = errMsg
                )
                ImportHistoryStore.add(ctx, rec)
                result = rec
            }
        }

        ImportProgressDialog(
            title = if (isOwe) "正在导入 $targetLabel 欠费表" else "正在导入采暖用户信息表",
            totalProgress = totalProgress, stepProgress = stepProgress, stepName = stepName,
            logMessages = logs, isImportFinished = finished,
            onDismiss = { showProgress = false }
        )
    }
}

/** 选完文件后的提示文案（两种表说法不同，但位置一致） */
private fun pickerNote(): String =
    "文件已选好；上面是读取结果，下面可直接勾小区。换一份文件请点「重新选择文件」。"

// ── 组件 ─────────────────────────────────────────────────────────────

@Composable
private fun StepBar(step: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        for (i in 1..4) {
            val done = i < step
            val on = i == step
            Box(
                Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            done -> Color(0xFF2E7D32)
                            on -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (done) "✓" else "$i",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (done || on) Color.White else MaterialTheme.colorScheme.outline
                )
            }
            if (i < 4) {
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 5.dp)
                        .height(2.dp)
                        .background(
                            if (done) Color(0xFF2E7D32) else MaterialTheme.colorScheme.surfaceVariant
                        )
                )
            }
        }
    }
}

@Composable
private fun CommunityCard(
    communities: List<Pair<String, Int>>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onImport: () -> Unit,
    enabled: Boolean
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("选择要导入的小区", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "共 ${communities.size} 个小区，已选 ${selected.size} 个；只覆盖所选小区，未勾选的原样不动。",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.outline
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onSelectAll) { Text("全选", fontSize = 12.sp) }
                TextButton(onClick = onClearAll) { Text("清空选择", fontSize = 12.sp) }
            }
            HorizontalDivider()
            communities.forEach { (name, rows) ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onToggle(name) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = name in selected, onCheckedChange = { onToggle(name) })
                    Text(name, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                    Text("$rows 户", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
            }
            Spacer(Modifier.height(12.dp))
            Button(onClick = onImport, enabled = enabled && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text(if (selected.isEmpty()) "请先勾选小区" else "导入 ${selected.size} 个小区")
            }
        }
    }
}

@Composable
private fun ResultCard(result: ImportRecord, elapsedMs: Long, isOwe: Boolean) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(if (result.ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error),
                    contentAlignment = Alignment.Center
                ) {
                    Text(if (result.ok) "✓" else "!", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (result.ok) "导入成功" else "导入失败",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (result.ok) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error
                )
            }
            Spacer(Modifier.height(8.dp))
            if (!result.ok) {
                Text(result.message, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(6.dp))
            }
            KvRow(if (isOwe) "未缴户数" else "写入条数", String.format(Locale.CHINA, "%,d", result.count) + if (isOwe) " 户" else " 条")
            KvRow("小区", "${result.communities} 个")
            if (isOwe) KvRow("供暖季", result.seasonLabel.ifBlank { "-" })
            KvRow("工作表", result.sheetName.ifBlank { "-" })
            KvRow("用时", String.format(Locale.CHINA, "%.1f s", elapsedMs / 1000.0), last = true)
        }
    }
}

@Composable
private fun KvRow(k: String, v: String, last: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(k, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, modifier = Modifier.width(if (isElderLayout()) 128.dp else 78.dp))
        Text(v, fontSize = 11.sp)
    }
    if (!last) HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))
}

@Composable
private fun FileCardReadOnly(name: String, info: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("文件", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(name.ifBlank { "-" }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (info.isNotBlank()) Text(info, fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
        }
    }
}
