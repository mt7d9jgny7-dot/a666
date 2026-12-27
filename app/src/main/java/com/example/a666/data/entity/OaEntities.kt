package com.example.a666.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * OA 账号档案（`oa_user`）。
 *
 * 四个字段都按字段级 [com.example.a666.data.Seal] 加密后再入库；
 * 密码在 Seal 之外还会先过一次 [com.example.a666.data.TokenCipher]，
 * 库里既看不到明文密码，也看不到可逆的中间值。
 */
@Entity(tableName = "oa_user")
data class OaUserEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "account") val account: String = "",
    @ColumnInfo(name = "password") val password: String = "",
    @ColumnInfo(name = "device_name") val deviceName: String = "",
    @ColumnInfo(name = "device_no") val deviceNo: String = "",
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0
)

/** 电子围栏（最多 3 个）。points_json 是 `[[lat,lon],...]` 的 WGS-84 顶点。 */
@Entity(tableName = "oa_fence")
data class OaFenceEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "name") val name: String = "",
    @ColumnInfo(name = "address") val address: String = "",
    @ColumnInfo(name = "points_json") val pointsJson: String = "",
    @ColumnInfo(name = "enabled") val enabled: Boolean = true,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0
)

/**
 * 每个账号、每天、每个窗口只允许一条记录（唯一索引）。
 * 一条记录就是该时段的「结果卡」：计划时刻、首次提交时刻、OA 确认成功时刻、打卡地点都挂在这上面，
 * 同一次执行里的多次重试用 REPLACE 覆盖同一条，跨时段、跨天互不影响。
 */
@Entity(
    tableName = "oa_checkin_log",
    indices = [Index(value = ["account_id", "date", "window_index"], unique = true)]
)
data class OaCheckinLogEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "account_id") val accountId: Long = 0,
    @ColumnInfo(name = "date") val date: String = "",
    @ColumnInfo(name = "window_index") val windowIndex: Int = 0,
    @ColumnInfo(name = "planned_at") val plannedAt: Long = 0,
    @ColumnInfo(name = "fired_at") val firedAt: Long = 0,
    @ColumnInfo(name = "fence_id") val fenceId: Long = 0,
    @ColumnInfo(name = "latitude") val latitude: Double = 0.0,
    @ColumnInfo(name = "longitude") val longitude: Double = 0.0,
    @ColumnInfo(name = "success") val success: Boolean = false,
    @ColumnInfo(name = "errcode") val errcode: String = "",
    @ColumnInfo(name = "errmsg") val errmsg: String = "",
    /** 首次提交给 OA 的时刻 */
    @ColumnInfo(name = "submit_at") val submittedAt: Long = 0,
    /** OA 回查确认成功的时刻 */
    @ColumnInfo(name = "success_at") val successAt: Long = 0,
    /** 打卡地点（围栏地址） */
    @ColumnInfo(name = "address") val address: String = "",
    /** OA 侧记录的打卡时间 HH:mm:ss */
    @ColumnInfo(name = "oa_time") val oaTime: String = ""
)
