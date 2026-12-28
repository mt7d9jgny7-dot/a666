package com.example.a666.oa

import org.json.JSONObject
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * OA「今日打卡流水」解析。
 *
 * `getAppUserCheckIn` 的 `data.signData` 就是当天已经打过的卡，每条形如：
 * ```
 * { "signDateTime": "13:09:17", "sign_type": "address", "addressName": "..." }
 * { "signDateTime": "08:05:55", "sign_type": "...", "addressName": "考勤服务器" }
 * ```
 * 有了它才能真正做到「同一时段只打一次」：**提交之前先看这里**有没有落在本时段硬边界内的记录，
 * 有就说明这个时段的卡已经打过了（可能是另一条触发路径刚打的，也可能是用户自己在 OA App、
 * 考勤机/考勤服务器等任意方式打的），直接算成功、不再提交。
 *
 * 注意：不再按 `sign_type` 过滤——考勤机/考勤服务器等非地址方式同样算已打卡，
 * `signData` 里任意一条能解析出时间的打卡记录都参与判重。
 */
object OaSigns {

    private val HMS = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** 当天所有打卡记录的时间点（地址签到、考勤机/考勤服务器等任意方式都算） */
    fun punches(status: JSONObject): List<LocalTime> {
        val arr = status.optJSONObject("data")?.optJSONArray("signData") ?: return emptyList()
        val out = ArrayList<LocalTime>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("signDateTime").trim()
            if (text.isBlank()) continue
            runCatching { out += LocalTime.parse(text, HMS) }
        }
        return out
    }

    /**
     * 硬边界窗口 [startMs, endMs] 内的打卡记录（HH:mm:ss，任意打卡方式都算）。
     * 空 = 这个时段还没打过；1 条 = 正常；多于 1 条 = OA 上已经重复，界面要提示出来。
     */
    fun hitsInWindow(status: JSONObject, startMs: Long, endMs: Long): List<String> =
        hitsInWindow(punches(status), OaTime.today(), startMs, endMs)

    internal fun hitsInWindow(
        times: List<LocalTime>,
        day: java.time.LocalDate,
        startMs: Long,
        endMs: Long
    ): List<String> {
        if (endMs <= 0L || endMs < startMs) return emptyList()
        val out = ArrayList<String>(times.size)
        for (p in times) {
            val at = OaTime.at(day, p.hour, p.minute) + p.second * 1000L
            if (at in startMs..endMs) out += "%02d:%02d:%02d".format(p.hour, p.minute, p.second)
        }
        return out.sorted()
    }

}
