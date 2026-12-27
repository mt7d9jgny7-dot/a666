package com.example.a666.license

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * a666 自己的两组安装级授权密钥，全部在 Android Keystore 内生成，私钥不可导出。
 *
 *  - req-sign：ECDSA P-256，签 `.req`，证明申请确实由本机这次安装导出；
 *  - license-unwrap：RSA-3072 OAEP，解 `.key` 里包裹的 AES key。
 *
 * 公钥随 `.req` 一起发给 Key 生成端；私钥永远不出 Keystore。
 * 卸载 / 清数据 / 恢复出厂后两组密钥消失，旧 `.req` 作废，必须重新导出。
 *
 * RSA 解封固定走 TEE，不申请 StrongBox：部分 StrongBox 实现不支持
 * OAEP-SHA256 + MGF1-SHA1 组合，而 Key 生成端 1.3.0 正是用这个组合包裹 AES key。
 */
object A666Keystore {

    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val SIGN_ALIAS = "a666.req.sign.v1"
    private const val UNWRAP_ALIAS = "a666.license.unwrap.v1"

    data class Keys(
        val signPublic: PublicKey,
        val unwrapPublic: PublicKey,
        val signFp: String,
        val unwrapFp: String
    )

    @Volatile
    private var cached: Keys? = null

    @Synchronized
    fun ensure(): Keys {
        cached?.let { return it }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val signEntry = loadOrCreateEc(ks, SIGN_ALIAS)
        val unwrapEntry = loadOrCreateRsa(ks, UNWRAP_ALIAS)
        val keys = Keys(
            signPublic = signEntry.certificate.publicKey,
            unwrapPublic = unwrapEntry.certificate.publicKey,
            signFp = LicenseCrypto.sha256Hex(signEntry.certificate.publicKey.encoded),
            unwrapFp = LicenseCrypto.sha256Hex(unwrapEntry.certificate.publicKey.encoded)
        )
        cached = keys
        return keys
    }

    fun sign(data: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(SIGN_ALIAS, null) as? KeyStore.PrivateKeyEntry
            ?: error("a666 请求签名密钥不存在")
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(entry.privateKey)
            update(data)
            sign()
        }
    }

    fun decryptWrappedKey(wrapped: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(UNWRAP_ALIAS, null) as? KeyStore.PrivateKeyEntry
            ?: error("a666 授权解封密钥不存在")
        return LicenseCrypto.rsaOaepDecrypt(entry.privateKey, wrapped)
    }

    fun unwrapPublicB64(): String = LicenseCrypto.b64(ensure().unwrapPublic.encoded)
    fun unwrapFingerprint(): String = ensure().unwrapFp

    private fun loadOrCreateEc(ks: KeyStore, alias: String): KeyStore.PrivateKeyEntry {
        existing(ks, alias)?.let { return it }
        runCatching { ks.deleteEntry(alias) }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN
        )
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setUserAuthenticationRequired(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            .apply { initialize(spec) }
            .generateKeyPair()
        return existing(ks, alias) ?: error("a666 请求签名密钥创建失败")
    }

    private fun loadOrCreateRsa(ks: KeyStore, alias: String): KeyStore.PrivateKeyEntry {
        existing(ks, alias)?.let { return it }
        runCatching { ks.deleteEntry(alias) }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_DECRYPT
        )
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setKeySize(3072)
            .setUserAuthenticationRequired(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
            .apply { initialize(spec) }
            .generateKeyPair()
        return existing(ks, alias) ?: error("a666 授权解封密钥创建失败")
    }

    private fun existing(ks: KeyStore, alias: String): KeyStore.PrivateKeyEntry? =
        runCatching { ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry }.getOrNull()
}
