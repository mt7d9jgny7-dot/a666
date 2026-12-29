package com.example.a666.update

import com.example.a666.license.LicenseLevel
import java.security.MessageDigest

/**
 * 更新说明的分级显示。
 *
 * 发版时在 Release 说明里给「只对某些级别开放」的条目行首加一个 8 位标记，
 * 例如 `- [AE532891] OA 自动打卡支持 XX`；没有标记的条目视为所有级别可见。
 * 客户端按「当前级别 rank ≥ 标记级别 rank」过滤，所以高一级的条目对更高级别依旧可见。
 *
 * 标记不是明文「开发者」两个字，而是 `SHA-256(SALT + 级别 code)` 前 4 字节的 16 进制，
 * 固定 8 位；这样说明里不会直接把「这里藏着开发者功能」写在脸上，
 * 同时两端用同一个公式算，不用手工维护一张表。盐值一旦改了历史说明会全部失配，故固定不变。
 *
 * 兼容：正文里一个标记都没有（1.9.4 及以前的说明）→ 原样整段显示，不会空白。
 */
object UpdateNotes {

    /** 标记盐值：和发版时生成标记用的字符串必须完全一致 */
    private const val SALT = "a666-notes-2026"

    /** 任何级别都追加的一行 */
    private const val TAIL = "提高程序稳定性，优化运行速度"

    /** 级别 → 8 位标记：basic→6B8FF59A、standard→2B0A314C、pro→9803135D、
     *  insider→98BCF20C、developer→AE532891、owner→0715A2A0 */
    fun tag(level: LicenseLevel): String {
        val digest = MessageDigest.getInstance("SHA-256").digest((SALT + level.code).toByteArray())
        val sb = StringBuilder(8)
        for (i in 0 until 4) {
            val v = digest[i].toInt() and 0xFF
            sb.append(v.toString(16).uppercase().padStart(2, '0'))
        }
        return sb.toString()
    }

    private val BY_TAG: Map<String, LicenseLevel> by lazy {
        LicenseLevel.entries.associateBy { tag(it) }
    }

    /** `- [AE532891] 文案`；标记后面没写文案的行当作空行处理 */
    private val TAGGED = Regex("""^\s*[-*+]?\s*\[([0-9A-Fa-f]{8})\]\s*(.*)$""")
    /** 任意位置的 8 位十六进制标记：只要含标记语法就走分级过滤，绝不按老版本整段裸放 */
    private val ANY_TAG = Regex("""\[[0-9A-Fa-f]{8}\]""")

    private fun isHeading(line: String): Boolean = line.trimStart().startsWith("#")

    /** 通用条目的秩：比任何级别都低，谁都看得见 */
    private const val RANK_ALL = -1

    /**
     * 去掉说明里的 HTML 注释块。
     *
     * 发版说明末尾那段「分级写法说明」是写给人看的注释，线上除了 GitHub 网页，
     * 客户端「检查更新」也直接把 Release 正文当纯文本贴出来 —— 注释不清掉，用户就会看到
     * `<!--`、`-->` 和一堆标记对照表。1.9.52～1.9.54 的说明都带这段，所以这里做兜底清除。
     */
    private fun stripComments(body: String): String {
        var s = body
        // ① 完整注释块（可能跨多行）
        s = s.replace(Regex("""<!--[\s\S]*?-->"""), "")
        // ② 没闭合的开头：说明正文不会写在注释后面，直接截断
        val open = s.indexOf("<!--")
        if (open >= 0) s = s.substring(0, open)
        // ③ 只剩半截的结束标记 / 分隔线
        return s.lines()
            .filterNot { it.trim().startsWith("-->") }
            .joinToString("\n")
            .trim()
    }

    /**
     * 按级别过滤说明正文。返回可直接显示的文本：只含本级可见条目 + 末尾固定那句稳定性说明。
     */
    fun filter(body: String, level: LicenseLevel): String {
        val raw = stripComments(body)
        if (raw.isEmpty()) return "- $TAIL"

        // 只有完全不含任何 8 位 hex 标记语法才按老版本整段兼容（只补一句稳定性）；
        // 只要出现了标记语法（哪怕打错一位 hex 导致不认识）就走过滤，避免整段向低级别泄露。
        if (!ANY_TAG.containsMatchIn(raw)) {
            return if (raw.contains(TAIL)) raw else raw + "\n\n- $TAIL"
        }

        data class Line(val text: String, val rank: Int, val visible: Boolean)

        val blocks = mutableListOf<Pair<List<String>, List<String>>>()
        var headings = mutableListOf<String>()
        var lines = mutableListOf<Line>()

        fun flush() {
            if (headings.isEmpty() && lines.isEmpty()) return
            val visible = lines.filter { it.visible && it.text.isNotBlank() }.map { it.text }
            if (visible.isNotEmpty()) blocks += headings.toList() to visible
            headings = mutableListOf()
            lines = mutableListOf()
        }

        for (l in raw.lines()) {
            if (isHeading(l)) {
                if (lines.isNotEmpty()) flush()
                headings += l.trimEnd()
                continue
            }
            val m = TAGGED.matchEntire(l.trim())
            if (m != null) {
                val tag = m.groupValues[1].uppercase()
                val text = m.groupValues[2].trim()
                val owner = BY_TAG[tag]
                if (owner == null) {
                    // 未识别的 8 位标记：失败关闭，整行隐藏（既不裸漏标记原文，也不向低级别泄露内容）。
                    // 旧实现会连标记带正文对所有级别显示，打错一位 hex 或新版新增级别都会全量泄露。
                    lines += Line("", 0, false)
                } else {
                    lines += Line(if (text.isEmpty()) "" else "- $text", owner.rank, level.rank >= owner.rank)
                }
            } else {
                val t = l.trimEnd()
                lines += Line(t, RANK_ALL, true)
            }
        }
        flush()

        val out = StringBuilder()
        for ((head, content) in blocks) {
            if (out.isNotEmpty()) out.append('\n')
            head.forEach { out.append(it).append('\n') }
            content.forEach { out.append(it).append('\n') }
        }

        if (!out.contains(TAIL)) {
            if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
            if (out.isNotEmpty()) out.append('\n')
            out.append("- ").append(TAIL).append('\n')
        }
        return out.toString().trimEnd()
    }
}
