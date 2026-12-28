package com.example.a666.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.example.a666.oa.OaAccountCard
import com.example.a666.oa.OaAccountItem
import com.example.a666.oa.OaAccountStore

/**
 * OA 页（实验室 → OA，开发者及以上）。
 *
 * 三件事排在一页里：
 *  1. OA 账号管理（原来的 OA 打卡账号页）；
 *  2. 自动打卡（原来的 OA 打卡主页面，账号只读，不再提供管理入口）；
 *  3. 自动报外出单（四个模板 + 总开关，到填报时间段自动提交外出单）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OaHomeScreen(nav: NavHostController) {
    val ctx = LocalContext.current
    // 当前 OA 登录账号（脱敏，只读）——放在页面最下方
    var account by remember { mutableStateOf<OaAccountItem?>(null) }

    LaunchedEffect(Unit) { account = OaAccountStore.currentItem(ctx) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OA", fontWeight = FontWeight.Bold) },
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
            Modifier
                .padding(pad)
                .fillMaxSize()
                .padding(horizontal = 12.dp)
                // 系统字体放大时内容会超出一屏，整页可上下滑动
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(shape = RoundedCornerShape(16.dp)) {
                Column {
                    OaRow("OA 账号管理", "多账号 · 密码本机加密 · 区分打卡设备") {
                        nav.navigate("dev_oa_accounts")
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    // 后台保活向导：和打卡相关的开关都在这里，入口紧跟账号管理，日常最容易找到
                    OaRow("后台保活向导", "系统开关自检 · 定时核对补跑 · 高权限/高代价保活") {
                        nav.navigate("bg_guide")
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    OaRow("自动打卡", "四固定时段 · 三电子围栏 · 与外出单共用登录会话") {
                        nav.navigate("dev_oa")
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    OaRow("自动报外出单", "四模板 · 工作日按时段自动提交（节假日跳过）") {
                        nav.navigate("dev_oa_outing")
                    }
                }
            }

            OaAccountCard(account)
        }
    }
}

@Composable
private fun OaRow(title: String, sub: String, onClick: () -> Unit) {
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
