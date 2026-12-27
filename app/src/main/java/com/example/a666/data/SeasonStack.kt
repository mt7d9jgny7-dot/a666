package com.example.a666.data

/**
 * 用暖状态栈（`user_info.season`，32 位）。
 *
 * 布局：`[S1 S2][Q1 … Q30]`
 *  - 开头 2 位是**本季状态码**：`00` 已查询（已缴）/ `01` 未缴费 / `10` 禁止缴费 / `11` 未查询；
 *  - 后面 30 位是**季度栈**，`Q30` = 本季（栈顶在右），`Q1` = 最老季；
 *  - 季度位 `0` = 该季缴费（用暖），`1` = 该季未缴 / 未知。
 *
 * 状态码独立于栈：换季只让 30 位季度栈左移一位（丢 Q1），状态码重置为 `11`（新季未查询）。
 * 长度恒为 [LEN]，字符串里只允许 `0` / `1`。
 */
object SeasonStack {

    const val LEN = 32
    const val HEAD = 2
    const val QUARTERS = 30

    const val CODE_PAID = "00"
    const val CODE_UNPAID = "01"
    const val CODE_BLOCKED = "10"
    const val CODE_UNCHECKED = "11"

    /** 未记录 / 新导入户：未查询 + 30 季全部未知 */
    val DEFAULT: String = CODE_UNCHECKED + "1".repeat(QUARTERS)

    /** 字符串只允许 0/1；不足 [LEN] 左侧补 `1`（未知按未缴，绝不虚增用暖），超出取后 [LEN] 位 */
    fun normalize(s: String?): String {
        val raw = (s ?: "").filter { it == '0' || it == '1' }
        return when {
            raw.length == LEN -> raw
            raw.length > LEN -> raw.takeLast(LEN)
            else -> "1".repeat(LEN - raw.length) + raw
        }
    }

    /** 本季状态码 `00` / `01` / `10` / `11` */
    fun code(s: String?): String = normalize(s).substring(0, HEAD)

    fun isChecked(s: String?): Boolean = code(s) != CODE_UNCHECKED

    fun statusText(s: String?): String = when (code(s)) {
        CODE_PAID -> "已缴费"
        CODE_UNPAID -> "未缴费"
        CODE_BLOCKED -> "禁止缴费"
        else -> "未查询"
    }

    /** 状态码 → 本季位（`00` 记 0 缴费，其余都记 1） */
    fun bitOfCode(code: String): Char = if (code == CODE_PAID) '0' else '1'

    /** 从栈顶往上数第 [fromTop] 位的季度位（0 = 本季，1 = 上一季 …） */
    fun bitAt(s: String?, fromTop: Int): Char {
        if (fromTop < 0 || fromTop >= QUARTERS) return '1'
        val n = normalize(s)
        return n[LEN - 1 - fromTop]
    }

    /** 写本季结论：换状态码 + 换 Q30 位，其余 29 位原样 */
    fun withResult(s: String?, code: String, bit: Char = bitOfCode(code)): String {
        val n = normalize(s)
        return code + n.substring(HEAD, LEN - 1) + bit
    }

    /** 所有「用暖（缴费）」季离本季的偏移，从近到远 */
    fun warmOffsets(s: String?): List<Int> {
        val n = normalize(s)
        val out = ArrayList<Int>(QUARTERS)
        for (i in 0 until QUARTERS) {
            if (n[LEN - 1 - i] == '0') out.add(i)
        }
        return out
    }

}
