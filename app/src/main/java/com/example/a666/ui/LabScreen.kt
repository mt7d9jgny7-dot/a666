package com.example.a666.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseStore

/**
 * 实验室（内测及以上）。
 *
 * 原来挂在「开发者模式」页里的四个工具挪到这里：
 *  - 数据库查看器 / 自动化脚本 / 位置模拟：内测及以上；
 *  - OA 自动打卡：开发者 / 所有者。
 *
 * 每个工具仍然有自己的 [LicenseFeature] 路由门禁，这里只做入口显隐。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    val license by LicenseStore.state.collectAsState()
    val level = license.level

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("实验室", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
            )
        },
        containerColor = androidx.compose.ui.graphics.Color.Transparent
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                // 系统字体放大时内容会超出一屏，整页可上下滑动
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("实验功能", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "这些工具会直接读库、改系统状态或跑后台任务，只在测试环境使用。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Card(shape = RoundedCornerShape(16.dp)) {
                Column {
                    if (AccessPolicy.allows(level, LicenseFeature.LAB_DB)) {
                        LabRow("数据库查看器", "8 个库 · 原始密文 / 解密明文 · 严格只读") {
                            nav.navigate("dev_db")
                        }
                    }
                    if (AccessPolicy.allows(level, LicenseFeature.LAB_SCRIPT)) {
                        if (AccessPolicy.allows(level, LicenseFeature.LAB_DB)) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                        LabRow("自动化脚本", "自写 DSL · 定时触发 · 后台常驻运行") {
                            nav.navigate("dev_script")
                        }
                    }
                    if (AccessPolicy.allows(level, LicenseFeature.LAB_MOCK)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        LabRow("位置模拟", "WGS-84 · 三 provider 注入 · 悬浮微调按钮") {
                            nav.navigate("dev_mock")
                        }
                    }
                    // 值班室：纯文字放置增量游戏，地图/怪物全部读本机用户库（小区=大地图、大楼=小地图、户=关卡）
                    if (AccessPolicy.allows(level, LicenseFeature.LAB_GAME)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        LabRow("值班室 · 管网征途", "纯文字冒险 · 小区大地图 / 大楼小地图 / 一户一关 · 离线挂机") {
                            nav.navigate("dev_game")
                        }
                    }
                    if (AccessPolicy.allows(level, LicenseFeature.LAB_OA) &&
                        com.example.a666.oa.OaDeviceCode.allowed(ctx)
                    ) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        LabRow("OA", "账号管理 · 自动打卡 · 自动报外出单") {
                            nav.navigate("dev_oa_home")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabRow(title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.outline)
        }
        Text("进入", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
    }
}
