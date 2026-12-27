package com.example.a666.excel

object SheetNames {
    val USER_INFO     = listOf("采暖用户信息", "用户信息", "用户基础信息")
    val OWE_LAST_YEAR = listOf("去年未缴费", "去年欠费", "2025欠费", "上年未缴费")

    /** 表名认不出来时的兜底顺序：第一个表 → 用户信息，第二个表 → 去年未缴费 */
    const val DEFAULT_USER_INFO_INDEX = 0
    const val DEFAULT_OWE_LAST_YEAR_INDEX = 1
}
