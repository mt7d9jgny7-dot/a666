package com.example.a666.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.a666.data.Seal
import com.example.a666.data.entity.TokenEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Token 库（token_vault）。
 *
 * 两层加密叠着：
 *  - `cipher` 本来就是 TokenCipher（Keystore 密钥）的密文，明文 token 从不落库；
 *  - 现在整行文本列（cipher / mask / 时间来源 / 来源）又套了一层字段级确定性密文，
 *    所以就算有人把库文件整份解开（拿到 SQLCipher 口令），拿到的也不是 token。
 * 数值列（签发时间 / 存活状态）保持数值，排序与统计不受影响。
 *
 * 1.9.10 起去掉 `use_count`（取用次数统计）：这张票被复制了几次既不影响查询也不影响选票，
 * 还要为每次请求多写一次 UPDATE，收益为零。
 */
@Dao
interface TokenVaultDao {

    // ───────── 裸查询（密文进出） ─────────

    @Query("SELECT * FROM token_vault ORDER BY sign_time DESC, id DESC")
    fun sealedObserveAll(): Flow<List<TokenEntity>>

    @Query("SELECT * FROM token_vault ORDER BY sign_time DESC, id DESC")
    suspend fun sealedAll(): List<TokenEntity>

    // ───────── 迁移校验（只在 TokenDbMigrator 里用） ─────────

    @Query("DELETE FROM token_vault")
    suspend fun clearAll()

    @Query("SELECT * FROM token_vault WHERE id = :id")
    suspend fun sealedById(id: Long): TokenEntity?

    /** 最新一张「已验活」的票（[TokenEntity.ALIVE_OK]）：直接在 SQL 里挑，不再全表读出来筛 */
    @Query(
        "SELECT * FROM token_vault WHERE alive_status = 1 " +
            "ORDER BY sign_time DESC, id DESC LIMIT 1"
    )
    suspend fun sealedLatestAlive(): TokenEntity?

    @Insert
    suspend fun insertSealed(item: TokenEntity): Long

    @Query("DELETE FROM token_vault WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        """
        UPDATE token_vault
        SET alive_status = :status, last_check_at = :checkAt, alive_ms = :aliveMs
        WHERE id = :id
        """
    )
    suspend fun updateAlive(id: Long, status: Int, checkAt: Long, aliveMs: Long)

    // ───────── 对外明文接口 ─────────

    fun observeAll(): Flow<List<TokenEntity>> =
        sealedObserveAll().map { list -> list.map(Seal::unsealToken) }

    suspend fun getAll(): List<TokenEntity> = sealedAll().map(Seal::unsealToken)

    suspend fun getById(id: Long): TokenEntity? = sealedById(id)?.let(Seal::unsealToken)

    /** 最新一张有效票（明文），库里没有时返回 null */
    suspend fun latestAlive(): TokenEntity? = sealedLatestAlive()?.let(Seal::unsealToken)

    suspend fun insert(item: TokenEntity): Long = insertSealed(Seal.sealToken(item))
}
