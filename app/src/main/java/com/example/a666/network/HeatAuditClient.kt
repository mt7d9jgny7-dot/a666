package com.example.a666.network

import com.example.a666.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * 公司「供热稽查」App 端接口（前缀 `/opengisapp`，与网页端 `/opengis` 并存）。
 *
 * 全部来自 `pt2.chlz` 抓包 + 2026-12-29 的只读回放验证；字段与枚举都是报文原文：
 *  - 提交：`{userCode, valveStatus, heatStatus, remark, aid}`
 *    `userCode` = 本 App 的卡号；`valveStatus` int 1 开 / 2 关；`heatStatus` 字符串 "1"/"2"/"3"
 *  - 照片：`getFileId` 拿到的 `aid` 是**附件组**，对同一 aid 连传 1~6 次，submit 只带这个 aid
 *  - 成功判定：`success==true && code==1000`（这组接口不用 0/200）
 *  - `submit` **不返回记录号**，记录号只能靠 `getRecords` 回查（且日期必填，空串会 500）
 *
 * 这里不复制登录：token 由调用方（[com.example.a666.audit.AuditToken]）给出。
 */
object HeatAuditClient {

    private val BASE = BuildConfig.OI_BASE
    private const val PREFIX = "/opengisapp"

    class AuditError(message: String, val code: Int = 0, val httpCode: Int = 0) : Exception(message)

    data class Uploaded(val filePath: String, val aid: String, val fileId: String)

    data class Record(
        val id: Long,
        val userCode: String,
        val username: String,
        val auditTime: String,
        val valveStatus: Int,
        val heatStatus: Int,
        val photos: Int
    )

    // ───────────────────────── 查询 / 校验 ─────────────────────────

    fun summary(token: String): JSONObject = post(token, "/op/audit/summary", JSONObject())

    fun getUserInfo(token: String, userCode: String): JSONObject =
        post(token, "/op/audit/getUserInfo", JSONObject().put("userCode", userCode))

    /** 提交前查重：按卡号搜，看该户 `auditStatus` / 最近一次结论 */
    fun getList(token: String, keyword: String, pageSize: Int = 30): JSONArray =
        post(
            token, "/op/audit/getList",
            JSONObject()
                .put("pageSize", pageSize).put("pageIndex", 1)
                .put("keyword", keyword).put("community", "").put("oweState", "all")
        ).optJSONArray("records") ?: JSONArray()

    fun getRecords(token: String, beginDate: String, endDate: String, pageSize: Int = 20): List<Record> {
        val arr = post(
            token, "/op/audit/getRecords",
            JSONObject()
                .put("pageSize", pageSize).put("pageIndex", 1)
                .put("beginDate", beginDate).put("endDate", endDate)
        ).optJSONArray("records") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val photos = o.optString("photosJson").takeIf { it.isNotBlank() }?.let { js ->
                runCatching { JSONArray(js).length() }.getOrNull()
            } ?: o.optJSONArray("photos")?.length() ?: 0
            Record(
                id = o.optLong("id"),
                userCode = o.optString("userCode"),
                username = o.optString("username"),
                auditTime = o.optString("auditTime"),
                valveStatus = o.optInt("valveStatus"),
                heatStatus = o.optInt("heatStatus"),
                photos = photos
            )
        }
    }

    fun monthStat(token: String, month: String): JSONObject =
        post(token, "/op/audit/monthStat", JSONObject().put("month", month))

    // ───────────────────────── 照片 ─────────────────────────

    fun getFileId(token: String): String {
        val data = post(token, "/api/report/event/getFileId", JSONObject())
        val aid = data.optString("aid")
        if (aid.isBlank()) throw AuditError("附件位申请失败（未返回 aid）")
        return aid
    }

    fun upload(token: String, aid: String, file: File): Uploaded {
        val boundary = "----a666" + System.nanoTime()
        val url = BASE + PREFIX + "/api/report/event/upload?aid=" + URLEncoder.encode(aid, "UTF-8")
        val (http, text) = Http.call(url, "POST", 10_000, 120_000) { conn ->
            conn.setRequestProperty("token", token)
            conn.setRequestProperty("User-Agent", Http.USER_AGENT)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.doOutput = true
            conn.outputStream.use { out ->
                out.write(("--$boundary\r\n").toByteArray(Charsets.UTF_8))
                out.write(
                    ("Content-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n")
                        .toByteArray(Charsets.UTF_8)
                )
                out.write("Content-Type: image/jpeg\r\n\r\n".toByteArray(Charsets.UTF_8))
                file.inputStream().use { it.copyTo(out) }
                out.write(("\r\n--$boundary--\r\n").toByteArray(Charsets.UTF_8))
            }
        }
        val json = parse(http, text)
        ensureOk(json, http, "上传照片")
        val arr = json.optJSONArray("data") ?: JSONArray()
        // 组内已累积 N 条，取最后一条就是刚传的这张
        val last = (arr.length() - 1).takeIf { it >= 0 }?.let { arr.optJSONObject(it) }
            ?: throw AuditError("上传返回为空")
        return Uploaded(
            filePath = last.optString("filePath"),
            aid = last.optString("aid").ifBlank { aid },
            fileId = last.optString("fileId")
        )
    }

    // ───────────────────────── 提交 ─────────────────────────

    fun submit(
        token: String,
        userCode: String,
        valveStatus: Int,
        heatStatus: String,
        remark: String,
        aid: String
    ): String {
        val body = JSONObject()
            .put("userCode", userCode)
            .put("valveStatus", valveStatus)
            .put("heatStatus", heatStatus)
            .put("remark", remark)
            .put("aid", aid)
        val json = post(token, "/op/audit/submit", body)
        return json.optString("message").ifBlank { "提交成功" }
    }

    // ───────────────────────── 内部 ─────────────────────────

    private fun post(token: String, path: String, body: JSONObject, readMs: Int = 60_000): JSONObject {
        val (http, text) = Http.call(BASE + PREFIX + path, "POST", 8_000, readMs) { conn ->
            conn.setRequestProperty("token", token)
            conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            conn.setRequestProperty("accept", Http.ACCEPT)
            conn.setRequestProperty("User-Agent", Http.USER_AGENT)
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        }
        val json = parse(http, text)
        ensureOk(json, http, path.substringAfterLast('/'))
        return json.optJSONObject("data") ?: JSONObject()
    }

    private fun parse(http: Int, text: String): JSONObject {
        if (text.isBlank()) {
            throw AuditError(if (http in 200..299) "平台返回空响应" else "平台请求失败（HTTP $http）", httpCode = http)
        }
        return runCatching { JSONObject(text) }.getOrElse {
            throw AuditError("平台返回非 JSON（HTTP $http）：${text.take(80)}", httpCode = http)
        }
    }

    private fun ensureOk(json: JSONObject, http: Int, what: String) {
        val code = json.optInt("code", 0)
        if (code == 1000 && json.optBoolean("success", true)) return
        val msg = json.optString("message").ifBlank { "HTTP $http" }
        throw AuditError("$what 失败：$msg", code = code, httpCode = http)
    }

    // Http.call 的 configure 里必须能设 doOutput：HttpURLConnection 默认 GET
    // （这里没有额外处理，requestMethod 已由 Http.call 设成 POST）
}
