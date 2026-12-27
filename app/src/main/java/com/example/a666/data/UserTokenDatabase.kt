package com.example.a666.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.a666.data.dao.TokenMetaDao
import com.example.a666.data.dao.TokenVaultDao
import com.example.a666.data.entity.TokenEntity
import com.example.a666.data.entity.TokenMetaEntity

/**
 * Token 独立库（user_token_all.db）。
 *
 * 为什么从 violation.db 里拆出来：
 *  - Token 是所有在线查询共用的「钥匙」，不该跟违规台账同生共死；
 *  - 在线查询每秒几十上百次请求，Token 计数只该堵它自己的库，不能拖住违规保存 / OA / 热源；
 *  - 以后清违规库、换季、重建台账时，Token 不会跟着被误删。
 *
 * 加密方式**完全沿用现有那一套**，没有另起炉灶：
 *  - 整库 SQLCipher：口令来自 [DbKey.factory]，仍是一台设备一把本机主密钥；
 *  - 字段级确定性加密：[Seal.sealToken] / [Seal.unsealToken]，与旧库同一套；
 *  - Token 本体：[TokenCipher]（Android Keystore AES-GCM），明文 token 从不落库。
 *
 * 表名与字段沿用旧库 `token_vault`，迁移时逐行原样搬密文，不解密、不重封。
 *
 * **v2（1.9.10）**：去掉 `use_count`。SQLite 删不了列（旧版没有 DROP COLUMN），
 * 所以整表重建：改名列 → 建新表（12 列）→ 逐行搬密文（不碰 use_count）→ 删旧表 → 重建索引。
 */
@Database(
    entities = [TokenEntity::class, TokenMetaEntity::class],
    version = 2,
    exportSchema = false
)
abstract class UserTokenDatabase : RoomDatabase() {

    abstract fun tokenVaultDao(): TokenVaultDao

    companion object {
        /** 库文件名：所有 Token 读写都只认这个文件 */
        const val DB_NAME = "user_token_all.db"

        /** 界面别称 */
        const val ALIAS = "Token 独立库"

        /**
         * v1 → v2：去掉 `use_count`（整表重建）。
         *
         * 只搬数据不搬 `use_count`，其余列原样复制；索引名与 Room 生成的保持一致，
         * 否则 identity check 会判定结构不符。
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `token_vault` RENAME TO `token_vault_old`")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `token_vault` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`cipher` TEXT NOT NULL, " +
                        "`mask` TEXT NOT NULL, " +
                        "`note` TEXT NOT NULL, " +
                        "`sign_time` INTEGER NOT NULL, " +
                        "`time_source` TEXT NOT NULL, " +
                        "`source` TEXT NOT NULL, " +
                        "`created_at` INTEGER NOT NULL, " +
                        "`alive_status` INTEGER NOT NULL, " +
                        "`last_check_at` INTEGER NOT NULL, " +
                        "`alive_ms` INTEGER NOT NULL, " +
                        "`valid_ms` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "INSERT INTO `token_vault` (" +
                        "`id`,`cipher`,`mask`,`note`,`sign_time`,`time_source`,`source`," +
                        "`created_at`,`alive_status`,`last_check_at`,`alive_ms`,`valid_ms`) " +
                        "SELECT `id`,`cipher`,`mask`,`note`,`sign_time`,`time_source`,`source`," +
                        "`created_at`,`alive_status`,`last_check_at`,`alive_ms`,`valid_ms` " +
                        "FROM `token_vault_old`"
                )
                db.execSQL("DROP TABLE `token_vault_old`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_token_vault_sign_time` ON `token_vault` (`sign_time`)"
                )
            }
        }

        @Volatile
        private var instance: UserTokenDatabase? = null

        fun get(context: Context): UserTokenDatabase {
            instance?.let { return it }
            synchronized(this) {
                instance?.let { return it }
                val app = context.applicationContext
                FieldKeys.init(app)
                val built = Room.databaseBuilder(app, UserTokenDatabase::class.java, DB_NAME)
                    // 与其它库同一套 SQLCipher 口令；每个库文件各自有 salt
                    .openHelperFactory(DbKey.factory(app, DB_NAME))
                    .addMigrations(MIGRATION_1_2)
                    // Token 计数、列表、巡检只占自己的线程池，不和违规库 / OA / 热源抢
                    .setQueryExecutor(DbExecutors.query("user_token", 2))
                    .setTransactionExecutor(DbExecutors.transaction("user_token", 1))
                    .addCallback(DbKey.pragmaCallback)
                    .build()
                instance = built
                return built
            }
        }

        fun close() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }
    }
}
