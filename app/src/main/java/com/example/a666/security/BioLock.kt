package com.example.a666.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.core.content.ContextCompat
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 生物识别绑定用的 Keystore 密钥。
 *
 * 关键点：`setUserAuthenticationRequired(true)` + 每次使用都要生物识别（API 30 起 validity=0），
 * 并且 `setInvalidatedByBiometricEnrollment(true)`——**手机里新录一枚指纹/面容，这把钥立刻失效**，
 * 别人把手指按到系统设置里加指纹也没用。密钥本身不出 Keystore，App 也只能"请求一次认证"。
 *
 * 绑定凭证：认证成功后把固定串加密存进 `us.db`；解锁时用同一把钥解密，
 * 解得开 = 这次认证确实通过了本机生物识别。
 */
object BioKey {

    private const val TAG = "BioKey"
    private const val KEYSTORE = "AndroidKeyStore"
    const val ALIAS = "a666_bio_key_v1"
    private const val PROOF = "a666-bio-proof-v1"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private const val IV_BYTES = 12

    /** 生物识别能力：0 = 可用 */
    fun biometricStatus(ctx: Context): Int =
        BiometricManager.from(ctx)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)

    fun canUseBiometric(ctx: Context): Boolean =
        biometricStatus(ctx) == BiometricManager.BIOMETRIC_SUCCESS

    private fun existing(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }.getOrNull()

    /** 生成绑定密钥（已存在则复用）；认证方式必须是强生物识别 */
    fun ensureKey(): Boolean = runCatching {
        if (existing() != null) return true
        val builder = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            .apply { init(builder.build()) }
            .generateKey()
        true
    }.getOrElse {
        Log.e(TAG, "生成生物识别密钥失败", it)
        false
    }

    fun deleteKey() {
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(ALIAS)
        }
    }

    /** 绑定用：加密模式，认证通过后 doFinal 得到凭证 */
    fun encryptCipher(): Cipher? = runCatching {
        val key = existing() ?: return null
        Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
    }.getOrNull()

    /** 解锁用：按凭证里的 IV 初始化解密模式 */
    fun decryptCipher(storedB64: String): Cipher? = runCatching {
        val raw = Base64.decode(storedB64, Base64.NO_WRAP)
        if (raw.size <= IV_BYTES) return null
        val key = existing() ?: return null
        val iv = raw.copyOfRange(0, IV_BYTES)
        Cipher.getInstance(TRANSFORM).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
    }.getOrNull()

    /** 认证通过后调用：返回 Base64(IV + 密文) 作为绑定凭证 */
    fun sealProof(cipher: Cipher): String? = runCatching {
        val body = cipher.doFinal(PROOF.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
    }.getOrElse {
        Log.e(TAG, "生成生物识别凭证失败", it)
        null
    }

    /** 认证通过后调用：解得开且内容对得上才算通过 */
    fun openProof(storedB64: String, cipher: Cipher): Boolean = runCatching {
        val raw = Base64.decode(storedB64, Base64.NO_WRAP)
        val body = raw.copyOfRange(IV_BYTES, raw.size)
        String(cipher.doFinal(body), Charsets.UTF_8) == PROOF
    }.getOrElse {
        Log.w(TAG, "生物识别凭证解不开（${it.javaClass.simpleName}）")
        false
    }

}

/**
 * 生物识别弹窗（androidx.biometric）：
 *  - 成功 → [onSuccess] 拿到已授权的 Cipher；
 *  - 单次识别失败（手指不对）→ [onAttemptFailed]，由调用方计数；
 *  - 用户取消 / 系统锁定 → [onAbort]，不计入失败次数。
 */
object BioAuth {

    fun prompt(
        activity: FragmentActivity,
        cipher: Cipher,
        title: String,
        subtitle: String,
        onSuccess: (Cipher) -> Unit,
        onAttemptFailed: () -> Unit,
        onAbort: (Int, CharSequence) -> Unit
    ): Boolean {
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher ?: cipher
                onSuccess(c)
            }

            override fun onAuthenticationFailed() {
                // 只代表这一下没对上，弹窗还在，继续等下一次
                onAttemptFailed()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onAbort(errorCode, errString)
            }
        }
        val prompt = BiometricPrompt(
            activity, ContextCompat.getMainExecutor(activity), callback
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText("改用密码")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        // 返回是否真的弹出来了：调用失败（窗口没焦点 / 上一次没释放 / 硬件忙）时
        // 由调用方重试，而不是让用户面对「点了没反应」。
        return runCatching { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) }
            .onFailure {
                Log.w("BioAuth", "生物识别弹窗未能显示：${it.javaClass.simpleName} ${it.message}")
                onAbort(0, it.message ?: "生物识别不可用")
            }
            .isSuccess
    }
}
