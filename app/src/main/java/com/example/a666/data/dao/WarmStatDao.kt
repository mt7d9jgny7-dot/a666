package com.example.a666.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.a666.data.Sec
import com.example.a666.data.entity.WarmStatEntity

/** 单元粒度的原始聚合结果（密文投影），供 WarmStatBuilder 汇总成三层并写入 warm_stat */
data class UnitAggRaw(
    @androidx.room.ColumnInfo(name = "h_comm") val hComm: String,
    @androidx.room.ColumnInfo(name = "c_comm") val cComm: String,
    @androidx.room.ColumnInfo(name = "h_bld") val hBld: String,
    @androidx.room.ColumnInfo(name = "c_bld") val cBld: String,
    @androidx.room.ColumnInfo(name = "h_unit") val hUnit: String,
    @androidx.room.ColumnInfo(name = "c_unit") val cUnit: String,
    val total: Int,
    val warmCur: Int,
    val warmLast: Int
) {
    val community: String get() = Sec.dec(cComm)
    val building: String get() = Sec.dec(cBld)
    val unit: String get() = Sec.dec(cUnit)
}

/** 单元粒度的明文聚合结果 */
data class UnitAggRow(
    val community: String,
    val building: String,
    val unit: String,
    val total: Int,
    val warmCur: Int,
    val warmLast: Int
)

/**
 * 用暖率汇总 DAO。
 *
 * 1.3.30 起 warm_stat 表也是密文 + 定位哈希：主键 (h_comm, h_bld, h_unit)。
 * 聚合仍然由 SQLite 一次算完（CASE / SUM / COUNT 都是数值列，加密不影响），
 * 只是分组键换成哈希、明文列取 `MIN(c_*)` 作代表（同一组里明文相同）。
 */
@Dao
interface WarmStatDao {
    /** 单元粒度聚合：一次扫描算出所有小区的总户数 / 今年用暖 / 上年用暖 */
    @Query(
        """
        SELECT u.h_comm AS h_comm, MAX(u.c_comm) AS c_comm,
               u.h_bld AS h_bld, MAX(u.c_bld) AS c_bld,
               u.h_unit AS h_unit, MAX(u.c_unit) AS c_unit,
               COUNT(*) AS total,
               SUM(CASE WHEN substr(u.season, 1, 2) = '00' THEN 1 ELSE 0 END) AS warmCur,
               SUM(CASE WHEN substr(u.season, 31, 1) = '0' THEN 1 ELSE 0 END) AS warmLast
        FROM user_info u
        GROUP BY u.h_comm, u.h_bld, u.h_unit
        """
    )
    suspend fun aggregateUnitsRaw(): List<UnitAggRaw>

    /**
     * 只聚合指定小区（大楼查看页「更新」、按小区查完后重建用）。
     *
     * 没有这条查询时，改一个小区也要把 3.7 万户 × 3 张表聚合一遍再把别的小区的行在内存里丢掉，
     * 查完一栋楼要白等好几秒。
     */
    @Query(
        """
        SELECT u.h_comm AS h_comm, MAX(u.c_comm) AS c_comm,
               u.h_bld AS h_bld, MAX(u.c_bld) AS c_bld,
               u.h_unit AS h_unit, MAX(u.c_unit) AS c_unit,
               COUNT(*) AS total,
               SUM(CASE WHEN substr(u.season, 1, 2) = '00' THEN 1 ELSE 0 END) AS warmCur,
               SUM(CASE WHEN substr(u.season, 31, 1) = '0' THEN 1 ELSE 0 END) AS warmLast
        FROM user_info u
        WHERE u.h_comm IN (:hComms)
        GROUP BY u.h_comm, u.h_bld, u.h_unit
        """
    )
    suspend fun aggregateUnitsInRaw(hComms: List<String>): List<UnitAggRaw>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<WarmStatEntity>)

    @Query("DELETE FROM warm_stat")
    suspend fun clearAll()

    @Query("DELETE FROM warm_stat WHERE h_comm IN (:hComms)")
    suspend fun deleteCommsRaw(hComms: List<String>)

    @Query("SELECT COUNT(*) FROM warm_stat WHERE h_comm = :hComm AND scope = 0")
    suspend fun countCommunityRaw(hComm: String): Int

    @Query("SELECT * FROM warm_stat WHERE h_comm = :hComm AND scope = 0 LIMIT 1")
    suspend fun getCommunityRaw(hComm: String): WarmStatEntity?

    @Query("SELECT * FROM warm_stat WHERE h_comm = :hComm AND h_bld = :hBld AND scope = 1 LIMIT 1")
    suspend fun getBuildingRaw(hComm: String, hBld: String): WarmStatEntity?

    @Query("SELECT * FROM warm_stat WHERE h_comm = :hComm AND h_bld = :hBld AND scope = 2")
    suspend fun getUnitsRaw(hComm: String, hBld: String): List<WarmStatEntity>

    /**
     * 取该小区所有楼栋（scope = 1），按今年用暖率从高到低排；同率按楼号在内存里重排。
     * 楼号里的「#」在 SQL 里只做字符串兜底排序，最终顺序由 Kotlin 侧按数字重排。
     */
    @Query(
        """
        SELECT * FROM warm_stat
        WHERE h_comm = :hComm AND scope = 1
        ORDER BY (warmCur * 1.0 / CASE WHEN total <= 0 THEN 1 ELSE total END) DESC
        """
    )
    suspend fun getBuildingsRaw(hComm: String): List<WarmStatEntity>

    // ── 明文接口（内部转哈希） ─────────────────────────────────────────
    suspend fun aggregateUnits(): List<UnitAggRow> = aggregateUnitsRaw().map { it.toRow() }

    suspend fun aggregateUnitsIn(communities: List<String>): List<UnitAggRow> {
        val h = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        if (h.isEmpty()) return emptyList()
        return h.chunked(800).flatMap { part -> aggregateUnitsInRaw(part).map { it.toRow() } }
    }

    suspend fun deleteByCommunities(communities: List<String>) {
        val h = Sec.locList(communities).filter { it.isNotEmpty() }.distinct()
        h.chunked(800).forEach { deleteCommsRaw(it) }
    }

    suspend fun countCommunity(community: String): Int = countCommunityRaw(Sec.loc(community))

    suspend fun getCommunity(community: String): WarmStatEntity? = getCommunityRaw(Sec.loc(community))

    suspend fun getBuilding(community: String, building: String): WarmStatEntity? =
        getBuildingRaw(Sec.loc(community), Sec.loc(building))

    suspend fun getUnits(community: String, building: String): List<WarmStatEntity> =
        getUnitsRaw(Sec.loc(community), Sec.loc(building))
            .sortedWith(compareBy { it.unit })

    suspend fun getBuildings(community: String): List<WarmStatEntity> =
        getBuildingsRaw(Sec.loc(community))

    private fun UnitAggRaw.toRow() = UnitAggRow(community, building, unit, total, warmCur, warmLast)
}
