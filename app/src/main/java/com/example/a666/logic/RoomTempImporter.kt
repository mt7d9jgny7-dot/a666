package com.example.a666.logic

import com.example.a666.data.AppDatabase
import com.example.a666.data.RtisDatabase
import com.example.a666.data.entity.RoomTempEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 室内温度记录（表 room_temp）的落库入口。
 *
 * 数据来源只有一个：供热运营平台「室内温度」页面的接口
 * `POST /opengis/dataManagement/temperature/getRealRoomTempDeviceTable`，
 * 每页响应里 `data.records[]` 一条一户：
 * ```
 * {"deviceCode":"02202400013588","dataTime":"2026-12-14 05:05:41","temprature":"26.3",
 *  "stationName":"耿庄家园","userAddress":"耿庄家园3#  2单元  12004","userName":"郑**",
 *  "userCode":"365941","payStatus":"不欠费","onLineStatus":"在线","community":"耿庄家园"}
 * ```
 * `userCode` 就是本 App 用户信息表里的卡号（card_no），所以直接按卡号落库。
 *
 * 取数由 [com.example.a666.network.OpengisClient] 在线完成，这里只负责：
 *  - 字段映射（[recordOf]，两条路共用）；
 *  - 同卡号留 `dataTime` 最新的一条；
 *  - 与库里已有记录比对，只写「变新」的行，同新 / 更旧算跳过。
 */
object RoomTempImporter {

    private val saveMutex = Mutex()

    /** 一条室温记录（对应接口 records[] 的一行） */
    data class TempRecord(
        val cardNo: String,
        val community: String,
        val station: String,
        val address: String,
        val temp: Double,
        val dataTime: String,
        val deviceCode: String,
        val online: String
    )

    /** 一次更新的结果 */
    data class Summary(
        /** 抓包文件数（在线更新恒为 0，保留字段兼容旧文案） */
        val files: Int = 0,
        /** 取到几页数据 */
        val pages: Int = 0,
        /** 原始记录条数（含重复户） */
        val rows: Int = 0,
        /** 去重后的户数 */
        val cards: Int = 0,
        /** 其中能在用户信息表里匹配到卡号的户数（只有这些会在矩阵打 [温]） */
        val matched: Int = 0,
        val inserted: Int = 0,
        val updated: Int = 0,
        /** 库里已有同样新（或更新）的记录，未写入 */
        val unchanged: Int = 0,
        /** 刷新范围文字（如「耿庄家园 整个小区」），在线更新时为当前选择的范围 */
        val scope: String = ""
    ) {
        fun toastText(): String =
            "室温 $cards 户：新增 $inserted，更新 $updated，跳过 $unchanged"

        fun detailText(): String = buildString {
            if (files > 0) append("解析 $files 个文件 · ") else append("在线取数 · ")
            if (scope.isNotBlank()) append("$scope · ")
            append("温度表 $pages 页 · 原始 $rows 条\n")
            append("去重后 $cards 户，其中 $matched 户能在用户库匹配\n")
            append("写入：新增 $inserted，更新 $updated，跳过 $unchanged")
        }
    }

    /** 一次写入的行数 */
    private val BATCH: Int get() = com.example.a666.dev.DevCfg.i("room_import.batch", 300).coerceIn(50, 5000)

    /**
     * 解析接口 `data.records[]` 里的一条；卡号为空返回 null。
     *
     * 界面上的 [com.example.a666.network.OpengisClient] 与历史抓包解析都走这一段字段映射，
     * 字段拼写（`temprature` 是平台原始拼写）只维护这一处。
     */
    fun recordOf(o: JSONObject): TempRecord? {
        val cardNo = CardText.cleanCardNo(o.optString("userCode"))
        if (cardNo.isEmpty()) return null
        return TempRecord(
            cardNo = cardNo,
            community = o.optString("community").trim(),
            station = o.optString("stationName").trim(),
            address = o.optString("userAddress").trim(),
            temp = o.optString("temprature").trim().toDoubleOrNull() ?: 0.0,
            dataTime = o.optString("dataTime").trim(),
            deviceCode = o.optString("deviceCode").trim(),
            online = o.optString("onLineStatus").trim()
        )
    }

    /**
     * 把一批室温记录写库（同卡号留 `dataTime` 最新，只写比库里新的行）。
     *
     * @param pages 取到几页数据
     * @param rows 原始记录条数（去重前）
     */
    suspend fun saveMerged(
        db: AppDatabase,
        rtisDb: RtisDatabase,
        records: Collection<TempRecord>,
        pages: Int,
        rows: Int,
        scope: String = "",
        onLog: (String) -> Unit
    ): Summary = saveMutex.withLock {
        withContext(Dispatchers.IO) {
        val merged = HashMap<String, TempRecord>(records.size * 2)
        for (r in records) {
            val old = merged[r.cardNo]
            if (old == null || r.dataTime > old.dataTime) merged[r.cardNo] = r
        }
        if (merged.isEmpty()) return@withContext Summary(pages = pages, rows = rows, scope = scope)

        // 与库里已有的对比：只写「比库里新」的行
        val existing = HashMap<String, String>(merged.size * 2)
        runCatching { rtisDb.roomTempDao().cardTimes() }.getOrNull()
            ?.forEach { existing[it.cardNo] = it.dataTime }

        // 哪些卡号在用户信息表里（只有它们会在大楼矩阵里出现 [温]）
        val cards = merged.keys.toList()
        val known = runCatching {
            val out = HashSet<String>(cards.size * 2)
            for (chunk in cards.chunked(500)) {
                db.userInfoDao().getByCardNos(chunk).forEach { out.add(CardText.cleanCardNo(it.cardNo)) }
            }
            out
        }.getOrDefault(emptySet())

        val now = System.currentTimeMillis()
        var inserted = 0
        var updated = 0
        var unchanged = 0
        val pending = ArrayList<RoomTempEntity>(BATCH)

        for (r in merged.values) {
            val old = existing[r.cardNo]
            if (old != null && old >= r.dataTime) {
                unchanged++
                continue
            }
            if (old == null) inserted++ else updated++
            pending.add(
                RoomTempEntity(
                    cardNo = r.cardNo,
                    community = r.community,
                    station = r.station,
                    address = r.address,
                    temp = r.temp,
                    dataTime = r.dataTime,
                    deviceCode = r.deviceCode,
                    online = r.online,
                    updatedAt = now
                )
            )
            if (pending.size >= BATCH) {
                rtisDb.roomTempDao().upsertAll(pending.toList())
                pending.clear()
            }
        }
        if (pending.isNotEmpty()) rtisDb.roomTempDao().upsertAll(pending.toList())

        val sum = Summary(
            pages = pages, rows = rows, cards = merged.size,
            matched = merged.keys.count { it in known },
            inserted = inserted, updated = updated, unchanged = unchanged,
            scope = scope
        )
        onLog("入库完成，库里现有 ${runCatching { rtisDb.roomTempDao().count() }.getOrDefault(0)} 户室温记录")
        sum
        }
    }
}
