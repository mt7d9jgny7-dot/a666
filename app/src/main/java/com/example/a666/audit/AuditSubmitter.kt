package com.example.a666.audit

import android.content.Context
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.InspectionSubmitEntity
import com.example.a666.network.HeatAuditClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 一次稽查上报的完整执行：登录 → 申请附件位 → 逐张传图 → 提交 → 回查取号 → 删图。
 *
 * 三条硬约束，全部来自抓包实测：
 *  1. `submit` 不返回记录号，必须 `getRecords` 回查（日期必填，空串 500）→ 回查失败**不重发 submit**；
 *  2. 一个 `aid` 是附件组，1~6 张都往同一个 aid 传；
 *  3. 照片不留本地：成功即删；失败最多重试 3 次，之后同样删掉并只留错误文案。
 */
object AuditSubmitter {

    const val MAX_ATTEMPT = 3

    data class Result(val ok: Boolean, val message: String, val serverId: String? = null, val photoCount: Int = 0)

    suspend fun submit(
        ctx: Context,
        db: ViolationDatabase,
        item: InspectionSubmitEntity,
        onStep: (String) -> Unit = {}
    ): Result = withContext(Dispatchers.IO) {
        val dao = db.inspectionSubmitDao()
        val paths = item.photos.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val files = paths.map { File(it) }.filter { it.isFile }
        if (paths.isEmpty() || files.isEmpty()) {
            return@withContext fail(dao, item, "取证图已被清理，请重新拍摄", clearPhotos = true)
        }

        dao.markSubmitting(item.id, System.currentTimeMillis())

        val token = try {
            AuditToken.get(ctx, onStep)
        } catch (e: Exception) {
            return@withContext fail(dao, item, msgOf(e), clearPhotos = false)
        }

        try {
            // 1) 附件位（已申请过就复用，避免多占位）
            val aid = item.aid?.takeIf { it.isNotBlank() }
                ?: HeatAuditClient.getFileId(token).also { dao.setAid(item.id, it) }

            // 2) 逐张上传到同一组
            files.forEachIndexed { i, f ->
                onStep("上传取证图 ${i + 1}/${files.size}")
                HeatAuditClient.upload(token, aid, f)
            }

            // 3) 提交
            onStep("提交稽核登记…")
            val message = HeatAuditClient.submit(
                token = token,
                userCode = item.cardNo,
                valveStatus = item.valveState,
                heatStatus = item.heatState,
                remark = item.remark,
                aid = aid
            )

            // 4) 回查取号（失败只标"待核对"，绝不重发 submit）
            onStep("回查公司记录号…")
            delay(1_500)
            val begin = monthBegin()
            val end = monthEnd()
            val serverId = runCatching {
                HeatAuditClient.getRecords(token, begin, end)
                    .filter { it.userCode == item.cardNo }
                    .maxByOrNull { it.auditTime }
            }.getOrNull()

            dao.markSuccess(
                id = item.id,
                serverId = serverId?.id?.toString(),
                auditTime = serverId?.auditTime,
                aid = aid,
                at = System.currentTimeMillis()
            )
            AuditPhotos.delete(paths)
            val text = buildString {
                append(message.ifBlank { "提交成功" })
                append("（共 ").append(files.size).append(" 张照片）")
                if (serverId?.id != null && serverId.id > 0) append("，记录号 ").append(serverId.id)
                else append("，记录号待核对")
            }
            Result(true, text, serverId?.id?.toString(), files.size)
        } catch (e: Exception) {
            // 凭证失效：重取一次 token 再试同一单（不算失败次数）
            if (isAuthFailure(e)) {
                onStep("凭证失效，重新登录后重试…")
                val fresh = runCatching { AuditToken.refresh(ctx, onStep) }.getOrNull()
                if (fresh != null) {
                    val r = runCatching { submitOnce(ctx, db, item, fresh, files, onStep) }
                    if (r.isSuccess) return@withContext r.getOrThrow()
                }
            }
            fail(dao, item, msgOf(e), clearPhotos = item.attempt + 1 >= MAX_ATTEMPT)
        }
    }

    /** token 已拿到之后的单次执行（供凭证失效重试用） */
    private suspend fun submitOnce(
        ctx: Context,
        db: ViolationDatabase,
        item: InspectionSubmitEntity,
        token: String,
        files: List<File>,
        onStep: (String) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val dao = db.inspectionSubmitDao()
        val aid = item.aid?.takeIf { it.isNotBlank() }
            ?: HeatAuditClient.getFileId(token).also { dao.setAid(item.id, it) }
        files.forEachIndexed { i, f ->
            onStep("上传取证图 ${i + 1}/${files.size}")
            HeatAuditClient.upload(token, aid, f)
        }
        onStep("提交稽核登记…")
        val message = HeatAuditClient.submit(
            token, item.cardNo, item.valveState, item.heatState, item.remark, aid
        )
        delay(1_500)
        val server = runCatching {
            HeatAuditClient.getRecords(token, monthBegin(), monthEnd())
                .filter { it.userCode == item.cardNo }.maxByOrNull { it.auditTime }
        }.getOrNull()
        dao.markSuccess(item.id, server?.id?.toString(), server?.auditTime, aid, System.currentTimeMillis())
        AuditPhotos.delete(item.photos.split(';').map { it.trim() }.filter { it.isNotEmpty() })
        Result(
            true,
            message.ifBlank { "提交成功" } + if (server != null && server.id > 0) "，记录号 ${server.id}" else "，记录号待核对",
            server?.id?.toString(),
            files.size
        )
    }

    private suspend fun fail(
        dao: com.example.a666.data.dao.InspectionSubmitDao,
        item: InspectionSubmitEntity,
        message: String,
        clearPhotos: Boolean
    ): Result {
        val attempt = item.attempt + 1
        dao.markFailed(item.id, InspectionSubmitEntity.STATE_FAILED, attempt, message)
        if (clearPhotos) {
            AuditPhotos.delete(item.photos.split(';').map { it.trim() }.filter { it.isNotEmpty() })
            dao.clearPhotos(item.id)
        }
        return Result(false, message + if (clearPhotos) "（取证图已清除，请重拍）" else "")
    }

    private fun isAuthFailure(e: Throwable): Boolean {
        val err = e as? HeatAuditClient.AuditError
        if (err != null && (err.httpCode == 401 || err.code == 401)) return true
        val m = msgOf(e)
        return m.contains("401") || m.contains("token", true) || m.contains("登录")
    }

    private fun msgOf(e: Throwable): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    fun monthBegin(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        .format(Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
        }.time)

    fun monthEnd(): String {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, cal.getActualMaximum(Calendar.DAY_OF_MONTH))
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }

    /** 幂等键：同户 + 同季 + 同日 + 同结论（阀门 + 供热）才视为同一单 */
    fun idemKey(cardNo: String, valve: Int, heat: String, at: Long): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(at))
        return AuditCode.sha1(listOf(cardNo.trim(), AuditCode.seasonOf(at), day, valve.toString(), heat).joinToString("|"))
    }
}
