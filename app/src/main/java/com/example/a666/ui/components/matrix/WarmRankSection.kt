package com.example.a666.ui.components.matrix

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.logic.RankSnapshot
import com.example.a666.ui.isElderLayout

/**
 * 「只选小区、未选大楼」时直接铺在大楼查看页下方的排行区。
 * 数据来自 warm_stat（scope = 1），由 MatrixScreen 用 LaunchedEffect 装载后传进来。
 *
 * 这里只负责取数与版式编排；配色见 WarmRankPalette.kt，卡片实现见 WarmRankCards.kt。
 */

private val CurBar: Color @Composable get() = WarmRankPalette.CurBar
private val SubColor: Color @Composable get() = WarmRankPalette.SubColor
private fun shortName(community: String, building: String) = WarmRankPalette.shortName(community, building)

@Composable
fun WarmRankSection(
    community: String,
    minTotal: Int,
    snapshot: RankSnapshot?,
    loading: Boolean,
    /** 列表滚动位置：由上层持有，进矩阵再返回排行时能停在原来那一屏 */
    listState: LazyListState = rememberLazyListState(),
    /** 双击某一栋楼：由上层切到这栋楼的矩阵（小区不变） */
    onDoubleClickBuilding: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (loading || snapshot == null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp, color = CurBar)
                Spacer(Modifier.height(10.dp))
                Text("正在统计用暖率…", fontSize = 12.sp, color = SubColor)
            }
        }
        return
    }

    val ranked = snapshot.ranked
    val excluded = snapshot.excluded
    val total = snapshot.community?.total ?: 0
    val warmCur = snapshot.community?.warmCur ?: 0
    val warmLast = snapshot.community?.warmLast ?: 0
    val commercial = (ranked + excluded).filter { it.building.contains("商") }.sumOf { it.total }
    val top3 = ranked.take(3)
    val rest = ranked.drop(3)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 20.dp)
    ) {
        item {
            HeroCard(
                community = community,
                buildings = snapshot.buildingCount,
                commercial = commercial,
                total = total,
                warmCur = warmCur,
                warmLast = warmLast
            )
            Spacer(Modifier.height(14.dp))
        }

        if (top3.isNotEmpty()) {
            item {
                SectionTitle("用暖率前三", "按今年从高到低")
                Spacer(Modifier.height(6.dp))
            }
            item {
                if (isElderLayout()) {
                    // 老花眼档：前三名从三列并排改成一列纵向，每张卡占满宽度
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        top3.forEachIndexed { i, b ->
                            TopCard(
                                modifier = Modifier.fillMaxWidth(),
                                rank = i + 1,
                                name = shortName(community, b.building),
                                b = b,
                                onDoubleClick = { onDoubleClickBuilding(b.building) }
                            )
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        top3.forEachIndexed { i, b ->
                            TopCard(
                                modifier = Modifier.weight(1f),
                                rank = i + 1,
                                name = shortName(community, b.building),
                                b = b,
                                onDoubleClick = { onDoubleClickBuilding(b.building) }
                            )
                        }
                        // 楼栋不足三栋时占位，保证前几名卡片宽度一致
                        repeat(3 - top3.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        if (rest.isNotEmpty()) {
            item {
                Box(Modifier.padding(bottom = 6.dp)) {
                    val tail = if (excluded.isEmpty()) "共 ${snapshot.buildingCount} 栋"
                    else "共 ${snapshot.buildingCount} 栋，${excluded.size} 栋不参与排名"
                    SectionTitle("各楼用暖率排行", "4 — ${ranked.size} 名 · $tail")
                }
            }
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                ) {
                    rest.forEachIndexed { i, b ->
                        RankRow(
                            rank = i + 4,
                            name = shortName(community, b.building),
                            b = b,
                            onDoubleClick = { onDoubleClickBuilding(b.building) }
                        )
                        if (i != rest.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        if (excluded.isNotEmpty()) {
            item {
                ExcludedCard(
                    community = community, minTotal = minTotal, rows = excluded,
                    onDoubleClick = { onDoubleClickBuilding(it) }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        item { Legend() }
    }
}
