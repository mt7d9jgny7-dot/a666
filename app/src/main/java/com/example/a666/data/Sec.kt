package com.example.a666.data

import com.example.a666.data.wh.WhCrypto

/**
 * 主库（heating.db / quanwang.db）的字段级加密。
 *
 * 与物化库（`wh_heating.db` / `wh_quanwang.db`）用的是**同一套算法、同一把密钥**（[WhCrypto]）：
 *  - [enc]：AES-256-GCM 随机 IV，明文 → `v1:` + Base64 密文（同一明文每次密文不同，只能存值）；
 *  - [dec]：密文 → 明文；不带 `v1:` 前缀的历史明文原样返回（升级期不会读崩）；
 *  - [loc]：HMAC-SHA256 确定性哈希，用来做**定位列**（`h_*`），可索引、可比较，但反推不出原文。
 *
 * 为什么另起一个名字：主库的代码里出现 `WhCrypto` 容易让人以为是物化库专用；
 * 实际它就是全 App 唯一那套字段级加密实现，这里只是给它一个业务中性的入口。
 */
object Sec {

    fun enc(plain: String?): String = WhCrypto.enc(plain)

    fun dec(stored: String?): String = WhCrypto.dec(stored)

    /** 定位哈希：空串 → 空串（`h_* <> ''` 这种写法因此仍然成立） */
    fun loc(plain: String?): String = WhCrypto.loc(plain)

    fun locList(items: List<String>): List<String> = items.map { loc(it) }
}
