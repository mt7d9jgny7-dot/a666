package com.example.a666.dev

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.data.DbEncryptor
import com.example.a666.data.DbKey
import com.example.a666.data.wh.WhCrypto
import com.example.a666.ui.ha.hapticPress
import com.example.a666.ui.lock.overlayAllowed
import com.example.a666.ui.ha.IconButton
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.isElderLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File

/**
 * 数据库查看器：**严格只读**。
 *
 *  - 只以 OPEN_READONLY 打开，物理上写不进去；
 *  - 没有任何编辑 / 导出 / 复制入口，文本不可选中（长按不会弹复制菜单）；
 *  - 能看所有库、所有表；
 *  - 「原始密文」看落盘原值，「解密明文」按字段级加密规则解一页（50 行），不会整表解。
 *
 * 界面上不出现 .db 文件名，只用中文别称。
 */
private data class DbEntry(val label: String, val fileName: String)

private val DBS = listOf(
    DbEntry("用户库", "heating.db"),
    DbEntry("违规记录库", "violation.db"),
    DbEntry("Token 库（独立）", "user_token_all.db"),
    DbEntry("室温表库", "quanwang_rtis.db"),
    DbEntry("矩阵缓存", "wh_heating.db"),
    DbEntry("全网小区快照", "all_rezhan.db"),
    DbEntry("应用密码库", "us.db")
)

private data class DbPage(
    val columns: List<String>,
    val rows: List<List<String>>,
    val total: Int,
    val offset: Int,
    val error: String = ""
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevDbScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    var dbIndex by remember { mutableIntStateOf(0) }
    var tables by remember { mutableStateOf(listOf<String>()) }
    var table by remember { mutableStateOf("") }
    var decrypted by remember { mutableStateOf(false) }
    var offset by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf(DbPage(emptyList(), emptyList(), 0, 0, "读取中…")) }
    var dbMenu by remember { mutableStateOf(false) }
    var tableMenu by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    // 表头与所有数据行共用同一个横向滚动状态：滑任意一行，整张表一起跟着动
    val hScroll = rememberScrollState()

    val db = DBS[dbIndex]

    // 换表 / 换库时把横向位置归零，避免看到一半的新表
    LaunchedEffect(dbIndex, table) { hScroll.scrollTo(0) }

    // 切库：重置表与页码，拉表清单
    LaunchedEffect(dbIndex, reloadTick) {
        offset = 0
        page = DbPage(emptyList(), emptyList(), 0, 0, "读取中…")
        tables = withContext(Dispatchers.IO) { listTables(ctx, db.fileName) }
        table = tables.firstOrNull().orEmpty()
    }

    // 取一页
    LaunchedEffect(dbIndex, table, decrypted, offset, reloadTick) {
        if (table.isBlank()) {
            page = DbPage(emptyList(), emptyList(), 0, offset, "这个库里没有可显示的表")
            return@LaunchedEffect
        }
        page = withContext(Dispatchers.IO) { readPage(ctx, db.fileName, table, offset, decrypted) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("数据库查看器", fontWeight = FontWeight.Bold) },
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
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp)) {
            // 系统字体放大（老花眼）时顶部的库/表选择区会吃掉表格高度：限高并可自身滚动，
            // 表格区与分页按钮始终留在屏幕内。
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
            ) {
            Text(
                "只读 · 仅可查看，不能修改、导出或复制",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    Selector("数据库：${db.label}", enabled = true) { dbMenu = true }
                    DropdownMenu(expanded = dbMenu && overlayAllowed(), onDismissRequest = { dbMenu = false }) {
                        DBS.forEachIndexed { i, e ->
                            DropdownMenuItem(text = { Text(e.label) }, onClick = { dbIndex = i; dbMenu = false })
                        }
                    }
                }
                Box(Modifier.weight(1f)) {
                    Selector("数据表：${table.ifBlank { "—" }}", enabled = tables.isNotEmpty()) { tableMenu = true }
                    DropdownMenu(expanded = tableMenu && overlayAllowed(), onDismissRequest = { tableMenu = false }) {
                        tables.forEach { t ->
                            DropdownMenuItem(text = { Text(t) }, onClick = { table = t; offset = 0; tableMenu = false })
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(3.dp)
            ) {
                Seg("原始密文", !decrypted, Modifier.weight(1f)) { decrypted = false }
                Seg("解密明文", decrypted, Modifier.weight(1f)) { decrypted = true }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                "共 ${page.total} 行 · 第 ${if (page.total == 0) 0 else page.offset + 1}–${minOf(page.offset + page.rows.size, page.total)} 行",
                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
            )
            }

            if (page.error.isNotBlank()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text(page.error, fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                }
            } else {
                // 表头
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(hScroll)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                ) {
                    page.columns.forEach { c ->
                        Text(c, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            // 老花眼档：单元格列宽随字号加宽（表格本身可横向滚动），并允许折两行
                            maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(if (isElderLayout()) 190.dp else 112.dp).padding(horizontal = 6.dp))
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(page.rows.size) { i ->
                        val r = page.rows[i]
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(hScroll)
                                .background(
                                    if (i % 2 == 1) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.16f)
                                    else Color.Transparent
                                )
                                .padding(vertical = 7.dp)
                        ) {
                            page.columns.indices.forEach { ci ->
                                Text(
                                    r.getOrElse(ci) { "" },
                                    fontSize = 10.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (decrypted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(if (isElderLayout()) 190.dp else 112.dp).padding(horizontal = 6.dp)
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { offset = (offset - 50).coerceAtLeast(0) },
                    enabled = page.offset > 0
                ) { Text("上一页", fontSize = 12.sp) }
                TextButton(
                    onClick = { offset += 50 },
                    enabled = page.offset + page.rows.size < page.total
                ) { Text("下一页", fontSize = 12.sp) }
                Spacer(Modifier.weight(1f))
                Text("每页最多 50 行", fontSize = 10.sp, color = MaterialTheme.colorScheme.outline)
            }

            Text(
                "解密视图按页解密，单页最多 50 行；只读模式下无法复制任何单元格。",
                fontSize = 9.5.sp, color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
            )
        }
    }
}

@Composable
private fun Selector(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .hapticPress().clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, fontSize = 12.sp, maxLines = if (isElderLayout()) 2 else 1, overflow = TextOverflow.Ellipsis,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                modifier = Modifier.weight(1f)
            )
            Icon(
                Icons.Filled.ArrowDropDown, null,
                tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun RowScope.Seg(text: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(17.dp))
            .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent)
            .hapticPress().clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = 12.sp,
            // 深色模式下 primary 是浅蓝，写死白色会糊在一起，用 onPrimary 才在两种模式都清楚
            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

// ── 读取实现（全在 IO 线程）────────────────────────────────────

private fun dbFile(ctx: Context, name: String): File = ctx.getDatabasePath(name)

private fun listTables(ctx: Context, name: String): List<String> {
    return try {
        DbEncryptor.loadLibrary()
        val f = dbFile(ctx, name)
        if (!f.exists() || f.length() == 0L) emptyList()
        else {
            val key = DbKey.forDatabase(ctx, name)
            val db = SQLiteDatabase.openDatabase(f.absolutePath, key, null, SQLiteDatabase.OPEN_READONLY, null)
            try {
                val out = ArrayList<String>()
                db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' " +
                        "AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'android_%' AND name NOT LIKE 'room_%' " +
                        "ORDER BY name", null
                ).use { c ->
                    while (c.moveToNext()) out.add(c.getString(0))
                }
                out
            } finally {
                db.close()
            }
        }
    } catch (e: Exception) {
        emptyList()
    }
}

private fun readPage(ctx: Context, name: String, table: String, offset: Int, decrypt: Boolean): DbPage {
    return try {
        DbEncryptor.loadLibrary()
        val f = dbFile(ctx, name)
        if (!f.exists() || f.length() == 0L) {
            DbPage(emptyList(), emptyList(), 0, offset, "库文件不存在或为空")
        } else {
            val key = DbKey.forDatabase(ctx, name)
            val db = SQLiteDatabase.openDatabase(f.absolutePath, key, null, SQLiteDatabase.OPEN_READONLY, null)
            try {
                val total = db.rawQuery("SELECT COUNT(*) FROM `$table`", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
                val rows = ArrayList<List<String>>()
                val cols = ArrayList<String>()
                db.rawQuery("SELECT * FROM `$table` LIMIT 50 OFFSET $offset", null).use { c ->
                    cols.addAll(c.columnNames)
                    while (c.moveToNext()) {
                        val line = ArrayList<String>(cols.size)
                        for (i in cols.indices) {
                            val v = runCatching { c.getString(i) }.getOrNull()
                            line.add(if (decrypt && v != null) decryptCell(v) else (v ?: "NULL"))
                        }
                        rows.add(line)
                    }
                }
                DbPage(cols, rows, total, offset)
            } finally {
                db.close()
            }
        }
    } catch (e: Exception) {
        DbPage(emptyList(), emptyList(), 0, offset, "读取失败：${e.javaClass.simpleName}")
    }
}

/** 带 v1:/v2: 前缀的按字段级密钥解，其余原样返回 */
private fun decryptCell(v: String): String =
    if (WhCrypto.SEALED_PREFIXES.any { v.startsWith(it) }) {
        runCatching { WhCrypto.dec(v) }.getOrDefault("‹解密失败›")
    } else v

