package com.example.a666.data.wh

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.a666.data.DbEncryptor

/**
 * 物化库（wh_heating.db）。
 *
 * 1.9.10：用户扫描库与其物化库（all_heating.db / wh_all_heating.db）已下线，只剩部门库这一套。
 *
 * 从 heating.db + violation.db + quanwang_rtis.db 三边算出来的大楼矩阵、小区用暖率汇总，
 * 落在这一个独立文件里，主库再热也顶不到它；反过来清空主库 / 换季也不影响它（靠 ver 失效重算）。
 *
 * 三重防护：
 *  1. 整库 SQLCipher（与其余几库同一套口令）；
 *  2. 字段级 AES-256-GCM（payload 列）；
 *  3. 定位列确定性哈希（h_comm / h_bld），库里没有任何明文小区名、楼栋名、卡号。
 *
 * **版本 3，不再带历史迁移（1.9.7 起）**：v1→v2 只是给部门库补建空 station_cache，
 * v2→v3 是清空三张表让历史 v1/v2 密文消失。现存安装都是从 1.8.13 起步（库已是 v3），
 * 迁移链不会走到；低于 v3 的老库（1.4.4 及更早）不再支持——真要落后，删掉本库文件即可，
 * 下次打开某栋楼会现场重算写回。
 */
@Database(
    entities = [WhMatrixRow::class, WhSummaryRow::class, WhMeta::class, StationCacheRow::class],
    version = 3,
    exportSchema = false
)
abstract class WhHeatingDatabase : RoomDatabase() {

    abstract fun whDao(): WhDao

    companion object {
        /** 物化库文件名（单库后固定，不再跟「选中的用户库」走） */
        const val DB_NAME = "wh_heating.db"

        /** 界面展示用的中文名 */
        fun aliasNow(@Suppress("UNUSED_PARAMETER") context: Context): String = "部门物化"

        /** 按库名缓存（保留接口：历史诊断代码仍按库名取） */
        private val INSTANCES = java.util.concurrent.ConcurrentHashMap<String, WhHeatingDatabase>()

        fun get(context: Context): WhHeatingDatabase {
            val app = context.applicationContext
            return getByName(app, DB_NAME)
        }

        fun getByName(context: Context, name: String): WhHeatingDatabase {
            val app = context.applicationContext
            return INSTANCES[name] ?: synchronized(this) {
                INSTANCES[name] ?: build(app, name).also { INSTANCES[name] = it }
            }
        }

        private fun build(app: Context, name: String): WhHeatingDatabase {
            DbEncryptor.loadLibrary()
            return Room.databaseBuilder(app, WhHeatingDatabase::class.java, name)
                // 口令来自 DbKey：每台设备一把本机密钥（Keystore 包裹）
                .openHelperFactory(com.example.a666.data.DbKey.factory(app, name))
                .setQueryExecutor(com.example.a666.data.DbExecutors.query("wh-${name}", 2))
                .setTransactionExecutor(com.example.a666.data.DbExecutors.transaction("wh-${name}", 1))
                .build()
        }
    }
}
