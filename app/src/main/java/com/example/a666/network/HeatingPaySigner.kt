package com.example.a666.network

import android.util.Base64
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Arrays

/**
 * 供热平台签名桥（私钥只在 native 里，Java 侧拿不到）。
 *
 * 安全模型：
 *  - 私钥以「分片 + 掩码 + 置换」的密文形态编在 liba666guard.so 的只读段，
 *    每次发版换一套分片（Gradle 构建期生成），dex 与 resources 里都没有密钥材料；
 *  - 签名（SHA-256 摘要、PKCS#1 v1.5 填充、RSA 模幂）全部在 native 完成，
 *    私钥只在该函数栈上短暂重组、返回前清零，不进 Java 堆，也不产出 PrivateKey 对象；
 *  - 进程内首次签名后用内置公钥（[HeatingPayPub] 的模数 N）验一次结果：
 *    验不过说明 .so 被掉包或密钥包被改坏，直接拒绝发送请求（fail-closed）。
 *
 * 拿不到签名能力以外的东西：即便有人 hook 这个入口，也只能借用「签一条卡号」的能力，
 * 抄不出私钥，也无法给别的服务端伪造签名。
 */
internal object HeatingPaySigner {

    /** native 入口：message 的 UTF-8 字节 → 256 字节 RSA 签名；失败返回 null */
    private external fun nativeSign(message: String): ByteArray?

    private val loaded: Boolean = runCatching { System.loadLibrary("a666guard") }.isSuccess

    /** 每个进程只验一次：自检要跑一次完整 RSA 验签（公钥运算），不必每次请求都做 */
    @Volatile
    private var verified = false

    private const val MISSING_KEY =
        "缺少供热签名材料：请先把签名材料放到本机 secrets 目录后重新构建"

    /**
     * 返回 Base64(Sign)，口径与平台前端一致：SHA256withRSA，PKCS#1 v1.5。
     * @throws IllegalStateException 原生组件没装载、没有密钥包、或自检失败
     */
    fun sign(message: String): String {
        check(loaded) { "缺少原生签名组件（liba666guard.so 未装载），请重新安装完整安装包" }
        val raw = nativeSign(message) ?: throw IllegalStateException(MISSING_KEY)
        try {
            if (!verified) {
                selfCheck(message, raw)
                verified = true
            }
            return Base64.encodeToString(raw, Base64.NO_WRAP)
        } finally {
            Arrays.fill(raw, 0)
        }
    }

    /** 用内置公钥验一次签名结果；同时校出「公钥为空（没密钥包）」的情况 */
    private fun selfCheck(message: String, sig: ByteArray) {
        val mod = HeatingPayPub.MODULUS_B64
        check(mod.isNotEmpty()) { MISSING_KEY }
        val n = BigInteger(1, Base64.decode(mod, Base64.NO_WRAP))
        val pub = KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(n, BigInteger.valueOf(HeatingPayPub.EXPONENT.toLong())))
        val v = Signature.getInstance("SHA256withRSA")
        v.initVerify(pub)
        v.update(message.toByteArray(Charsets.UTF_8))
        check(v.verify(sig)) {
            "供热签名自检失败：原生签名与内置公钥不匹配，已拒绝发送（安装包可能被替换）"
        }
    }
}
