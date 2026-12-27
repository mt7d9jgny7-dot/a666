package com.example.a666.excel

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.a666.data.entity.UserInfoEntity
import com.example.a666.logic.CardText
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 表格单元格的清洗与列定位。
 *
 * 大文件走 [XlsStreamScanner]（流式），这里只负责「哪一列是什么」以及「一行怎么变成实体」，
 * 两条路径共用同一套映射，避免解析口径分叉。
 */
class ExcelParser {

    /** 表头 → 各业务列的下标（-1 表示该表没有这一列） */
    data class SheetColumns(
        val community: Int = -1, val building: Int = -1, val room: Int = -1, val unit: Int = -1,
        val floor: Int = -1, val roomNo: Int = -1, val card: Int = -1,
        val status: Int = -1, val date: Int = -1
    )

    /** 单元格清洗与卡号规范化统一走 CardText（与矩阵、查询同一套口径） */
    fun cleanStr(s: String?): String = CardText.clean(s)

    fun formatCardNo(cardNo: String?): String = CardText.cleanCardNo(cardNo)

    fun getUniqueKey(
        cardNo: String?, community: String?, building: String?,
        unit: String?, floor: String?, roomNo: String?
    ): String {
        val cleanCard = formatCardNo(cardNo)
        return if (cleanCard.isNotBlank()) "card_$cleanCard"
        else "pos_${cleanStr(community)}_${cleanStr(building)}_${cleanStr(unit)}_${cleanStr(floor)}_${cleanStr(roomNo)}"
    }

    fun resolveSheet(all: Set<String>, names: List<String>): String? =
        names.firstNotNullOfOrNull { findActualSheetName(all, it) }

    // ── 列定位 ────────────────────────────────────────────────────────────

    fun columnsOf(header: Array<String>): SheetColumns {
        fun find(vararg keys: String): Int {
            for (pass in 0..1) {
                for (i in header.indices) {
                    val t = header[i].replace(" ", "").replace("\n", "")
                    if (t.isEmpty()) continue
                    if (if (pass == 0) keys.any { t == it } else keys.any { t.contains(it) }) return i
                }
            }
            return -1
        }
        return SheetColumns(
            community = find("小区名称", "小区"),
            building = find("大楼名称", "大楼"),
            room = find("房间编号"),
            unit = find("单元"),
            floor = find("楼层"),
            roomNo = find("编号", "房号"),
            card = find("卡号", "缴费号"),
            status = find("状态"),
            date = find("日期", "时间")
        )
    }

    // ── 行映射 ────────────────────────────────────────────────────────────

    /** 用户信息行；小区/大楼/楼层为空视为无效行（与原逻辑一致） */
    fun mapUser(cells: Array<String>, col: SheetColumns): UserInfoEntity? {
        val community = cells.getOrNull(col.community).orEmpty()
        val building = cells.getOrNull(col.building).orEmpty()
        val floor = if (col.floor >= 0) cellNorm(cells.getOrNull(col.floor)) else ""
        if (community.isBlank() || building.isBlank() || floor.isBlank()) return null
        return UserInfoEntity.of(
            community = community,
            building = building,
            room = cells.getOrNull(col.room).orEmpty(),
            unit = (if (col.unit >= 0) cellNorm(cells.getOrNull(col.unit)) else "").replace("单元", "").trim(),
            floor = floor,
            roomNo = if (col.roomNo >= 0) cellNorm(cells.getOrNull(col.roomNo)) else "",
            cardNo = formatCardNo(cells.getOrNull(col.card))
        )
    }

    fun mapOwe(cells: Array<String>, col: SheetColumns): ExcelOweRow? {
        val community = cells.getOrNull(col.community).orEmpty()
        val building = cells.getOrNull(col.building).orEmpty()
        if (community.isBlank() || building.isBlank()) return null
        return ExcelOweRow(
            community = community,
            building = building,
            unit = (if (col.unit >= 0) cellNorm(cells.getOrNull(col.unit)) else "").replace("单元", "").trim(),
            floor = if (col.floor >= 0) cellNorm(cells.getOrNull(col.floor)) else "",
            roomNo = if (col.roomNo >= 0) cellNorm(cells.getOrNull(col.roomNo)) else "",
            cardNo = formatCardNo(cells.getOrNull(col.card)),
            status = cells.getOrNull(col.status).orEmpty(),
            payDate = cells.getOrNull(col.date).orEmpty()
        )
    }

    /**
     * 把用户选的文件复制到应用缓存。
     *
     * 兼容层（鸿蒙「卓易通」等）和网盘/文件管理器类 Provider 的 [ContentResolver.openInputStream]
     * 有可能读到一半就正常结束：不抛异常，但文件只落了一半，上层就只解析到一部分小区。
     * 所以这里先尽量走「文件描述符直读」，再把「实际写入字节数 vs 声明大小」对不上的当失败，
     * 换另一种读法重试；三种读法都短读就明确报错，绝不把残缺文件交给解析器。
     *
     * @return 实际写入的字节数
     */
    fun copyUriToFile(context: Context, uri: Uri, tempFile: File): Long {
        val cr = context.contentResolver
        val sizeHint = querySize(cr, uri)
        var lastMsg = "未知原因"

        for (attempt in 1..3) {
            // ① 文件描述符直读：拿到的就是真实文件句柄，最可靠，且能校验 statSize
            tempFile.delete()
            val fdRes = runCatching { copyViaFd(cr, uri, tempFile) }
            fdRes.getOrNull()?.let { (copied, declared) ->
                val expected = if (declared > 0) declared else sizeHint
                if (copied > 0 && (expected <= 0 || copied == expected)) return copied
                lastMsg = shortReadMsg("文件描述符", copied, expected)
            }
            fdRes.exceptionOrNull()?.let { e -> lastMsg = errMsg("文件描述符", e) }

            // ② 资源描述符：有的 Provider 只支持这条通道
            tempFile.delete()
            val afdRes = runCatching { copyViaAfd(cr, uri, tempFile) }
            afdRes.getOrNull()?.let { (copied, declared) ->
                val expected = if (declared > 0) declared else sizeHint
                if (copied > 0 && (expected <= 0 || copied == expected)) return copied
                lastMsg = shortReadMsg("资源描述符", copied, expected)
            }
            afdRes.exceptionOrNull()?.let { e -> lastMsg = errMsg("资源描述符", e) }

            // ③ 输入流：分段续读，每段从「已写长度」继续往后补，专治只给一段的兼容层
            tempFile.delete()
            val stRes = runCatching { copyViaStreamResume(cr, uri, tempFile, sizeHint) }
            stRes.getOrNull()?.let { (copied, expected) ->
                if (copied > 0 && (expected <= 0 || copied == expected)) return copied
                lastMsg = shortReadMsg("输入流", copied, expected)
            }
            stRes.exceptionOrNull()?.let { e -> lastMsg = errMsg("输入流", e) }
        }

        tempFile.delete()
        throw IllegalStateException(
            "文件没有完整读进来（$lastMsg）。请先在文件管理里把这份 .xls 复制到手机本地存储" +
                "（例如「下载」目录），再从「文件」里选择它重新导入。"
        )
    }

    private fun shortReadMsg(way: String, copied: Long, expected: Long) =
        "$way 只读到 $copied 字节" + if (expected > 0) "（应为 $expected 字节）" else ""

    private fun errMsg(way: String, e: Throwable) = when (e) {
        is SecurityException -> "没有读取该文件的权限"
        else -> "$way 读取失败：${e.message ?: e.javaClass.simpleName}"
    }

    private fun querySize(cr: ContentResolver, uri: Uri): Long = runCatching {
        cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                if (i >= 0 && !c.isNull(i)) c.getLong(i) else -1L
            } else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    /** 文件描述符直读：返回 实际字节数 to 声明的文件大小（未知为 -1） */
    private fun copyViaFd(cr: ContentResolver, uri: Uri, out: File): Pair<Long, Long> {
        val pfd = cr.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("打不开文件")
        try {
            val declared = runCatching { pfd.statSize }.getOrDefault(-1L)
            val copied = FileInputStream(pfd.fileDescriptor).use { input ->
                FileOutputStream(out).use { o -> input.copyTo(o) }
            }
            return copied to declared
        } finally {
            runCatching { pfd.close() }
        }
    }

    /** AssetFileDescriptor 直读：declaredLength 是可校验的期望长度 */
    private fun copyViaAfd(cr: ContentResolver, uri: Uri, out: File): Pair<Long, Long> {
        val afd = cr.openAssetFileDescriptor(uri, "r")
            ?: throw IllegalStateException("打不开文件")
        try {
            val copied = FileInputStream(afd.fileDescriptor).use { input ->
                FileOutputStream(out).use { o -> input.copyTo(o) }
            }
            return copied to afd.declaredLength
        } finally {
            runCatching { afd.close() }
        }
    }

    /**
     * 输入流分段续读。
     *
     * 兼容层有时给的是「一次只能读到一段」的流，读完不报错就结束；这里每次重开都跳过
     * 已写入的字节，接着往后补，直到补齐声明大小（或连续两次补不动为止）。
     *
     * @return 实际字节数 to 期望字节数（未知为 -1）
     */
    private fun copyViaStreamResume(cr: ContentResolver, uri: Uri, out: File, sizeHint: Long): Pair<Long, Long> {
        var copied = 0L
        var stale = 0
        val buf = ByteArray(1 shl 16)
        for (round in 1..8) {
            if (sizeHint > 0 && copied >= sizeHint) break
            val input = cr.openInputStream(uri) ?: throw IllegalStateException("无法获取文件流，请重新选择文件")
            var progressed = 0L
            input.use { i ->
                var skip = copied
                while (skip > 0) {
                    val n = i.read(buf, 0, minOf(buf.size.toLong(), skip).toInt())
                    if (n < 0) break
                    skip -= n
                }
                FileOutputStream(out, true).use { o -> progressed = i.copyTo(o) }
            }
            copied += progressed
            if (progressed == 0L) {
                stale++
                if (stale >= 2) break
            } else stale = 0
        }
        return copied to sizeHint
    }

    private fun findActualSheetName(availableNames: Set<String>, targetName: String): String? {
        val target = normalizeName(targetName)
        return availableNames.firstOrNull { normalizeName(it) == target }
    }

    private fun normalizeName(s: String) = CardText.clean(s)

    private fun cellNorm(valStr: String?): String {
        if (valStr.isNullOrEmpty()) return ""
        return try {
            val d = valStr.toDouble()
            if (d == d.toLong().toDouble()) d.toLong().toString() else valStr
        } catch (_: NumberFormatException) { valStr }
    }
}
