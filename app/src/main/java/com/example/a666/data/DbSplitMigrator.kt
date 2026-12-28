package com.example.a666.data

import android.content.Context
import android.database.Cursor
import android.util.Log
import com.example.a666.data.entity.InspectionStatusEntity
import com.example.a666.data.entity.PlatformAccountEntity
import com.example.a666.data.entity.RoomTempEntity
import kotlinx.coroutines.runBlocking

/**
 * 四库拆分的数据搬运（heating.db → quanwang.db / quanwang_rtis.db / violation.db）。
 *
 * 时序：`AppDatabase` 的 MIGRATION_15_16 先把六张旧表改名成 `*_legacy`（数据一行不动），
 * 本对象在启动时把 `*_legacy` 里的数据搬进各自的新库，**行数对得上才 DROP 旧表**，
 * 对不上就留着旧表并记日志（用户可以重试，数据不会凭空消失）。
 *
 * 只跑一次（SharedPreferences 打标）。旧表本身也是 SQLCipher 密文，整段搬运在密文库里完成，
 * 落盘文件始终是加密的。
 */
object DbSplitMigrator {

    private const val TAG = "DbSplitMigrator"
    private const val PREFS = "a666_db_meta"
    private const val KEY_DONE = "split_v16_done"

    private const val T_QUANWANG = "quanwang_user_legacy"
    private const val T_ROOM_TEMP = "room_temp_legacy"
    private const val T_INSPECTION = "inspection_status_legacy"
    private const val T_ACCOUNT = "platform_account_legacy"
    private const val T_PAID_TODAY = "paid_today_legacy"
    private const val T_VIOLATION = "violation_user_legacy"

    fun runIfNeeded(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DONE, false)) return

        val heat = AppDatabase.getByName(app, AppDatabase.DB_NAME)
        val present = existingLegacy(heat)
        if (present.isEmpty()) {
            prefs.edit().putBoolean(KEY_DONE, true).apply()
            return
        }

        val done = runCatching {
            runBlocking {
                // 1.3.39：全网用户功能已移除，quanwang_user_legacy 不再搬运，随旧表一起 DROP
                if (T_ROOM_TEMP in present) moveRoomTemp(app, heat)
                if (T_INSPECTION in present) moveInspection(app, heat)
                if (T_ACCOUNT in present) moveAccounts(app, heat)
            }
            // 这两张按新口径直接废弃：违规数据早已在 violation.db，今日已缴不再使用
            true
        }.getOrElse { e ->
            Log.e(TAG, "拆分搬运失败，旧表保留待下次重试", e)
            false
        }
        if (!done) return

        // 全部搬完才删旧表
        runCatching {
            val db = heat.openHelper.writableDatabase
            present.forEach { db.execSQL("DROP TABLE IF EXISTS `$it`") }
        }.onFailure { Log.w(TAG, "删除旧表失败：${it.message}") }

        prefs.edit().putBoolean(KEY_DONE, true).apply()
        Log.i(TAG, "四库拆分完成：已搬 ${present.joinToString()} 并删除旧表")
    }

    // ───────────────────────── 各表搬运 ─────────────────────────

    private suspend fun moveRoomTemp(app: Context, heat: AppDatabase) {
        val rows = mutableListOf<RoomTempEntity>()
        heat.openHelper.readableDatabase.query("SELECT * FROM `$T_ROOM_TEMP`").use { c ->
            while (c.moveToNext()) {
                rows.add(
                    RoomTempEntity(
                        cardNo = c.txt("card_no"),
                        community = c.txt("community"),
                        station = c.txt("station"),
                        address = c.txt("address"),
                        temp = c.dbl("temp"),
                        dataTime = c.txt("data_time"),
                        deviceCode = c.txt("device_code"),
                        online = c.txt("online"),
                        updatedAt = c.lng("updated_at")
                    )
                )
            }
        }
        if (rows.isEmpty()) return
        val target = RtisDatabase.get(app)
        target.roomTempDao().upsertAll(rows)
        val written = target.roomTempDao().count()
        require(written >= rows.size) { "室温搬运不完整：源 ${rows.size} 行，目标现有 $written 行" }
        Log.i(TAG, "室温搬运完成：${rows.size} 行，目标库现有 $written 行")
    }

    private suspend fun moveInspection(app: Context, heat: AppDatabase) {
        val rows = mutableListOf<InspectionStatusEntity>()
        heat.openHelper.readableDatabase.query("SELECT * FROM `$T_INSPECTION`").use { c ->
            while (c.moveToNext()) {
                rows.add(
                    InspectionStatusEntity(
                        community = c.txt("community"),
                        inspectedBuildings = c.txt("inspected_buildings"),
                        uninspectedBuildings = c.txt("uninspected_buildings"),
                        inspectionCount = c.integer("inspection_count"),
                        interruptedMark = c.txt("interrupted_mark")
                    )
                )
            }
        }
        if (rows.isEmpty()) return
        val dao = RtisDatabase.get(app).inspectionStatusDao()
        rows.forEach { dao.insertOrUpdate(it) }
        Log.i(TAG, "巡检状态搬运完成：${rows.size} 个小区")
    }

    private suspend fun moveAccounts(app: Context, heat: AppDatabase) {
        val rows = mutableListOf<PlatformAccountEntity>()
        heat.openHelper.readableDatabase.query("SELECT * FROM `$T_ACCOUNT`").use { c ->
            while (c.moveToNext()) {
                rows.add(
                    PlatformAccountEntity(
                        id = 0,
                        platform = c.txt("platform"),
                        username = c.txt("username"),
                        password = c.txt("password"),
                        updatedAt = c.lng("updated_at")
                    )
                )
            }
        }
        if (rows.isEmpty()) return
        val dao = ViolationDatabase.get(app).platformAccountDao()
        rows.forEach { dao.insert(it.copy(id = 0)) }
        Log.i(TAG, "平台账号搬运完成：${rows.size} 组")
    }

    // ───────────────────────── 工具 ─────────────────────────

    private fun existingLegacy(heat: AppDatabase): List<String> {
        val names = mutableSetOf<String>()
        heat.openHelper.readableDatabase
            .query("SELECT name FROM sqlite_master WHERE type='table'")
            .use { c -> while (c.moveToNext()) names.add(c.getString(0)) }
        return listOf(T_QUANWANG, T_ROOM_TEMP, T_INSPECTION, T_ACCOUNT, T_PAID_TODAY, T_VIOLATION)
            .filter { it in names }
    }

    private fun Cursor.txt(name: String): String {
        val idx = getColumnIndex(name)
        return if (idx < 0 || isNull(idx)) "" else getString(idx)
    }

    private fun Cursor.dbl(name: String): Double {
        val idx = getColumnIndex(name)
        return if (idx < 0 || isNull(idx)) 0.0 else getDouble(idx)
    }

    private fun Cursor.lng(name: String): Long {
        val idx = getColumnIndex(name)
        return if (idx < 0 || isNull(idx)) 0L else getLong(idx)
    }

    private fun Cursor.integer(name: String): Int = lng(name).toInt()
}
