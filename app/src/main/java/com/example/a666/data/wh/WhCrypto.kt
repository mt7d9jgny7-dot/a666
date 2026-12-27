package com.example.a666.data.wh

import android.util.Base64
import com.example.a666.data.FieldKeys
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 物化库 / 违规库 / 室温巡检库 / 全网快照库的字段级加密与确定性定位哈希。
 *
 * **1.4.6 起只有一套密钥**：全部由本机 Keystore 里的主密钥派生（[FieldKeys]），
 * 代码里不再含任何口令常量，也不再有「历史口令密钥」分支。
 *
 * | 前缀 | 含义 | 密钥来源 |
 * |------|------|----------|
 * | `v3:` | 随机 IV，同一明文每次密文不同 | 本机密钥派生 |
 * | `v4:` | 确定性 IV，同一明文永远同一密文 | 本机密钥派生 |
 *
 * 历史 `v1:` / `v2:` 密文已在 1.4.5 全量重封 / 清缓存，1.4.6 不再认识它们：
 * 读到这类值时 [dec] 返回空串（等价于"这条历史值不可用"），
 * 而不是悄悄用内置口令去解——那正是要删掉的东西。
 *
 * 定位哈希 [loc] 用本机定位密钥（随 dbkey.v3 一起存在安全区）。
 * 它是**单向**哈希，只保留相等关系、反推不出原文；1.4.5 搬迁时保留了原值，
 * 所以 `h_*` 列与 warm_stat / query_result 的主键都没有变动。
 */
object WhCrypto {

    /** 历史前缀（只用于识别"这不是本机密钥的密文"；不再解密） */
    private const val PREFIX_OLD = "v1:"
    private const val PREFIX_OLD_DET = "v2:"

    /** 随机 IV + 本机密钥 */
    const val PREFIX_DEV = "v3:"

    /** 确定性密文 + 本机密钥 */
    const val PREFIX_DET_DEV = "v4:"

    /** 封库时用来跳过已封的行（1.4.6 只认这两代） */
    val SEALED_PREFIXES = listOf(PREFIX_DEV, PREFIX_DET_DEV)

    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /** 定位哈希密钥（HMAC-SHA256）：1.4.5 起由 dbkey.v3 提供 */
    @Volatile
    private var locKeyCache: ByteArray? = null

    private fun locKey(): ByteArray? {
        locKeyCache?.let { return it }
        synchronized(this) {
            locKeyCache?.let { return it }
            val k = FieldKeys.locKey()?.takeIf { it.size == 32 }
            if (k != null) locKeyCache = k
            return k
        }
    }

    @Volatile
    private var deviceKeyCache: ByteArray? = null

    @Volatile
    private var deviceChecked = false

    private val random = SecureRandom()

    /** 每个线程一个 Cipher，避免同步开销；GCM 每次都要重新 init，不能跨调用复用状态 */
    private val cipherBox = ThreadLocal.withInitial { Cipher.getInstance(TRANSFORM) }

    /** 当前写库用的字段密钥（null = 本机密钥还没就绪，此时不写密文） */
    private fun currentKey(): ByteArray? {
        if (!deviceChecked) {
            synchronized(this) {
                if (!deviceChecked) {
                    val k = if (FieldKeys.available) FieldKeys.fieldKey() else null
                    deviceKeyCache = k
                    // 关键：只有真拿到密钥才算「检查过」。
                    // 之前不看是否拿到就置 true，一旦在 Keystore 就绪前被调用一次，
                    // 本进程内所有解密都会永远返回空串（密码校验值读成空 = 误判成删库）。
                    deviceChecked = k != null
                }
            }
        }
        return deviceKeyCache
    }


    // ───────────────── 字段级加密 ─────────────────

    /** 明文 → 密文（`v3:`）。空串仍然存空串；密钥未就绪时也写空串，绝不落明文 */
    fun enc(plain: String?): String {
        if (plain.isNullOrEmpty()) return ""
        val key = currentKey() ?: return ""
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        return PREFIX_DEV + Base64.encodeToString(seal(key, plain, iv), Base64.NO_WRAP)
    }

    /**
     * 确定性加密：IV = HMAC(key, "det|" + 明文) 前 12 字节，同一明文永远同一密文。
     * 用在「必须保持等值查询 / 主键 / 索引」的列上（违规库、室温库的卡号等）。
     * 空串仍然存空串（否则 `WHERE interrupted_mark <> ''` 这类判断会全部为真）。
     */
    fun encDet(plain: String?): String {
        if (plain.isNullOrEmpty()) return ""
        val key = currentKey() ?: return ""
        return PREFIX_DET_DEV + Base64.encodeToString(seal(key, plain, detIv(key, plain)), Base64.NO_WRAP)
    }

    /** 只认本机密钥的两代；历史 v1/v2 与裸明文一律返回空串（不再用内置口令去解） */
    fun dec(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        val body = when {
            stored.startsWith(PREFIX_DEV) -> stored.substring(PREFIX_DEV.length)
            stored.startsWith(PREFIX_DET_DEV) -> stored.substring(PREFIX_DET_DEV.length)
            stored.startsWith(PREFIX_OLD) || stored.startsWith(PREFIX_OLD_DET) -> return ""
            else -> return "" // 不带前缀 = 历史明文（1.4.5 已全部封成密文），不再当正文用
        }
        val key = currentKey() ?: return ""
        return runCatching {
            val raw = Base64.decode(body, Base64.NO_WRAP)
            if (raw.size <= IV_BYTES) return@runCatching ""
            val iv = raw.copyOfRange(0, IV_BYTES)
            val ct = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = cipherBox.get()!!
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun seal(key: ByteArray, plain: String, iv: ByteArray): ByteArray {
        val cipher = cipherBox.get()!!
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val out = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ct, 0, out, iv.size, ct.size)
        return out
    }

    /** 确定性 IV：HMAC(key, "det|" + 明文) 取前 12 字节 */
    private fun detIv(key: ByteArray, plain: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal("det|$plain".toByteArray(Charsets.UTF_8)).copyOfRange(0, IV_BYTES)
    }

    // ───────────────── 确定性定位哈希 ─────────────────

    /** 明文 → 32 位十六进制（HMAC-SHA256 取前 16 字节）。同一明文永远同一个值；空串定位到空串 */
    fun loc(plain: String?): String {
        if (plain.isNullOrEmpty()) return ""
        val norm = plain.trim()
        if (norm.isEmpty()) return ""
        val key = locKey() ?: throw IllegalStateException("定位密钥不可用，请重启应用")
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val digest = mac.doFinal(norm.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(32)
        for (i in 0 until 16) {
            val b = digest[i].toInt() and 0xFF
            if (b < 0x10) hex.append('0')
            hex.append(Integer.toHexString(b))
        }
        return hex.toString()
    }

}
