package com.example.a666.ui.components.matrix

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.logic.RankBuilding
import com.example.a666.ui.components.elderFont
import com.example.a666.ui.components.elderMaxLines
import com.example.a666.ui.components.elderOverflow
import com.example.a666.ui.isElderLayout
import java.util.Locale

/**
 * 用暖率排行区的卡片：顶部概览、前三名、4 名以后的排行行、不参与排名、图例。
 * 颜色和数字格式统一取 WarmRankPalette，这里只搭版式。
 *
 * 1.9.48（老花眼适配）：普通档版式原样保留；isElderLayout() 时切 T3 版式——
 * 前三名三列并排改 1 列、7 列的排行行改三行卡、概览左右两栏改上下堆叠、小标注抬到 >=11sp。
 */

private val CurText: Color @Composable get() = WarmRankPalette.CurText
private val CurBar: Color @Composable get() = WarmRankPalette.CurBar
private val LastBar: Color @Composable get() = WarmRankPalette.LastBar
private val LastText: Color @Composable get() = WarmRankPalette.LastText
private val TitleColor: Color @Composable get() = WarmRankPalette.TitleColor
private val SubColor: Color @Composable get() = WarmRankPalette.SubColor
private val BodyColor: Color @Composable get() = WarmRankPalette.BodyColor
private val HeroTop = WarmRankPalette.HeroTop
private val HeroBottom = WarmRankPalette.HeroBottom
private val HeroGreen = WarmRankPalette.HeroGreen
private val HeroSub = WarmRankPalette.HeroSub
private val MedalGold: Color @Composable get() = WarmRankPalette.MedalGold
private val MedalSilver: Color @Composable get() = WarmRankPalette.MedalSilver
private val MedalBronze: Color @Composable get() = WarmRankPalette.MedalBronze

private fun fmtRate(v: Float): String = WarmRankPalette.fmtRate(v)
private fun fmtDelta(v: Float): String = WarmRankPalette.fmtDelta(v)
@Composable
@ReadOnlyComposable
private fun deltaColor(v: Float): Color = WarmRankPalette.deltaColor(v)
private fun shortName(community: String, building: String) = WarmRankPalette.shortName(community, building)

/** 与上年差值的小胶囊（概览卡、前三名共用） */
@Composable
private fun DeltaPill(d: Float) {
    val pillColor = if (d > 0.001f) Color(0xFFFF9A90) else if (d < -0.001f) Color(0xFF8CC4F5) else HeroSub
    val pillBg = when {
        d > 0.001f -> Color(0x33FF9A90)
        d < -0.001f -> Color(0x298CC4F5)
        else -> Color(0x22B9CBE0)
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(pillBg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        val text = when {
            d > 0.001f -> String.format(Locale.US, "▲ %.2f 个百分点", d)
            d < -0.001f -> String.format(Locale.US, "▼ %.2f 个百分点", -d)
            else -> "持平"
        }
        Text(text, fontSize = elderFont(9f, 11f), fontWeight = FontWeight.Bold, color = pillColor)
    }
}

/** 小区概览：栋数、户数、商业户数、今年/上年用暖率与差值 */
@Composable
internal fun HeroCard(
    community: String,
    buildings: Int,
    commercial: Int,
    total: Int,
    warmCur: Int,
    warmLast: Int
) {
    val cur = if (total > 0) warmCur * 100f / total else 0f
    val last = if (total > 0) warmLast * 100f / total else 0f
    val d = cur - last
    val line1 = buildString {
        append("$buildings 栋楼")
        if (commercial > 0) append("（含 $commercial 户商业）")
        append(" · $total 户")
    }

    val container = Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(Brush.linearGradient(listOf(HeroTop, HeroBottom)))
        .padding(horizontal = 14.dp, vertical = 12.dp)

    if (isElderLayout()) {
        // 老花眼档：左右两栏改上下堆叠，小区名不再单行省略
        Column(container) {
            Text(community, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(4.dp))
            Text(line1, fontSize = elderFont(10f, 12f), color = HeroSub, lineHeight = 19.sp)
            Text("今年用暖 $warmCur 户", fontSize = elderFont(10f, 12f), color = HeroSub, lineHeight = 19.sp)
            Spacer(Modifier.height(8.dp))
            Text(fmtRate(cur), fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = HeroGreen)
            Text("上一年 ${fmtRate(last)} · $warmLast 户", fontSize = elderFont(10f, 12f), color = HeroSub, lineHeight = 19.sp)
            Spacer(Modifier.height(4.dp))
            DeltaPill(d)
        }
    } else {
        Row(container, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    community, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(line1, fontSize = 10.sp, color = HeroSub, lineHeight = 14.sp)
                Text("今年用暖 $warmCur 户", fontSize = 10.sp, color = HeroSub, lineHeight = 14.sp)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(fmtRate(cur), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, color = HeroGreen)
                Text(
                    "上一年 ${fmtRate(last)} · $warmLast 户",
                    fontSize = 10.sp, color = HeroSub
                )
                Spacer(Modifier.height(4.dp))
                DeltaPill(d)
            }
        }
    }
}

/** 小节标题：左边标题，右边补充说明 */
@Composable
internal fun SectionTitle(title: String, right: String) {
    if (isElderLayout()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TitleColor)
            Text(right, fontSize = elderFont(11f, 12f), color = SubColor)
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TitleColor)
            Spacer(Modifier.weight(1f))
            Text(right, fontSize = 10.sp, color = SubColor, textAlign = TextAlign.End)
        }
    }
}

/** 前三名卡片（金/银/铜描边）；双击直接进这栋楼的矩阵 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TopCard(modifier: Modifier, rank: Int, name: String, b: RankBuilding, onDoubleClick: () -> Unit = {}) {
    val border = when (rank) {
        1 -> MedalGold
        2 -> MedalSilver
        else -> MedalBronze
    }
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.5.dp, border, RoundedCornerShape(12.dp))
            .combinedClickable(onClick = {}, onDoubleClick = onDoubleClick)
            .padding(horizontal = 7.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                // 名次数字压在浅金/银/铜上，白字在浅色模式里也认不出，两种模式统一用深色字
                rank.toString(), fontSize = elderFont(9f, 11f), fontWeight = FontWeight.Bold,
                color = com.example.a666.ui.appColors().badgeText,
                modifier = Modifier
                    .clip(RoundedCornerShape(3.dp))
                    .background(border)
                    .padding(horizontal = 3.dp, vertical = 1.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                name, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = TitleColor,
                modifier = Modifier.weight(1f),
                maxLines = elderMaxLines(1, 2), overflow = elderOverflow()
            )
            Spacer(Modifier.width(4.dp))
            Text(
                fmtDelta(b.delta), fontSize = elderFont(8f, 11f), fontWeight = FontWeight.Bold,
                color = deltaColor(b.delta),
                maxLines = elderMaxLines(1, 2), overflow = elderOverflow()
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(fmtRate(b.curRate), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = CurText)
        Spacer(Modifier.height(4.dp))
        Bar(b.curRate, CurBar, 5.dp)
        Spacer(Modifier.height(5.dp))
        Text("上年 ${fmtRate(b.lastRate)}", fontSize = elderFont(9f, 11f), color = LastText)
        Spacer(Modifier.height(3.dp))
        Bar(b.lastRate, LastBar, 5.dp)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        Spacer(Modifier.height(5.dp))
        Text("总 ${b.total} 户", fontSize = elderFont(9f, 11f), color = BodyColor)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今 ${b.warmCur}", fontSize = elderFont(9f, 11f), color = CurText, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(4.dp))
            Text("上 ${b.warmLast}", fontSize = elderFont(9f, 11f), color = LastText)
        }
    }
}

/** 细进度条：底色浅灰，按百分比填色 */
@Composable
internal fun Bar(rate: Float, color: Color, height: Dp) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(
            Modifier
                .fillMaxWidth(rate.coerceIn(0f, 100f) / 100f)
                .fillMaxHeight()
                .clip(RoundedCornerShape(height / 2))
                .background(color)
        )
    }
}

/** 4 名以后的一行：名次、楼号、总户数、双条、今年/上年、今上户数、增减；双击进这栋楼矩阵 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RankRow(rank: Int, name: String, b: RankBuilding, onDoubleClick: () -> Unit = {}) {
    if (isElderLayout()) {
        // 老花眼档：7 列并排改成三行卡（名次+楼名+增减 / 今年·上年 / 户数+双条）
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = {}, onDoubleClick = onDoubleClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RankBadge(rank)
                Spacer(Modifier.width(6.dp))
                Text(
                    name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = TitleColor,
                    modifier = Modifier.weight(1f), maxLines = 2
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    fmtDelta(b.delta), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    color = deltaColor(b.delta)
                )
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text("今年 ${fmtRate(b.curRate)}", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = CurText)
                Spacer(Modifier.width(12.dp))
                Text("上年 ${fmtRate(b.lastRate)}", fontSize = 13.sp, color = LastText)
            }
            Text(
                "总 ${b.total} 户 · 今年 ${b.warmCur} 户 · 上年 ${b.warmLast} 户",
                fontSize = 12.sp, color = LastText
            )
            Bar(b.curRate, CurBar, 6.dp)
            Bar(b.lastRate, LastBar, 6.dp)
        }
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .combinedClickable(onClick = {}, onDoubleClick = onDoubleClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            rank.toString(), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = SubColor,
            modifier = Modifier.width(20.dp), textAlign = TextAlign.Center, maxLines = 1
        )
        Text(
            name, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = TitleColor,
            modifier = Modifier.width(52.dp), maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Text(
            "总${b.total}", fontSize = 9.sp, color = LastText,
            modifier = Modifier.width(38.dp), maxLines = 1
        )
        Column(
            Modifier
                .weight(1f)
                .padding(end = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Bar(b.curRate, CurBar, 6.dp)
            Bar(b.lastRate, LastBar, 6.dp)
        }
        Column(Modifier.width(44.dp), horizontalAlignment = Alignment.End) {
            Text(fmtRate(b.curRate), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = CurText, maxLines = 1)
            Text(fmtRate(b.lastRate), fontSize = 9.sp, color = LastText, maxLines = 1)
        }
        Column(Modifier.width(38.dp), horizontalAlignment = Alignment.End) {
            Text("${b.warmCur}户", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = CurText, maxLines = 1)
            Text("${b.warmLast}户", fontSize = 9.sp, color = LastText, maxLines = 1)
        }
        Text(
            fmtDelta(b.delta), fontSize = 10.sp, fontWeight = FontWeight.Bold,
            color = deltaColor(b.delta), modifier = Modifier.width(54.dp),
            textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Visible, softWrap = false
        )
    }
}

/** 老花眼档排行用的名次徽章 */
@Composable
private fun RankBadge(rank: Int) {
    Text(
        rank.toString(), fontSize = 12.sp, fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

/** 「不参与排名」的楼栋（总户数太少）；双击同样能进这栋楼矩阵 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ExcludedCard(
    community: String,
    minTotal: Int,
    rows: List<RankBuilding>,
    onDoubleClick: (String) -> Unit = {}
) {
    val elder = isElderLayout()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .rankDashedBorder(MaterialTheme.colorScheme.outlineVariant, 14.dp)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        if (elder) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("不参与排名", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = LastText)
                Text("总户数 ≤ $minTotal 户 · 可在设置中调整", fontSize = elderFont(11f, 12f), color = SubColor)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("不参与排名", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = LastText)
                Spacer(Modifier.weight(1f))
                Text("总户数 ≤ $minTotal 户 · 可在设置中调整", fontSize = 9.sp, color = SubColor)
            }
        }
        Spacer(Modifier.height(6.dp))
        rows.forEach { b ->
            if (elder) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(onClick = {}, onDoubleClick = { onDoubleClick(b.building) })
                        .padding(vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            shortName(community, b.building), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            color = TitleColor, modifier = Modifier.weight(1f), maxLines = 2
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            Text(fmtRate(b.curRate), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = CurText)
                            Text("上年 ${fmtRate(b.lastRate)}", fontSize = 12.sp, color = LastText)
                        }
                    }
                    Text(
                        "总 ${b.total} 户 · 今年 ${b.warmCur} 户 · 上年 ${b.warmLast} 户",
                        fontSize = 12.sp, color = LastText, modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(onClick = {}, onDoubleClick = { onDoubleClick(b.building) })
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        shortName(community, b.building), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        color = TitleColor, modifier = Modifier.width(52.dp), maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "总 ${b.total} 户 · 今年 ${b.warmCur} 户 · 上年 ${b.warmLast} 户",
                        fontSize = 9.sp, color = LastText, modifier = Modifier.weight(1f), maxLines = 1
                    )
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmtRate(b.curRate), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = CurText)
                        Text("上年 ${fmtRate(b.lastRate)}", fontSize = 9.sp, color = LastText)
                    }
                }
            }
        }
    }
}

/** 底部图例：今年 / 上一年用暖率 */
@Composable
internal fun Legend() {
    if (isElderLayout()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LegendRow("今年用暖率", CurBar)
            LegendRow("上一年用暖率", LastBar)
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = 14.dp, height = 6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(CurBar)
        )
        Spacer(Modifier.width(5.dp))
        Text("今年用暖率", fontSize = 9.sp, color = LastText)
        Spacer(Modifier.width(14.dp))
        Box(
            Modifier
                .size(width = 14.dp, height = 6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(LastBar)
        )
        Spacer(Modifier.width(5.dp))
        Text("上一年用暖率", fontSize = 9.sp, color = LastText)
    }
}

@Composable
private fun LegendRow(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = 14.dp, height = 6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(text, fontSize = elderFont(11f, 12f), color = LastText)
    }
}