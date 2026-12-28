package com.example.a666.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import android.os.SystemClock
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.example.a666.logic.NetHeadlineRepository
import com.example.a666.ui.isElderLayout
import com.example.a666.ui.isLargeFont
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 卡片刷新周期（秒），倒计时也按它走 */
private val CYCLE_SECONDS: Int get() = com.example.a666.dev.DevCfg.i("heat.cycle_sec", 5).coerceIn(1, 60)

private val LABELS = listOf(
    "全网目标温度", "全网目标温度计算值", "全网目标温度修正值",
    "热源瞬时热量", "热源供水温度", "热源回水温度",
    "热源供水流量", "热源回水流量", "热源补水瞬时流量"
)

/**
 * 首页「热源」卡片：9 项全网 / 热源指标 + 更新时间 + 5 秒倒计时。
 *
 * 只在首页可见时刷新：切到别的页面或进后台，协程随 RESUMED 状态一起停，
 * 回来立刻补刷一次再重新计时——这样一天下来只有真正盯着首页的那段时间在打接口。
 * 取数失败时保留上一组值，右上角改成「刷新失败 · 重试中」，不让整张卡变空。
 */
@Composable
fun HeatCard(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val data by NetHeadlineRepository.ui.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)

    var left by remember { mutableIntStateOf(0) }        // 剩余整秒，只给文案用
    var progress by remember { mutableFloatStateOf(0f) } // 0..1 进度条，逐帧推进
    var status by remember { mutableStateOf(NetHeadlineRepository.Result.FAILED) }

    LaunchedEffect(resumed) {
        if (!resumed) {
            left = 0
            progress = 0f
            return@LaunchedEffect
        }
        while (isActive) {
            // 刷新阶段：进度条归零，文案显示「取数中 / 刷新中」
            left = 0
            progress = 0f
            // 刷新放到子协程里等，最多等 12 秒。底层 socket 已有超时，但数据库/Keystore
            // 偶发卡住时不归这里管；到点就先把界面切回倒计时，下一轮用 tryLock 再试，
            // 绝不让首页停在「刷新中…」一动不动。
            var finished = false
            val job = launch {
                try {
                    status = NetHeadlineRepository.refresh(ctx)
                } finally {
                    finished = true
                }
            }
            withTimeoutOrNull(12_000L) { job.join() }
            if (!finished) {
                job.cancel()
                status = NetHeadlineRepository.Result.FAILED
            }

            // 没配账号：不进倒计时、不打接口，5 秒后再看账号有没有补上（只查本地库）
            if (status == NetHeadlineRepository.Result.NO_ACCOUNT) {
                delay(CYCLE_SECONDS * 1000L)
                continue
            }

            // 拿到数据（或失败）后重新计时：按毫秒算，每帧画一次，进度条不会一秒一跳
            val start = SystemClock.uptimeMillis()
            while (isActive) {
                withFrameNanos { }
                val elapsed = SystemClock.uptimeMillis() - start
                progress = (elapsed.toFloat() / (CYCLE_SECONDS * 1000f)).coerceIn(0f, 1f)
                left = ((CYCLE_SECONDS * 1000L - elapsed + 999L) / 1000L)
                    .toInt().coerceIn(0, CYCLE_SECONDS)
                if (elapsed >= CYCLE_SECONDS * 1000L) break
            }
        }
    }

    // 没配账号就按「空卡」显示：不再展示上一次的旧值，避免和「未配置」文案打架
    val noAccount = status == NetHeadlineRepository.Result.NO_ACCOUNT
    val items = if (noAccount) null else data?.items
    val meta = when {
        noAccount -> "未配置全网账号 · 去设置录入"
        items == null && left == 0 -> "取数中…"
        items == null -> "未取到数据 · ${left}s 后重试"
        left == 0 -> "刷新中…"
        status == NetHeadlineRepository.Result.BUSY -> "上一轮刷新未返回 · ${left}s 后重试"
        status == NetHeadlineRepository.Result.FAILED -> "刷新失败 · ${left}s 后重试"
        else -> "更新于 ${data?.stamp ?: "--"} · ${left}s 后刷新"
    }

    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        // 1.9.42：卡片是叠在入口列表之上的一层，给一圈很淡的投影，
        // 让「卡片浮在上面、内容从底下过」的关系看得出来（2dp 只出柔边，不压黑边缘）。
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        // 系统字体放大（老花眼）时，3 列并排会把 9 个指标名挤到互相叠字，
        // 改成「一项一行、名字在左值在右」，横向不再需要争夺宽度。
        // 1.9.48：老花眼极限档再进一步，名字一行、数值另起一行（字号翻倍后左右并排仍放不下）。
        val bigFont = isLargeFont()
        val elder = isElderLayout()

        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("热源", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(6.dp))
                Text(
                    "实时",
                    fontSize = elderFont(9f, 11f),
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
                if (!bigFont) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        meta,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1
                    )
                }
            }
            if (bigFont) {
                Spacer(Modifier.height(4.dp))
                Text(meta, fontSize = elderFont(10f, 12f), color = MaterialTheme.colorScheme.outline)
            }

            Spacer(Modifier.height(11.dp))

            if (bigFont) {
                for (i in 0 until 9) {
                    if (elder) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Text(
                                LABELS[i],
                                fontSize = elderFont(10f, 12f),
                                color = MaterialTheme.colorScheme.outline
                            )
                            Text(
                                items?.getOrNull(i)?.second ?: "--",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                LABELS[i],
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.outline,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                items?.getOrNull(i)?.second ?: "--",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            } else {
                // 3 × 3 指标
                for (r in 0 until 3) {
                    Row(Modifier.fillMaxWidth()) {
                        for (c in 0 until 3) {
                            val i = r * 3 + c
                            Column(Modifier.weight(1f)) {
                                Text(
                                    LABELS[i],
                                    fontSize = 9.5.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    items?.getOrNull(i)?.second ?: "--",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    if (r < 2) Spacer(Modifier.height(9.dp))
                }
            }

            Spacer(Modifier.height(12.dp))

            // 倒计时进度条：按帧推进（毫秒级），不再一秒跳一大格
            val fraction = if (status == NetHeadlineRepository.Result.NO_ACCOUNT) 0f else progress
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.18f))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}
