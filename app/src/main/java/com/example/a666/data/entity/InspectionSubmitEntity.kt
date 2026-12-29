package com.example.a666.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次「违规户上报公司稽查」的本地记录（violation.db / inspection_submit，v12 起）。
 *
 * 存在的意义只有两个：
 *  1. 提交失败时把这一单排进队列，联网/重登后能重试，不用重新拍照；
 *  2. 提交成功后留一条可回查的痕迹（`server_id` + `hw_codes`）。
 *
 * **照片不保留本地**：`photos` 里只是应用私有临时目录的路径，提交成功（或重试 3 次失败）
 * 就整组删掉并把该字段置空串；`hw_codes` 永久保留，用于事后核对"这些图当时算出的码"。
 *
 * `idem_key` 唯一：同一户、同一天、同一结论（阀门 + 供热）只允许一条，防连点重复写台账。
 */
@Entity(
    tableName = "inspection_submit",
    indices = [
        Index(value = ["idem_key"], unique = true),
        Index(value = ["state"]),
        Index(value = ["card_no", "captured_at"])
    ]
)
data class InspectionSubmitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,

    @ColumnInfo(name = "card_no") val cardNo: String,
    val community: String = "",
    val building: String = "",
    val unit: String = "",
    @ColumnInfo(name = "room_no") val roomNo: String = "",

    /** 阀门：1 开启 / 2 关闭（平台 `valveStatus`） */
    @ColumnInfo(name = "valve_state") val valveState: Int,
    /** 供热：\"1\" 违规用热 / \"2\" 正常供热 / \"3\" 正常停供（平台 `heatStatus`，字符串） */
    @ColumnInfo(name = "heat_state") val heatState: String,
    val remark: String,

    /** 水印图绝对路径，';' 分隔；成功后整组删除并置空串 */
    val photos: String,
    /** 提交时的张数（删图后仍能核对当时传了几张） */
    @ColumnInfo(name = "photo_count") val photoCount: Int,
    /** 每张的 8 位防伪码，';' 分隔，顺序同 photos；永久保留 */
    @ColumnInfo(name = "hw_codes") val hwCodes: String = "",

    @ColumnInfo(name = "captured_at") val capturedAt: Long,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val address: String = "",

    /** 0 草稿 / 1 待提交 / 2 提交中 / 3 成功 / 4 失败 / 5 已放弃 */
    val state: Int = STATE_DRAFT,
    val attempt: Int = 0,
    @ColumnInfo(name = "last_error") val lastError: String? = null,

    /** 公司稽查记录号（A7 `getRecords` 回查得到；`submit` 本身不返回） */
    @ColumnInfo(name = "server_id") val serverId: String? = null,
    /** 公司侧 auditTime，与本地 capturedAt 并列留证 */
    @ColumnInfo(name = "server_audit_time") val serverAuditTime: String? = null,
    /** 附件组 id（重试时复用，避免重复占附件位） */
    val aid: String? = null,

    @ColumnInfo(name = "submit_at") val submitAt: Long = 0,
    @ColumnInfo(name = "idem_key") val idemKey: String
) {
    companion object {
        const val STATE_DRAFT = 0
        const val STATE_PENDING = 1
        const val STATE_SUBMITTING = 2
        const val STATE_SUCCESS = 3
        const val STATE_FAILED = 4
        const val STATE_ABANDONED = 5
    }
}
