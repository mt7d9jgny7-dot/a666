package com.example.a666.data.wh

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * 物化库（wh_heating.db / wh_quanwang.db）的表结构。两库结构完全对称，换一个文件就是另一套业务。
 *
 * 每一列的性质分两类：
 *  - **定位列**（`h_comm` / `h_bld`）：[WhCrypto.loc] 确定性哈希，明文十六进制，可建索引、可做主键；
 *  - **数据列**（`payload` 等）：[WhCrypto.enc] 字段级密文，只能整段解开用，不能比较。
 *
 * 没有第三类：连「小区叫什么」这种名字都不落明文——名字在 payload 里，跟着密文走。
 */

/** 一栋楼的矩阵（一行一栋楼） */
@Entity(tableName = "mx_building", primaryKeys = ["h_comm", "h_bld"])
data class WhMatrixRow(
    /** 小区名定位哈希 */
    @ColumnInfo(name = "h_comm") val hComm: String,
    /** 楼栋名定位哈希 */
    @ColumnInfo(name = "h_bld") val hBld: String,
    /** 整栋矩阵 JSON 的密文 */
    @ColumnInfo(name = "payload") val payload: String,
    /** 格子数（明文计数，用于校验解码是否完整；不含任何业务信息） */
    @ColumnInfo(name = "cells") val cells: Int,
    /** 写入时的数据版本；与 wh_meta.ver 不一致 = 已过期，需要重算 */
    @ColumnInfo(name = "ver") val ver: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** 一个小区一行：用暖率汇总（三个粒度打包）+ 该小区大楼矩阵索引项 */
@Entity(tableName = "sum_community", primaryKeys = ["h_comm"])
data class WhSummaryRow(
    @ColumnInfo(name = "h_comm") val hComm: String,
    /**
     * 该小区所有大楼的矩阵索引：`h_bld` 逗号分隔（明文哈希）。
     * 全集在索引项里，按楼取矩阵时不必再扫 mx_building 全表。
     */
    @ColumnInfo(name = "bld_index") val bldIndex: String,
    /** 用暖率汇总 JSON 的密文（小区 / 楼栋 / 单元三层都在里面，含小区与楼栋名字） */
    @ColumnInfo(name = "payload") val payload: String,
    @ColumnInfo(name = "ver") val ver: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** 库级元信息：数据版本号。任何一次数据改动都 +1，所有物化行随之失效 */
@Entity(tableName = "wh_meta")
data class WhMeta(
    @PrimaryKey val id: Int = 0,
    @ColumnInfo(name = "ver") val ver: Long = 0L
)

/**
 * 「全网小区」页的最后一次快照（一个换热系统 = 一行）。
 *
 * 这页数据来自全网平衡平台的实时接口，一次刷新要跑十几批请求（十几秒到半分钟）。
 * 把上次结果整片落库，进页面先秒显上次的数据（标注刷新时间），再在后台照常刷新、覆盖写回。
 * 这里不参与 ver 失效机制：平台的实时值本来就靠「刷新」，不靠本地数据改动。
 */
@Entity(tableName = "station_cache", primaryKeys = ["h_key"])
data class StationCacheRow(
    /** `小区名|分区` 的确定性哈希（同一张卡片永远同一个键，刷新时 REPLACE 覆盖） */
    @ColumnInfo(name = "h_key") val hKey: String,
    /** 单张卡片 JSON 的密文（含小区名、分区、站号、数据时间、15 个点位值） */
    @ColumnInfo(name = "payload") val payload: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Dao
interface WhDao {

    @Query("SELECT * FROM wh_meta WHERE id = 0 LIMIT 1")
    suspend fun meta(): WhMeta?

    /**
     * 订阅库级版本号：任何一次 [com.example.a666.logic.WhMaterializer.invalidate]（查询收尾、
     * 更新室温、标记违规、导入、清空）都会把它 +1，界面据此原地重算矩阵，
     * 不用退出重进页面才看到新数据。
     */
    @Query("SELECT ver FROM wh_meta WHERE id = 0 LIMIT 1")
    fun observeVer(): Flow<Long?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMeta(meta: WhMeta)

    @Query("SELECT * FROM mx_building WHERE h_comm = :hComm AND h_bld = :hBld LIMIT 1")
    suspend fun matrix(hComm: String, hBld: String): WhMatrixRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMatrix(row: WhMatrixRow)

    @Query("SELECT COUNT(*) FROM mx_building")
    suspend fun matrixCount(): Int

    @Query("DELETE FROM mx_building")
    suspend fun clearMatrix()

    @Query("SELECT * FROM sum_community WHERE h_comm = :hComm LIMIT 1")
    suspend fun summary(hComm: String): WhSummaryRow?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSummary(row: WhSummaryRow)

    @Query("SELECT COUNT(*) FROM sum_community")
    suspend fun summaryCount(): Int

    @Query("DELETE FROM sum_community")
    suspend fun clearSummary()

    // ───── 全网小区快照（仅 wh_quanwang.db 有这张表） ─────

    @Query("SELECT * FROM station_cache ORDER BY h_key")
    suspend fun stations(): List<StationCacheRow>

    @Query("SELECT MAX(updated_at) FROM station_cache")
    suspend fun stationUpdatedAt(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putStation(row: StationCacheRow)

    @Query("DELETE FROM station_cache WHERE h_key NOT IN (:keys)")
    suspend fun pruneStations(keys: List<String>)

    @Query("DELETE FROM station_cache")
    suspend fun clearStations()

    @Query("SELECT COUNT(*) FROM station_cache")
    suspend fun stationCount(): Int
}
