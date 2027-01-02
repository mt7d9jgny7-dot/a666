package com.example.a666.oa

import android.content.Context
import com.example.a666.data.TokenCipher
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.OaCheckinLogEntity
import com.example.a666.data.entity.OaFenceEntity
import com.example.a666.data.entity.OaUserEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.random.Random

/** 本机加密库打不开时，最后的错误摘要（页面据此给用户一句话，不再闪退）。 */
object OaDbHealth {
    @Volatile
    var lastError: String? = null
        private set

    fun record(e: Throwable) {
        lastError = "${e.javaClass.simpleName}: ${e.message}".take(300)
    }

    fun clear() {
        lastError = null
    }
}

/** 自动打卡总开关。 */
object OaPrefs {
    private const val FILE = "oa_checkin"
    private const val K_ENABLED = "enabled"
    private const val K_SKIP_OUTING = "skip_when_outing"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    fun enabled(ctx: Context): Boolean = sp(ctx).getBoolean(K_ENABLED, false)
    fun setEnabled(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ENABLED, on).commit()

    /** 外出报告单覆盖当前时刻时跳过打卡（默认关闭，主开关打开时才生效）。 */
    fun skipWhenOuting(ctx: Context): Boolean = sp(ctx).getBoolean(K_SKIP_OUTING, false)
    fun setSkipWhenOuting(ctx: Context, on: Boolean) =
        sp(ctx).edit().putBoolean(K_SKIP_OUTING, on).commit()
}

/**
 * 每天四个窗口的随机时刻。生成一次后按日期落盘，重启 / 重排闹钟都不会改时间。
 * 每个窗口留 90 秒给网络请求，避免随机点压着结束时间。
 */
object OaPlanStore {
    private const val FILE = "oa_plan"
    private const val SAFETY_MS = 90_000L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun planKey(date: String) = "plan:$date"
    private fun firedKey(date: String, index: Int) = "fired:$date:$index"

    fun today(ctx: Context): OaDayPlan = planFor(ctx, OaTime.today())
    fun tomorrow(ctx: Context): OaDayPlan = planFor(ctx, OaTime.today().plusDays(1))

    fun planFor(ctx: Context, date: LocalDate): OaDayPlan = synchronized(this) {
        val windows = OaWindows.all(ctx)
        val key = OaTime.dateKey(date)
        val saved = sp(ctx).getString(planKey(key), null).orEmpty()
            .split(',')
            .mapNotNull { it.toLongOrNull() }
        if (saved.size == windows.size) return OaDayPlan(key, saved.toLongArray())

        val times = LongArray(windows.size) { i -> randomAt(date, windows[i]) }
        // 计划必须先落盘再排闹钟：异步 apply 在进程被回收时可能丢写，
        // 会造成闹钟按旧计划触发、页面却显示新抽到的计划。
        sp(ctx).edit().putString(planKey(key), times.joinToString(",")).commit()
        OaDayPlan(key, times)
    }

    /** 改了自定义时段：丢弃今天与明天已抽好的时刻，下次排闹钟按新时段重抽。 */
    fun clearPlans(ctx: Context) {
        val e = sp(ctx).edit()
        for (date in listOf(OaTime.today(), OaTime.today().plusDays(1))) {
            e.remove(planKey(OaTime.dateKey(date)))
        }
        e.commit()
    }

    private fun randomAt(date: LocalDate, w: OaWindow): Long {
        val start = OaTime.start(date, w)
        val end = OaTime.end(date, w)
        val latest = (end - SAFETY_MS).coerceAtLeast(start)
        val spanSec = ((latest - start) / 1000L).coerceAtLeast(0L)
        // 注意：不能用 java.util.Random.nextLong(bound)——那是 JDK17 才有的方法，
        // Android 运行时没有这个虚方法，真机上直接 NoSuchMethodError 闪退（1.9.34 已踩）。
        val offset = if (spanSec > 0) Random.nextLong(spanSec + 1) else 0L
        return start + offset * 1000L
    }

    fun markFired(ctx: Context, date: String, index: Int) {
        sp(ctx).edit().putBoolean(firedKey(date, index), true).commit()
    }

    /**
     * 抢触发标记：返回 true 的调用方才真正执行打卡。
     * 预热闹钟、主闹钟、兜底重排可能在同一时刻都到点，[commit] 是同步落盘，只有一个能抢到。
     */
    fun markFiredOnce(ctx: Context, date: String, index: Int): Boolean = synchronized(this) {
        val p = sp(ctx)
        if (p.getBoolean(firedKey(date, index), false)) false
        else p.edit().putBoolean(firedKey(date, index), true).commit()
    }

    fun isFired(ctx: Context, date: String, index: Int): Boolean = sp(ctx).getBoolean(firedKey(date, index), false)

    /** 测试用：清掉今天的已触发标记，让下一轮调度可以重新排。 */
    fun clearFiredToday(ctx: Context) {
        val d = OaTime.dateKey()
        val e = sp(ctx).edit()
        OaWindows.all(ctx).forEach { e.remove(firedKey(d, it.index)) }
        e.commit()
    }

    fun plannedAt(ctx: Context, index: Int): Long = today(ctx).times.getOrNull(index) ?: 0L
}

/** OA 账号库（oa_user）。密码先 TokenCipher，再随四字段一起 Seal。 */
object OaAccountStore {
    private const val PREFS = "oa_user_sel"
    private const val KEY = "sel"
    private const val PLAIN_PREFIX = "p:"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    suspend fun currentItem(ctx: Context): OaAccountItem? = withContext(Dispatchers.IO) {
        currentRow(ctx)?.let { OaAccountItem(it.id, it.account, it.deviceName, it.deviceNo, it.updatedAt) }
    }

    suspend fun current(ctx: Context): OaAccount? = withContext(Dispatchers.IO) {
        val row = currentRow(ctx) ?: return@withContext null
        val pass = decode(row.password) ?: return@withContext null
        if (row.account.isBlank() || pass.isEmpty() || row.deviceNo.isBlank()) return@withContext null
        // 历史版本加密失败时把明文（p: 前缀）写进过库：读到即升级为密文，加密失败不再落明文
        if (row.password.startsWith(PLAIN_PREFIX)) {
            runCatching {
                val enc = TokenCipher.encrypt(pass) ?: return@runCatching
                ViolationDatabase.get(ctx).oaUserDao().update(row.copy(password = enc))
            }
        }
        OaAccount(row.id, row.account.trim(), pass, row.deviceName.trim(), row.deviceNo.trim())
    }

    suspend fun passwordOf(ctx: Context, id: Long): String = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaUserDao().byId(id) }.getOrNull()
            ?.let { decode(it.password) }.orEmpty()
    }

    suspend fun save(
        ctx: Context,
        account: String,
        password: String,
        deviceName: String,
        deviceNo: String
    ): Long = withContext(Dispatchers.IO) {
        val a = account.trim()
        val d = deviceNo.trim()
        if (a.isEmpty() || password.isEmpty() || d.isEmpty()) return@withContext 0L
        val dao = runCatching { ViolationDatabase.get(ctx).oaUserDao() }.getOrNull() ?: return@withContext 0L
        // 加密失败直接放弃保存：绝不退回落明文
        val enc = encode(password) ?: return@withContext 0L
        val now = System.currentTimeMillis()
        val old = dao.findByAccount(a)
        val id = runCatching {
            if (old == null) {
                dao.insert(
                    OaUserEntity(
                        account = a, password = enc,
                        deviceName = deviceName.trim(), deviceNo = d, updatedAt = now
                    )
                )
            } else {
                dao.update(old.copy(password = enc, deviceName = deviceName.trim(), deviceNo = d, updatedAt = now))
                old.id
            }
        }.getOrDefault(0L)
        if (id > 0L) select(ctx, id)
        id
    }

    suspend fun update(
        ctx: Context,
        id: Long,
        account: String,
        password: String,
        deviceName: String,
        deviceNo: String
    ): Boolean = withContext(Dispatchers.IO) {
        val a = account.trim()
        val d = deviceNo.trim()
        if (id <= 0L || a.isEmpty() || password.isEmpty() || d.isEmpty()) return@withContext false
        val dao = runCatching { ViolationDatabase.get(ctx).oaUserDao() }.getOrNull() ?: return@withContext false
        val old = runCatching { dao.byId(id) }.getOrNull() ?: return@withContext false
        // 加密失败直接放弃保存：绝不退回落明文
        val enc = encode(password) ?: return@withContext false
        runCatching {
            dao.update(
                old.copy(
                    account = a, password = enc,
                    deviceName = deviceName.trim(), deviceNo = d, updatedAt = System.currentTimeMillis()
                )
            )
        }.isSuccess.also { if (it) select(ctx, id) }
    }

    suspend fun delete(ctx: Context, id: Long) = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaUserDao().delete(id) }
        if (sp(ctx).getLong(KEY, 0L) == id) sp(ctx).edit().remove(KEY).commit()
        Unit
    }

    suspend fun select(ctx: Context, id: Long) = withContext(Dispatchers.IO) {
        sp(ctx).edit().putLong(KEY, id).commit()
    }

    private suspend fun currentRow(ctx: Context): OaUserEntity? {
        val dao = runCatching { ViolationDatabase.get(ctx).oaUserDao() }.getOrNull() ?: return null
        val wanted = sp(ctx).getLong(KEY, 0L)
        val picked = if (wanted > 0L) runCatching { dao.byId(wanted) }.getOrNull() else null
        val row = picked ?: dao.list().firstOrNull() ?: return null
        if (row.id != wanted) sp(ctx).edit().putLong(KEY, row.id).commit()
        return row
    }

    /** 加密失败返回 null，由调用方放弃保存——绝不把明文密码落到库里。 */
    private fun encode(password: String): String? = TokenCipher.encrypt(password)

    private fun decode(stored: String): String? =
        if (stored.startsWith(PLAIN_PREFIX)) stored.removePrefix(PLAIN_PREFIX)
        else TokenCipher.decrypt(stored)
}

/** 电子围栏库（oa_fence），最多三个。 */
object OaFenceStore {
    suspend fun list(ctx: Context): List<OaFence> = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaFenceDao().list() }.getOrDefault(emptyList())
            .map(::toFence)
    }

    fun observe(ctx: Context): Flow<List<OaFence>> =
        ViolationDatabase.get(ctx).oaFenceDao().observeList().map { rows -> rows.map(::toFence) }

    suspend fun byId(ctx: Context, id: Long): OaFence? = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaFenceDao().byId(id) }.getOrNull()?.let(::toFence)
    }

    /**
     * 新增或修改。新增时超过 3 个返回 0；顶点少于 3 个、面积过小、边自交都返回 0。
     * @return 围栏 id；0 表示失败
     */
    suspend fun save(
        ctx: Context,
        id: Long,
        name: String,
        address: String,
        points: List<OaPoint>,
        enabled: Boolean = true
    ): Long = withContext(Dispatchers.IO) {
        if (points.size < 3 || points.size > 30) return@withContext 0L
        if (OaGeo.areaM2(points) < 50.0) return@withContext 0L
        if (OaGeo.selfIntersects(points)) return@withContext 0L

        val dao = runCatching { ViolationDatabase.get(ctx).oaFenceDao() }.getOrNull() ?: return@withContext 0L
        if (id <= 0L && dao.count() >= 3) return@withContext 0L
        val now = System.currentTimeMillis()
        val n = name.trim().ifBlank { "围栏 ${dao.count() + 1}" }
        val a = address.trim().ifBlank { n }
        val json = encodePoints(points)
        val row = OaFenceEntity(
            id = if (id > 0L) id else 0L,
            name = n, address = a, pointsJson = json, enabled = enabled, updatedAt = now
        )
        runCatching {
            if (id > 0L) {
                val old = dao.byId(id) ?: return@withContext 0L
                dao.update(row.copy(enabled = old.enabled))
                id
            } else {
                dao.insert(row)
            }
        }.getOrDefault(0L)
    }

    suspend fun setEnabled(ctx: Context, id: Long, enabled: Boolean) = withContext(Dispatchers.IO) {
        runCatching {
            val dao = ViolationDatabase.get(ctx).oaFenceDao()
            dao.byId(id)?.let { dao.update(it.copy(enabled = enabled, updatedAt = System.currentTimeMillis())) }
        }
        Unit
    }

    suspend fun delete(ctx: Context, id: Long) = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaFenceDao().delete(id) }
        Unit
    }

    private fun toFence(e: OaFenceEntity) = OaFence(
        id = e.id, name = e.name, address = e.address,
        points = decodePoints(e.pointsJson), enabled = e.enabled, updatedAt = e.updatedAt
    )

    private fun encodePoints(points: List<OaPoint>): String {
        val arr = JSONArray()
        points.forEach { p -> arr.put(JSONArray().put(p.lat).put(p.lon)) }
        return arr.toString()
    }

    private fun decodePoints(raw: String): List<OaPoint> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val p = arr.optJSONArray(i) ?: return@mapNotNull null
            if (p.length() < 2) null else OaPoint(p.getDouble(0), p.getDouble(1))
        }
    }.getOrDefault(emptyList())
}

/**
 * 每个时段固定「一个围栏 + 一个点」。
 *
 * 口径：同一个时段不管重试几次，始终只在同一个围栏里的同一个点提交——不再每次换围栏换点。
 * 抽一次就按日期 + 时段落盘（`oa_pin`），进程重启、闹钟重排都复用同一个点；
 * 围栏被删/停用或点跑到围栏外时，才重新抽一个并覆盖。
 */
object OaPinStore {
    private const val FILE = "oa_pin"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun keyOf(date: String, index: Int) = "pin:$date:$index"

    /** 本时段今天固定用的围栏与坐标 */
    data class Pin(val fenceId: Long, val address: String, val point: OaPoint)

    fun pinFor(ctx: Context, index: Int, fences: List<OaFence>): Pin? = synchronized(this) {
        val date = OaTime.dateKey()
        val key = keyOf(date, index)
        val saved = sp(ctx).getString(key, null).orEmpty()
        if (saved.isNotBlank()) {
            val parts = saved.split('|')
            if (parts.size == 3) {
                val fenceId = parts[0].toLongOrNull() ?: 0L
                val lat = parts[1].toDoubleOrNull()
                val lon = parts[2].toDoubleOrNull()
                val fence = fences.firstOrNull { it.id == fenceId && it.enabled && it.points.size >= 3 }
                if (lat != null && lon != null && fence != null &&
                    OaGeo.contains(OaPoint(lat, lon), fence.points)
                ) {
                    return@synchronized Pin(fence.id, fence.address, OaPoint(lat, lon))
                }
            }
        }
        // 没有可用存档：抽一个启用围栏 + 围栏内随机点，立刻落盘，后面所有重试都用它
        val fence = fences.filter { it.enabled && it.points.size >= 3 }.randomOrNull()
            ?: return@synchronized null
        val point = OaGeo.randomPoint(fence.points) ?: return@synchronized null
        sp(ctx).edit().putString(key, "${fence.id}|${point.lat}|${point.lon}").commit()
        Pin(fence.id, fence.address, point)
    }

    /** 清掉非今天的固定点，库里只留当天 */
    fun pruneOtherDays(ctx: Context) {
        val p = sp(ctx)
        val today = OaTime.dateKey()
        val stale = p.all.keys.filter { it.startsWith("pin:") && !it.startsWith("pin:$today:") }
        if (stale.isEmpty()) return
        val e = p.edit()
        stale.forEach { e.remove(it) }
        e.commit()
    }

}

/** 执行记录（oa_checkin_log）。只保留当天：界面只看今天，跨天自动清空。 */
object OaLogStore {
    const val CODE_SKIPPED_OUTING = "SKIPPED_OUTING"

    /**
     * 写一次尝试的结果。唯一索引保证一个时段只有一行：
     * - 这一行已经成功过：后面任何失败/重复成功都不覆盖（成功一次即止，界面与判重都以它为准）；
     * - 这一行已经「因外出单跳过」：后面的非成功写入不覆盖（保留跳过状态）；
     * - 这一行还没成功：合并写入，提交时刻取最早那次，地点/OA 时间沿用已有值。
     * 真正的读改写判断在 DAO 的 @Transaction 方法里完成，并发写入不会把成功刷回失败。
     */
    suspend fun insertAttempt(ctx: Context, log: OaLog) = withContext(Dispatchers.IO) {
        runCatching {
            val dao = ViolationDatabase.get(ctx).oaCheckinLogDao()
            val old = dao.find(log.accountId, log.date, log.windowIndex)
            if (old != null && old.success) return@runCatching
            if (old != null && old.errcode == CODE_SKIPPED_OUTING && !log.success) return@runCatching
            val merged = log.copy(
                submittedAt = when {
                    log.submittedAt > 0 && old != null && old.submittedAt in 1 until log.submittedAt ->
                        old.submittedAt
                    log.submittedAt > 0 -> log.submittedAt
                    old != null -> old.submittedAt
                    else -> 0L
                },
                successAt = if (log.success) log.successAt else 0L,
                address = log.address.ifBlank { old?.address.orEmpty() },
                oaTime = log.oaTime.ifBlank { old?.oaTime.orEmpty() },
                plannedAt = if (log.plannedAt <= 0L && old != null) old.plannedAt else log.plannedAt
            )
            dao.upsertIfNotSuccess(toEntity(merged))
        }
        Unit
    }

    private fun toEntity(l: OaLog) = OaCheckinLogEntity(
        accountId = l.accountId, date = l.date, windowIndex = l.windowIndex,
        plannedAt = l.plannedAt, firedAt = l.firedAt, fenceId = l.fenceId,
        latitude = l.latitude, longitude = l.longitude,
        success = l.success, errcode = l.errcode, errmsg = l.errmsg,
        submittedAt = l.submittedAt, successAt = l.successAt,
        address = l.address, oaTime = l.oaTime
    )

    /** 当日记录：查询条件就带日期，跨天后旧记录自然不再出现。 */
    fun observeToday(ctx: Context, limit: Int = 30): Flow<List<OaLog>> =
        ViolationDatabase.get(ctx).oaCheckinLogDao().observeByDate(OaTime.dateKey(), limit)
            .map { rows -> rows.map(::toLog) }

    /**
     * 页面专用版：开库失败 / 查询失败都不抛，改成空列表 + 记一条 [OaDbHealth.lastError]。
     *
     * 本库是加密库（口令来自 Keystore），真机上「设备密钥失效、库文件损坏、迁移链对不上」
     * 都会让开库直接抛。其它页面早就各自 runCatching 吞掉了，只有「OA 自动打卡」原来在
     * Compose 组合期同步开库，于是整页闪退——这里补上兜底：页面照常渲染，只是打卡记录空着，
     * 顶部把原因写成一行字给用户看。
     */
    fun observeTodaySafe(ctx: Context, limit: Int = 30): Flow<List<OaLog>> = flow {
        val src = runCatching { observeToday(ctx, limit) }.getOrElse { e ->
            OaDbHealth.record(e)
            emit(emptyList())
            return@flow
        }
        src.catch { e ->
            OaDbHealth.record(e)
            emit(emptyList())
        }.collect { emit(it) }
    }

    /** 这一天这个账号这个时段是否已经成功打过：兜底核对据此决定要不要补一次 */
    suspend fun hasSuccessToday(ctx: Context, accountId: Long, windowIndex: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            ViolationDatabase.get(ctx).oaCheckinLogDao()
                .successCount(OaTime.dateKey(), windowIndex, accountId) > 0
        }.getOrDefault(false)
    }

    /** 今天该时段的那一行记录（未成功/未跳过时可能为 null）。 */
    suspend fun todayLog(ctx: Context, accountId: Long, windowIndex: Int): OaLog? = withContext(Dispatchers.IO) {
        runCatching {
            ViolationDatabase.get(ctx).oaCheckinLogDao()
                .find(accountId, OaTime.dateKey(), windowIndex)?.let(::toLog)
        }.getOrNull()
    }

    /** 已成功，或已因外出报告单覆盖而跳过：都算该时段今天已处理，不再补打/重复查询。 */
    suspend fun hasSettledToday(ctx: Context, accountId: Long, windowIndex: Int): Boolean {
        val row = todayLog(ctx, accountId, windowIndex) ?: return false
        return row.success || row.errcode == CODE_SKIPPED_OUTING
    }

    /** 清掉非今天的记录；打卡开跑和进入页面时各调一次，保证库里只有当天数据。 */
    suspend fun pruneOtherDays(ctx: Context): Int = withContext(Dispatchers.IO) {
        runCatching {
            ViolationDatabase.get(ctx).oaCheckinLogDao().deleteOtherDates(OaTime.dateKey())
        }.getOrDefault(0)
    }

    suspend fun clear(ctx: Context) = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).oaCheckinLogDao().deleteAll() }
        Unit
    }

    private fun toLog(e: OaCheckinLogEntity) = OaLog(
        id = e.id, accountId = e.accountId, date = e.date, windowIndex = e.windowIndex,
        plannedAt = e.plannedAt, firedAt = e.firedAt, fenceId = e.fenceId,
        latitude = e.latitude, longitude = e.longitude,
        success = e.success, errcode = e.errcode, errmsg = e.errmsg,
        submittedAt = e.submittedAt, successAt = e.successAt,
        address = e.address, oaTime = e.oaTime
    )
}

