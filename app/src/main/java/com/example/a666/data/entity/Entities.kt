package com.example.a666.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.a666.data.Sec

/**
 * 主库的实体都走「字段级加密」（1.3.30 / v17）：
 *
 *  - `c_*` 列存**密文**（AES-256-GCM，带 `v1:` 前缀），原文只有本机拿口令才能解开；
 *  - `h_*` 列存**确定性哈希**（HMAC-SHA256，32 位 hex），专门用来做 WHERE / JOIN / GROUP BY，
 *    可索引、可比较，但反推不出原文；
 *  - 数值列（金额 / 面积 / 状态码 / 计数）保持数值，否则 SUM / CASE 全废。
 *
 * 对外接口不变：`entity.community`、`entity.cardNo` 这些明文属性仍然可读（读时解密一次并缓存），
 * 业务代码不需要关心底下存的是密文；**新建实体请用 `of(...)` 工厂**，别直接传 c_/h_ 列。
 */

/**
 * 用户信息：一个房间一行。
 *
 * 1.3.31 起这张表是**部门用户库与全网用户库共用**的同一套结构：
 * 部门库的行来自 Excel 导入（面积/金额通常为空），全网库的行来自扫描（平台返回多少写多少）。
 * 两库只是数据不同，schema、索引、加密方式完全一致，所以才能整库切换。
 *
 * 1.3.49 / v20 起**不再保存户主姓名与电话**：平台侧姓名只给打码（党*军）、电话恒为空，
 * 存下来既不可用又平白多一份个人敏感信息，故整列删除（历史数据随迁移一并丢弃）。
 */
@Entity(
    tableName = "user_info",
    // season 上前缀索引：本季欠费 / 本季未查 / 禁缴这类「状态码前缀」查询原来是 substr() 全表扫，
    // 全网库三万行时每次都要把整表过一遍。注意 SQLite 的 LIKE 只能命中 NOCASE 索引，BINARY 索引下
    // `season LIKE 'xx%'` 仍然是整段索引扫；所以 DAO 里统一写成 `season >= 'xx' AND season < 'xy'`
    // 的半开区间，执行计划是 SEARCH ... USING INDEX (范围定位)。
    indices = [Index("h_comm", "h_bld"), Index("h_card"), Index("season")]
)
data class UserInfoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "h_comm")    val hComm: String = "",
    @ColumnInfo(name = "c_comm")    val cComm: String = "",
    @ColumnInfo(name = "h_bld")     val hBld: String = "",
    @ColumnInfo(name = "c_bld")     val cBld: String = "",
    @ColumnInfo(name = "c_room")    val cRoom: String = "",
    @ColumnInfo(name = "c_unit")    val cUnit: String = "",
    /** 单元的定位哈希：用暖率按「小区/楼/单元」分组时做 GROUP BY 用（密文没法分组） */
    @ColumnInfo(name = "h_unit")    val hUnit: String = "",
    @ColumnInfo(name = "c_floor")   val cFloor: String = "",
    @ColumnInfo(name = "c_room_no") val cRoomNo: String = "",
    @ColumnInfo(name = "h_card")    val hCard: String = "",
    @ColumnInfo(name = "c_card")    val cCard: String = "",
    /** 平台房间ID / 禁止缴费原因：扫描全网用户时由平台返回，部门库导入时为空 */
    @ColumnInfo(name = "c_room_id") val cRoomId: String = "",
    @ColumnInfo(name = "c_note")    val cNote: String = "",
    /** 建筑面积 / 供暖面积 / 应收金额：数值列，SUM / CASE 直接算 */
    @ColumnInfo(name = "build_area") val buildArea: Double = 0.0,
    @ColumnInfo(name = "heat_area")  val heatArea: Double = 0.0,
    @ColumnInfo(name = "amount")     val amount: Double = 0.0,
    /** 这行数据的写入时间（扫描入库时用于看最近更新） */
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0L,

    /**
     * 用暖状态栈（32 位，见 [com.example.a666.data.SeasonStack]）：
     * `[状态码 2 位][季度栈 30 位]`，末位 = 本季。
     */
    @ColumnInfo(name = "season") val season: String = com.example.a666.data.SeasonStack.DEFAULT,
    /** 本季台账「缴费状态」原文（导入本季欠费表时带来） */
    @ColumnInfo(name = "cur_status") val curStatus: String = "",
    /** 本季台账「缴费日期」原文 */
    @ColumnInfo(name = "cur_pay_date") val curPayDate: String = "",
    /** 上年台账「缴费状态 / 缴费日期」原文（导入往年欠费表认到上一季时写入） */
    @ColumnInfo(name = "last_status") val lastStatus: String = "",
    @ColumnInfo(name = "last_pay_date") val lastPayDate: String = "",
    /** 在线查询备注：禁止缴费原因，正常为 "" */
    @ColumnInfo(name = "q_note") val qNote: String = "",
    /** 在线查询得到的建筑面积 / 供暖面积 / 应收（与台账列 build_area / heat_area / amount 分开存） */
    @ColumnInfo(name = "q_build_area") val qBuildArea: Double = 0.0,
    @ColumnInfo(name = "q_heat_area") val qHeatArea: Double = 0.0,
    @ColumnInfo(name = "q_receivable") val qReceivable: Double = 0.0,
    /** 本季查询时间（ms），0 = 迁移前的历史结果 */
    @ColumnInfo(name = "q_at") val qAt: Long = 0L
) {
    @Ignore private var pComm: String? = null
    @Ignore private var pBld: String? = null
    @Ignore private var pRoom: String? = null
    @Ignore private var pUnit: String? = null
    @Ignore private var pFloor: String? = null
    @Ignore private var pRoomNo: String? = null
    @Ignore private var pCard: String? = null
    @Ignore private var pRoomId: String? = null
    @Ignore private var pNote: String? = null
    @Ignore private var pCurStatus: String? = null
    @Ignore private var pCurPayDate: String? = null
    @Ignore private var pLastStatus: String? = null
    @Ignore private var pLastPayDate: String? = null
    @Ignore private var pQNote: String? = null

    val community: String get() = pComm ?: Sec.dec(cComm).also { pComm = it }
    val building: String get() = pBld ?: Sec.dec(cBld).also { pBld = it }
    val room: String get() = pRoom ?: Sec.dec(cRoom).also { pRoom = it }
    val unit: String get() = pUnit ?: Sec.dec(cUnit).also { pUnit = it }
    val floor: String get() = pFloor ?: Sec.dec(cFloor).also { pFloor = it }
    val roomNo: String get() = pRoomNo ?: Sec.dec(cRoomNo).also { pRoomNo = it }
    val cardNo: String get() = pCard ?: Sec.dec(cCard).also { pCard = it }
    val roomId: String get() = pRoomId ?: Sec.dec(cRoomId).also { pRoomId = it }
    val note: String get() = pNote ?: Sec.dec(cNote).also { pNote = it }
    val queryNote: String get() = pQNote ?: Sec.dec(qNote).also { pQNote = it }

    /** 本季状态码：00 已缴 / 01 未缴 / 10 禁止 / 11 未查 */
    val stateCode: String get() = com.example.a666.data.SeasonStack.code(season)
    val checked: Boolean get() = com.example.a666.data.SeasonStack.isChecked(season)


    companion object {
        fun of(
            community: String,
            building: String,
            room: String,
            unit: String,
            floor: String,
            roomNo: String,
            cardNo: String,
            buildArea: Double = 0.0,
            heatArea: Double = 0.0,
            amount: Double = 0.0,
            roomId: String = "",
            note: String = "",
            updatedAt: Long = 0L,
            season: String = com.example.a666.data.SeasonStack.DEFAULT,
            curStatus: String = "",
            curPayDate: String = "",
            lastStatus: String = "",
            lastPayDate: String = "",
            qNote: String = "",
            qBuildArea: Double = 0.0,
            qHeatArea: Double = 0.0,
            qReceivable: Double = 0.0,
            qAt: Long = 0L
        ) = UserInfoEntity(
            hComm = Sec.loc(community), cComm = Sec.enc(community),
            hBld = Sec.loc(building), cBld = Sec.enc(building),
            cRoom = Sec.enc(room), cUnit = Sec.enc(unit), hUnit = Sec.loc(unit),
            cFloor = Sec.enc(floor), cRoomNo = Sec.enc(roomNo),
            hCard = Sec.loc(cardNo), cCard = Sec.enc(cardNo),
            buildArea = buildArea, heatArea = heatArea, amount = amount,
            cRoomId = Sec.enc(roomId), cNote = Sec.enc(note),
            updatedAt = updatedAt,
            season = com.example.a666.data.SeasonStack.normalize(season),
            curStatus = Sec.enc(curStatus), curPayDate = Sec.enc(curPayDate),
            lastStatus = Sec.enc(lastStatus), lastPayDate = Sec.enc(lastPayDate),
            qNote = Sec.enc(qNote),
            qBuildArea = qBuildArea, qHeatArea = qHeatArea, qReceivable = qReceivable,
            qAt = qAt
        )
    }
}

// 【修改】增加 record_times 字段；v2 增加建筑面积 / 供暖面积 / 供暖应收（主库清空后违规卡片仍能显示）
// v8（violation.db）：补 (community, building) 复合索引——大楼查看按「小区 + 楼栋」读违规，
//                     原来只按 card_no 建了索引，这条查询每次都要全表扫。
@Entity(
    tableName = "violation_user",
    indices = [Index("card_no"), Index(value = ["community", "building"], name = "index_violation_user_community_building")]
)
data class ViolationUserEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "community") val community: String,
    @ColumnInfo(name = "building")  val building: String,
    @ColumnInfo(name = "room")      val room: String,
    @ColumnInfo(name = "unit")      val unit: String,
    @ColumnInfo(name = "floor")     val floor: String,
    @ColumnInfo(name = "room_no")   val roomNo: String,
    @ColumnInfo(name = "card_no")   val cardNo: String,
    @ColumnInfo(name = "violation_count") var violationCount: Int = 1,
    @ColumnInfo(name = "violation_time")  var violationTime: String = "",
    @ColumnInfo(name = "record_times")    var recordTimes: String = "", // 新增，存储历史记录（逗号分隔）
    @ColumnInfo(name = "is_paid")         var isPaid: Boolean = false,
    /** 建筑面积（标记违规时从查询结果抄一份，主库被清空后仍可显示） */
    @ColumnInfo(name = "build_area")      var buildArea: Double = 0.0,
    /** 供暖面积 */
    @ColumnInfo(name = "heat_area")       var heatArea: Double = 0.0,
    /** 供暖应收 */
    @ColumnInfo(name = "receivable")      var receivable: Double = 0.0
)

@Entity(tableName = "inspection_status")
data class InspectionStatusEntity(
    @PrimaryKey val community: String,
    @ColumnInfo(name = "inspected_buildings")   val inspectedBuildings: String = "",
    @ColumnInfo(name = "uninspected_buildings") val uninspectedBuildings: String = "",
    @ColumnInfo(name = "inspection_count")      val inspectionCount: Int = 0,
    @ColumnInfo(name = "interrupted_mark")      val interruptedMark: String = ""
)
