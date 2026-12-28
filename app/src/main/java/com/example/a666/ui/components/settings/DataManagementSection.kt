package com.example.a666.ui.components.settings

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.room.withTransaction
import com.example.a666.data.AppDatabase
import com.example.a666.data.DbTarget
import com.example.a666.logic.WarmStatBuilder
import com.example.a666.logic.WhMaterializer
import com.example.a666.ui.components.ConfirmStepsDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.a666.ui.ha.Button
import com.example.a666.ui.ha.OutlinedButton

/**
 * 设置页「数据管理」区块。
 *
 * 1.9.10 起：**导入**（采暖用户信息表 / 往年欠费表）已经整体迁到首页「数据导入」页，
 * 这里只剩与本库自身结构相关的危险操作：数据库编辑 / 后台运行白名单 / 清空数据库 / 开始新的供暖季。
 */
@Composable
fun DataManagementSection(nav: NavHostController) {
    val ctx = LocalContext.current
    val dbTarget by DbTarget.active.collectAsStateWithLifecycle()
    val db = remember(dbTarget) { AppDatabase.get(ctx) }
    val scope = rememberCoroutineScope()

    var loading by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var seasonStep by remember { mutableIntStateOf(0) }
    var showClearStep by remember { mutableIntStateOf(0) }

    Text("数据管理", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 导入已迁走：这里只留一句指路，避免用户以为功能被删了
            Text(
                "采暖用户信息表与往年欠费表都已迁到首页「工具 · 导入中心」里，本页不再导入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline
            )

            OutlinedButton(
                onClick = { nav.navigate("database_edit") },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            ) { Text("数据库编辑") }

            // 息屏后继续查询：前台服务已内置，这一步把应用加入电池优化白名单（国产 ROM 还需在系统设置里允许后台运行）
            val powerManager = remember { ctx.getSystemService(PowerManager::class.java) }
            fun batteryFreeNow(): Boolean =
                runCatching { powerManager.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(false)

            var batteryFree by remember { mutableStateOf(batteryFreeNow()) }
            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) batteryFree = batteryFreeNow()
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            OutlinedButton(
                onClick = {
                    if (batteryFree) return@OutlinedButton
                    val direct = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${ctx.packageName}")
                    )
                    if (runCatching { ctx.startActivity(direct) }.isFailure) {
                        runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    }
                },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (batteryFree) "后台运行：已允许（息屏继续查询）" else "后台运行：允许息屏后继续查询") }

            Button(
                onClick = { showClearStep = 1 },
                enabled = !loading,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) { Text("清空数据库") }

            OutlinedButton(
                onClick = { seasonStep = 1 },
                enabled = !loading,
                modifier = Modifier.fillMaxWidth()
            ) { Text("开始新的供暖季 (危险操作)") }

            if (statusText.isNotBlank()) {
                Text(
                    statusText,
                    color = if (statusText.startsWith("失败") || statusText.startsWith("清空失败") ||
                        statusText.startsWith("换季失败")
                    ) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (loading) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("处理中…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }

    if (showClearStep > 0) {
        ConfirmStepsDialog(
            step = showClearStep, totalSteps = 2, title = "⚠️ 警告：清空数据库",
            messages = listOf(
                "确定要清空【${AppDatabase.aliasNow(ctx)}】这个库吗？" +
                    "将清空用户信息（含每户用暖记录与本季查询结论）、用暖率汇总；" +
                    "违规库、室温巡检、平台账号都不动。",
                "清空后将无法恢复，确定继续吗？"
            ),
            finalConfirmLabel = "确认清空", onDismiss = { showClearStep = 0 }, onAdvance = { showClearStep++ },
            onFinalConfirm = {
                showClearStep = 0
                scope.launch {
                    loading = true; statusText = "清空中..."
                    val alias = AppDatabase.aliasNow(ctx)
                    try {
                        withContext(Dispatchers.IO) {
                            val sqlite = db.openHelper.writableDatabase
                            db.runInTransaction {
                                AppDatabase.CLEARABLE_TABLES.forEach {
                                    sqlite.execSQL("DELETE FROM `$it`")
                                }
                            }
                        }
                        statusText = "已清空【$alias】；违规库、室温巡检库已保留"
                        WhMaterializer.invalidate(ctx)
                    } catch (e: Exception) {
                        statusText = "清空失败：${e.message}"
                    } finally { loading = false }
                }
            }
        )
    }

    if (seasonStep > 0) {
        ConfirmStepsDialog(
            step = seasonStep, totalSteps = 3, title = "⚠️ 警告：开始新的供暖季",
            messages = listOf(
                "确定进入新的供暖季？本季状态会重置为「未查询」。",
                "已记录的用暖结论整体前移一季：本季 → 上一季。",
                "此操作不可逆：最早一季（30 季前）的记录会被丢弃，本季查询备注与面积也会清空。确定继续吗？"
            ),
            finalConfirmLabel = "确认执行", onDismiss = { seasonStep = 0 }, onAdvance = { seasonStep++ },
            onFinalConfirm = {
                seasonStep = 0
                scope.launch {
                    loading = true; statusText = "正在执行换季..."
                    try {
                        db.withTransaction {
                            // 换季一次 SQL：状态码回「未查询」、用暖记录左移一位、本季台账承接为上年台账
                            db.userInfoDao().rolloverAllRaw()
                            // 用暖率汇总是按旧口径物化的，源数据已变，整表清掉等下次重建
                            db.warmStatDao().clearAll()
                        }
                        // 口径变了，重建用暖率汇总表
                        runCatching { WarmStatBuilder.rebuildAll(db) }
                        runCatching {
                            WhMaterializer.rebuildAllSummaries(ctx, db)
                            WhMaterializer.invalidate(ctx)
                        }
                        statusText = "换季成功！本季状态已重置为「未查询」。"
                    } catch (e: Exception) { statusText = "换季失败：${e.message}" } finally { loading = false }
                }
            }
        )
    }
}
