package com.example.a666.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.a666.PrefsManager
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore
import com.example.a666.security.AppLock
import com.example.a666.ui.components.settings.BackgroundSettingsSection
import com.example.a666.ui.components.settings.DataManagementSection
import com.example.a666.ui.components.settings.LicenseEntry
import com.example.a666.ui.components.settings.WarmRankSettingsSection
import com.example.a666.ui.onboard.OnboardPrefs
import kotlin.math.roundToInt
import com.example.a666.ui.ha.IconButton

/**
 * 设置页。
 *
 * 1.9.10：用户库切换（heating.db ↔ all_heating.db）随扫描库一起下线，
 * 「导入初始数据」也已迁到首页「数据导入」页，本页只剩密码 / 授权 / 数据管理（清空、换季等）/ 显示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    nav: NavHostController,
    prefs: PrefsManager
) {
    val scrollState = rememberScrollState()
    val context = LocalContext.current
    val license by LicenseStore.state.collectAsStateWithLifecycle()
    val level = license.level

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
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
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 设置密码（独立页面）：密码保护开关 / 修改密码 / 生物识别 / 锁定方式
            SecurityEntry { nav.navigate("security") }

            HorizontalDivider()

            // 授权 / 导入 Key / 导出加密申请文件：所有级别都能看、都能导入或更换
            LicenseEntry()

            HorizontalDivider()

            DataManagementSection(nav)

            HorizontalDivider()

            WarmRankSettingsSection(prefs)

            HorizontalDivider()

            // 显示设置入口（独立页面）
            DisplaySettingsEntry(prefs) { nav.navigate("display_settings") }

            HorizontalDivider()

            // 背景图：留在设置页原位置，不属于配色设置
            BackgroundSettingsSection(prefs)

            // Token 库（专业及以上）：从主页工具区移入设置页
            if (AccessPolicy.allows(level, LicenseFeature.TOKEN_VAULT)) {
                HorizontalDivider()
                PlatformAccountEntry(
                    title = "Token 库",
                    summary = "手工录入 Token，加密保存"
                ) { nav.navigate("token_vault") }
            }

            // 后台保活向导（内测及以上）：从主页移入设置页（OA 页里还有第二个入口）
            if (AccessPolicy.allows(level, LicenseFeature.BG_GUIDE)) {
                HorizontalDivider()
                PlatformAccountEntry(
                    title = "后台保活向导",
                    summary = "系统开关自检 · 定时核对补跑 · 高权限/高代价保活"
                ) { nav.navigate("bg_guide") }
            }

            // 首次使用向导：只在「还没走完」或「当初是右上跳过走的」时显示。
            // 正常走完一次后，本页不再挂这个入口，避免配好的用户每次都看到。
            if (!OnboardPrefs.done(context) || OnboardPrefs.skipped(context)) {
                HorizontalDivider()
                PlatformAccountEntry(
                    title = "首次使用向导",
                    summary = buildString {
                        append("按当前状态重新检查授权、初始数据")
                        if (AccessPolicy.allows(level, LicenseFeature.PLATFORM_ACCOUNTS)) append("、平台账号")
                        if (AccessPolicy.allows(level, LicenseFeature.LAB_OA)) append("、OA 账号")
                    }
                ) { nav.navigate("onboard") }
            }

            // 平台账号管理（最下方）：标准及以上显示
            if (AccessPolicy.allows(level, LicenseFeature.PLATFORM_ACCOUNTS)) {
                HorizontalDivider()
                PlatformAccountEntry { nav.navigate("platform_accounts") }
            }

            // 崩溃记录（开发者及以上）：只有真留下过崩溃栈才显示；没记录时整条不出现
            // （每次重组现读一次文件，只是 exists + length，清空后返回本页立即消失）
            if (AccessPolicy.allows(level, LicenseFeature.DEV_MODE) &&
                com.example.a666.security.CrashLog.has(context)
            ) {
                HorizontalDivider()
                PlatformAccountEntry(title = "崩溃记录", summary = crashSummary(context)) { nav.navigate("crash_log") }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

/** 设置页 → 设置密码 的入口行（放最上方） */
@Composable
private fun SecurityEntry(onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("设置密码", fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (AppLock.hasPassword) "已开启 · 打开应用需要 6 位密码"
                    else "未开启 · 点此开启密码保护",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, "",
                tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** 设置页 → 普通入口行（标题 + 一行说明 + 箭头）：平台账号管理 / 崩溃记录共用 */
@Composable
private fun PlatformAccountEntry(
    title: String = "平台账号管理",
    summary: String = "录入并选择「智慧供热管理」「全网平衡」平台的登录账号，密码加密存储",
    onClick: () -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    summary,
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, "",
                tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** 崩溃记录入口的副标题：有记录就直接说出来，没记录也讲清这页是干什么的 */
private fun crashSummary(ctx: android.content.Context): String =
    if (com.example.a666.security.CrashLog.has(ctx)) "有一次闪退记录 · 点此查看崩溃栈"
    else "最近没有闪退 · 闪退的栈会显示在这里"

@Composable
private fun DisplaySettingsEntry(prefs: PrefsManager, onClick: () -> Unit) {
    val onCount = PrefsManager.StateColorKey.values().count { prefs.specOf(it).enabled }
    val summary = if (!prefs.displayMasterEnabled) "总开关已关闭 · 使用默认配色"
    else "六状态配色 · 已启用 $onCount / 6 套"

    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("显示设置", fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Text(summary, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, "",
                tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp)
            )
        }
    }
}
