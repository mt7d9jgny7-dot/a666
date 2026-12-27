package com.example.a666.logic

import android.content.Context
import com.example.a666.data.AppDatabase
import com.example.a666.data.SeasonStack
import com.example.a666.data.RtisDatabase
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.wh.WhCrypto
import com.example.a666.data.wh.WhHeatingDatabase
import com.example.a666.data.wh.WhMatrixCodec
import com.example.a666.data.wh.WhMatrixRow
import com.example.a666.data.wh.WhMeta
import com.example.a666.data.wh.WhSummaryRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * 物化（预计算落库）的总入口。
 *
 * 为什么要有它：大楼矩阵原来是「每次打开都现算」——读 4 张表（用户信息 / 今年欠费 / 去年欠费 / 违规）
 * 再逐户匹配，加密之后还要逐字段解密，一栋楼要几百次解密。把结果整栋落进 wh_heating.db 之后，
 * 打开一栋楼只要「一次哈希定位 + 一次 AES-GCM 解密 + 一次 JSON 解析」。
 *
 * 刷新靠**版本号**，不靠事件通知：
 *  - 任何写库动作（导入 / 在线查询 / 更新室温 / 标记违规 / 清空 / 换季）结束后调用 [invalidate]，
 *    库级 ver +1，所有物化行瞬间过期；
 *  - 下次打开某栋楼时发现行上的 ver 落后，就地重算并写回（[loadMatrix]）；
 *  - 想强制全部重算（例如刚改了口径）同样是 [invalidate]。
 *
 * 这样既满足「数据改动后同步改对应矩阵表」，又不会在批量导入 / 3 万户在线查询的中途
 * 反复重算几百栋楼（那才是真正的性能杀手）。
 */
object WhMaterializer {

    /** 失效标记是纯后台动作，失败不影响主流程 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ───────────────────────── 版本 / 失效 ─────────────────────────

    /**
     * 数据改动后调一次：物化库版本号 +1（下次打开对应页面时自然重算）。
     *
     * 默认作用于「当前选中库的物化库」；用户扫描收尾要写 wh_all_heating.db，
     * 显式传 [wh] 即可，不必把用户的库选择临时切过去。
     * 内部起后台协程，调用方不必 await。
     */
    fun invalidate(context: Context, wh: WhHeatingDatabase = WhHeatingDatabase.get(context)) {
        val app = context.applicationContext
        scope.launch {
            runCatching { invalidate(wh) }
        }
    }

    suspend fun invalidate(wh: WhHeatingDatabase) {
        val dao = wh.whDao()
        dao.putMeta(WhMeta(id = 0, ver = (dao.meta()?.ver ?: 0L) + 1L))
    }

    // ───────────────────────── 大楼矩阵 ─────────────────────────

    /**
     * 取一栋楼的矩阵：先按哈希定位读物化行，版本对得上就直接解码返回；
     * 否则现场重算、写回，再把结果给界面。
     *
     * 读物化行的开销与楼层数无关，只与这栋楼的格子数有关（一次解密 + 一次 JSON 解析），
     * 不再依赖 4 张表 + 跨库卡号集合的内存匹配。
     */
    suspend fun loadMatrix(
        context: Context,
        db: AppDatabase,
        violationDb: ViolationDatabase,
        rtisDb: RtisDatabase,
        community: String,
        building: String,
        /**
         * null：全量（专业及以上），可读物化缓存；
         * 非 null：标准 / 基础按可见小区收口，**不读也不写全量物化行**，现场重算。
         */
        visibleCommunities: Set<String>? = null
    ): BuildingMatrix {
        val wh = WhHeatingDatabase.get(context)
        val dao = wh.whDao()
        val ver = dao.meta()?.ver ?: 0L
        val hComm = WhCrypto.loc(community)
        val hBld = WhCrypto.loc(building)

        // 标准 / 基础：物化行里可能带着专业级别算出的全量 [温]，不能复用；直接按范围现场算。
        if (visibleCommunities != null) {
            return buildLive(db, violationDb, rtisDb, community, building, visibleCommunities)
        }

        if (hComm.isNotEmpty() && hBld.isNotEmpty()) {
            val row = runCatching { dao.matrix(hComm, hBld) }.getOrNull()
            if (row != null && row.ver == ver) {
                WhMatrixCodec.decode(WhCrypto.dec(row.payload))?.let {
                    android.util.Log.i(
                        "WhMatrix", "命中物化行：${row.cells} 格 / 密文 ${row.payload.length} 字符 / ver $ver"
                    )
                    return it
                }
            } else if (row != null) {
                android.util.Log.i("WhMatrix", "物化行过期（行 ver ${row.ver} ≠ 库 ver $ver），重算")
            } else {
                android.util.Log.i("WhMatrix", "无物化行，重算并写回")
            }
        }

        val built = buildLive(db, violationDb, rtisDb, community, building, null)

        if (built.cells.isNotEmpty() && hComm.isNotEmpty() && hBld.isNotEmpty()) {
            runCatching {
                dao.putMatrix(
                    WhMatrixRow(
                        hComm = hComm,
                        hBld = hBld,
                        payload = WhCrypto.enc(WhMatrixCodec.encode(built)),
                        cells = built.cells.size,
                        ver = ver,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return built
    }

    /** 现场重算一栋楼（数据源仍是三库，只是结果会物化） */
    private suspend fun buildLive(
        db: AppDatabase,
        violationDb: ViolationDatabase,
        rtisDb: RtisDatabase,
        community: String,
        building: String,
        visibleCommunities: Set<String>? = null
    ): BuildingMatrix {
        val rooms = db.userInfoDao().getRooms(community, building)
        val violations = violationDb.violationUserDao().observeByBuilding(community, building).first()

        // 室温在 quanwang_rtis.db，跨库不能 JOIN：取全表卡号集合（两千级），
        // 只对本栋楼的户做存在判断；结果随物化行一起落库，不必每次重新拉。
        // 标准 / 基础按 visibleCommunities 过滤；空集合 = 没有任何 [温]，失败关闭。
        val tempAll = runCatching {
            if (visibleCommunities == null) {
                rtisDb.roomTempDao().allCardNos()
            } else {
                rtisDb.roomTempDao().cardCommunities()
                    .filter { it.community in visibleCommunities }
                    .map { it.cardNo }
            }
        }.getOrDefault(emptyList())
        val tempSet = tempAll.toHashSet()
        val tempCards = rooms.map { it.cardNo }.filter { it in tempSet }

        return MatrixBuilder.build(
            rooms, violations, community, building, tempCards
        )
    }

    // ───────────────────────── 小区用暖率汇总 ─────────────────────────

    /**
     * 重建若干小区的用暖率汇总（写 wh_heating.db 的 sum_community）。
     *
     * 三个粒度（小区 / 楼栋 / 单元）打包进一段 JSON 密文；`bld_index` 存该小区所有楼栋的
     * 哈希索引项（明文哈希），以后按楼取矩阵不用扫 mx_building 全表。
     *
     * 数值本身也是密文的一部分：库里没有任何可读的用暖户数，只有本机解开才看得到。
     */
    suspend fun rebuildSummaries(
        context: Context,
        db: AppDatabase,
        communities: List<String>
    ) {
        if (communities.isEmpty()) return
        val wh = WhHeatingDatabase.get(context)
        val dao = wh.whDao()
        val ver = dao.meta()?.ver ?: 0L
        val now = System.currentTimeMillis()

        for (c in communities) {
            val communityStat = runCatching { db.warmStatDao().getCommunity(c) }.getOrNull() ?: continue
            val buildings = runCatching { db.warmStatDao().getBuildings(c) }.getOrDefault(emptyList())

            val bldArr = JSONArray()
            val idxArr = ArrayList<String>(buildings.size * 2)
            for (b in buildings) {
                idxArr.add(WhCrypto.loc(b.building))
                val units = runCatching { db.warmStatDao().getUnits(c, b.building) }.getOrDefault(emptyList())
                val unitArr = JSONArray()
                units.forEach { u ->
                    unitArr.put(
                        JSONObject().put("u", u.unit).put("t", u.total)
                            .put("c", u.warmCur).put("l", u.warmLast)
                    )
                }
                bldArr.put(
                    JSONObject().put("b", b.building).put("t", b.total)
                        .put("c", b.warmCur).put("l", b.warmLast).put("un", unitArr)
                )
            }

            val payload = JSONObject()
                .put("c", c)
                .put("t", communityStat.total)
                .put("wc", communityStat.warmCur)
                .put("wl", communityStat.warmLast)
                .put("bld", bldArr)
                .toString()

            runCatching {
                dao.putSummary(
                    WhSummaryRow(
                        hComm = WhCrypto.loc(c),
                        bldIndex = idxArr.joinToString(","),
                        payload = WhCrypto.enc(payload),
                        ver = ver,
                        updatedAt = now
                    )
                )
            }
        }
    }

    /** 全部小区的汇总（导入完 / 换季后的全量重建） */
    suspend fun rebuildAllSummaries(context: Context, db: AppDatabase) {
        val communities = runCatching { db.userInfoDao().getAll() }
            .getOrDefault(emptyList())
            .map { it.community }
            .filter { it.isNotBlank() }
            .distinct()
        rebuildSummaries(context, db, communities)
    }

    // ───────────────────────── 读汇总（用暖率弹窗） ─────────────────────────

    data class WarmUnit(val unit: String, val total: Int, val warmCur: Int, val warmLast: Int)

    data class WarmBld(
        val building: String,
        val total: Int,
        val warmCur: Int,
        val warmLast: Int,
        val units: List<WarmUnit>
    )

    data class WarmSum(
        val community: String,
        val total: Int,
        val warmCur: Int,
        val warmLast: Int,
        val buildings: List<WarmBld>
    )

    /**
     * 读一个小区的用暖率汇总（`wh_heating.db` 的 `sum_community`）。
     *
     * 命中条件：行存在且行上的 ver == 库 ver（任何一次数据改动都会让 ver +1，行随即过期）。
     * 过期 / 缺失就地重算这个小区并写回，语义与 [loadMatrix] 一致。
     *
     * 返回的数值来自密文 payload：库里没有任何可读的户数、小区名、楼栋名。
     */
    suspend fun loadSummary(context: Context, db: AppDatabase, community: String): WarmSum? {
        if (community.isBlank()) return null
        val dao = WhHeatingDatabase.get(context).whDao()
        val hComm = WhCrypto.loc(community)
        val ver = dao.meta()?.ver ?: 0L

        fun parse(row: WhSummaryRow?): WarmSum? {
            if (row == null || row.ver != ver) return null
            val json = runCatching { JSONObject(WhCrypto.dec(row.payload)) }.getOrNull() ?: return null
            val bldArr = json.optJSONArray("bld") ?: JSONArray()
            val buildings = ArrayList<WarmBld>(bldArr.length())
            for (i in 0 until bldArr.length()) {
                val b = bldArr.optJSONObject(i) ?: continue
                val unArr = b.optJSONArray("un") ?: JSONArray()
                val units = ArrayList<WarmUnit>(unArr.length())
                for (k in 0 until unArr.length()) {
                    val u = unArr.optJSONObject(k) ?: continue
                    units.add(
                        WarmUnit(
                            unit = u.optString("u"),
                            total = u.optInt("t"),
                            warmCur = u.optInt("c"),
                            warmLast = u.optInt("l")
                        )
                    )
                }
                buildings.add(
                    WarmBld(
                        building = b.optString("b"),
                        total = b.optInt("t"),
                        warmCur = b.optInt("c"),
                        warmLast = b.optInt("l"),
                        units = units
                    )
                )
            }
            return WarmSum(
                community = json.optString("c"),
                total = json.optInt("t"),
                warmCur = json.optInt("wc"),
                warmLast = json.optInt("wl"),
                buildings = buildings
            )
        }

        parse(dao.summary(hComm))?.let { return it }
        runCatching { rebuildSummaries(context, db, listOf(community)) }
        return parse(dao.summary(hComm))
    }

    /** 诊断用：部门物化库有多少条物化行（全网物化库已随全网库下线） */
    suspend fun stats(context: Context): String = runCatching {
        val d = WhHeatingDatabase.get(context).whDao()
        "矩阵 ${d.matrixCount()} 栋 / 汇总 ${d.summaryCount()} 小区 / ver ${d.meta()?.ver ?: 0L}"
    }.getOrDefault("未初始化")
}
