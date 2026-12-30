package com.example.a666.data.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.example.a666.data.Sec
import com.example.a666.data.SeasonStack
import com.example.a666.data.entity.UserInfoEntity
import com.example.a666.data.entity.WarmStatEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 用暖率统计的聚合结果。
 * - building / unit 为空串时表示该层级不区分（小区整体 / 整楼整体）
 * - total     总户数
 * - warmCur   本季用暖户数（season 状态码 = 00，即本季已缴费）
 * - warmLast  上一季用暖户数（season 季度栈第 2 位 = 0，即该季已缴费）
 */
data class WarmStatRow(
    val building: String = "",
    val unit: String = "",
    val total: Int = 0,
    val warmCur: Int = 0,
    val warmLast: Int = 0
)

/** 只取一列密文的投影（分组去重时用） */
data class CipherCell(@ColumnInfo(name = "v") val v: String = "")

/**
 * 小区统计（供暖大冒险的大地图用）：一行一个小区。
 * 返回值只有「密文列取一条」+ 计数，调用方自行解密名字，不额外读取任何户行。
 */
data class CommStatRow(
    @ColumnInfo(name = "name") val name: String = "",
    @ColumnInfo(name = "h") val h: String = "",
    @ColumnInfo(name = "n") val n: Int = 0,
    @ColumnInfo(name = "b") val b: Int = 0,
    /** 本季已缴费（用暖）户数：供暖大冒险的小区难度要按用暖率加权（面积金额都为 0 的不算用暖） */
    @ColumnInfo(name = "w") val w: Int = 0,
    /** 禁止缴费户数：每户让该小区的怪物难度额外 +2.0× */
    @ColumnInfo(name = "b10") val b10: Int = 0,
    /** 这个小区里有没有「终极关卡」（有效面积 > 1000㎡ 的户）：1 有 / 0 没有 */
    @ColumnInfo(name = "bg") val bg: Int = 0
)

/** 楼栋统计（小地图用） */
data class BldStatRow(
    @ColumnInfo(name = "name") val name: String = "",
    @ColumnInfo(name = "h") val h: String = "",
    @ColumnInfo(name = "n") val n: Int = 0,
    /** 这栋楼里有没有「终极关卡」（有效面积 > 1000㎡ 的户）：1 有 / 0 没有 */
    @ColumnInfo(name = "bg") val bg: Int = 0
)

/**
 * warm_stat 一行 → 展示用行。
 * 「查看用暖率」的两个入口（整楼明细、小区排行）原来各写了一遍同样的字段搬运，统一放这里。
 */
fun WarmStatEntity.toWarmStatRow() = WarmStatRow(building, unit, total, warmCur, warmLast)

/**
 * 用户信息 DAO。
 *
 * 1.3.30（v17）字段级加密后，所有按「小区 / 大楼 / 卡号」的过滤都改走 `h_*` 定位哈希列
 * （列上仍能走索引，SQL 侧性能与加密前一致）；需要「按名字排序 / 去重」的地方
 * 改成先按哈希分组、再在内存里解密排序（一个小区几十个楼栋，开销可忽略）。
 * 对外方法签名保持明文入参，调用方不用关心哈希。
 */
private const val IN_CHUNK = 800

@Dao
interface UserInfoDao {
    @Query("SELECT * FROM user_info") fun observeAll(): Flow<List<UserInfoEntity>>
    @Query("SELECT * FROM user_info") suspend fun getAll(): List<UserInfoEntity>

    // ── 原始（哈希入参）查询 ────────────────────────────────────────────
    @Query("SELECT * FROM user_info WHERE h_comm = :hComm AND h_bld = :hBld")
    suspend fun roomsRaw(hComm: String, hBld: String): List<UserInfoEntity>

    /**
     * 按卡号取户。
     * 走 `h_card`（确定性哈希，带索引）：卡号入库前已过 CardText.cleanCardNo 清洗，
     * 库里没有带空格的卡号，所以哈希能一一对上。
     */
    @Query("SELECT * FROM user_info WHERE h_card = :hCard LIMIT 1")
    suspend fun byCardRaw(hCard: String): UserInfoEntity?

    @Query("SELECT * FROM user_info WHERE h_card IN (:hCards)")
    suspend fun byCardsRaw(hCards: List<String>): List<UserInfoEntity>

    @Query("SELECT * FROM user_info WHERE h_comm IN (:hComms)")
    suspend fun byCommsRaw(hComms: List<String>): List<UserInfoEntity>

    /** 按 (h_comm, h_bld) 精确配对查询，避免两列 IN 产生跨小区交叉命中 */
    @Query("SELECT * FROM user_info WHERE (h_comm || '|' || h_bld) IN (:pairs)")
    suspend fun byCommBldPairsRaw(pairs: List<String>): List<UserInfoEntity>

    @Query("SELECT * FROM user_info WHERE h_bld IN (:hBlds)")
    suspend fun byBldsRaw(hBlds: List<String>): List<UserInfoEntity>

    @Query("SELECT MAX(c_comm) AS v FROM user_info WHERE c_comm <> '' GROUP BY h_comm")
    fun communitiesRaw(): Flow<List<CipherCell>>

    /**
     * 小区清单 + 户数 + 楼栋数 + 本季用暖户数 + 禁止缴费户数（供暖大冒险的「大地图」）。
     * 只做一次 GROUP BY，不把 3 万多户搬进内存；名字取该小区任意一行的密文（同组同值）。
     * 用暖口径：season 前两位 = 00（本季已缴），且面积与金额不能同时为 0——都为 0 的按欠费、不计用暖。
     * 面积/金额台账列与在线查询列（q_*）任一有值即算有计量数据。
     * 禁缴口径：season 前两位 = 10（禁止缴费户），每户给小区难度额外加权。
     */
    @Query(
        "SELECT MAX(c_comm) AS name, h_comm AS h, COUNT(*) AS n, COUNT(DISTINCT h_bld) AS b, " +
            "SUM(CASE WHEN substr(season, 1, 2) = '00' AND (" +
            "heat_area > 0 OR amount > 0 OR q_heat_area > 0 OR q_receivable > 0" +
            ") THEN 1 ELSE 0 END) AS w, " +
            "SUM(CASE WHEN substr(season, 1, 2) = '10' THEN 1 ELSE 0 END) AS b10, " +
            // 终极关卡（面积 > 1000㎡）的存在性：面积口径与 GameRepo 一致——台账供暖面积 > 在线查询供暖面积 > 建筑面积
            "MAX(CASE WHEN (CASE WHEN heat_area > 0 THEN heat_area " +
            "WHEN q_heat_area > 0 THEN q_heat_area ELSE build_area END) > 1000 THEN 1 ELSE 0 END) AS bg " +
            "FROM user_info WHERE c_comm <> '' GROUP BY h_comm"
    )
    suspend fun commStatsRaw(): List<CommStatRow>

    /** 某小区里的楼栋清单 + 户数（「小地图」） */
    @Query(
        "SELECT MAX(c_bld) AS name, h_bld AS h, COUNT(*) AS n, " +
            "MAX(CASE WHEN (CASE WHEN heat_area > 0 THEN heat_area " +
            "WHEN q_heat_area > 0 THEN q_heat_area ELSE build_area END) > 1000 THEN 1 ELSE 0 END) AS bg " +
            "FROM user_info WHERE h_comm = :hComm AND c_bld <> '' GROUP BY h_bld"
    )
    suspend fun bldStatsRaw(hComm: String): List<BldStatRow>

    @Query("SELECT MAX(c_bld) AS v FROM user_info WHERE h_comm = :hComm AND c_bld <> '' GROUP BY h_bld")
    suspend fun buildingsRaw(hComm: String): List<CipherCell>

    @Query("SELECT MAX(c_bld) AS v FROM user_info WHERE h_comm = :hComm AND c_bld <> '' GROUP BY h_bld")
    fun observeBuildingsRaw(hComm: String): Flow<List<CipherCell>>

    @Insert suspend fun insertAll(items: List<UserInfoEntity>)
    /** 整行更新（重新导入采暖用户信息表时覆盖档案字段，调用方已把 season/台账/查询结论沿用旧行） */
    @Update suspend fun updateAll(items: List<UserInfoEntity>)
    @Query("DELETE FROM user_info") suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM user_info") suspend fun count(): Int

    @Query("DELETE FROM user_info WHERE h_card IN (:hCards)")
    suspend fun deleteCardsRaw(hCards: List<String>)

    @Query("DELETE FROM user_info WHERE h_comm IN (:hComms)")
    suspend fun deleteCommsRaw(hComms: List<String>)
    @Query("DELETE FROM user_info WHERE h_comm = :hComm AND h_bld = :hBld")
    suspend fun deleteBldRaw(hComm: String, hBld: String)

    // ── 明文接口（内部转哈希） ─────────────────────────────────────────
    suspend fun getRooms(community: String, building: String): List<UserInfoEntity> =
        roomsRaw(Sec.loc(community), Sec.loc(building))
            .sortedWith(compareBy({ it.floor }, { it.unit }, { it.roomNo }))

    suspend fun getByCardNo(cardNo: String): UserInfoEntity? = byCardRaw(Sec.loc(cardNo))

    /** 按卡号集合取户（批量查档案用）：只读这批卡的行，不再把整表搬进内存 */
    suspend fun getByCardNos(cardNos: List<String>): List<UserInfoEntity> =
        Sec.locList(cardNos).filter { it.isNotEmpty() }.distinct().let { h ->
            if (h.isEmpty()) emptyList() else h.chunked(IN_CHUNK).flatMap { byCardsRaw(it) }
        }

    /** 只取这些小区的户（按小区跑批用），SQL 层过滤，不读全表再在内存里筛 */
    /** 只取这些小区的户（按小区跑批用），SQL 层过滤，不读全表再在内存里筛；自动分片避开 SQLite 999 变量上限 */
    suspend fun getByCommunities(communities: List<String>): List<UserInfoEntity> =
        Sec.locList(communities).filter { it.isNotEmpty() }.distinct().let { h ->
            if (h.isEmpty()) emptyList() else h.chunked(IN_CHUNK).flatMap { byCommsRaw(it) }
        }

    /** 只取指定小区里指定几栋楼的户（大楼查看页的「更新」用） */
    /** 只取指定小区里指定几栋楼的户（大楼查看页的「更新」用），严格按 (小区, 楼栋) 配对 */
    suspend fun getByCommunitiesAndBuildings(
        communities: List<String>,
        buildings: List<String>
    ): List<UserInfoEntity> {
        val c = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        val b = Sec.locList(buildings).filter { it.isNotEmpty() }.distinct()
        if (c.isEmpty() || b.isEmpty()) return emptyList()
        val pairs = ArrayList<String>(c.size * b.size)
        for (ch in c) for (bh in b) pairs.add("$ch|$bh")
        return pairs.chunked(IN_CHUNK).flatMap { byCommBldPairsRaw(it) }
    }

    /** 只知道楼栋名（未指定小区）时按楼栋哈希取户，自动分片 */
    suspend fun getByBuildingsOnly(buildings: List<String>): List<UserInfoEntity> =
        Sec.locList(buildings).filter { it.isNotEmpty() }.distinct().let { b ->
            if (b.isEmpty()) emptyList() else b.chunked(IN_CHUNK).flatMap { byBldsRaw(it) }
        }

    fun observeCommunities(): Flow<List<String>> =
        communitiesRaw().map { cells -> cells.map { Sec.dec(it.v) }.sorted() }

    suspend fun getBuildings(community: String): List<String> =
        buildingsRaw(Sec.loc(community)).map { Sec.dec(it.v) }.sorted()

    fun observeBuildings(community: String): Flow<List<String>> =
        observeBuildingsRaw(Sec.loc(community)).map { cells -> cells.map { Sec.dec(it.v) }.sorted() }

    @Query("UPDATE user_info SET last_status = :cStatus, last_pay_date = :cPayDate WHERE h_card IN (:hCards)")
    suspend fun setLastLedgerGroupRaw(hCards: List<String>, cStatus: String, cPayDate: String)

    suspend fun deleteByCommunities(communities: List<String>) {
        val h = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        h.chunked(IN_CHUNK).forEach { deleteCommsRaw(it) }
    }

    /** 按 h_card 哈希批量删除，分片防 IN 变量超限 */
    suspend fun deleteByCardHashes(hCards: List<String>) {
        hCards.filter { it.isNotEmpty() }.distinct().chunked(IN_CHUNK).forEach { deleteCardsRaw(it) }
    }

    suspend fun deleteByBuilding(community: String, building: String) =
        deleteBldRaw(Sec.loc(community), Sec.loc(building))

    // ── 用暖状态栈 season（32 位，见 SeasonStack） ───────────────────────

    /**
     * 本季结论回写（在线查询的一户）：状态码 + 本季位 + 查询备注/面积，一次 UPDATE 落定。
     * `substr(season, 3, 29)` 保住 Q1..Q29 这 29 位历史，只换掉 Q30（本季）。
     */
    @Query(
        """
        UPDATE user_info
        SET season = :code || substr(season, 3, 29) || :bit,
            q_note = :cNote, q_build_area = :buildArea, q_heat_area = :heatArea,
            q_receivable = :receivable, q_at = :at, updated_at = :at
        WHERE h_card = :hCard
        """
    )
    suspend fun writeResultRaw(
        hCard: String,
        code: String,
        bit: String,
        cNote: String,
        buildArea: Double,
        heatArea: Double,
        receivable: Double,
        at: Long
    )

    /**
     * 只改某一位季度位（导入往年欠费表用）。
     *
     * SQL 里不写算术：位置先算好，`head` = pos-1（左侧保留长度）、`tail` = pos+1（右侧起点）。
     * pos = 32 即本季（栈顶），pos = 3 即最老一季。
     */
    @Query(
        """
        UPDATE user_info
        SET season = substr(season, 1, :head) || :bit || substr(season, :tail)
        WHERE h_card IN (:hCards)
        """
    )
    suspend fun setSeasonBitRaw(hCards: List<String>, head: Int, tail: Int, bit: String)

    /** 清本季结论（全新一批查询前）：状态码回「未查询」，季度栈 30 位原样保留，q_* 清零 */
    @Query(
        """
        UPDATE user_info
        SET season = '11' || substr(season, 3, 30),
            q_note = '', q_build_area = 0, q_heat_area = 0, q_receivable = 0, q_at = 0
        """
    )
    suspend fun clearResultsAllRaw()

    @Query(
        """
        UPDATE user_info
        SET season = '11' || substr(season, 3, 30),
            q_note = '', q_build_area = 0, q_heat_area = 0, q_receivable = 0, q_at = 0
        WHERE h_comm IN (:hComms)
        """
    )
    suspend fun clearResultsInCommsRaw(hComms: List<String>)

    @Query(
        """
        UPDATE user_info
        SET season = '11' || substr(season, 3, 30),
            q_note = '', q_build_area = 0, q_heat_area = 0, q_receivable = 0, q_at = 0
        WHERE (h_comm || '|' || h_bld) IN (:pairs)
        """
    )
    suspend fun clearResultsInPairsRaw(pairs: List<String>)

    @Query(
        """
        UPDATE user_info
        SET season = '11' || substr(season, 3, 30),
            q_note = '', q_build_area = 0, q_heat_area = 0, q_receivable = 0, q_at = 0
        WHERE h_bld IN (:hBlds)
        """
    )
    suspend fun clearResultsBldsOnlyRaw(hBlds: List<String>)

    /**
     * 换季推进（整库一次 SQL）：状态码重置「未查询」、季度栈左移一位并补 `1`、
     * 本季台账承接为上年台账、本季查询结果清空。
     */
    @Query(
        """
        UPDATE user_info
        SET season = '11' || substr(substr(season, 3) || '1', -30),
            last_status = cur_status, last_pay_date = cur_pay_date,
            cur_status = '', cur_pay_date = '',
            q_note = '', q_build_area = 0, q_heat_area = 0, q_receivable = 0, q_at = 0
        """
    )
    suspend fun rolloverAllRaw()

    /** 名单：本季未缴（含禁止缴费）= 当季欠费名单 */
    @Query("SELECT c_card AS v FROM user_info WHERE ((season >= '01' AND season < '02') OR (season >= '10' AND season < '11'))")
    suspend fun curUnpaidCardNosRaw(): List<CipherCell>

    /** 名单：上一季未缴 = 上年欠费名单 */
    @Query("SELECT c_card AS v FROM user_info WHERE substr(season, 31, 1) = '1'")
    suspend fun lastUnpaidCardNosRaw(): List<CipherCell>

    @Query("SELECT c_card AS v FROM user_info")
    suspend fun allCardNosRaw(): List<CipherCell>

    @Query("SELECT COUNT(*) FROM user_info WHERE h_card = :hCard AND ((season >= '01' AND season < '02') OR (season >= '10' AND season < '11'))")
    suspend fun countUnpaidRaw(hCard: String): Int

    @Query("SELECT COUNT(*) FROM user_info WHERE ((season >= '01' AND season < '02') OR (season >= '10' AND season < '11'))")
    suspend fun countUnpaid(): Int

    // ── 明文接口 ───────────────────────────────────────────────────────
    /** 写一户本季查询结论：[code] ∈ 00/01/10，本季位自动按状态码推 */
    suspend fun writeResult(
        cardNo: String,
        code: String,
        note: String = "",
        buildArea: Double = 0.0,
        heatArea: Double = 0.0,
        receivable: Double = 0.0,
        at: Long = System.currentTimeMillis()
    ) = writeResultRaw(
        Sec.loc(cardNo), code, SeasonStack.bitOfCode(code).toString(),
        Sec.enc(note), buildArea, heatArea, receivable, at
    )

    /** 批量改某一位季度位（按卡号集合，500 一批）：pos = 32 - fromTop，head/tail 在 Kotlin 侧算好 */
    suspend fun setSeasonBit(cardNos: List<String>, fromTop: Int, bit: Char) {
        val pos = SeasonStack.LEN - fromTop
        if (pos < 3 || pos > SeasonStack.LEN) return
        val h = Sec.locList(cardNos).filter { it.isNotEmpty() }
        h.chunked(500).forEach { setSeasonBitRaw(it, pos - 1, pos + 1, bit.toString()) }
    }

    suspend fun curUnpaidCardNos(): List<String> = curUnpaidCardNosRaw().map { Sec.dec(it.v) }

    suspend fun lastUnpaidCardNos(): List<String> = lastUnpaidCardNosRaw().map { Sec.dec(it.v) }

    /** 按 (状态, 缴费日期) 分组批量写上年台账：几万行导入从几万次单条 UPDATE 降为几十次 IN 批量 UPDATE */
    suspend fun setLastLedgerMany(entries: Collection<Triple<String, String, String>>) {
        entries.groupBy({ it.second to it.third }, { Sec.loc(it.first) }).forEach { (pair, hCards) ->
            val cStatus = Sec.enc(pair.first)
            val cPayDate = Sec.enc(pair.second)
            hCards.filter { it.isNotEmpty() }.distinct().chunked(IN_CHUNK).forEach { part ->
                setLastLedgerGroupRaw(part, cStatus, cPayDate)
            }
        }
    }

    /** 清指定小区查询结果（自动分片） */
    suspend fun clearResultsInCommsFiltered(communities: List<String>) {
        val h = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        h.chunked(IN_CHUNK).forEach { clearResultsInCommsRaw(it) }
    }

    /** 按 (小区, 楼栋) 精确配对清查询结果，绝不交叉误清其他同名楼栋 */
    suspend fun clearResultsInCommBldPairs(communities: List<String>, buildings: List<String>) {
        val c = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        val b = Sec.locList(buildings).filter { it.isNotEmpty() }.distinct()
        if (c.isEmpty() || b.isEmpty()) return
        val pairs = ArrayList<String>(c.size * b.size)
        for (ch in c) for (bh in b) pairs.add("$ch|$bh")
        pairs.chunked(IN_CHUNK).forEach { clearResultsInPairsRaw(it) }
    }

    suspend fun clearResultsInBldsOnly(buildings: List<String>) {
        val b = Sec.locList(buildings).filter { it.isNotEmpty() }.distinct()
        b.chunked(IN_CHUNK).forEach { clearResultsBldsOnlyRaw(it) }
    }

    suspend fun allCardNos(): List<String> = allCardNosRaw().map { Sec.dec(it.v) }

    suspend fun countUnpaid(cardNo: String): Int = countUnpaidRaw(Sec.loc(cardNo))

}