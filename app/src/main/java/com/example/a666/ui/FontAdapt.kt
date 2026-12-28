package com.example.a666.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity

/**
 * 系统字体是否被放大（老花眼用户常把系统「字体和显示大小」调到 1.5~2.0 倍）。
 *
 * 几个页面用了「一行两个按钮 / 一行标题 + 数值」这类等分宽度布局，字号翻倍后文字会被挤成竖排或被裁掉，
 * 这种时候要改成上下堆叠。默认阈值 1.15 倍：系统最小档（0.85~1.0）仍走原来的紧凑布局。
 *
 * 1.9.48（老花眼适配）：把「显示大小调到最大」也并入这一档。
 * 系统显示大小最大时，屏幕可用宽度会被压到 320dp 左右（普通手机 360~411dp），
 * 和字体放大一样会挤占横向空间，所以窄屏（<=340dp）同样按大字号档处理（轻让步：
 * 去固定高、允许换行、双列变单列）。
 */
@Composable
@ReadOnlyComposable
fun isLargeFont(threshold: Float = 1.15f): Boolean =
    LocalDensity.current.fontScale >= threshold || isNarrowScreen()

/** 显示大小最大带来的窄屏（普通手机 360~411dp；最大档约 320dp） */
@Composable
@ReadOnlyComposable
fun isNarrowScreen(): Boolean = LocalConfiguration.current.screenWidthDp <= 340

/**
 * 老花眼极限档：字体超大号（fontScale >= 1.5），或 字体大 + 显示大小最大。
 * 只有这一档才做「重排级」让步：多列行改两行卡、按钮竖排、三列变单列。
 */
@Composable
@ReadOnlyComposable
fun isElderLayout(): Boolean {
    val f = LocalDensity.current.fontScale
    return f >= 1.5f || (f >= 1.15f && isNarrowScreen())
}
