package com.example.a666.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.a666.data.Seal
import com.example.a666.data.entity.OaCheckinLogEntity
import com.example.a666.data.entity.OaFenceEntity
import com.example.a666.data.entity.OaUserEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Dao
interface OaUserDao {

    @Query("SELECT * FROM oa_user ORDER BY updated_at DESC")
    suspend fun sealedList(): List<OaUserEntity>

    @Query("SELECT * FROM oa_user ORDER BY updated_at DESC")
    fun sealedObserveList(): Flow<List<OaUserEntity>>

    @Query("SELECT * FROM oa_user WHERE id = :id LIMIT 1")
    suspend fun sealedById(id: Long): OaUserEntity?

    @Query("SELECT * FROM oa_user WHERE account = :sealedAccount LIMIT 1")
    suspend fun sealedFindByAccount(sealedAccount: String): OaUserEntity?

    @Query("SELECT COUNT(*) FROM oa_user")
    suspend fun count(): Int

    @Insert
    suspend fun insertSealed(row: OaUserEntity): Long

    @Update
    suspend fun updateSealed(row: OaUserEntity)

    @Query("DELETE FROM oa_user WHERE id = :id")
    suspend fun delete(id: Long)

    suspend fun list(): List<OaUserEntity> = sealedList().map(Seal::unsealOaUser)
    fun observeList(): Flow<List<OaUserEntity>> = sealedObserveList().map { rows -> rows.map(Seal::unsealOaUser) }
    suspend fun byId(id: Long): OaUserEntity? = sealedById(id)?.let(Seal::unsealOaUser)
    suspend fun findByAccount(account: String): OaUserEntity? =
        sealedFindByAccount(Seal.enc(account))?.let(Seal::unsealOaUser)
    suspend fun insert(row: OaUserEntity): Long = insertSealed(Seal.sealOaUser(row))
    suspend fun update(row: OaUserEntity) = updateSealed(Seal.sealOaUser(row))
}

@Dao
interface OaFenceDao {

    @Query("SELECT * FROM oa_fence ORDER BY updated_at DESC")
    suspend fun sealedList(): List<OaFenceEntity>

    @Query("SELECT * FROM oa_fence ORDER BY updated_at DESC")
    fun sealedObserveList(): Flow<List<OaFenceEntity>>

    @Query("SELECT * FROM oa_fence WHERE id = :id LIMIT 1")
    suspend fun sealedById(id: Long): OaFenceEntity?

    @Query("SELECT COUNT(*) FROM oa_fence")
    suspend fun count(): Int

    @Insert
    suspend fun insertSealed(row: OaFenceEntity): Long

    @Update
    suspend fun updateSealed(row: OaFenceEntity)

    @Query("DELETE FROM oa_fence WHERE id = :id")
    suspend fun delete(id: Long)

    suspend fun list(): List<OaFenceEntity> = sealedList().map(Seal::unsealOaFence)
    fun observeList(): Flow<List<OaFenceEntity>> = sealedObserveList().map { rows -> rows.map(Seal::unsealOaFence) }
    suspend fun byId(id: Long): OaFenceEntity? = sealedById(id)?.let(Seal::unsealOaFence)
    suspend fun insert(row: OaFenceEntity): Long = insertSealed(Seal.sealOaFence(row))
    suspend fun update(row: OaFenceEntity) = updateSealed(Seal.sealOaFence(row))
}

@Dao
interface OaCheckinLogDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: OaCheckinLogEntity): Long

    /** 只看当天的执行记录（界面用）。 */
    @Query("SELECT * FROM oa_checkin_log WHERE date = :date ORDER BY fired_at DESC LIMIT :limit")
    fun observeByDate(date: String, limit: Int = 30): Flow<List<OaCheckinLogEntity>>

    /** 删掉除指定日期以外的记录，即跨天后自动清空。 */
    @Query("DELETE FROM oa_checkin_log WHERE date <> :date")
    suspend fun deleteOtherDates(date: String): Int

    @Query(
        "SELECT * FROM oa_checkin_log WHERE account_id = :accountId AND date = :date " +
            "AND window_index = :windowIndex LIMIT 1"
    )
    suspend fun find(accountId: Long, date: String, windowIndex: Int): OaCheckinLogEntity?

    /** 这一天这个时段有没有成功记录，窗口结束前的兜底核对用它判断要不要补一次。 */
    @Query(
        "SELECT COUNT(*) FROM oa_checkin_log WHERE date = :date AND window_index = :windowIndex " +
            "AND success = 1 AND window_index >= 0"
    )
    suspend fun successCount(date: String, windowIndex: Int): Int

    @Query("DELETE FROM oa_checkin_log")
    suspend fun deleteAll()
}
