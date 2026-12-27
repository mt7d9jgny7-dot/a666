package com.example.a666.excel

import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/**
 * .xls（BIFF8，Excel 97-2003）流式读取器，**零第三方依赖**。
 *
 * 之前这里用的是 Apache POI 的 eventusermodel：功能对，但 POI 让 dex 多了约 2.5MB，
 * 还顺带把 193KB 的资源（presetShapeDefinitions.xml、font_metrics.properties、
 * commons-math 的随机数表……）打进包里——我们只用它读一张两列表格。
 * 现在自己解 OLE2 复合文档 + BIFF8 记录流：内存只留一行缓冲，也省掉了 POIFS 对象树
 * 与 record 的反射实例化。
 *
 * 支持范围（覆盖本 App 导入的全部单元格类型）：
 *  - 数字 NUMBER / RK / MULRK、公式 FORMULA 的缓存值（数字/文本/布尔）、SST / LABEL 文本
 *  - 日期：XF → FORMAT 格式串判定，输出 yyyy-MM-dd（1900 / 1904 两种日期系统）
 *  - 空串按空处理，与原实现一致
 *
 * 明确不支持：BIFF5/BIFF7、加密工作簿、.xlsx —— 抛可读的错误信息，由上层转成提示。
 */
class XlsStreamScanner(private val file: File) {

    class Sheet(val index: Int, val name: String)

    private var sst: SstReader? = null

    /**
     * @param onNames 工作表名单确定后回调一次（在第一张表的数据之前）
     * @param wantSheet 每进入一张工作表回调一次，返回 true 才读取该表的行
     * @param onRow 逐行回调：cells 按列号对齐，缺列补 ""，长度 = 最后一个非空列 + 1
     */
    fun scan(
        onNames: (List<String>) -> Unit,
        wantSheet: (Sheet) -> Boolean,
        onRow: (sheetIndex: Int, rowIndex: Int, cells: Array<String>) -> Unit
    ) {
        val data = Ole2.read(file)
        if (data.size < 8 || !isBiff(data, 0)) throw IllegalStateException("文件不是 Excel 97-2003 工作簿")
        if (u16(data, 4) != 0x0600) {
            throw IllegalStateException("文件是老版 Excel（BIFF5/7），请用 Excel 另存为「Excel 97-2003 工作簿」后重试")
        }

        val sheetNames = ArrayList<String>(8)
        val formatStrings = HashMap<Int, String>(64)
        val xfIfmt = HashMap<Int, Int>(256)
        var use1904 = false
        var namesSent = false
        var sheetIndex = -1
        var want = false

        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val dateFmtCache = HashMap<String, Boolean>(16)

        fun formatOf(xf: Int): String {
            val ifmt = xfIfmt[xf] ?: return ""
            return formatStrings[ifmt] ?: BUILTIN_FORMATS[ifmt] ?: ""
        }

        // 当前行缓冲：下标即列号，换行时整体吐出
        val buf = ArrayList<String?>(32)
        var bufRow = -1
        var bufMax = -1

        fun resetRow() {
            for (i in buf.indices) buf[i] = null
            bufRow = -1
            bufMax = -1
        }

        fun flushRow() {
            val row = bufRow
            val width = bufMax + 1
            if (row >= 0 && width > 0) onRow(sheetIndex, row, Array(width) { i -> buf[i] ?: "" })
            resetRow()
        }

        fun put(row: Int, col: Int, value: String) {
            if (col < 0 || value.isEmpty()) return
            if (row != bufRow) {
                flushRow()
                bufRow = row
            }
            while (buf.size <= col) buf.add(null)
            buf[col] = value
            if (col > bufMax) bufMax = col
        }

        var pendingFormulaRow = -1
        var pendingFormulaCol = -1

        fun numberText(xf: Int, value: Double): String {
            val fmt = formatOf(xf)
            if (fmt.isNotEmpty() && dateFmtCache.getOrPut(fmt) { looksLikeDate(fmt) }) {
                return dateFmt.format(serialToDate(value, use1904))
            }
            return numberToText(value)
        }

        var pos = 0
        val len = data.size
        var cutMidRecord = false
        while (pos + 4 <= len) {
            val type = u16(data, pos)
            val recLen = u16(data, pos + 2)
            val body = pos + 4
            if (body + recLen > len) {
                // 记录头在、记录体不完整：文件被截断（常见于兼容层/网盘 Provider 只读到一半）
                cutMidRecord = true
                break
            }

            when (type) {
                REC_BOF -> {
                    if (u16(data, body + 2) == 0x0010) { // 工作表子流
                        if (!namesSent) {
                            namesSent = true
                            onNames(sheetNames.toList())
                        }
                        flushRow()
                        sheetIndex++
                        want = wantSheet(Sheet(sheetIndex, sheetNames.getOrNull(sheetIndex) ?: "Sheet$sheetIndex"))
                    }
                }

                REC_EOF -> flushRow()

                REC_BOUNDSHEET -> if (!namesSent && recLen >= 8) {
                    sheetNames.add(readShortUnicode(data, body + 6))
                }

                REC_DATEMODE -> if (recLen >= 2) use1904 = u16(data, body) == 1

                REC_FORMAT -> if (recLen >= 4) {
                    formatStrings[u16(data, body)] = readLongUnicode(data, body + 2)
                }

                REC_XF -> xfIfmt[xfIfmt.size] = if (recLen >= 4) u16(data, body + 2) else 0

                REC_SST -> {
                    // SST + CONTINUE：字符串的字符数据可能被切成几段，跨段处首字节是编码标志
                    val chunks = ArrayList<ByteArray>(4)
                    chunks.add(data.copyOfRange(body, body + recLen))
                    var next = body + recLen
                    while (next + 4 <= len && u16(data, next) == REC_CONTINUE) {
                        val cl = u16(data, next + 2)
                        if (next + 4 + cl > len) break
                        chunks.add(data.copyOfRange(next + 4, next + 4 + cl))
                        next += 4 + cl
                    }
                    sst = SstReader(chunks)
                    pos = next
                    continue
                }

                REC_LABELSST -> if (want) {
                    put(u16(data, body), u16(data, body + 2), sst?.string(readS32(data, body + 6)) ?: "")
                }

                REC_LABEL -> if (want) put(u16(data, body), u16(data, body + 2), readLongUnicode(data, body + 6))

                REC_NUMBER -> if (want) {
                    put(u16(data, body), u16(data, body + 2), numberText(u16(data, body + 4), readDouble(data, body + 6)))
                }

                REC_RK -> if (want) {
                    put(u16(data, body), u16(data, body + 2), numberText(u16(data, body + 4), rkValue(readS32(data, body + 6))))
                }

                REC_MULRK -> if (want) {
                    val row = u16(data, body)
                    val firstCol = u16(data, body + 2)
                    val lastCol = u16(data, body + recLen - 2)
                    var p = body + 4
                    var col = firstCol
                    while (col <= lastCol && p + 6 <= body + recLen - 2) {
                        put(row, col, numberText(u16(data, p), rkValue(readS32(data, p + 2))))
                        col++
                        p += 6
                    }
                }

                REC_BOOLERR -> if (want) {
                    val isErr = (data[body + 7].toInt() and 0xFF) != 0
                    if (!isErr) put(u16(data, body), u16(data, body + 2), if (data[body + 6].toInt() != 0) "TRUE" else "FALSE")
                }

                REC_FORMULA -> if (want && recLen >= 14) {
                    val row = u16(data, body)
                    val col = u16(data, body + 2)
                    val xf = u16(data, body + 4)
                    val special = (data[body + 12].toInt() and 0xFF) == 0xFF && (data[body + 13].toInt() and 0xFF) == 0xFF
                    if (!special) {
                        put(row, col, numberText(xf, readDouble(data, body + 6)))
                    } else {
                        when (data[body + 6].toInt() and 0xFF) {
                            0 -> { // 文本结果，紧跟一条 STRING 记录
                                pendingFormulaRow = row
                                pendingFormulaCol = col
                            }
                            1 -> put(row, col, if (data[body + 8].toInt() != 0) "TRUE" else "FALSE")
                            else -> Unit // 错误值 / 空结果
                        }
                    }
                }

                REC_STRING -> if (pendingFormulaRow >= 0) {
                    put(pendingFormulaRow, pendingFormulaCol, readLongUnicode(data, body))
                    pendingFormulaRow = -1
                    pendingFormulaCol = -1
                }

                REC_FILEPASS -> throw IllegalStateException("工作簿已加密，请先用 Excel 去掉密码再导入")
            }

            pos = body + recLen
        }
        flushRow()
        if (cutMidRecord) {
            throw IllegalStateException(
                "文件不完整：表格数据在第 ${pos} 字节处断开（文件共 ${len} 字节）。" +
                    "多半是复制/读取这个文件时只读到一半，请把 .xls 先复制到手机本地存储后再导入。"
            )
        }
    }

    // ── 文本记录解析 ───────────────────────────────────────────────────────

    /** XLUnicodeString（cch 为 2 字节；SST / STRING / FORMAT / LABEL 用） */
    private fun readLongUnicode(d: ByteArray, at: Int): String {
        if (at + 3 > d.size) return ""
        return readChars(d, at + 3, u16(d, at), (d[at + 2].toInt() and 0x01) != 0)
    }

    /** 短字符串（cch 为 1 字节；BOUNDSHEET 表名用） */
    private fun readShortUnicode(d: ByteArray, at: Int): String {
        if (at + 2 > d.size) return ""
        return readChars(d, at + 2, d[at].toInt() and 0xFF, (d[at + 1].toInt() and 0x01) != 0)
    }

    private fun readChars(d: ByteArray, at: Int, cch: Int, high: Boolean): String {
        if (cch <= 0 || at >= d.size) return ""
        var n = cch
        val avail = d.size - at
        if ((if (high) avail / 2 else avail) < n) n = if (high) avail / 2 else avail
        if (n <= 0) return ""
        val sb = StringBuilder(n)
        if (high) {
            var i = 0
            while (i < n) {
                sb.append(((d[at + i * 2].toInt() and 0xFF) or ((d[at + i * 2 + 1].toInt() and 0xFF) shl 8)).toChar())
                i++
            }
        } else {
            var i = 0
            while (i < n) {
                sb.append((d[at + i].toInt() and 0xFF).toChar())
                i++
            }
        }
        return sb.toString()
    }

    /**
     * SST 解析：维护「段号 + 段内偏移」。字符数据跨段时，新段首字节是编码标志位（bit0=是否双字节）。
     * 富文本 run 与扩展段直接跳过，跨段不读标志。
     */
    private class SstReader(chunks: List<ByteArray>) {
        private val chunks = chunks
        private var idx = 0
        private var pos = 0
        private val strings = ArrayList<String>(1024)

        private fun requireByte(): Boolean {
            while (idx < chunks.size && pos >= chunks[idx].size) {
                idx++
                pos = 0
            }
            return idx < chunks.size
        }

        private fun u8(): Int = if (requireByte()) chunks[idx][pos++].toInt() and 0xFF else 0

        private fun u16(): Int = u8() or (u8() shl 8)

        private fun u32(): Long = u8().toLong() or (u8().toLong() shl 8) or (u8().toLong() shl 16) or (u8().toLong() shl 24)

        private fun skip(n: Long) {
            var left = n
            while (left > 0) {
                if (!requireByte()) return
                val take = minOf(left, (chunks[idx].size - pos).toLong())
                pos += take.toInt()
                left -= take
            }
        }

        init {
            if (chunks.isNotEmpty()) {
                u32() // 总计（含重复）
                val unique = u32().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                strings.ensureCapacity(unique)
                var s = 0
                while (s < unique && idx < chunks.size) {
                    val cch = u16()
                    val flags = u8()
                    var high = (flags and 0x01) != 0
                    val rich = (flags and 0x08) != 0
                    val ext = (flags and 0x04) != 0
                    val nRich = if (rich) u16() else 0
                    val nExt = if (ext) u32() else 0L

                    val sb = StringBuilder(if (cch > 4096) 4096 else cch)
                    var left = cch
                    // 字符串头（cch/flags/nRich/nExt）正好落在段尾：字符数据在新段开头，
                    // 新段首字节是「是否双字节」标志位，必须先吃掉，否则整条 SST 从此错位
                    var needFlag = false
                    if (left > 0 && idx < chunks.size && pos >= chunks[idx].size) {
                        idx++
                        pos = 0
                        needFlag = true
                    }
                    while (left > 0) {
                        if (!requireByte()) break
                        val chunk = chunks[idx]
                        if (needFlag) {
                            high = (chunk[pos].toInt() and 0x01) != 0
                            pos++
                            needFlag = false
                            continue
                        }
                        val avail = chunk.size - pos
                        if (high) {
                            val can = minOf(left, avail / 2)
                            if (can <= 0) {
                                idx++
                                pos = 0
                                needFlag = true
                                continue
                            }
                            var i = 0
                            while (i < can) {
                                sb.append(
                                    ((chunk[pos + i * 2].toInt() and 0xFF) or
                                        ((chunk[pos + i * 2 + 1].toInt() and 0xFF) shl 8)).toChar()
                                )
                                i++
                            }
                            pos += can * 2
                            left -= can
                        } else {
                            val can = minOf(left, avail)
                            if (can <= 0) {
                                idx++
                                pos = 0
                                needFlag = true
                                continue
                            }
                            var i = 0
                            while (i < can) {
                                sb.append((chunk[pos + i].toInt() and 0xFF).toChar())
                                i++
                            }
                            pos += can
                            left -= can
                        }
                        if (left > 0) {
                            idx++
                            pos = 0
                            needFlag = true
                        }
                    }
                    skip(nRich.toLong() * 4 + nExt)
                    strings.add(sb.toString())
                    s++
                }
            }
        }

        fun string(i: Int): String = if (i in strings.indices) strings[i] else ""
    }

    // ── 日期与数字 ─────────────────────────────────────────────────────────

    private fun looksLikeDate(fmt: String): Boolean {
        // 去掉引号段、转义字符、颜色/条件段后再判断，避免 "#,##0.00" 之类被误判
        val sb = StringBuilder()
        var i = 0
        while (i < fmt.length) {
            val c = fmt[i]
            when {
                c == '"' -> { i++; while (i < fmt.length && fmt[i] != '"') i++ }
                c == '\\' -> i++
                c == '[' -> { i++; while (i < fmt.length && fmt[i] != ']') i++ }
                else -> sb.append(c)
            }
            i++
        }
        val s = sb.toString()
        return s.contains('y') || s.contains('Y') || s.contains('年') || s.contains('日')
    }

    /** Excel 序列号 → 日期：1900 系统以 1899-12-30 为 0（25569 = 1970-01-01），1904 系统以 1904-01-01 为 0 */
    private fun serialToDate(serial: Double, use1904: Boolean): Date {
        val days = Math.floor(serial).toLong()
        val base = if (use1904) LocalDate.of(1904, 1, 1) else LocalDate.of(1899, 12, 30)
        val day = base.plusDays(days)
        return Date(day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
    }

    private fun numberToText(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return ""
        if (v == 0.0) return "0"
        val abs = kotlin.math.abs(v)
        if (abs < 1e15 && v == Math.rint(v)) return v.toLong().toString()
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
    }

    private fun rkValue(rk: Int): Double {
        val d: Double = if ((rk and 0x02) != 0) {
            (rk shr 2).toDouble()      // 30 位有符号整数
        } else {
            // 30 位是 double 的高 30 位：补回低 2 位并放到高 32 位
            Double.fromBits((rk.toLong() and 0xFFFFFFFCL) shl 32)
        }
        return if ((rk and 0x01) != 0) d / 100.0 else d
    }

    // ── 基础读取 ──────────────────────────────────────────────────────────

    private fun isBiff(d: ByteArray, at: Int): Boolean =
        (d[at].toInt() and 0xFF) == 0x09 && (d[at + 1].toInt() and 0xFF) == 0x08

    private fun u16(d: ByteArray, at: Int): Int =
        (d[at].toInt() and 0xFF) or ((d[at + 1].toInt() and 0xFF) shl 8)

    private fun readS32(d: ByteArray, at: Int): Int =
        (d[at].toInt() and 0xFF) or ((d[at + 1].toInt() and 0xFF) shl 8) or
            ((d[at + 2].toInt() and 0xFF) shl 16) or ((d[at + 3].toInt() and 0xFF) shl 24)

    private fun readDouble(d: ByteArray, at: Int): Double =
        Double.fromBits((readS32(d, at).toLong() and 0xFFFFFFFFL) or (readS32(d, at + 4).toLong() shl 32))

    private companion object {
        const val REC_FORMULA = 0x0006
        const val REC_EOF = 0x000A
        const val REC_DATEMODE = 0x0022
        const val REC_FILEPASS = 0x002F
        const val REC_CONTINUE = 0x003C
        const val REC_BOUNDSHEET = 0x0085
        const val REC_MULRK = 0x00BD
        const val REC_XF = 0x00E0
        const val REC_SST = 0x00FC
        const val REC_LABELSST = 0x00FD
        const val REC_NUMBER = 0x0203
        const val REC_LABEL = 0x0204
        const val REC_BOOLERR = 0x0205
        const val REC_STRING = 0x0207
        const val REC_RK = 0x027E
        const val REC_FORMAT = 0x041E
        const val REC_BOF = 0x0809

        /** 内置格式里需要参与「是不是日期」判定的部分 */
        val BUILTIN_FORMATS: Map<Int, String> = mapOf(
            0 to "General", 1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
            9 to "0%", 10 to "0.00%", 11 to "0.00E+00", 12 to "# ?/?", 13 to "# ??/??",
            14 to "m/d/yy", 15 to "d-mmm-yy", 16 to "d-mmm", 17 to "mmm-yy",
            18 to "h:mm AM/PM", 19 to "h:mm:ss AM/PM", 20 to "h:mm", 21 to "h:mm:ss",
            22 to "m/d/yy h:mm", 37 to "#,##0 ;(#,##0)", 38 to "#,##0 ;[Red](#,##0)",
            39 to "#,##0.00;(#,##0.00)", 40 to "#,##0.00;[Red](#,##0.00)",
            45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mmss.0", 48 to "##0.0E+0", 49 to "@"
        )
    }
}

/**
 * OLE2 复合文档（.xls 的外壳）最小实现：只做「取出一条流」。
 *
 * 512 字节头 → FAT（扇区表）/ MiniFAT（小于 4096 字节的流走 64 字节小扇区）
 * → 目录项（128 字节一个，红黑树，这里线性扫描找名字）→ 目标流的数据扇区链。
 */
private object Ole2 {

    private val OLE_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()
    )

    fun read(file: File): ByteArray {
        val buf = file.readBytes()
        if (buf.size < 512) throw IllegalStateException("文件过小，不是有效的 Excel 文件")
        var magic = true
        for (i in OLE_MAGIC.indices) {
            if (buf[i] != OLE_MAGIC[i]) { magic = false; break }
        }
        if (!magic) {
            if (buf.size >= 4 && (buf[0].toInt() and 0xFF) == 0x50 && (buf[1].toInt() and 0xFF) == 0x4B) {
                throw IllegalStateException("这是 .xlsx 文件，请另存为「Excel 97-2003 工作簿（.xls）」后再导入")
            }
            throw IllegalStateException("文件不是 Excel 97-2003（.xls）格式")
        }

        val sectorShift = u16(buf, 30)
        if (sectorShift != 9 && sectorShift != 12) throw IllegalStateException("不支持的扇区大小")
        val sectorSize = 1 shl sectorShift
        val miniSize = 1 shl u16(buf, 32)

        val firstDir = le32(buf, 48)
        val cutoff = le32(buf, 56)
        val firstMiniFat = le32(buf, 60)
        val firstDifat = le32(buf, 68)
        val numDifat = le32(buf, 72).toInt()

        // DIFAT：头里 109 个 + 扩展扇区链
        val fatSectors = ArrayList<Long>(128)
        var i = 0
        while (i < 109) {
            val sid = le32(buf, 76 + i * 4)
            if (sid == 0xFFFFFFFFL) break
            fatSectors.add(sid)
            i++
        }
        var difat = firstDifat
        var guard = 0
        while (difat != 0xFFFFFFFEL && difat != 0xFFFFFFFFL && guard++ < numDifat + 16) {
            val off = sectorOffset(difat, sectorSize)
            if (off < 0 || off + sectorSize > buf.size) break
            val per = sectorSize / 4 - 1
            var k = 0
            while (k < per) {
                val sid = le32(buf, off + k * 4)
                if (sid != 0xFFFFFFFFL) fatSectors.add(sid)
                k++
            }
            difat = le32(buf, off + per * 4)
        }

        // FAT
        val fat = IntArray(fatSectors.size * (sectorSize / 4))
        var fi = 0
        for (sid in fatSectors) {
            val off = sectorOffset(sid, sectorSize)
            if (off < 0 || off + sectorSize > buf.size) break
            var k = 0
            while (k < sectorSize / 4) {
                if (fi < fat.size) fat[fi] = le32(buf, off + k * 4).toInt()
                k++
                fi++
            }
        }

        fun chain(start: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream(4096)
            var sid = start
            var steps = 0
            while (sid != 0xFFFFFFFEL && sid != 0xFFFFFFFFL && steps++ <= fat.size) {
                if (sid < 0 || sid >= fat.size) break
                val off = sectorOffset(sid, sectorSize)
                if (off < 0 || off + sectorSize > buf.size) break
                out.write(buf, off, sectorSize)
                sid = fat[sid.toInt()].toLong() and 0xFFFFFFFFL
            }
            return out.toByteArray()
        }

        // 目录
        val dir = chain(firstDir)
        if (dir.size < 128) {
            throw IllegalStateException(
                "文件不完整：只读到 ${buf.size} 字节，目录区都没读全（可能在复制/传输时被截断）。" +
                    "请把 .xls 先复制到手机本地存储后再导入，或重新传一份完整文件。"
            )
        }
        var rootStart = -1L
        var wbStart = -1L
        var wbSize = 0L
        var e = 0
        while (e + 128 <= dir.size) {
            val nameLen = u16(dir, e + 64)
            val entryType = dir[e + 66].toInt() and 0xFF
            val start = le32(dir, e + 116)
            val size = le32(dir, e + 120)
            val name = if (nameLen in 2..64) {
                val sb = StringBuilder(nameLen / 2)
                var k = 0
                while (k < nameLen / 2) {
                    val c = (dir[e + k * 2].toInt() and 0xFF) or ((dir[e + k * 2 + 1].toInt() and 0xFF) shl 8)
                    if (c == 0) break
                    sb.append(c.toChar())
                    k++
                }
                sb.toString()
            } else ""
            when {
                entryType == 5 -> rootStart = start
                entryType == 2 && (name == "Workbook" || name == "Book") -> {
                    wbStart = start
                    wbSize = size
                }
            }
            e += 128
        }
        if (wbStart < 0) throw IllegalStateException(
            "文件里没有找到工作簿数据（只读到 ${buf.size} 字节，可能不是 .xls、复制不完整或文件已损坏）"
        )

        val want = wbSize
        if (wbSize >= cutoff) {
            val all = chain(wbStart)
            if (all.size < want) {
                throw IllegalStateException(
                    "文件不完整：工作簿数据只读到 ${all.size} / $want 字节。" +
                        "请把 .xls 先复制到手机本地存储后再导入。"
                )
            }
            return if (all.size > want) all.copyOf(want.toInt()) else all
        }

        // 小扇区流：MiniFAT + root 的 mini 流，按 64 字节切
        val miniFatBytes = chain(firstMiniFat)
        val miniFat = IntArray(miniFatBytes.size / 4) { k -> le32(miniFatBytes, k * 4).toInt() }
        val miniStream = chain(rootStart)
        val out = java.io.ByteArrayOutputStream(wbSize.toInt().coerceAtLeast(64))
        var sid = wbStart
        var steps = 0
        while (sid != 0xFFFFFFFEL && sid != 0xFFFFFFFFL && steps++ <= miniFat.size) {
            if (sid < 0 || sid >= miniFat.size) break
            val off = (sid * miniSize).toInt()
            if (off + miniSize > miniStream.size) {
                if (off < miniStream.size) out.write(miniStream, off, miniStream.size - off)
                break
            }
            out.write(miniStream, off, miniSize)
            sid = miniFat[sid.toInt()].toLong() and 0xFFFFFFFFL
        }
        val all = out.toByteArray()
        if (all.size < want) {
            throw IllegalStateException(
                "文件不完整：工作簿数据只读到 ${all.size} / $want 字节。" +
                    "请把 .xls 先复制到手机本地存储后再导入。"
            )
        }
        return if (all.size > want) all.copyOf(want.toInt()) else all
    }

    private fun sectorOffset(sid: Long, sectorSize: Int): Int {
        val v = (sid + 1) * sectorSize
        if (v > Int.MAX_VALUE) return -1
        return v.toInt()
    }

    private fun u16(d: ByteArray, at: Int): Int =
        (d[at].toInt() and 0xFF) or ((d[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(d: ByteArray, at: Int): Long =
        (d[at].toLong() and 0xFF) or ((d[at + 1].toLong() and 0xFF) shl 8) or
            ((d[at + 2].toLong() and 0xFF) shl 16) or ((d[at + 3].toLong() and 0xFF) shl 24)

}
