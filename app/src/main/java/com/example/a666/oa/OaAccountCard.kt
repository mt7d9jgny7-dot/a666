package com.example.a666.oa

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.isElderLayout

/**
 * 「登录账号」卡片：OA 三个页面（自动打卡 / 自动报外出单 / OA 主页面）共用同一块。
 *
 * 只显示脱敏账号（`gao********`）与「设备名称、设备号已隐藏」；账号本身只读，
 * 新增或修改一律去「OA → OA 账号管理」。抽成公共组件是为了三处文案、字号、间距完全一致，
 * 以后要改只改这一处。
 */
@Composable
fun OaAccountCard(account: OaAccountItem?, modifier: Modifier = Modifier) {
    val elder = isElderLayout()
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("登录账号", fontSize = elderFont(12f, 12f), color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        account?.let { OaMask.account(it.account) } ?: "未选择 OA 账号",
                        fontSize = 15.sp, fontWeight = FontWeight.Bold
                    )
                    if (account != null) {
                        Text(
                            OaMask.DEVICE_HIDDEN,
                            fontSize = elderFont(11f, 12f), color = MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }
            Text(
                "账号只读；新增或修改请到「OA → OA 账号管理」。",
                fontSize = if (elder) 12.sp else 10.5.sp, color = MaterialTheme.colorScheme.outline
            )
        }
    }
}
