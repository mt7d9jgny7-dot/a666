package com.example.a666.network

import com.example.a666.BuildConfig
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/**
 * 微信授权取 token 的辅助工具。
 *
 * 背景：token 由热付通后端在公众号静默授权（snsapi_base）后签发，只能在微信客户端里产生，
 * App 无法自己签发。所以这里的做法是「一键把授权链接发到微信 + 回来自动从剪贴板捡 token」：
 *   1. 点「微信授权」→ 拉起微信分享面板 → 选「文件传输助手」发给自己
 *   2. 在微信里点开那条链接，页面会自动完成授权并落到查询页
 *   3. 右上角「…」→「复制链接」
 *   4. 切回 App，本工具从剪贴板里正则提取 32 位 token，自动填进输入框
 */
object WeChatTokenHelper {

    /** 公众号菜单同款授权入口（WechatID 由构建期注入） */
    val AUTH_URL = BuildConfig.HP_WEB + BuildConfig.HP_OAUTH

    private const val WECHAT_PKG = "com.tencent.mm"

    /** URL 查询串里的 token 参数（32 位十六进制，大小写不敏感） */
    private val TOKEN_IN_URL = Regex("[?&#]token=([0-9A-Fa-f]{32})")

    /** 纯 token 文本 */
    private val BARE_TOKEN = Regex("(?<![0-9A-Fa-f])([0-9A-Fa-f]{32})(?![0-9A-Fa-f])")

    /** 从任意文本（整条链接 / 纯 token）里提取 token，统一转大写 */
    fun extractToken(raw: CharSequence?): String? {
        val text = raw?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        TOKEN_IN_URL.find(text)?.let { return it.groupValues[1].uppercase() }
        BARE_TOKEN.find(text)?.let { return it.groupValues[1].uppercase() }
        return null
    }

    /** 读剪贴板里的 token，没有则返回 null */
    fun readClipboardToken(ctx: Context): String? {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return extractToken(clip.getItemAt(0).coerceToText(ctx))
    }

    /** 把授权链接发到微信（直接跳到微信的分享/选联系人页），失败返回 false */
    fun shareAuthLinkToWeChat(ctx: Context): Boolean {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "热付通授权")
            putExtra(Intent.EXTRA_TEXT, AUTH_URL)
            setPackage(WECHAT_PKG)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            ctx.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 没有微信时退而求其次：把链接复制到剪贴板，用户自己粘到微信里发给自己 */
    @Suppress("DEPRECATION")
    fun copyAuthLink(ctx: Context) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(android.content.ClipData.newPlainText("热付通授权链接", AUTH_URL))
    }
}
