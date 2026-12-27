package com.example.a666.oa

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.data.ViolationDatabase
import com.example.a666.ui.Haptics
import com.example.a666.ui.lock.overlayAllowed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * OA 账号管理独立页（oa_user）。
 * 四字段：账号、密码、设备名称、设备号；密码 TokenCipher 加密后再随字段 Seal 入库。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OaAccountScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val dao = remember { ViolationDatabase.get(ctx).oaUserDao() }

    val rows by remember {
        dao.observeList().map { list ->
            list.map { OaAccountItem(it.id, it.account, it.deviceName, it.deviceNo, it.updatedAt) }
        }
    }.collectAsState(initial = emptyList())
    var account by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var deviceName by rememberSaveable { mutableStateOf("") }
    var deviceNo by rememberSaveable { mutableStateOf("") }
    var editingId by rememberSaveable { mutableStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<OaAccountItem?>(null) }
    var pendingDelete by remember { mutableStateOf<OaAccountItem?>(null) }

    LaunchedEffect(rows) {
        selected = OaAccountStore.currentItem(ctx)
    }

    fun clearInput() {
        account = ""; password = ""; deviceName = ""; deviceNo = ""; editingId = 0L
    }

    fun save() {
        if (busy) return
        val a = account.trim()
        val d = deviceNo.trim()
        if (a.isBlank() || password.isBlank() || d.isBlank()) {
            Toast.makeText(ctx, "账号、密码、设备号不能为空", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        scope.launch {
            val id = if (editingId > 0L) {
                val ok = OaAccountStore.update(ctx, editingId, a, password, deviceName, d)
                if (ok) editingId else 0L
            } else {
                OaAccountStore.save(ctx, a, password, deviceName, d)
            }
            busy = false
            if (id > 0L) {
                Haptics.confirm(view)
                Toast.makeText(ctx, if (editingId > 0L) "已保存修改" else "已录入并设为当前 OA 账号", Toast.LENGTH_SHORT).show()
                clearInput()
            } else {
                Haptics.reject(view)
                Toast.makeText(ctx, "保存失败，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 用当前输入重新登录一次 OA 并读一条打卡状态，专门用来验证「打卡报 401」到底是哪一环。 */
    fun testLogin() {
        if (busy) return
        val a = account.trim()
        val p = password
        if (a.isBlank() || p.isBlank()) {
            Toast.makeText(ctx, "先填账号和密码再测试", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        scope.launch {
            val msg = try {
                val session = OaSessionKeeper.session(a, p)
                val st = OaClient.status(session)
                val code = OaClient.errcode(st)
                if (code == "0") {
                    val member = OaClient.memberId(st)
                    if (member.isBlank()) "登录成功，但没取到 member_id"
                    else "登录成功，会话可用（member_id ${member.take(10)}…）"
                } else {
                    "登录成功但接口 errcode=$code：${OaClient.errmsg(st)}"
                }
            } catch (e: OaClient.SessionDeadException) {
                "登录后被判定未登录：${e.message}"
            } catch (e: Throwable) {
                e.message ?: e.toString()
            }
            busy = false
            Haptics.key(view)
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OA 账号管理") },
                navigationIcon = {
                    IconButton(onClick = { Haptics.key(view); nav.popBackStack() }) {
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(
                        if (editingId > 0L) "编辑 OA 账号 #$editingId" else "新增 OA 账号",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold
                    )
                    if (editingId > 0L) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "已把这条账号的原值填在下面：账号、密码、设备名称、设备号都能直接看到并改哪项改哪项；" +
                                "密码只在本机解密显示。改完点「保存修改」，不想改点「取消编辑」。",
                            fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                        )
                    }
                    Spacer(Modifier.height(10.dp))

                    OutlinedTextField(
                        value = account, onValueChange = { account = it },
                        label = { Text("账号") },
                        singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = password, onValueChange = { password = it },
                        label = { Text("密码") },
                        singleLine = true, enabled = !busy,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = deviceName, onValueChange = { deviceName = it },
                        label = { Text("设备名称") }, singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = deviceNo, onValueChange = { deviceNo = it },
                        label = { Text("设备号") }, singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { Haptics.key(view); save() }, enabled = !busy) {
                            if (busy) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if (editingId > 0L) "保存修改" else "录入")
                        }
                        if (editingId > 0L) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { Haptics.key(view); clearInput() }, enabled = !busy) {
                                Text("取消编辑")
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { Haptics.key(view); testLogin() },
                            enabled = !busy && account.isNotBlank() && password.isNotBlank()
                        ) { Text("测试登录") }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "「测试登录」会用上面填的账号密码重新建立一次 OA 会话并读一次打卡状态，" +
                            "打卡报 HTTP 401 时就点这里：能通过说明登录没问题，通不过就是账号/密码或在 OA 侧被踢下线。",
                        fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("选择当前 OA 账号", fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(6.dp))
                    ExposedDropdownMenuBox(
                        expanded = menuOpen && overlayAllowed(),
                        onExpandedChange = { menuOpen = it }
                    ) {
                        OutlinedTextField(
                            value = selected?.let { OaMask.account(it.account) } ?: "未选择账号",
                            onValueChange = {}, readOnly = true, singleLine = true,
                            label = { Text("当前账号", fontSize = 12.sp) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = menuOpen) },
                            modifier = Modifier.fillMaxWidth().menuAnchor()
                        )
                        ExposedDropdownMenu(
                            expanded = menuOpen && overlayAllowed(),
                            onDismissRequest = { menuOpen = false }
                        ) {
                            if (rows.isEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("还没有录入 OA 账号", fontSize = 13.sp) },
                                    onClick = { menuOpen = false }
                                )
                            }
                            rows.forEach { row ->
                                val isSelected = selected?.id == row.id
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(OaMask.account(row.account), fontSize = 14.sp)
                                                Text(
                                                    OaMask.DEVICE_HIDDEN,
                                                    fontSize = 10.sp, color = MaterialTheme.colorScheme.outline
                                                )
                                            }
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Default.Check, "当前",
                                                    modifier = Modifier.size(16.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            IconButton(
                                                onClick = {
                                                    Haptics.key(view)
                                                    editingId = row.id
                                                    // 编辑时把已保存的四项先填进输入框，改哪项改哪项；
                                                    // 密码存在本地加密字段里（TokenCipher），这里解出来填上，只在这台手机上可见
                                                    account = row.account
                                                    deviceName = row.deviceName
                                                    deviceNo = row.deviceNo
                                                    password = ""
                                                    menuOpen = false
                                                    scope.launch {
                                                        val p = OaAccountStore.passwordOf(ctx, row.id)
                                                        // 用户可能已经开始手动输入：只在还空着、且仍在编辑这一条时才回填
                                                        if (p.isNotEmpty() && password.isEmpty() && editingId == row.id) {
                                                            password = p
                                                        }
                                                    }
                                                }
                                            ) { Icon(Icons.Default.Edit, "编辑", modifier = Modifier.size(18.dp)) }
                                            IconButton(
                                                onClick = {
                                                    Haptics.key(view)
                                                    pendingDelete = row
                                                    menuOpen = false
                                                }
                                            ) { Icon(Icons.Default.Delete, "删除", modifier = Modifier.size(18.dp)) }
                                        }
                                    },
                                    onClick = {
                                        menuOpen = false
                                        scope.launch {
                                            OaAccountStore.select(ctx, row.id)
                                            selected = OaAccountStore.currentItem(ctx)
                                            Haptics.key(view)
                                            Toast.makeText(ctx, "已选择 ${OaMask.accountShort(row.account)}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (rows.isNotEmpty()) {
                Text(
                    "已录入 ${rows.size} 个账号；下拉里的删除只删本机记录，不影响 OA。",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    pendingDelete?.takeIf { overlayAllowed() }?.let { row ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除 OA 账号？") },
            text = { Text("只删除本机保存的 ${OaMask.accountShort(row.account)}，不会注销 OA 账号。") },
            confirmButton = {
                TextButton(onClick = {
                    Haptics.reject(view)
                    pendingDelete = null
                    scope.launch {
                        OaAccountStore.delete(ctx, row.id)
                        selected = OaAccountStore.currentItem(ctx)
                    }
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }
}
