package com.example.a666.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.data.TokenVaultStore
import com.example.a666.data.UserTokenDatabase
import com.example.a666.data.entity.TokenEntity
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.logic.TokenProbe
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.a666.ui.components.tokenvault.TokenRow
import kotlinx.coroutines.launch
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.TextButton
import com.example.a666.ui.ha.OutlinedButton
import com.example.a666.ui.ha.IconButton

/**
 * Token 库（首页 → 工具区进入）。
 *
 * 抓包导入链路已下线，现在只有一种录入方式：手工粘贴 / 输入 32 位 Token，可填备注名。
 * 保存前先打一次接口验活：**已失效的直接拒收**；网络异常导致探不明的照收，标记为「未检测」，
 * 之后还能在列表里手动「检测」。
 *
 * 1.6.1 起库文件是独立的 `user_token_all.db`，不再读写 violation.db。
 * 库里存的密文有两层：TokenCipher（Keystore AES-GCM）+ 独立库的字段级加密（[com.example.a666.data.Seal]），
 * 明文 token 从不落库；列表只显示「前 4 + 后 4」的掩码。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TokenVaultScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { UserTokenDatabase.get(ctx).tokenVaultDao() }
    val rows by dao.observeAll().collectAsState(initial = emptyList())

    var input by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var checkingAll by remember { mutableStateOf(false) }
    var busyId by remember { mutableLongStateOf(-1L) }

    // 抓包文件导入是开发者及以上才有的入口（Token 库本身专业起）
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val canImportFile = AccessPolicy.allows(license.level, LicenseFeature.TOKEN_FILE_IMPORT)

    fun toast(text: String) = Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()

    fun pasteFromClipboard(): String? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = runCatching {
            cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
        }.getOrNull()?.trim().orEmpty()
        return text.ifBlank { null }
    }

    fun save() {
        val token = input.filterNot { it.isWhitespace() }.uppercase()
        when {
            token.isEmpty() -> { toast("请先输入或粘贴 Token"); return }
            token.length != 32 -> { toast("Token 应为 32 位，当前 ${token.length} 位"); return }
        }
        scope.launch {
            saving = true
            try {
                val now = System.currentTimeMillis()
                when (val status = TokenProbe.check(token)) {
                    TokenProbe.Status.DEAD -> toast("Token 已失效，未保存")
                    else -> {
                        val alive = status == TokenProbe.Status.OK
                        when (val r = TokenVaultStore.add(
                            context = ctx,
                            token = token,
                            signTime = now,                      // 手工录入：添加时间即排序依据
                            timeSource = "录入时间",
                            source = "手工录入",
                            note = note.trim(),
                            aliveStatus = if (alive) TokenEntity.ALIVE_OK else TokenEntity.ALIVE_UNKNOWN,
                            lastCheckAt = if (alive) now else 0L
                        )) {
                            is TokenVaultStore.AddResult.Added -> {
                                input = ""
                                note = ""
                                toast(if (alive) "已验证有效，已加密保存" else "没能验活（网络异常），已保存为「未检测」")
                            }
                            TokenVaultStore.AddResult.Duplicate -> toast("这条 Token 已经在库里了")
                            TokenVaultStore.AddResult.EncryptFailed -> toast("保存失败，请重试")
                        }
                    }
                }
            } finally {
                saving = false
            }
        }
    }

    fun checkAll() {
        val snapshot = rows
        scope.launch {
            checkingAll = true
            var okCount = 0
            var deadCount = 0
            var unknown = 0
            try {
                snapshot.forEach { row ->
                    when (TokenVaultStore.probeOnly(ctx, row.id)) {
                        TokenProbe.Status.OK -> {
                            TokenVaultStore.markAlive(ctx, row.id)
                            okCount++
                        }
                        TokenProbe.Status.DEAD -> {
                            TokenVaultStore.delete(ctx, row.id)
                            deadCount++
                        }
                        TokenProbe.Status.UNKNOWN -> unknown++
                    }
                }
                val msg = "有效 $okCount 条" +
                    if (deadCount > 0) " · 已删失效 $deadCount 条" else "" +
                    if (unknown > 0) " · 未探明 $unknown 条" else ""
                toast(msg)
            } finally {
                checkingAll = false
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Token 库") },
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
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                // 系统字体放大（老花眼）时录入卡片会占满一屏：整页可上下滑动，列表随页面一起滚
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {

            // ───── 手动录入 ─────
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Token 值", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("粘贴或输入 32 位 Token", fontSize = 12.sp) },
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        ),
                        singleLine = false,
                        maxLines = 3,
                        visualTransformation = TokenMask
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("备注（可选），如「一号票」", fontSize = 12.sp) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        OutlinedButton(
                            onClick = {
                                val text = pasteFromClipboard()
                                if (text == null) toast("剪贴板是空的") else input = text
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("粘贴", fontSize = 12.sp) }

                        OutlinedButton(
                            onClick = { input = ""; note = "" },
                            modifier = Modifier.weight(1f)
                        ) { Text("清空", fontSize = 12.sp) }

                        Button(
                            onClick = { save() },
                            enabled = !saving,
                            modifier = Modifier.weight(1f)
                        ) { Text(if (saving) "验活中…" else "保存", fontSize = 12.sp) }
                    }
                }
            }

            // ───── 从抓包文件导入（开发者及以上） ─────
            if (canImportFile) {
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("从抓包文件导入", fontSize = 14.sp)
                            Text(
                                "支持 .har / .json / .txt / .log / .hcy / .zip；先预览再入库。" +
                                    "微信 / QQ 里直接「分享到缴费查询」也会进这一页。",
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        OutlinedButton(
                            onClick = { nav.navigate("token_file_import") { launchSingleTop = true } }
                        ) { Text("选文件", fontSize = 12.sp) }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已保存 ${rows.size} 条",
                    fontSize = 10.5.sp,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { checkAll() }, enabled = !checkingAll && rows.isNotEmpty()) {
                    Text(if (checkingAll) "检测中…" else "全部检测", fontSize = 11.sp)
                }
            }

            if (rows.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text("还没有录入 Token", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                }
            } else {
                // 外层已可滚，这里顺序排列（不再是独立 LazyColumn）
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { row ->
                        TokenRow(
                            row = row,
                            busy = busyId == row.id,
                            onCheck = {
                                busyId = row.id
                                scope.launch {
                                    val status = TokenVaultStore.probeAndUpdate(ctx, row.id)
                                    busyId = -1L
                                    toast(
                                        when (status) {
                                            TokenProbe.Status.OK -> "有效"
                                            TokenProbe.Status.DEAD -> "已失效"
                                            TokenProbe.Status.UNKNOWN -> "没探出来（网络或接口异常）"
                                        }
                                    )
                                }
                            },
                            onCopy = {
                                scope.launch {
                                    val plain = TokenVaultStore.plainOf(row)
                                    if (plain == null) {
                                        toast("解密失败，无法复制")
                                    } else {
                                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("token", plain))
                                        // 复制不算一次使用：次数口径是「每发一次接口请求 +1」
                                        toast("已复制到剪贴板")
                                    }
                                }
                            },
                            onDelete = {
                                scope.launch {
                                    TokenVaultStore.delete(ctx, row.id)
                                    toast("已删除")
                                }
                            }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

/**
 * 输入时打码：保留前 4 / 后 4 位，中间按长度一对一换成「•」。
 * 长度不变，所以光标映射可以安全地直接用 Identity（不做长度变化的映射，避免越界闪退）。
 */
private object TokenMask : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        if (s.length <= 8) return TransformedText(text, OffsetMapping.Identity)
        val masked = buildString {
            append(s.take(4))
            repeat(s.length - 8) { append('•') }
            append(s.takeLast(4))
        }
        return TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
    }
}


