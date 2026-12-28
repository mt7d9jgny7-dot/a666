package com.example.a666.ui.components.matrix

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle // ★ 修复：新增缺失的导入
import com.example.a666.data.AppDatabase
import com.example.a666.data.SeasonStack
import com.example.a666.data.RtisDatabase
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.InspectionStatusEntity
import com.example.a666.data.entity.UserProfile
import com.example.a666.data.wh.WhHeatingDatabase
import com.example.a666.logic.BuildingMatrix
import com.example.a666.logic.RoomCell
import com.example.a666.logic.UserQueryHelper
import com.example.a666.logic.WhMaterializer
import com.example.a666.ui.helper.ViolationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Stable
class MatrixViewModel(
    private val app: Context,
    private val db: AppDatabase,
    private val violationDb: ViolationDatabase,
    /** 室温 / 巡检库（quanwang_rtis.db）：room_temp、inspection_status 都在这里 */
    private val rtisDb: RtisDatabase,
    private val scope: CoroutineScope,
    /** null：全量（专业及以上）；空集合：没有任何可见小区（基础 / 标准无缓存） */
    initialVisible: Set<String>? = null
) {
    var community by mutableStateOf<String?>(null)
    var building by mutableStateOf<String?>(null)
    var matrix by mutableStateOf<BuildingMatrix?>(null)
    var loading by mutableStateOf(false)

    /** 室温 [温] 的可见小区；变化时重算矩阵并让物化缓存按范围收口 */
    var visibleCommunities by mutableStateOf(initialVisible)

    var isInspecting by mutableStateOf(false)
    var currentInspectionCount by mutableIntStateOf(0)
    var selectedProfile by mutableStateOf<UserProfile?>(null)

    /** 用暖率弹窗是否显示 */
    var showWarmRate by mutableStateOf(false)

    // 缩放与偏移状态
    var contentScale by mutableFloatStateOf(1f)
    var offsetX by mutableFloatStateOf(0f)
    var offsetY by mutableFloatStateOf(0f)

    // ★ 修复：改为 private，因为只在 ObserveDatabase 内部使用
    private var isRestored by mutableStateOf(false)

    fun resetTransform() {
        contentScale = 1f; offsetX = 0f; offsetY = 0f
    }

    fun onCommunitySelected(c: String) {
        community = c
        building = null
        // 离开大楼层（含侧滑分层返回）：查暖标记模式只对当前这栋楼有意义，留着会把排行页的下拉框锁死
        isInspecting = false
        showWarmRate = false
        resetTransform()
    }

    fun onBuildingSelected(b: String) {
        // 下拉里选「全部」传空串：回到「只选小区」的状态（下方变用暖率排行）
        building = b.ifBlank { null }
        if (building == null) isInspecting = false
        resetTransform()
    }

    /**
     * 用暖率排行里双击某栋楼：直接切到这栋楼的矩阵。
     * 小区不变，只把 building 定下来；界面上就从「排行」换成「矩阵」，不用再回顶部选大楼。
     */
    fun onRankBuildingDoubleClick(b: String) {
        if (b.isBlank()) return
        building = b
        showWarmRate = false
        resetTransform()
    }

    fun onCellLongClick(cell: RoomCell) {
        if (cell.cardNo.isNotBlank()) {
            scope.launch { selectedProfile = UserQueryHelper.queryUser(db, violationDb, rtisDb, cell.cardNo) }
        } else {
            selectedProfile = UserProfile(
                cardNo = "无", community = community ?: "", building = building ?: "",
                unit = cell.unit, floor = cell.floor, roomNo = cell.roomNo, room = cell.room,
                status = cell.status, violationCount = cell.violationCount
            )
        }
    }

    fun copyCardNo(clipboardManager: ClipboardManager) {
        selectedProfile?.let {
            clipboardManager.setText(AnnotatedString(it.cardNo))
        }
    }

    fun markViolation(onSuccess: () -> Unit) {
        val profile = selectedProfile ?: return
        scope.launch {
            ViolationHelper.markViolation(violationDb, profile)
            // 违规状态进了矩阵（「违」角标），物化行作废
            WhMaterializer.invalidate(app)
            selectedProfile = null
            onSuccess()
        }
    }

    fun toggleInspect() {
        val c = community ?: return
        val b = building ?: return
        scope.launch {
            if (!isInspecting) {
                isInspecting = true
            } else {
                rtisDb.inspectionStatusDao().clearAllInterruptedMarks()
                val stat = rtisDb.inspectionStatusDao().getByCommunity(c) ?: InspectionStatusEntity(community = c)

                val inspectedList = stat.inspectedBuildings.split(",").filter { it.isNotBlank() }.toMutableList()
                if (!inspectedList.contains(b)) inspectedList.add(b)

                val uninspectedList = stat.uninspectedBuildings.split(",").filter { it.isNotBlank() }.toMutableList()
                uninspectedList.remove(b)

                rtisDb.inspectionStatusDao().insertOrUpdate(
                    stat.copy(
                        inspectedBuildings = inspectedList.joinToString(","),
                        uninspectedBuildings = uninspectedList.joinToString(","),
                        inspectionCount = stat.inspectionCount + 1
                    )
                )
                currentInspectionCount++
                isInspecting = false

                rtisDb.inspectionStatusDao().getByCommunity(c)?.let { saved ->
                    rtisDb.inspectionStatusDao().insertOrUpdate(saved.copy(interruptedMark = "$c|$b"))
                }
            }
        }
    }

    @Composable
    fun ObserveDatabase(initialCommunity: String = "", initialBuilding: String = "") {
        // 从室温查询页直达：先把参数带进来的小区/大楼定下来，下面的「上次巡检位置」恢复就不能覆盖它
        if (initialCommunity.isNotBlank() && community == null) {
            community = initialCommunity
            building = initialBuilding.ifBlank { null }
        }

        val communities by db.userInfoDao().observeCommunities().collectAsStateWithLifecycle(emptyList())
        val buildingsFlow = remember(community) {
            community?.let { db.userInfoDao().observeBuildings(it) } ?: flowOf(emptyList())
        }
        val buildings by buildingsFlow.collectAsStateWithLifecycle(emptyList())

        val violations by remember(community, building) {
            if (community != null && building != null) violationDb.violationUserDao().observeByBuilding(community!!, building!!) else flowOf(emptyList())
        }.collectAsStateWithLifecycle(emptyList())

        // 物化库版本号：查询 / 更新室温 / 标记违规 / 导入 / 清空 收尾都会 +1，
        // 界面订阅到它就原地重算当前这栋楼的矩阵——不必退出重进，也不必再点一次查询。
        val whVer by remember { WhHeatingDatabase.get(app).whDao().observeVer() }
            .collectAsStateWithLifecycle(initialValue = null)

        // 禁止缴费不再单订一份卡号流：状态码 10 已在本栋楼的户上（矩阵重建时会带上）

        // 有室温记录的卡号：`room_temp` 已在 quanwang_rtis.db，跨库没法 JOIN 用户信息表，
        // 这里只取全表卡号集合（两千级），建矩阵时拿本栋楼的卡号做存在性判断
        var tempCardSet by remember { mutableStateOf<Set<String>>(emptySet()) }
        LaunchedEffect(community, building, visibleCommunities, whVer) {
            tempCardSet = if (community != null && building != null) {
                val all = runCatching { rtisDb.roomTempDao().cardCommunities() }.getOrDefault(emptyList())
                val visible = visibleCommunities
                all.asSequence()
                    .filter { visible == null || it.community in visible }
                    .map { it.cardNo }
                    .toHashSet()
            } else {
                emptySet()
            }
        }

        // 用暖率统计在 MatrixScreen 里按需收集（Dialog 打开时用），这里不中转

        LaunchedEffect(Unit) {
            // 带参数进来（室温卡片直达）时按参数显示，不去恢复上次巡检停留的小区/大楼
            if (initialCommunity.isBlank()) {
                val interrupted = rtisDb.inspectionStatusDao().getInterruptedRecord()
                if (interrupted != null && interrupted.interruptedMark.isNotBlank()) {
                    val parts = interrupted.interruptedMark.split("|")
                    if (parts.size == 2) {
                        community = parts[0]
                        if (parts[1].isNotBlank()) building = parts[1]
                    }
                    val stat = rtisDb.inspectionStatusDao().getByCommunity(parts[0])
                    currentInspectionCount = stat?.inspectionCount ?: 0
                }
            }
            isRestored = true
        }

        LaunchedEffect(community, building, isRestored) {
            if (isRestored && community != null) {
                val c = community!!
                val b = building ?: ""
                rtisDb.inspectionStatusDao().clearAllInterruptedMarks()
                val stat = rtisDb.inspectionStatusDao().getByCommunity(c) ?: InspectionStatusEntity(community = c)
                rtisDb.inspectionStatusDao().insertOrUpdate(stat.copy(interruptedMark = "$c|$b"))
            }
        }

        LaunchedEffect(community) {
            if (community != null) {
                val stat = rtisDb.inspectionStatusDao().getByCommunity(community!!)
                currentInspectionCount = stat?.inspectionCount ?: 0
            }
        }

        LaunchedEffect(communities, isRestored) {
            if (isRestored && communities.isNotEmpty() && community !in communities) {
                community = null; building = null
            }
        }

        LaunchedEffect(buildings, isRestored) {
            if (isRestored && buildings.isNotEmpty() && building != null && building !in buildings) {
                building = null
            }
        }

        LaunchedEffect(community, building, violations, tempCardSet, visibleCommunities, whVer) {
            val c = community; val b = building
            if (c == null || b == null) { matrix = null; loading = false; return@LaunchedEffect }
            // 换小区/换楼才转圈；只是数据变动（查询收尾、标记违规、更新室温）就地换掉旧矩阵，界面不闪
            val switching = c != lastCommunity || b != lastBuilding
            if (switching || matrix == null) loading = true
            // 矩阵改为读「物化库」wh_heating.db：一次哈希定位 + 一次解密 + 一次 JSON 解析；
            // 版本落后（刚导入/刚查询/刚更新室温/刚标记违规）时由 WhMaterializer 就地重算并写回，
            // 界面这里不再关心重算细节，也没有 4 张表 + 跨库卡号集合的内存匹配
            // visibleCommunities 非 null 时（标准/基础）不走全量物化行，现场按可见范围重算，避免串数据。
            matrix = WhMaterializer.loadMatrix(app, db, violationDb, rtisDb, c, b, visibleCommunities)
            lastCommunity = c; lastBuilding = b
            loading = false
        }

        _communities.value = communities
        _buildings.value = buildings
        _dataVer.value = whVer
    }

    private val _dataVer = mutableStateOf<Long?>(null)
    /** 物化库版本号（界面把它当「数据变了」的信号，排行 / 用暖率跟着刷新） */
    val dataVer: Long? by _dataVer

    /** 上一次真正算过的小区 / 大楼：用来区分「换楼」与「数据变了」 */
    private var lastCommunity: String? = null
    private var lastBuilding: String? = null

    private val _communities = mutableStateOf(emptyList<String>())
    val communitiesList: List<String> by _communities

    private val _buildings = mutableStateOf(emptyList<String>())
    val buildingsList: List<String> by _buildings
}

@Composable
fun rememberMatrixViewModel(
    app: Context,
    db: AppDatabase,
    violationDb: ViolationDatabase,
    rtisDb: RtisDatabase,
    scope: CoroutineScope,
    initialCommunity: String = "",
    initialBuilding: String = "",
    initialVisible: Set<String>? = null
): MatrixViewModel {
    // 以 db 为 key：设置页切换用户库后，旧 VM 绑的是旧库，必须整只重建
    val vm = remember(db) { MatrixViewModel(app, db, violationDb, rtisDb, scope, initialVisible) }
    vm.ObserveDatabase(initialCommunity, initialBuilding)
    return vm
}