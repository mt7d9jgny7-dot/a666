package com.example.a666.excel

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.a666.data.AppDatabase
import com.example.a666.data.SeasonStack
import com.example.a666.logic.CardText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 小区及其在导入表里的行数 */
data class CommunityStat(val name: String, val rows: Int)

class ExcelImporter(private val db: AppDatabase) {

    private val parser = ExcelParser()

    /** 选文件后把内容复制到应用缓存，后续解析都读这份本地副本 */
    suspend fun cacheFile(context: Context, uri: Uri): File = withContext(Dispatchers.IO) {
        val tempFile = File(context.cacheDir, "import_src_${System.currentTimeMillis()}.xls")
        parser.copyUriToFile(context, uri, tempFile)
        tempFile
    }

    /** 工作表名清单（判断欠费表属于哪个供暖季用） */
    fun sheetNames(file: File): List<String> = ImportCache.listSheetNames(file)

    /** 第一段（采暖用户信息表）：扫文件建缓存 + 小区清单 */
    suspend fun prepareUsers(
        file: File,
        cacheDir: File,
        onProgress: (String, Int) -> Unit = { _, _ -> }
    ): ImportCache = prepare(file, cacheDir, ImportMode.USERS, null, onProgress)

    /** 第一段（往年欠费表）：[oweSheet] 为空时按表名规则自动认表 */
    suspend fun prepareOwe(
        file: File,
        cacheDir: File,
        oweSheet: String? = null,
        onProgress: (String, Int) -> Unit = { _, _ -> }
    ): ImportCache = prepare(file, cacheDir, ImportMode.OWE, oweSheet, onProgress)

    private suspend fun prepare(
        file: File,
        cacheDir: File,
        mode: ImportMode,
        oweSheet: String?,
        onProgress: (String, Int) -> Unit
    ): ImportCache = withContext(Dispatchers.IO) {
        try {
            ImportCache.build(file, cacheDir, mode, oweSheet, onProgress)
        } catch (e: Exception) {
            runCatching { cacheDir.deleteRecursively() }
            val msg = e.message ?: "未知错误"
            val hint = if (msg.contains("不完整") || msg.contains("完整读")) ""
            else "（请确认是 Excel 97-2003 的 .xls 文件）"
            throw IllegalStateException("读取失败：$msg$hint")
        }
    }

    /**
     * 第二段（采暖用户信息表）：按勾选的小区写档案。
     *
     * **只写档案字段**（地址、面积、金额），已有户的 `season` / 台账 / 本季查询结果**原样保留**：
     * 重新导入一次表，不会把攒下来的用暖记录和本季结论清掉。
     * 新表里已经没有的卡号，会在本小区范围内被删掉。
     */
    suspend fun importUsers(
        cache: ImportCache,
        communities: Set<String>,
        onProgress: (String, Int) -> Unit = { _, _ -> }
    ): ImportReport = withContext(Dispatchers.IO) {
        val names = communities.toList()
        val warnings = cache.warnings.toMutableList()
        var userCount = 0

        onProgress("准备写入 ${names.size} 个小区...", 5)
        db.withTransaction {
            val dao = db.userInfoDao()
            val old = dao.getByCommunities(names)
            val oldByCard = HashMap<String, com.example.a666.data.entity.UserInfoEntity>(old.size * 2)
            for (o in old) if (o.hCard.isNotEmpty()) oldByCard[o.hCard] = o
            val seen = HashSet<String>(old.size * 2)

            cache.readUsers(communities) { batch ->
                val insert = ArrayList<com.example.a666.data.entity.UserInfoEntity>(batch.size)
                val update = ArrayList<com.example.a666.data.entity.UserInfoEntity>(batch.size)
                for (e in batch) {
                    seen.add(e.hCard)
                    val o = oldByCard[e.hCard]
                    if (o == null) {
                        insert.add(e)
                    } else {
                        // 只覆盖档案字段；用暖状态、台账、本季查询结论沿用旧行
                        update.add(
                            e.copy(
                                id = o.id,
                                season = o.season,
                                curStatus = o.curStatus, curPayDate = o.curPayDate,
                                lastStatus = o.lastStatus, lastPayDate = o.lastPayDate,
                                qNote = o.qNote, qBuildArea = o.qBuildArea,
                                qHeatArea = o.qHeatArea, qReceivable = o.qReceivable, qAt = o.qAt,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
                if (insert.isNotEmpty()) dao.insertAll(insert)
                if (update.isNotEmpty()) dao.updateAll(update)
                userCount += batch.size
            }

            // 新表里已经消失的卡号：连行一起删掉（原来靠「先删整小区再插」达到同样效果）
            val gone = old.mapNotNull { o -> o.hCard.takeIf { it.isNotEmpty() && it !in seen } }
            if (gone.isNotEmpty()) dao.deleteByCardHashes(gone)
        }

        if (userCount == 0) warnings.add("勾选的小区里没有解析到有效用户信息，请检查表头")
        onProgress("导入完成", 100)

        ImportReport(
            userInfoCount = userCount,
            oweCurrentCount = 0,
            oweLastYearCount = 0,
            paidTodayCount = 0,
            refundProcessedCount = 0,
            refundAppendedCount = 0,
            markedPaidCount = 0,
            warnings = warnings
        )
    }

    /**
     * 第二段（往年欠费表）：把某一季的欠费结论写进 `user_info.season`。
     *
     * 口径（与方案一致）：
     *  - 表里出现的卡号 → 该季位 `1`（未缴）；
     *  - 勾选小区内档案有、但表里没有的卡号 → 该季位 `0`（已缴 / 用暖）；
     *  - 未勾选的小区一位都不动；
     *  - 卡号在表里但档案里没有 → 计入未匹配，**不建户**；
     *  - [fromTop] = 1（目标季就是上一季）时，顺带把表里的状态 / 缴费日期写进 `last_*`。
     *
     * @param fromTop 目标季在 season 栈里的偏移（1 = 上一季，29 = 最老一季）
     */
    suspend fun importOweSeason(
        cache: ImportCache,
        communities: Set<String>,
        fromTop: Int,
        onProgress: (String, Int) -> Unit = { _, _ -> }
    ): ImportReport = withContext(Dispatchers.IO) {
        val names = communities.toList()
        val warnings = cache.warnings.toMutableList()
        if (fromTop !in 1 until SeasonStack.QUARTERS) {
            throw IllegalStateException("目标供暖季不在可写入范围（1~29 季）")
        }

        onProgress("读取欠费表…", 5)
        val archive = HashMap<String, com.example.a666.data.entity.UserInfoEntity>(1 shl 15)
        for (u in db.userInfoDao().getByCommunities(names)) {
            val k = CardText.cleanCardNo(u.cardNo)
            if (k.isNotEmpty()) archive.putIfAbsent(k, u)
        }

        val present = LinkedHashSet<String>(archive.size)
        val ledger = HashMap<String, Pair<String, String>>(archive.size)
        var rows = 0
        val unmatched = ArrayList<String>(64)
        var unmatchedTotal = 0

        cache.readOwe(communities) { batch ->
            for (r in batch) {
                rows++
                val k = CardText.cleanCardNo(r.cardNo)
                if (k.isEmpty()) continue
                val hit = archive[k]
                if (hit == null) {
                    unmatchedTotal++
                    if (unmatched.size < 200) unmatched.add(r.cardNo)
                    continue
                }
                present.add(k)
                if (fromTop == 1) ledger[k] = r.status to r.payDate
            }
        }
        onProgress("欠费表读到 $rows 行，匹配档案 ${present.size} 户", 40)

        val absent = archive.keys.filter { it !in present }
        onProgress("写入第 $fromTop 季：未缴 ${present.size} 户 / 已缴 ${absent.size} 户…", 60)

        db.withTransaction {
            val dao = db.userInfoDao()
            dao.setSeasonBit(present.toList(), fromTop, '1')
            dao.setSeasonBit(absent, fromTop, '0')
            if (fromTop == 1) {
                dao.setLastLedgerMany(ledger.map { Triple(it.key, it.value.first, it.value.second) })
            }
            // 用暖口径变了：物化统计作废，下次打开大楼 / 用暖率时重算
            db.warmStatDao().clearAll()
        }

        if (rows == 0) warnings.add("没有从【${cache.sheetName}】解析到有效欠费行，请检查表头")
        if (unmatchedTotal > 0) {
            warnings.add(
                "有 $unmatchedTotal 个卡号在档案里找不到（未建户，已跳过）" +
                    if (unmatched.isNotEmpty()) "：${unmatched.take(5).joinToString("、")}${if (unmatchedTotal > 5) "…" else ""}" else ""
            )
        }
        onProgress("导入完成", 100)

        ImportReport(
            userInfoCount = 0,
            oweCurrentCount = 0,
            oweLastYearCount = present.size,
            paidTodayCount = 0,
            refundProcessedCount = 0,
            refundAppendedCount = 0,
            markedPaidCount = 0,
            warnings = warnings
        )
    }
}
