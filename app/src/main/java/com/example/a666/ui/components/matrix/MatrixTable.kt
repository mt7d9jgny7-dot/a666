package com.example.a666.ui.components.matrix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.a666.PrefsManager
import com.example.a666.logic.BuildingMatrix
import com.example.a666.logic.MatrixCellStatus
import com.example.a666.logic.RoomCell
import com.example.a666.ui.MatrixDimens
import com.example.a666.ui.appColors
import com.example.a666.ui.components.elderMaxLines
import com.example.a666.ui.components.elderOverflow
import com.example.a666.ui.dimForDark
import com.example.a666.ui.isElderLayout
import androidx.compose.foundation.isSystemInDarkTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

/**
 * 抬手后的惯性滑行手感参数。
 *
 * 上一版 k=1.15、上限 9000 是按「滑得远才顺」调的，实际用起来发飘：随手一划就滑过好几屏，
 * 想看某一行得反复回拉。这一版整体收一档——轻扫不滑、快甩也不会飞走、尾巴短一点容易停：
 *   · 起滑门槛 260→380：正常翻页速度才滑，轻拨停在原地
 *   · 初速上限 9000→4200：一甩最多滑一屏多一点
 *   · 衰减 k 1.15→2.6：滑行距离约为原来的 45%，越到后面收得越快
 *   · 最长滑行 900ms：再久的尾巴也强行收住，避免长距离空滑
 * 想改手感只动这五个数即可，别处没有硬编码。
 */

/** 初速低于这个值（px/s）不滑行，比如轻点或慢拖 */
private val FLING_MIN_START_SPEED: Float get() = com.example.a666.dev.DevCfg.f("matrix.fling_min", 380f).coerceIn(100f, 2000f)

/** 初速上限（px/s），避免一甩就飞到底 */
private val FLING_MAX_SPEED: Float get() = com.example.a666.dev.DevCfg.f("matrix.fling_max", 3600f).coerceIn(500f, 12000f)

/** 速度每秒按 e^(-k) 衰减，k 越小滑得越远、减速越缓 */
private val FLING_DECAY_PER_SEC: Float get() = com.example.a666.dev.DevCfg.f("matrix.fling_decay", 2.9f).coerceIn(0.5f, 10f)

/** 低于这个速度（px/s）就认为停住 */
private val FLING_STOP_SPEED: Float get() = com.example.a666.dev.DevCfg.f("matrix.fling_stop", 70f).coerceIn(10f, 500f)

/** 一次滑行最长持续（毫秒），超过就停，防止长尾巴空滑 */
private val FLING_MAX_MS: Long get() = com.example.a666.dev.DevCfg.i("matrix.fling_ms", 900).toLong().coerceIn(200L, 3000L)

@Composable
fun MatrixTable(
    matrix: BuildingMatrix,
    prefs: PrefsManager,
    contentScale: Float,
    onScaleChange: (Float) -> Unit,
    offsetX: Float,
    offsetY: Float,
    onOffsetChange: (Float, Float) -> Unit,
    onLongClickCell: (RoomCell) -> Unit,
    focusCardNo: String? = null,
    highlightCardNo: String? = null,
    onFocusDone: (Boolean) -> Unit = {}
) {
    // 老花眼档（方案 D2 / R10）：表格区冻结系统 fontScale，格子与表头字号统一 ×1.15、尺寸同步放大，
// 避免 2.0 倍字体把 92dp 格子里的「房间号 + 卡号」撑爆；表格外（图例）仍吃系统字号并单独放大。
    val elder = isElderLayout()
    val gridScale = if (elder) 1.15f else 1f
    val currentFloorWidth = MatrixDimens.FLOOR_WIDTH * contentScale * gridScale
    val currentCellWidth = MatrixDimens.CELL_WIDTH * contentScale * gridScale
    val currentCellHeight = MatrixDimens.CELL_HEIGHT * contentScale * gridScale
    val currentFontSize = prefs.matrixFontSize.sp * contentScale * gridScale
    val currentCardFontSize = (prefs.matrixFontSize - 2f).coerceAtLeast(6f).sp * contentScale * gridScale

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var contentSize by remember { mutableStateOf(IntSize.Zero) }

    val currentScale by rememberUpdatedState(contentScale)
    val currentOffsetX by rememberUpdatedState(offsetX)
    val currentOffsetY by rememberUpdatedState(offsetY)
    val currentOnScaleChange by rememberUpdatedState(onScaleChange)
    val currentOnOffsetChange by rememberUpdatedState(onOffsetChange)

    val cellLookup = remember(matrix) {
        matrix.floors.associateWith { floor -> Array(matrix.columns.size) { i -> matrix.cells[floor to matrix.columns[i]] } }
    }

    // 从室温查询页双击卡号进来的：把那一格滚到视野中央（highlight 由外部的 highlightCardNo 一直保留）
    val density = androidx.compose.ui.platform.LocalDensity.current
    val frozenDensity = remember(density) { Density(density.density, fontScale = 1f) }
    LaunchedEffect(focusCardNo, matrix, contentScale, containerSize, contentSize) {
        val target = focusCardNo?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        if (containerSize == IntSize.Zero || contentSize == IntSize.Zero) return@LaunchedEffect

        var found: Pair<Int, Int>? = null
        matrix.floors.forEachIndexed { fi, floor ->
            matrix.columns.forEachIndexed { ci, col ->
                val c = matrix.cells[floor to col]
                if (found == null && c != null && c.cardNo.trim() == target) found = fi to ci
            }
        }
        val pos = found
        if (pos == null) {
            onFocusDone(false)
            return@LaunchedEffect
        }

        val cellW = with(density) { MatrixDimens.CELL_WIDTH.toPx() } * contentScale * gridScale
        val cellH = with(density) { MatrixDimens.CELL_HEIGHT.toPx() } * contentScale * gridScale
        val floorW = with(density) { MatrixDimens.FLOOR_WIDTH.toPx() } * contentScale * gridScale
        val pad = with(density) { 8.dp.toPx() }
        // 第 0 行是「楼层 / 单元」表头，所以行号要 +1
        val cx = pad + floorW + cellW * (pos.second + 0.5f)
        val cy = pad + cellH * (pos.first + 1.5f)
        val maxX = (contentSize.width - containerSize.width).coerceAtLeast(0).toFloat()
        val maxY = (contentSize.height - containerSize.height).coerceAtLeast(0).toFloat()
        onOffsetChange(
            (-(cx - containerSize.width / 2f)).coerceIn(-maxX, 0f),
            (-(cy - containerSize.height / 2f)).coerceIn(-maxY, 0f)
        )
        onFocusDone(true)
    }

    // 六状态配色、五个「显示卡号」开关、标识开关都只跟状态有关，在表格级算一次；
    // 滑动 / 缩放时本页会重组，但 inputs 没变，这份查表不会重算，格子也不会跟着重组。
    val looks = rememberCellLooks(prefs)

    Box(
        Modifier.fillMaxSize().onSizeChanged { containerSize = it }.clipToBounds()
            .pointerInput(Unit) {
                // 抬手后的惯性滑行放在这个 scope 里，手指再按下就取消
                val parent = coroutineContext[Job]
                val flingScope = CoroutineScope(coroutineContext + (parent?.let { Job(it) } ?: Job()))
                var flingJob: Job? = null

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 新的触摸立刻接管，滑行中断（就像原生滚动列表）
                    flingJob?.cancel()
                    flingJob = null

                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var lastX = currentOffsetX
                    var lastY = currentOffsetY
                    // 手指没真正拖动前不接管事件：高灵敏屏幕的轻微抖动会被当成平移，
                    // 一旦在这里 consume，格子里的长按就被取消，长按几乎按不出来。
                    val dragSlop = 12.dp.toPx()
                    var dragging = false
                    var zoomAccum = 1f

                    do {
                        val event = awaitPointerEvent()
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()

                        event.changes.firstOrNull()?.let {
                            tracker.addPosition(it.uptimeMillis, it.position)
                        }

                        if (!dragging) {
                            val moved = event.changes.firstOrNull()?.let {
                                (it.position - down.position).getDistance()
                            } ?: 0f
                            if (zoomChange != 1f) zoomAccum *= zoomChange
                            if (moved > dragSlop || abs(zoomAccum - 1f) > 0.02f) dragging = true
                        }

                        if (dragging) {
                            if (zoomChange != 1f) {
                                currentOnScaleChange((currentScale * zoomChange).coerceIn(MatrixDimens.MIN_SCALE, MatrixDimens.MAX_SCALE))
                            }
                            if (panChange != Offset.Zero) {
                                val maxX = (contentSize.width - containerSize.width).coerceAtLeast(0).toFloat()
                                val maxY = (contentSize.height - containerSize.height).coerceAtLeast(0).toFloat()
                                val newX = (currentOffsetX + panChange.x).coerceIn(-maxX, 0f)
                                val newY = (currentOffsetY + panChange.y).coerceIn(-maxY, 0f)
                                if (newX != currentOffsetX || newY != currentOffsetY) {
                                    lastX = newX; lastY = newY
                                    currentOnOffsetChange(newX, newY)
                                }
                            }
                            if (zoomChange != 1f || panChange != Offset.Zero) event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })

                    // ── 抬手：按手指最后的速度继续滑行，速度按 e^(-k·t) 衰减到停 ──
                    val velocity = tracker.calculateVelocity()
                    val speed0 = hypot(velocity.x, velocity.y)
                    if (speed0 > FLING_MIN_START_SPEED) {
                        val startX = lastX
                        val startY = lastY
                        // 整体等比限速（分轴各自裁剪会改掉滑动方向）
                        val speedK = if (speed0 > FLING_MAX_SPEED) FLING_MAX_SPEED / speed0 else 1f
                        val vx0 = velocity.x * speedK
                        val vy0 = velocity.y * speedK
                        val maxX = (contentSize.width - containerSize.width).coerceAtLeast(0).toFloat()
                        val maxY = (contentSize.height - containerSize.height).coerceAtLeast(0).toFloat()

                        flingJob = flingScope.launch {
                            var x = startX
                            var y = startY
                            var vx = vx0
                            var vy = vy0
                            var lastFrame = withFrameNanos { it }
                            val startFrame = lastFrame
                            while (true) {
                                val now = withFrameNanos { it }
                                val dt = ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
                                lastFrame = now
                                if (dt <= 0f) continue
                                if ((now - startFrame) / 1_000_000L > FLING_MAX_MS) break

                                val decay = exp(-FLING_DECAY_PER_SEC * dt)
                                val nvx = vx * decay
                                val nvy = vy * decay
                                val nx = (x + (vx + nvx) / 2f * dt).coerceIn(-maxX, 0f)
                                val ny = (y + (vy + nvy) / 2f * dt).coerceIn(-maxY, 0f)
                                // 撞到边界的那一轴速度清零，另一轴继续滑
                                if (nx == x) vx = 0f else vx = nvx
                                if (ny == y) vy = 0f else vy = nvy
                                val moved = nx != x || ny != y
                                x = nx; y = ny
                                if (moved) currentOnOffsetChange(x, y)
                                if (hypot(vx, vy) < FLING_STOP_SPEED) break
                            }
                        }
                    }
                }
            }
    ) {
        CompositionLocalProvider(LocalDensity provides (if (elder) frozenDensity else density)) {
        Column(
            Modifier.wrapContentSize(align = Alignment.TopStart, unbounded = true)
                // 只做绘制平移，不触发子布局：高刷下滑动/惯性每帧只重绘，掉帧明显更少
                .graphicsLayer {
                    translationX = offsetX
                    translationY = offsetY
                }
                .onSizeChanged { contentSize = it }.padding(8.dp)
        ) {
            // 单元分组：列是按单元排好的，这里把「第几个单元、从第几列起、几列」算出来。
            // 黑框只按「单元」画一整块（表头顶边 + 最后一行底边 + 单元之间的竖线），
            // 层与层之间不加横线——否则每层一个框，行数一多就满屏都是黑杠。
            val unitGroups = remember(matrix.columns) {
                val list = mutableListOf<UnitGroup>()
                matrix.columns.forEachIndexed { idx, col ->
                    val last = list.lastOrNull()
                    if (last != null && last.unit == col.unit) {
                        list[list.lastIndex] = last.copy(count = last.count + 1)
                    } else {
                        list.add(UnitGroup(col.unit, idx, 1))
                    }
                }
                list
            }
            // 只有一个单元时不需要分界框，画上去反而像个大黑框
            val frameUnits = unitGroups.size > 1
            val unitFrameColor = if (isSystemInDarkTheme()) Color(0xFFF2F2F2) else Color.Black
            val unitFrameWidth = 1.5.dp
            val tableWidth = currentFloorWidth + currentCellWidth * matrix.columns.size
            val tableHeight = currentCellHeight * (matrix.floors.size + 1)

            Box(Modifier.wrapContentSize(Alignment.TopStart)) {
                Column {
                    Row {
                        HeaderCell("楼层", currentFloorWidth, currentCellHeight, currentFontSize)
                        unitGroups.forEach { g ->
                            HeaderCell(
                                "${g.unit}单元", currentCellWidth * g.count,
                                currentCellHeight, currentFontSize
                            )
                        }
                    }

                    matrix.floors.forEach { floor ->
                        val rowCells = cellLookup[floor]
                        Row {
                            HeaderCell(floor, currentFloorWidth, currentCellHeight, currentFontSize)
                            unitGroups.forEach { g ->
                                Row {
                                    for (i in g.start until g.start + g.count) {
                                        val cell = rowCells?.getOrNull(i)
                                        MatrixCell(
                                            cell = cell,
                                            look = if (cell == null) EMPTY_LOOK
                                            else looks[cell.status.ordinal][if (cell.forbidden) 1 else 0],
                                            cellWidth = currentCellWidth, cellHeight = currentCellHeight,
                                            fontSize = currentFontSize, cardFontSize = currentCardFontSize,
                                            onLongClick = onLongClickCell,
                                            highlighted = highlightCardNo != null && cell?.cardNo?.trim() == highlightCardNo.trim()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 覆盖层画单元外框：竖线落在每个单元的起始列（首个单元落在表格左沿）、末列靠右封口，
                // 横线只在表头顶边和最后一行底边各画一条，整块单元从头贯到尾。
                if (frameUnits) {
                    Canvas(Modifier.size(tableWidth, tableHeight)) {
                        val stroke = unitFrameWidth.toPx()
                        val left = currentFloorWidth.toPx()
                        val cellW = currentCellWidth.toPx()
                        val half = stroke / 2f
                        val rightEdge = size.width - half
                        // 上、下横线（只框住格子区，楼层表头列不参与）
                        drawLine(unitFrameColor, Offset(left, half), Offset(rightEdge, half), stroke)
                        drawLine(
                            unitFrameColor, Offset(left, size.height - half),
                            Offset(rightEdge, size.height - half), stroke
                        )
                        // 单元分界竖线：相邻单元共用一条，不画双线
                        unitGroups.forEach { g ->
                            val x = left + cellW * g.start + if (g.start == 0) half else 0f
                            drawLine(unitFrameColor, Offset(x, 0f), Offset(x, size.height), stroke)
                        }
                        drawLine(unitFrameColor, Offset(rightEdge, 0f), Offset(rightEdge, size.height), stroke)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            if (elder) {
                // 老花眼档：表格区里字号是冻结的，图例文字单独放大；五项分两排，避免横向挤成一条
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LEGEND_STATUSES.chunked(3).forEach { chunk ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            chunk.forEach { st ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    LegendBox(legendColor(prefs, prefs.stateKeyOf(st), isSystemInDarkTheme()))
                                    Text(st.shortName, style = MaterialTheme.typography.bodySmall, fontSize = 15.sp)
                                }
                            }
                        }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 图例的「交/新/未/欠/违」短字与配色键统一从状态枚举推导，不再手写两套映射
                    for (st in LEGEND_STATUSES) {
                        LegendBox(legendColor(prefs, prefs.stateKeyOf(st), isSystemInDarkTheme()))
                        Text(st.shortName, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        }
    }
}

/** 算外观需要读的全部设置项。做成一个值对象当 remember 的 key：设置没变就不重算 */
private data class LookInputs(
    val master: Boolean,
    val specs: List<PrefsManager.StateColorSpec>,
    val forbiddenSpec: PrefsManager.StateColorSpec,
    val showCard: List<Boolean>,
    val newTag: Boolean,
    val violationTag: Boolean,
    /** 深色模式：用户自定义的浅色底统一压暗一点，夜里不再“发光” */
    val dark: Boolean
)

/**
 * 表格级查表：按「状态 × 是否禁缴」把格子外观一次算好（5×2 组）。
 * 返回 [状态序号][0 正常 / 1 禁缴]。
 */
@Composable
private fun rememberCellLooks(prefs: PrefsManager): Array<Array<CellLook>> {
    val statuses = MatrixCellStatus.values()
    val inputs = LookInputs(
        master = prefs.displayMasterEnabled,
        specs = statuses.map { prefs.specOf(prefs.stateKeyOf(it)) },
        forbiddenSpec = prefs.specOf(PrefsManager.StateColorKey.FORBIDDEN),
        showCard = statuses.map {
            when (it) {
                MatrixCellStatus.PAID_CURRENT -> prefs.showCardNoPaid26
                MatrixCellStatus.NEW_USER -> prefs.showCardNoNewUser
                MatrixCellStatus.OWED_CURRENT -> prefs.showCardNoOwed26
                MatrixCellStatus.OWED_CURRENT_PAID_LAST -> prefs.showCardNoOwed26Paid25
                MatrixCellStatus.VIOLATION -> prefs.showCardNoViolation
            }
        },
        newTag = prefs.showNewTag,
        violationTag = prefs.showViolationTag,
        dark = isSystemInDarkTheme()
    )
    return remember(inputs) { buildCellLooks(prefs, inputs) }
}

private fun buildCellLooks(prefs: PrefsManager, i: LookInputs): Array<Array<CellLook>> {
    val statuses = MatrixCellStatus.values()
    return Array(statuses.size) { s ->
        val status = statuses[s]
        val spec = i.specs[s]
        // 显示设置没启用 / 该项没启用 / 没勾「在大楼矩阵渲染」时，一律回落到内置默认配色
        val on = i.master && spec.enabled && spec.inMatrix
        val normal = CellLook(
            bg = dimForDark(
                if (on && spec.cellBgOn) Color(spec.cellBg) else Color(prefs.stateKeyOf(status).defBg),
                i.dark
            ),
            textColor = if (on && spec.roomFontOn) Color(spec.roomFont) else Color(prefs.stateKeyOf(status).defFont),
            // 「显示卡号」只看状态，不看是否禁缴（与原实现一致）
            showCardNo = i.showCard[s],
            tagVisible = if (i.master && spec.enabled) spec.tagInMatrix else true,
            newTagVisible = i.newTag,
            violationTagVisible = i.violationTag
        )
        val f = i.forbiddenSpec
        val onF = i.master && f.enabled && f.inMatrix
        val forbiddenKey = PrefsManager.StateColorKey.FORBIDDEN
        val forbidden = CellLook(
            bg = dimForDark(
                if (onF && f.cellBgOn) Color(f.cellBg) else Color(forbiddenKey.defBg),
                i.dark
            ),
            textColor = if (onF && f.roomFontOn) Color(f.roomFont) else Color(forbiddenKey.defFont),
            showCardNo = i.showCard[s],
            tagVisible = if (i.master && f.enabled) f.tagInMatrix else true,
            newTagVisible = i.newTag,
            violationTagVisible = i.violationTag
        )
        arrayOf(normal, forbidden)
    }
}

/** 图例跟随「单元格背景」配色：启用了自定义且作用于矩阵时用自定义色，否则用内置默认色。 */
private fun legendColor(prefs: PrefsManager, key: PrefsManager.StateColorKey, dark: Boolean): Color {
    val s = prefs.specOf(key)
    return dimForDark(
        if (prefs.matrixColorOf(key, s) != null && s.cellBgOn) Color(s.cellBg) else Color(key.defBg),
        dark
    )
}

/** 矩阵图例展示的五个状态（顺序即显示顺序） */
private val LEGEND_STATUSES = listOf(
    MatrixCellStatus.PAID_CURRENT,
    MatrixCellStatus.NEW_USER,
    MatrixCellStatus.OWED_CURRENT,
    MatrixCellStatus.OWED_CURRENT_PAID_LAST,
    MatrixCellStatus.VIOLATION
)

@Composable
private fun LegendBox(color: Color) {
    Box(Modifier.size(16.dp).background(color).border(1.dp, appColors().gridLine))
}

/** 一个单元的列区段：单元名、起始列下标、占几列 */
private data class UnitGroup(val unit: String, val start: Int, val count: Int)

@Composable
private fun HeaderCell(text: String, width: Dp, height: Dp, fontSize: TextUnit) {    Box(
        Modifier.width(width).height(height)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, fontSize = fontSize, textAlign = TextAlign.Center,
            maxLines = elderMaxLines(2, 3), overflow = elderOverflow(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}