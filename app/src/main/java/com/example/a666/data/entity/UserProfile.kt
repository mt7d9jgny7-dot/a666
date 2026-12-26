package com.example.a666.data.entity

import com.example.a666.logic.MatrixCellStatus

/**
 * 卡片/日志统一的地址：用户信息表 大楼-单元-房间（不带小区、不带楼层）。
 *
 * 房间优先用 `room` 字段（形如 `1-101`），为空时退回 `room_no`（形如 `1`）。
 * 例：building=东泰小区#2、unit=1、room=1-101 → `东泰小区#2-1单元-1-101室`
 */
fun shortAddressOf(
    building: String?,
    unit: String?,
    room: String?,
    roomNo: String? = null
): String {
    val b = building?.trim().orEmpty()
    val u = unit?.trim().orEmpty()
    val r = room?.trim().orEmpty().ifEmpty { roomNo?.trim().orEmpty() }
    val sb = StringBuilder()
    if (b.isNotEmpty()) sb.append(b)
    if (u.isNotEmpty()) {
        if (sb.isNotEmpty()) sb.append('-')
        sb.append(u).append("单元")
    }
    if (r.isNotEmpty()) {
        if (sb.isNotEmpty()) sb.append('-')
        sb.append(r).append("室")
    }
    return sb.toString()
}

data class UserProfile(
    val cardNo: String,
    val community: String,
    val building: String,
    val unit: String,
    val floor: String,
    val roomNo: String,
    val status: MatrixCellStatus,
    /** 用户信息表的房间字段，形如 `1-101`（单元-房号） */
    val room: String = "",
    val violationCount: Int = 0,
    val recordTimes: String = "",
    /** 以下三项来自「查询结果」表（query_result），没跑过在线查询时为 0 */
    val buildArea: Double = 0.0,
    val heatArea: Double = 0.0,
    val receivable: Double = 0.0,
    /** 在线查询的备注（禁止缴费原因等），没有则为空 */
    val note: String = "",
    /** 服务端禁止缴费（query_result.status = 2）：卡号后面标「[禁止缴费]」，原因看 note */
    val forbidden: Boolean = false,
    /** 以下三项来自「室温表」（room_temp，温度抓包导入），没有室温记录时为 0 / 空 */
    val temp: Double = 0.0,
    /** 设备上报时间，形如 `2026-12-14 05:05:41` */
    val tempTime: String = "",
    /** 在线 / 离线 */
    val tempOnline: String = "",
    /**
     * 用暖状态栈（`user_info.season`，32 位）：`[状态码2位][30 季季度位]`，栈顶在右。
     * 用户卡片据此显示「最近用暖季 / 共计几季 / 完整用暖记录」，与矩阵颜色同源。
     */
    val season: String = ""
)
