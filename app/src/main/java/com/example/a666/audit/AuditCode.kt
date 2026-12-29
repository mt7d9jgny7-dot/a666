package com.example.a666.audit

import com.example.a666.BuildConfig
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 稽查取证照片的 8 位防伪短码。
 *
 * 只做**内部一致性**校验：证明「这张图 + 这个户 + 这个时刻 + 这组坐标」出自同一台机、
 * 同一次拍摄，防的是事后随手改图/搬图，不是对外的第三方认证（公司系统的时间戳才算准）。
 *
 *  - 输入串：`cardNo:season:capturedAt:lat6:lon6:addrDetail`（冒号分隔，单行）
 *  - 算法：HMAC-SHA256(密钥) → 前 40 bit → Crockford Base32（去掉 I/L/O/U，避免 1/l/0/o 误读）→ 8 位
 *  - 密钥：`BuildConfig.AUDIT_HMAC_KEY`，来自 `secrets/endpoints.properties` 的 `audit.hmac`；
 *    公开仓库里没有这个文件，因此构建出来的包密钥为空，代码侧用固定兜底串保证仍可运算
 *    （兜底串只影响"用公开源码自建包"的码值，与正式包不同，不影响任何上传）。
 */
object AuditCode {

    /** Crockford Base32：0-9 + 去掉 I/L/O/U 的 22 个字母 = 32 个字符 */
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    private const val FALLBACK_KEY = "a666-audit-fallback-key"

    private val key: ByteArray
        get() = BuildConfig.AUDIT_HMAC_KEY.ifBlank { FALLBACK_KEY }.toByteArray(Charsets.UTF_8)

    /** 拼输入串。坐标固定 6 位小数，`season` 形如 `2026-2027`。 */
    fun input(
        cardNo: String,
        season: String,
        capturedAt: Long,
        lat: Double,
        lon: Double,
        addrDetail: String
    ): String = buildString {
        append(cardNo.trim())
        append(':').append(season)
        append(':').append(capturedAt)
        append(':').append(fmt6(lat))
        append(':').append(fmt6(lon))
        append(':').append(addrDetail.trim())
    }

    /** 算 8 位防伪码（大写）。 */
    fun sign(
        cardNo: String,
        season: String,
        capturedAt: Long,
        lat: Double,
        lon: Double,
        addrDetail: String
    ): String = signRaw(input(cardNo, season, capturedAt, lat, lon, addrDetail))

    fun signRaw(input: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return base32(mac.doFinal(input.toByteArray(Charsets.UTF_8))).take(8)
    }

    /** 供热季：10 月起算新季，形如 `2026-2027`。 */
    fun seasonOf(timestamp: Long = System.currentTimeMillis()): String {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
        val y = cal.get(java.util.Calendar.YEAR)
        val m = cal.get(java.util.Calendar.MONTH) + 1
        return if (m >= 10) "$y-${y + 1}" else "${y - 1}-$y"
    }

    /** 短哈希（幂等键用）。 */
    fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun base32(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(ALPHABET[(buffer shr bits) and 0x1F])
            }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
        return sb.toString()
    }

    private fun fmt6(v: Double): String = String.format(java.util.Locale.US, "%.6f", v)
}
