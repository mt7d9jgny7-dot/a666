package com.example.a666.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.a666.data.dao.OaCheckinLogDao
import com.example.a666.data.dao.OaFenceDao
import com.example.a666.data.dao.OaUserDao
import com.example.a666.data.dao.PlatformAccountDao
import com.example.a666.data.dao.ViolationUserDao
import com.example.a666.data.entity.OaCheckinLogEntity
import com.example.a666.data.entity.OaFenceEntity
import com.example.a666.data.entity.OaUserEntity
import com.example.a666.data.entity.PlatformAccountEntity
import com.example.a666.data.entity.ViolationUserEntity

/**
 * 违规记录独立数据库（violation.db）。
 *
 * 为什么要单独一个库：「清空数据库」「删除大楼数据」「换季」这些操作都只动 heating.db，
 * 一旦违规记录和普通业务表放在同一个库里，很容易被顺手清掉。现在违规数据放在另一个
 * 文件里，而且**不注册 fallbackToDestructiveMigration**——即使 heating.db 因为版本
 * 对不上被重建，违规记录也一行都不会丢。
 *
 * **版本 10，不再带任何历史迁移（1.9.7 起）**：
 *  - v2 补 build_area / heat_area / receivable；
 *  - v3 建 token_vault（Token 早已搬到 user_token_all.db，1.9.10 起本库彻底不再声明该表）；
 *  - v4 platform_account 搬进本库；
 *  - v5 字段级加密（[FieldSeal]，历史明文封成 `v2:` 密文）；
 *  - v6 字段密钥改按设备派生（重封成 `v4:`）；
 *  - v7 token_vault 加 note；
 *  - v8 violation_user 补 (community, building) 索引；
 *  - v9 OA 自动打卡三表（oa_user / oa_fence / oa_checkin_log）；
 *  - v10 移除 token_vault（Token 只在 user_token_all.db 里）；
 *  - v11 oa_checkin_log 补 submit_at / success_at / address / oa_time（计划·提交·成功·地点）。
 * 现存安装都是从 1.8.13 起步，库早就是 v9，故只保留 v9 之后的收尾迁移；
 * 低于 v9 的老库（1.8.12 及更早）不再支持。
 */
@Database(
    entities = [
        ViolationUserEntity::class, PlatformAccountEntity::class,
        OaUserEntity::class, OaFenceEntity::class, OaCheckinLogEntity::class
    ],
    version = 11,
    exportSchema = false
)
abstract class ViolationDatabase : RoomDatabase() {
    abstract fun violationUserDao(): ViolationUserDao
    abstract fun platformAccountDao(): PlatformAccountDao
    abstract fun oaUserDao(): OaUserDao
    abstract fun oaFenceDao(): OaFenceDao
    abstract fun oaCheckinLogDao(): OaCheckinLogDao

    companion object {
        private const val DB_NAME = "violation.db"

        /** 库文件名（只读对外暴露：向导要先看文件在不在，再决定要不要开库） */
        val DB_FILE_NAME: String get() = DB_NAME

        /** 界面别称 */
        const val ALIAS = "违规库"

        /** v9 → v10：本库不再声明 token_vault，把历史残留表删掉（Token 只认 user_token_all.db） */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `token_vault`")
            }
        }

        /** v10 → v11：打卡记录补「提交时间 / 成功时间 / 地点 / OA 时间」四列，历史行取默认值 */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `oa_checkin_log` ADD COLUMN `submit_at` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `oa_checkin_log` ADD COLUMN `success_at` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `oa_checkin_log` ADD COLUMN `address` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `oa_checkin_log` ADD COLUMN `oa_time` TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile private var INSTANCE: ViolationDatabase? = null

        fun get(context: Context): ViolationDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext, ViolationDatabase::class.java, DB_NAME
                )
                    // 整库加密：口令来自 DbKey（每台设备一把本机密钥）
                    .openHelperFactory(DbKey.factory(context.applicationContext, DB_NAME))
                    .addMigrations(MIGRATION_9_10, MIGRATION_10_11)
                    // OA / 热源 / 设置共用这个小库；独立线程池，在线查询跑批时不跟它排队
                    .setQueryExecutor(DbExecutors.query("violation", 2))
                    .setTransactionExecutor(DbExecutors.transaction("violation", 1))
                    .build().also { INSTANCE = it }
            }
    }
}
