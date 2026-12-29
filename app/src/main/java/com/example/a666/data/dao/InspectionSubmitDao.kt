package com.example.a666.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.a666.data.entity.InspectionSubmitEntity
import kotlinx.coroutines.flow.Flow

/**
 * 稽查上报队列（inspection_submit）。
 *
 * 不做字段级加密：这里只有户号/地址/说明/临时图路径，没有密码类内容；
 * 库本身是整库加密（DbKey），和违规台账同一个文件。
 */
@Dao
interface InspectionSubmitDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: InspectionSubmitEntity): Long

    @Query("SELECT * FROM inspection_submit WHERE id = :id")
    suspend fun byId(id: Long): InspectionSubmitEntity?

    @Query("SELECT * FROM inspection_submit WHERE idem_key = :key LIMIT 1")
    suspend fun byIdemKey(key: String): InspectionSubmitEntity?

    /** 队列：待提交/失败 + 最近的成功记录，按拍摄时间倒序 */
    @Query(
        "SELECT * FROM inspection_submit WHERE state IN (1, 2, 3, 4) " +
            "ORDER BY CASE WHEN state = 3 THEN 1 ELSE 0 END, captured_at DESC LIMIT 60"
    )
    fun observeQueue(): Flow<List<InspectionSubmitEntity>>

    @Query("SELECT * FROM inspection_submit WHERE state IN (1, 4) ORDER BY captured_at ASC LIMIT 10")
    suspend fun pending(): List<InspectionSubmitEntity>

    @Query("SELECT COUNT(*) FROM inspection_submit WHERE state IN (1, 2, 4)")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM inspection_submit WHERE card_no = :cardNo ORDER BY captured_at DESC LIMIT 1")
    suspend fun latestOfCard(cardNo: String): InspectionSubmitEntity?

    @Query("UPDATE inspection_submit SET state = :state WHERE id = :id")
    suspend fun setState(id: Long, state: Int)

    @Query("UPDATE inspection_submit SET state = :state, attempt = :attempt, last_error = :error WHERE id = :id")
    suspend fun markFailed(id: Long, state: Int, attempt: Int, error: String?)

    @Query("UPDATE inspection_submit SET state = 2, attempt = attempt + 1, submit_at = :at WHERE id = :id")
    suspend fun markSubmitting(id: Long, at: Long)

    @Query(
        "UPDATE inspection_submit SET state = 3, server_id = :serverId, server_audit_time = :auditTime, " +
            "aid = :aid, last_error = NULL, submit_at = :at, photos = '' WHERE id = :id"
    )
    suspend fun markSuccess(id: Long, serverId: String?, auditTime: String?, aid: String, at: Long)

    @Query("UPDATE inspection_submit SET aid = :aid WHERE id = :id")
    suspend fun setAid(id: Long, aid: String)

    @Query("UPDATE inspection_submit SET photos = '' WHERE id = :id")
    suspend fun clearPhotos(id: Long)

    @Query("DELETE FROM inspection_submit WHERE id = :id")
    suspend fun delete(id: Long)
}
