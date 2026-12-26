package com.example.a666.excel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.example.a666.license.KeyShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 分享面板 / 「用其他应用打开」进来的 Excel 表格。
 *
 * 微信、QQ、WPS、文件管理器把 .xls / .xlsx 分享过来时，各家给的类型不统一
 * （`application/vnd.ms-excel`、`application/octet-stream`、干脆没有类型），
 * 这里先认 MIME，认不出再按文件名扩展名认，两边都不中就当不是表格。
 */
object ExcelShare {

    private val MIME_TYPES = setOf(
        "application/vnd.ms-excel",                                          // .xls
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", // .xlsx
        "application/x-msexcel",
        "application/x-excel",
        "application/msexcel",
        "application/excel"
    )

    /** 与 KeyShare 同一套取 Uri 的逻辑（SEND / VIEW / SEND_MULTIPLE 都覆盖） */
    fun incomingUri(intent: Intent?): Uri? = KeyShare.incomingUri(intent)

    fun isExcel(ctx: Context, intent: Intent?): Boolean {
        val uri = incomingUri(intent) ?: return false
        val mime = runCatching {
            (intent?.type ?: ctx.contentResolver.getType(uri))
                ?.substringBefore(';')?.trim()?.lowercase()
        }.getOrNull()
        if (mime != null && mime in MIME_TYPES) return true
        val name = displayName(ctx, uri)?.lowercase()
            ?: uri.lastPathSegment?.lowercase()
            ?: return false
        return name.endsWith(".xls") || name.endsWith(".xlsx")
    }

    fun displayNameOrNull(ctx: Context, uri: Uri): String? = displayName(ctx, uri)

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.columnCount > 0) c.getString(0) else null
        }
    }.getOrNull()

    /**
     * 趁意图给的临时读权限还有效，立刻把共享进来的文件拷到缓存。
     * 微信 / QQ 的 content:// 是临时授权（活动退后台或稍后就失效），
     * 拖到后面再读就会报「没有读取该文件的权限」，所以收到即拷。
     */
    suspend fun copyToCache(ctx: Context, uri: Uri): File = withContext(Dispatchers.IO) {
        val raw = displayName(ctx, uri)?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "share.xls"
        val safe = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").takeLast(48)
        val dst = File(ctx.cacheDir, "share_${System.currentTimeMillis()}_$safe")
        val input = openSource(ctx, uri)
            ?: throw IllegalStateException("打不开这个文件（没有读取权限）")
        input.use { ins ->
            dst.outputStream().use { out -> ins.copyTo(out, 64 * 1024) }
        }
        if (dst.length() == 0L) throw IllegalStateException("这个文件是空的")
        dst
    }

    /**
     * 老应用还会用 file:// 分享，或者 content 背后就是一个能直接读的本地路径；
     * 这类不经过 ContentResolver，省得被临时授权失效挡住。
     */
    private fun openSource(ctx: Context, uri: Uri): java.io.InputStream? {
        if (uri.scheme == "file") {
            val path = uri.path
            if (path != null) {
                val f = File(path)
                if (f.canRead()) return f.inputStream()
            }
        }
        val alt = uri.path?.let { File(it) }
        if (alt != null && alt.canRead()) return alt.inputStream()
        return runCatching { ctx.contentResolver.openInputStream(uri) }.getOrNull()
    }
}

/**
 * 分享进来的表格先在这里排队：Activity 收到时已经把它拷成了本地文件，
 * 并顺手判定了是「采暖用户信息表」还是「往年欠费表」，界面可能还没挂上
 * （甚至还没解锁），等对应的导入页组合出来再取走开扫。
 * 取一次即清，避免重复导入。
 *
 * 拷不动的情况（对方给的临时授权没到、file:// 指向读不到的路径）排一个
 * [NeedPick]，让导入页改走系统文件选择器，用户再点一次同一个文件就能导入。
 */
object ExcelShareInbox {

    sealed interface Signal {
        /**
         * @param name 分享方给的原文件名：缓存副本名带 `share_时间戳_` 前缀，
         *             文件名兜底认季必须用原名，否则永远认不出来
         * @param kind 判定出的表类型，决定跳到哪个导入页
         * @param note 判定依据（「工作表名「2024-2025」」），界面原样显示
         */
        data class FileReady(
            val file: File,
            val name: String = "",
            val kind: ImportKind = ImportKind.USERS,
            val note: String = ""
        ) : Signal

        data object NeedPick : Signal
    }

    private val flow = MutableStateFlow<Signal?>(null)

    val pending = flow.asStateFlow()

    fun offer(file: File, name: String = "", kind: ImportKind = ImportKind.USERS, note: String = "") {
        flow.value = Signal.FileReady(file, name, kind, note)
    }

    fun offerNeedPick() {
        flow.value = Signal.NeedPick
    }

    /** 只看一眼不取走：类型对不上时留给真正该接它的页面 */
    fun peek(): Signal? = flow.value

    fun take(): Signal? {
        val signal = flow.value
        if (signal != null) flow.value = null
        return signal
    }
}

