package com.example.a666.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: OaCheckinLogEntity): Long

    @Update
    suspend fun updateRow(row: OaCheckinLogEntity)

    /**
     * 幂等写一次尝试（事务内读-判断-写）：
     * - 已有成功记录：返回 false，任何后来者都不能把它覆盖回失败或重复成功；
     * - 还没有记录：插入；已有未成功记录：按 id 更新。
     * 全程在一个事务里，并发写入不会把成功刷回失败。
     */
    @Transaction
    suspend fun upsertIfNotSuccess(row: OaCheckinLogEntity): Boolean {
        val old = find(row.accountId, row.date, row.windowIndex)
        if (old == null) return insertIgnore(row) != -1L
        if (old.success) return false
        // 「外出单覆盖跳过」也是一种终态：非成功的写入（例如撤销后手动测试失败）不能把它刷回失败。
        if (old.errcode == "SKIPPED_OUTING" && !row.success) return false
        updateRow(row.copy(id = old.id))
        return true
    }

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

    /** 这一天这个账号这个时段有没有成功记录，窗口结束前的兜底核对用它判断要不要补一次。 */
    @Query(
        "SELECT COUNT(*) FROM oa_checkin_log WHERE account_id = :accountId AND date = :date " +
            "AND window_index = :windowIndex AND success = 1 AND window_index >= 0"
    )
    suspend fun successCount(date: String, windowIndex: Int, accountId: Long): Int

    @Query("DELETE FROM oa_checkin_log")
    suspend fun deleteAll()
}
