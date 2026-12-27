package com.example.a666.excel

data class ImportReport(
    val userInfoCount: Int, val oweCurrentCount: Int, val oweLastYearCount: Int,
    val paidTodayCount: Int, val refundProcessedCount: Int, val refundAppendedCount: Int,
    val markedPaidCount: Int, val warnings: List<String>
)

data class ExcelOweRow(
    var community: String, var building: String, var unit: String, var floor: String,
    var roomNo: String, var cardNo: String, var status: String, var payDate: String
)