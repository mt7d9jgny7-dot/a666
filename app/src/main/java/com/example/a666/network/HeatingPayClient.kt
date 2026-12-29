package com.example.a666.network

import com.example.a666.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/** 单户查询的结果 */
sealed interface PayQueryResult {
    /**
     * 接口正常返回。
     * @param total      待缴金额（接口 Total），>0 表示今年还欠费，=0 表示已缴清
     * @param buildArea  建筑面积（接口 JZArea / 房间信息「建筑面积」）
     * @param heatArea   供暖（收费）面积（接口 Area / 房间信息「供暖面积」）
     * @param receivable 供暖应收（房间信息「实供应收」，取不到时退化为「供暖应收」，再取不到为 0）
     */
    data class Success(
        val total: Double,
        val buildArea: Double,
        val heatArea: Double,
        val receivable: Double,
        /**
         * 本季「计费面积」＝ NewPayQuery 订单里的 Area 原值（不是房间档案面积）。
         *
         * 停供 / 未出账的户，档案面积（房间信息「供暖面积」）照样有值，
         * 但本季没出账单时这个 Area 是 0 —— 这才是「这一户本季没计费」的信号。
         */
        val billArea: Double = -1.0
    ) : PayQueryResult {
        /**
         * 本季没出账单：待缴为 0 且本季计费面积为 0（停供 / 报停 / 未挂账 / 空户）。
         * 不能当成「已缴清」，按欠费处理。
         */
        val zeroMeter: Boolean get() = total <= 0.0 && (if (billArea >= 0.0) billArea else heatArea) <= 0.0

        /** 待缴金额 > 0，或本季没出账单，都算欠费 */
        val isOwed: Boolean get() = total > 0.0 || zeroMeter
    }

    /** token 过期或无效（接口 errcode == 2） */
    object TokenInvalid : PayQueryResult

    /**
     * 服务端「禁止缴费」：户存在，但拒绝返回任何费用/面积（如未交管网建设费、资料异常）。
     * 这类户查不出是否缴费，要按卡号录入查询结果表并带上原因。
     */
    data class Blocked(val reason: String) : PayQueryResult

    /** 其他失败；retryable 表示是否值得重试（网络/服务端瞬时问题为 true，卡号查无此人为 false） */
    data class Failed(val message: String, val retryable: Boolean = false) : PayQueryResult
}



/**
 * 热付通缴费查询客户端（平台地址由构建期注入，源码内不留域名）。
 *
 * 接口：POST 缴费查询（主机与路径都由构建期注入，源码不留）
 * 签名：Sign = Base64(RSA-PKCS1v1.5-SHA256(cardnum + Timestamp))
 * 注意：token 来自微信端静默授权，过期后需重新获取，接口返回 errcode==2。
 */
object HeatingPayClient {

    private val ENDPOINT = BuildConfig.HP_API + BuildConfig.HP_PAY_QUERY

    /**
     * 房间信息接口：拿建筑面积、供暖面积、供暖应收/实供应收。
     * 只能用 NewPayQuery 返回的 RoomID 查，传卡号会返回「获取用户信息失败」。
     */
    private val ROOM_INFO_ENDPOINT = BuildConfig.HP_API + BuildConfig.HP_ROOM_INFO

    /** 供热公司名称（构建期注入，CompanyID 与地址一起放在本机 secrets 里） */
    val COMPANY = BuildConfig.HP_COMPANY

    /** 公众号 wechatid（构建期注入） */
    val COMPANY_WECHAT_ID = BuildConfig.HP_WECHAT_ID

    /**
     * 对 cardnum + 毫秒时间戳做 SHA256withRSA 签名。
     *
     * 私钥已下沉到 liba666guard.so（见 cpp/hpa_core.c 的密钥包说明），这里只拿签名结果：
     *  - dex 里没有任何一段私钥，`strings` 拆包也抄不走；
     *  - 代价是签名不能走平台自带的 Java RSA 实现了，native 内核是自己写的模幂，
     *    已与 openssl 逐字节对比验证，并每进程用内置公钥自验一次（失败即拒绝发送）。
     */
    private fun sign(message: String): String = HeatingPaySigner.sign(message)

    private fun num(o: JSONObject, key: String): Double =
        o.optString(key, "").toDoubleOrNull() ?: o.optDouble(key, 0.0)

    suspend fun query(token: String, cardNo: String): PayQueryResult = withContext(Dispatchers.IO) {
        // 口径「每发一次接口请求 +1」：请求真发出去就记一次（超时/失败也算，都打到了服务端）
        val timestamp = System.currentTimeMillis()
        val payload = JSONObject().apply {
            put("company", COMPANY)
            put("cardnum", cardNo)
            put("bXArea", -1)
            put("bankname", "微信")
            put("Sign", sign(cardNo + timestamp))
            put("Timestamp", timestamp)
            put("wechatid", COMPANY_WECHAT_ID)
        }.toString()

        try {
            val (code, body) = Http.call(
                // 超时收短：原来 15s/20s，一卡就是半分钟，88 路并发时整屏进度都不动。
                // 正常响应都在 1 秒内，给 9 秒读已经够宽松；外面还有 15 秒的单户整体超时兜底。
                ENDPOINT, "POST", connectTimeoutMs = 6_000, readTimeoutMs = 9_000
            ) { conn ->
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Accept", Http.ACCEPT)
                conn.setRequestProperty("Origin", BuildConfig.HP_API)
                conn.setRequestProperty("Referer", BuildConfig.HP_API + "/dist/")
                conn.setRequestProperty("User-Agent", Http.USER_AGENT)
                conn.setRequestProperty("token", token)
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            }
            if (code !in 200..299) {
                PayQueryResult.Failed("HTTP $code", retryable = code >= 500 || code == 429)
            } else {
                parse(token, body)
            }
        } catch (e: Exception) {
            PayQueryResult.Failed(e.message ?: "网络异常", retryable = true)
        }
    }

    private fun parse(token: String, body: String): PayQueryResult {
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return PayQueryResult.Failed("返回内容不是 JSON", retryable = true)

        when (val errcode = json.optInt("errcode", -1)) {
            0 -> Unit
            2 -> return PayQueryResult.TokenInvalid
            else -> {
                val msg = json.optString("errmsg").ifBlank { "接口返回错误码 $errcode" }
                // 「温馨提示:禁止缴费 未交管网建设费」这类是户存在但被禁缴，要留档，不当成普通失败
                if (msg.contains("禁止缴费")) {
                    return PayQueryResult.Blocked(
                        msg.replace("温馨提示:", "").replace("温馨提示：", "").replace("禁止缴费", "").trim()
                            .ifBlank { "禁止缴费" }
                    )
                }
                return PayQueryResult.Failed(msg, retryable = false)
            }
        }

        val order = json.optJSONObject("data")?.optJSONObject("Order")
            ?: return PayQueryResult.Failed("未返回欠费信息")

        // NewPayQuery 的字段对应关系（抓包核对）：JZArea = 建筑面积，Area = 供暖（收费）面积，
        // Total = 待缴金额（已缴清时是 0，不是应收），HighArea = 超高面积（通常无）。
        val total = num(order, "Total")
        var buildArea = num(order, "JZArea")
        var heatArea = num(order, "Area")
        // 本季计费面积原值：房间档案面积会把它盖掉，所以先单独留一份给「有没有出账」的判定用
        val billArea = num(order, "Area")
        // 应收不能拿 Total 顶：已缴户 Total 恒为 0。用 RoomID 再查一次房间信息拿真实应收与面积。
        var receivable = 0.0

        val roomId = order.optString("RoomID").trim()
        // 欠费户（Total > 0）的应收就是 Total，面积 NewPayQuery 也给了：
        // 这一户再查一次房间信息纯属多花一次 TCP+TLS，欠费户占多数，跳过能省近一半请求。
        // 已缴户（Total 恒为 0）仍要查一次，否则拿不到真实应收。
        val needRoomInfo = total <= 0 || buildArea <= 0 || heatArea <= 0
        if (roomId.isNotEmpty() && roomId != "0" && needRoomInfo) {
            val info = runCatching { fetchRoomInfo(token, roomId) }.getOrNull()
            if (info != null) {
                if (info.buildArea > 0) buildArea = info.buildArea
                if (info.heatArea > 0) heatArea = info.heatArea
                receivable = info.receivable
            }
        }
        // 房间信息拿不到时，至少让欠费户的应收不至于空着
        if (receivable <= 0 && total > 0) receivable = total

        return PayQueryResult.Success(
            total = total,
            buildArea = buildArea,
            heatArea = heatArea,
            receivable = receivable,
            billArea = billArea
        )
    }

    /** 房间信息接口返回的三个数（单位：㎡ / 元） */
    private data class RoomInfo(val buildArea: Double, val heatArea: Double, val receivable: Double)

    /** 用 RoomID 查房间信息；失败返回 null，调用方退化为 NewPayQuery 的字段 */
    private fun fetchRoomInfo(token: String, roomId: String): RoomInfo? {
        val query = "Company=" + URLEncoder.encode(COMPANY, "UTF-8") +
            "&RoomID=" + URLEncoder.encode(roomId, "UTF-8") +
            "&NetSignType=0&wechatid=" + COMPANY_WECHAT_ID
        try {
            val (code, body) = Http.call(
                // 房间信息只是补面积/应收，查不到会退化成主接口的字段，不值得等太久
                "$ROOM_INFO_ENDPOINT?$query", "GET", connectTimeoutMs = 4_000, readTimeoutMs = 5_000
            ) { conn ->
                conn.setRequestProperty("Accept", Http.ACCEPT)
                conn.setRequestProperty("Origin", BuildConfig.HP_API)
                conn.setRequestProperty("Referer", BuildConfig.HP_API + "/dist/")
                conn.setRequestProperty("User-Agent", Http.USER_AGENT)
                conn.setRequestProperty("token", token)
            }
            if (code !in 200..299) return null
            val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
            if (json.optInt("errcode", -1) != 0) return null
            val row = json.optJSONArray("data")?.optJSONObject(0) ?: return null
            val receivable = num(row, "实供应收").takeIf { it > 0 } ?: num(row, "供暖应收")
            return RoomInfo(
                buildArea = num(row, "建筑面积"),
                heatArea = num(row, "供暖面积"),
                receivable = receivable
            )
        } catch (e: Exception) {
            return null
        }
    }

}
