package com.example.a666.license

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

data class AesData(val nonce: ByteArray, val cipher: ByteArray)

/**
 * 授权文件用到的全部密码学原语，纯 JCA 实现，不引第三方库。
 *
 * 约定：
 * - 非对称信封用 RSA-OAEP(SHA-256/MGF1-SHA1) 包 AES-256 会话密钥；
 * - 对称加密 AES-256-GCM，12 字节随机 nonce，128 位 tag；
 * - 签名 ECDSA-SHA256(secp256r1)，DER 编码。
 */
object LicenseCrypto {

    private val random = SecureRandom()
    private val urlEncoder = Base64.getUrlEncoder().withoutPadding()
    private val urlDecoder = Base64.getUrlDecoder()
    private val stdEncoder = Base64.getEncoder()
    private val stdDecoder = Base64.getDecoder()

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256Hex(data: ByteArray): String =
        sha256(data).joinToString("") { "%02x".format(it) }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun aesGcmEncrypt(key: ByteArray, plain: ByteArray, aad: ByteArray): AesData {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return AesData(nonce, cipher.doFinal(plain))
    }

    fun aesGcmDecrypt(key: ByteArray, nonce: ByteArray, cipherBytes: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher.doFinal(cipherBytes)
    }

    fun publicKey(spki: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))

    fun publicKeyB64(b64: String): PublicKey = publicKey(stdDecoder.decode(b64))

    fun rsaPublicKey(spki: ByteArray): PublicKey =
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(spki))

    fun rsaPublicKeyB64(b64: String): PublicKey = rsaPublicKey(stdDecoder.decode(b64))

    /**
     * 与 Key 生成端 1.3.0 完全一致：OAEP-SHA256，MGF1 用 SHA-1。
     *
     * Android Keystore 对 OAEP 的 MGF 摘要支持有限，Key 生成端实测
     * MGF1-SHA256 会报 INCOMPATIBLE_MGF_DIGEST，必须保持 MGF1-SHA1。
     */
    private val oaepSpec = OAEPParameterSpec(
        "SHA-256",
        "MGF1",
        MGF1ParameterSpec.SHA1,
        PSource.PSpecified.DEFAULT
    )

    fun rsaOaepEncrypt(publicKey: PublicKey, data: ByteArray): ByteArray =
        Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").run {
            init(Cipher.ENCRYPT_MODE, publicKey, oaepSpec)
            doFinal(data)
        }

    fun rsaOaepDecrypt(privateKey: PrivateKey, data: ByteArray): ByteArray =
        Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").run {
            init(Cipher.DECRYPT_MODE, privateKey, oaepSpec)
            doFinal(data)
        }

    fun newAesKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    fun privateKey(pkcs8: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

    fun sign(privateKey: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(data)
            sign()
        }

    fun verify(publicKey: PublicKey, data: ByteArray, signature: ByteArray): Boolean =
        runCatching {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(publicKey)
                update(data)
                verify(signature)
            }
        }.getOrDefault(false)

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        MessageDigest.isEqual(a, b)

    fun b64u(data: ByteArray): String = urlEncoder.encodeToString(data)
    fun unb64u(text: String): ByteArray = urlDecoder.decode(text)
    fun b64(data: ByteArray): String = stdEncoder.encodeToString(data)

}
