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
 * ```
 * 有了它才能真正做到「同一时段只打一次」：**提交之前先看这里**有没有落在本时段窗口内的记录，
 * 有就说明这个时段的卡已经打过了（可能是另一条触发路径刚打的，也可能是用户自己在 OA 里打的），
 * 直接算成功、不再提交 —— 这样就不会出现「13:09 连着打两次」。
 *
 * 注意：只有 `sign_type=address` 算打卡，外出/审批类记录不算。
 */
object OaSigns {

    private val HMS = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** 当天所有「地址打卡」的时间点 */
    fun punches(status: JSONObject): List<LocalTime> {
        val arr = status.optJSONObject("data")?.optJSONArray("signData") ?: return emptyList()
        val out = ArrayList<LocalTime>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("sign_type")
            if (type.isNotBlank() && type != "address") continue
            val text = o.optString("signDateTime").trim()
            if (text.isBlank()) continue
            runCatching { out += LocalTime.parse(text, HMS) }
        }
        return out
    }

    /**
     * 本时段窗口 [startMs, endMs] 内是否已经有打卡记录；命中返回那条记录的时间文本（HH:mm:ss）。
     * 返回非空即代表「这个时段的卡已经打过了」。
     */
    fun hitInWindow(status: JSONObject, startMs: Long, endMs: Long): String? {
        if (endMs <= 0L || endMs < startMs) return null
        val day = OaTime.today()
        for (p in punches(status)) {
            val at = OaTime.at(day, p.hour, p.minute) + p.second * 1000L
            if (at in startMs..endMs) return "%02d:%02d:%02d".format(p.hour, p.minute, p.second)
        }
        return null
    }
}
