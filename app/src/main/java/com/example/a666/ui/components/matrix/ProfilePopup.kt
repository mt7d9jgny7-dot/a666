package com.example.a666.ui.components.matrix

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.example.a666.data.entity.UserProfile
import com.example.a666.ui.UserCard
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.lock.overlayAllowed

/**
 * 长按格子的用户详情弹窗。
 *
 * 卡片尺寸定死：宽 = 屏幕宽，高 = 屏幕高的 1/4，位置在屏幕正中。
 * 内容（尤其是违规记录很多时）超出高度就在卡片内部滚动，卡片本身不再变大。
 */
@Composable
fun ProfilePopup(
    profile: UserProfile,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onMarkViolation: () -> Unit,
    /** 非空才画「稽查上报」按钮：由调用方按授权级别决定，级别不足时按钮不出现（不提示门槛） */
    onAuditReport: (() -> Unit)? = null
) {
    // Popup 是独立窗口，会画在密码锁上面：锁着的时候干脆不挂
    if (!overlayAllowed()) return

    val ctx = LocalContext.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.dp
    // 老花眼档：固定 1/4 屏高只剩 3~4 行字，改成 4/5 屏高、左右留边，卡片内部仍可滚动
    val elder = isElderLayout()
    val cardHeight = if (elder) screenHeightDp * 0.8f else screenHeightDp / 4

    Popup(onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)).clickable { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (elder) 0.94f else 1f)
                    .height(cardHeight)
                    .clickable(enabled = false) {}
            ) {
                UserCard(
                    profile = profile,
                    fixedHeight = cardHeight,
                    onCopy = {
                        onCopy()
                        Toast.makeText(ctx, "已复制卡号", Toast.LENGTH_SHORT).show()
                    },
                    onMarkViolation = {
                        onMarkViolation()
                        Toast.makeText(ctx, "已记录违规", Toast.LENGTH_SHORT).show()
                    },
                    onAuditReport = onAuditReport?.let { cb ->
                        {
                            onDismiss()
                            cb()
                        }
                    }
                )
            }
        }
    }
}
