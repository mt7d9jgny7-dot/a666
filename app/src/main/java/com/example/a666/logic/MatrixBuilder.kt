package com.example.a666.logic

import com.example.a666.data.SeasonStack
import com.example.a666.data.entity.*

enum class MatrixCellStatus(
    /** 角标短字（卡片右上角、矩阵图例共用） */
    val shortName: String,
    /** 状态字的内置默认色（自定义配色没生效时的回退，与显示设置里的默认值一致） */
    val defTagColor: Int
) {
    PAID_CURRENT("交", 0xFF1B5E20.toInt()),            // 1. 当年已缴（绿）
    NEW_USER("新", 0xFF1B5E20.toInt()),               // 2. 新缴费（去年欠当年交，黄）
    OWED_CURRENT("未", 0xFFE57373.toInt()),           // 3. 欠费（灰）
    OWED_CURRENT_PAID_LAST("上年用暖", 0xFFD32F2F.toInt()), // 4. 上年用暖、当年欠（红）
    VIOLATION("违", 0xFFB71C1C.toInt())               // 5. 违规用户（黑）
}

data class MatrixColumn(val unit: String, val roomNo: String)
data class RoomCell(
    val display: String,
    val cardNo: String,
    val status: MatrixCellStatus,
    val violationCount: Int = 0,
    val unit: String = "",
    val floor: String = "",
    val roomNo: String = "",
    val room: String = "",
    /** 服务端禁止缴费（query_result.status = 2），房间号后面标「[禁]」 */
    val forbidden: Boolean = false,
    /** 有室内温度记录（room_temp 里有这个卡号），卡号后面标「[温]」 */
    val hasTemp: Boolean = false
)

data class BuildingMatrix(
    val community: String, val building: String,
    val floors: List<String>, val columns: List<MatrixColumn>,
    val cells: Map<Pair<String, MatrixColumn>, RoomCell>
)

private val numComparator = Comparator<String> { a, b ->
    val da = a.toDoubleOrNull(); val db = b.toDoubleOrNull()
    when {
        da != null && db != null -> da.compareTo(db)
        da != null -> -1
        db != null -> 1
        else -> a.compareTo(b)
    }
}

// 文本清洗与卡号规范化统一在 CardText（同一套规则、不再每户编译正则）

/** 绘制位置：楼层行、格子内房号、所在列（室号），以及预先洗好的列键与位置键 */
private data class PlacedRoom(
    val entity: UserInfoEntity,
    val floor: String,
    val display: String,
    val columnRoom: String,
    /** clean 后的单元号，列键与位置键共用，不再重复清洗 */
    val unitKey: String,
    /** 原始字段清洗后的位置键（匹配用，与绘制坐标无关） */
    val posKey: String
)

/** 单元形态统计：户数 + 出现过的楼层值（判「单元被写进楼层」用） */
private class UnitStat {
    var count = 0
    val floors = HashSet<String>(2)
}

object MatrixBuilder {

    /**
     * 位置键：小区|大楼|单元|楼层|室号（都按 CardText 口径清洗）。
     * 今年欠费、去年欠费、违规记录、房间四处原来各拼了一遍同样的五段字符串，这里收成一个来源。
     */
    private fun joinPos(c: String, b: String, u: String, f: String, r: String): String = "$c|$b|$u|$f|$r"

    /**
     * 判断这栋楼是否属于「单元被写进了楼层」的错位数据。
     *
     * 公司导出的部分小区（花城小区全部楼栋）把单元号存到了 floor 字段：每个单元只占一行，
     * room_no 反而是单元内的户序（1..12，每层两户）。
     * 判据：≥2 个单元、每个单元在库里只有一个 floor 值、每单元户数 ≥4 且为偶数。
     *
     * 单次遍历统计，不再 groupBy 出中间列表再逐组 map/distinct。
     */
    private fun isUnitAsFloorLayout(rooms: List<UserInfoEntity>, clean: (String) -> String): Boolean {
        val units = HashMap<String, UnitStat>()
        for (r in rooms) {
            val u = clean(r.unit)
            if (u.isEmpty()) continue
            val st = units.getOrPut(u) { UnitStat() }
            st.count++
            st.floors.add(clean(r.floor))
        }
        if (units.size < 2) return false
        var evenCount = 0
        for (st in units.values) {
            if (st.floors.size != 1) return false
            // 至少过半的单元户数一致且为偶数，才算形态统一（个别单元缺户也能还原）
            if (st.count >= 4 && st.count % 2 == 0) evenCount++
        }
        return evenCount * 2 >= units.size
    }

    /**
     * 按「每层两户」把单元内户序换算成 楼层 + 室号（1→1层01室、2→1层02室、3→2层01室…）。
     * 只用于决定格子放在哪一行哪一列，格子里的房号仍显示库里原值。
     */
    private fun placeAsUnitAsFloor(
        rooms: List<UserInfoEntity>,
        clean: (String) -> String,
        posOf: (UserInfoEntity, String) -> String
    ): List<PlacedRoom> = rooms.map { r ->
        val unitKey = clean(r.unit)
        val pos = posOf(r, unitKey)
        val seq = r.roomNo.trim().toDoubleOrNull()?.toInt()
        if (seq != null && seq >= 1) {
            val f = (seq + 1) / 2
            val roomIdx = if (seq % 2 == 1) 1 else 2
            val label = if (r.room.isNotBlank()) r.room else "${r.unit}-${f}0$roomIdx"
            PlacedRoom(r, f.toString(), label, roomIdx.toString(), unitKey, pos)
        } else {
            // 户序不是数字：退回按单元内原始顺序两户一层
            PlacedRoom(
                r, r.floor,
                if (r.room.isNotBlank()) r.room else "${r.unit}-${r.roomNo}",
                r.roomNo, unitKey, pos
            )
        }
    }

    fun build(
        rooms: List<UserInfoEntity>,
        violations: List<ViolationUserEntity>,
        community: String,
        building: String,
        tempCards: Collection<String> = emptySet()
    ): BuildingMatrix {

        // 一栋楼里小区/大楼/单元/楼层/室号的取值种类很少（1 个小区、1 栋楼、几个单元、几十层），
        // 但同一个值会被反复清洗上百次。这里按原值缓存清洗结果，整栋楼只洗几十次。
        val cleanCache = HashMap<String, String>(64)
        val clean: (String) -> String = { s -> cleanCache.getOrPut(s) { CardText.clean(s) } }
        val cardCache = HashMap<String, String>(64)
        val card: (String) -> String = { s -> cardCache.getOrPut(s) { CardText.cleanCardNo(s) } }

        // 禁止缴费不再另取卡号集合：状态码 10 就在本栋楼的户上（v23 起 query_result 已并入 user_info）

        // 有室温记录的卡号（室温室一户一条，直接按卡号比对）
        val tempSet = HashSet<String>(tempCards.size * 2)
        for (c in tempCards) {
            val k = card(c)
            if (k.isNotEmpty()) tempSet.add(k)
        }

        // 本季 / 上一季欠费直接由 user_info.season 判（v23 起 owe_current / owe_last_year 已并入），
        // 卡号与位置两套集合都建，卡号对不上时位置仍能匹配。
        val currentCards = HashSet<String>(rooms.size)
        val currentPos = HashSet<String>(rooms.size)
        val lastCards = HashSet<String>(rooms.size)
        val lastPos = HashSet<String>(rooms.size)
        for (r in rooms) {
            val k = card(r.cardNo)
            val pos = joinPos(clean(r.community), clean(r.building), clean(r.unit), clean(r.floor), clean(r.roomNo))
            val code = SeasonStack.code(r.season)
            if (code == SeasonStack.CODE_UNPAID || code == SeasonStack.CODE_BLOCKED) {
                if (k.isNotEmpty()) currentCards.add(k)
                currentPos.add(pos)
            }
            if (SeasonStack.bitAt(r.season, 1) == '1') {
                if (k.isNotEmpty()) lastCards.add(k)
                lastPos.add(pos)
            }
        }

        // 违规记录按卡号和位置双重保存，确保哪怕卡号对不上，位置也能对得上；同卡号只留第一条
        val violationCards = HashMap<String, ViolationUserEntity>()
        val violationPos = HashMap<String, ViolationUserEntity>()
        for (v in violations) {
            val k = card(v.cardNo)
            if (k.isNotEmpty()) violationCards.putIfAbsent(k, v)
            violationPos.putIfAbsent(
                joinPos(clean(v.community), clean(v.building), clean(v.unit), clean(v.floor), clean(v.roomNo)), v
            )
        }

        val posOf: (UserInfoEntity, String) -> String = { r, unitKey ->
            joinPos(clean(r.community), clean(r.building), unitKey, clean(r.floor), clean(r.roomNo))
        }

        // 【单元当楼层还原】只改绘制坐标，匹配仍用原始 unit/floor/roomNo
        val placed: List<PlacedRoom> =
            if (isUnitAsFloorLayout(rooms, clean)) placeAsUnitAsFloor(rooms, clean, posOf)
            else rooms.map { r ->
                val unitKey = clean(r.unit)
                PlacedRoom(
                    r,
                    r.floor,
                    if (r.room.isNotBlank()) r.room else {
                        if (r.unit.isNotBlank()) "${r.unit}-${r.roomNo}" else r.roomNo
                    },
                    r.roomNo,
                    unitKey,
                    posOf(r, unitKey)
                )
            }

        val floors = placed.map { it.floor }.distinct().sortedWith(numComparator)
        val columns = placed.map { MatrixColumn(it.unitKey, it.columnRoom) }.distinct()
            .sortedWith { o1, o2 ->
                val unitCompare = numComparator.compare(o1.unit, o2.unit)
                if (unitCompare != 0) unitCompare else numComparator.compare(o1.roomNo, o2.roomNo)
            }

        val cells = HashMap<Pair<String, MatrixColumn>, RoomCell>(placed.size * 2)

        for (p in placed) {
            val r = p.entity
            val col = MatrixColumn(p.unitKey, p.columnRoom)
            val roomCard = card(r.cardNo)
            val hasCard = roomCard.isNotEmpty()

            val inCurrent = (hasCard && roomCard in currentCards) || p.posKey in currentPos
            val inLast = (hasCard && roomCard in lastCards) || p.posKey in lastPos

            // 优先卡号匹配违规，其次位置匹配
            val violation = (if (hasCard) violationCards[roomCard] else null) ?: violationPos[p.posKey]

            // 状态判定与单户/批量查询共用同一套规则（CardText.statusOf），改优先级只改一处
            val status = CardText.statusOf(inCurrent, inLast, violation != null)

            cells[p.floor to col] = RoomCell(
                display = p.display,
                cardNo = r.cardNo,
                status = status,
                violationCount = violation?.violationCount ?: 0,
                unit = r.unit,
                floor = p.floor,
                roomNo = p.display,
                room = r.room,
                forbidden = r.stateCode == SeasonStack.CODE_BLOCKED,
                hasTemp = hasCard && roomCard in tempSet
            )
        }
        return BuildingMatrix(community, building, floors, columns, cells)
    }
}
