package com.example.a666.logic

import com.example.a666.data.AppDatabase
import com.example.a666.data.RtisDatabase
import com.example.a666.data.SeasonStack
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.RoomTempEntity
import com.example.a666.data.entity.UserInfoEntity
import com.example.a666.data.entity.UserProfile
import com.example.a666.data.entity.ViolationUserEntity

object UserQueryHelper {

    /** 对外暴露的卡号规范化，界面上做 Map 查表时用，保证和内部建索引的口径一致 */
    fun normalizeCardNo(cardNo: String?): String = CardText.cleanCardNo(cardNo)

    private fun cleanCardNo(cardNo: String?): String = CardText.cleanCardNo(cardNo)

    /** 本季欠费（含禁止缴费）：状态码 01 / 10 */
    private fun isCurUnpaid(u: UserInfoEntity): Boolean =
        u.stateCode == SeasonStack.CODE_UNPAID || u.stateCode == SeasonStack.CODE_BLOCKED

    /** 上一季欠费：季度栈第 2 位为 '1' */
    private fun isLastUnpaid(u: UserInfoEntity): Boolean = SeasonStack.bitAt(u.season, 1) == '1'

    /**
     * 用户档案的唯一组装实现。
     *
     * 单户查询与批量查询原来各写了一遍「正常户」和「只有违规记录」两种组装（共四段、约 80 行），
     * 面积回退链、备注、禁缴标记都得四处同步改。现在两条路径都走这里，改口径只改一处。
     *
     * v23 起本季状态与查询面积都在 `user_info` 里（season / q_*），不再另读 query_result。
     */
    private fun profileOf(
        userInfo: UserInfoEntity,
        violation: ViolationUserEntity?,
        temp: RoomTempEntity? = null
    ): UserProfile = UserProfile(
        cardNo = userInfo.cardNo,
        community = userInfo.community,
        building = userInfo.building,
        unit = userInfo.unit,
        floor = userInfo.floor,
        roomNo = userInfo.roomNo,
        room = userInfo.room,
        status = CardText.statusOf(isCurUnpaid(userInfo), isLastUnpaid(userInfo), violation != null),
        violationCount = violation?.violationCount ?: 0,
        recordTimes = violation?.recordTimes ?: "",
        // 主库查不到面积（没跑过查询 / 已被清空）时，退回归违规库里抄存的那一份
        buildArea = userInfo.qBuildArea.takeIf { it > 0.0 } ?: violation?.buildArea ?: 0.0,
        heatArea = userInfo.qHeatArea.takeIf { it > 0.0 } ?: violation?.heatArea ?: 0.0,
        receivable = userInfo.qReceivable.takeIf { it > 0.0 } ?: violation?.receivable ?: 0.0,
        note = userInfo.queryNote,
        forbidden = userInfo.stateCode == SeasonStack.CODE_BLOCKED,
        temp = temp?.temp ?: 0.0,
        tempTime = temp?.dataTime ?: "",
        tempOnline = temp?.online ?: "",
        // 用暖记录与矩阵同源：都读 user_info.season 这一个字段
        season = userInfo.season
    )

    /**
     * 主库里没有这户（没导入 / 已清空），但违规库还有记录：
     * 地址、面积、应收全部取违规库里抄存的那一份，状态固定为违规。
     */
    private fun violationOnly(v: ViolationUserEntity): UserProfile = UserProfile(
        cardNo = v.cardNo,
        community = v.community,
        building = v.building,
        unit = v.unit,
        floor = v.floor,
        roomNo = v.roomNo,
        room = v.room,
        status = MatrixCellStatus.VIOLATION,
        violationCount = v.violationCount,
        recordTimes = v.recordTimes,
        buildArea = v.buildArea,
        heatArea = v.heatArea,
        receivable = v.receivable
    )

    /**
     * 根据卡号查询用户的完整状态（已缴费、新缴费、欠费、去年缴当年欠、违规），
     * 顺带把本季查询得到的面积/应收带出来，供用户卡片显示。
     *
     * 注意：违规记录放在独立库 [violationDb] 里，和主库分开查。
     */
    suspend fun queryUser(
        db: AppDatabase,
        violationDb: ViolationDatabase,
        rtisDb: RtisDatabase,
        inputCardNo: String
    ): UserProfile? {
        val cleanInput = cleanCardNo(inputCardNo)
        if (cleanInput.isBlank()) return null

        val userInfo = db.userInfoDao().getByCardNo(cleanInput)
        val violation = violationDb.violationUserDao().getLatestByCardNo(cleanInput)

        if (userInfo == null) return violation?.let { violationOnly(it) }

        // 室温读数在 quanwang_rtis.db（四库拆分后不再和用户信息同库）
        val temp = runCatching { rtisDb.roomTempDao().getByCardNo(cleanInput) }.getOrNull()

        return profileOf(userInfo, violation, temp)
    }

    /**
     * 批量查询：[queryUser] 的批量版，档案组装、状态判定、面积回退全部共用同一套实现。
     *
     * 取数改成「按卡号集合精确查」：原来不管要几户都把 user_info / query_result /
     * owe_current / owe_last_year / violation_user 五张全表读进内存（37k 户时约 15 万行），
     * 现在只取这批卡号对应的行；违规行由调用方直接传进来（它本来就已经在内存里，不再重读一遍）。
     * v23 起三表已并进 user_info，本季/上年状态直接从 season 判，一步查询到位。
     *
     * 返回的 key 是 clean 过的卡号；在 user_info 与违规库都查不到的卡不会出现在结果里。
     */
    suspend fun batchQueryUsers(
        db: AppDatabase,
        violations: List<ViolationUserEntity>
    ): Map<String, UserProfile> {
        // 单次遍历：清洗卡号 + 同卡号只留 id 最大的一条。
        val violationByCard = HashMap<String, ViolationUserEntity>(violations.size * 2)
        for (v in violations) {
            val k = CardText.cleanCardNo(v.cardNo)
            if (k.isEmpty()) continue
            val old = violationByCard[k]
            if (old == null || v.id > old.id) violationByCard[k] = v
        }
        if (violationByCard.isEmpty()) return emptyMap()
        val keyList = violationByCard.keys.toList()

        val users = db.userInfoDao().getByCardNos(keyList).mapNotNull { u ->
            val k = CardText.cleanCardNo(u.cardNo)
            if (k.isBlank()) null else k to u
        }.toMap()

        val out = HashMap<String, UserProfile>(keyList.size * 2)
        for (card in keyList) {
            val violation = violationByCard[card]
            val userInfo = users[card]
            if (userInfo == null) {
                if (violation != null) out[card] = violationOnly(violation)
                continue
            }
            out[card] = profileOf(userInfo, violation)
        }
        return out
    }
}

