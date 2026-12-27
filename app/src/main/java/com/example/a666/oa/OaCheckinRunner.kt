@file:Suppress("UNREACHABLE_CODE")

package com.example.a666.oa

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class OaRunResult(
    val success: Boolean,
    val message: String,
    val errcode: String = "",
    val errmsg: String = ""
)

/**
 * 一次完整的 OA 打卡：
 * 取共享会话（打卡 / 外出单共用，失效才重新登录）→ getAppUserCheckIn 取 member_id → 随机围栏随机点 → userCheckIn。
 *
 * 失败重试：OA 经常因为「地点不在可打卡范围」或临时状态失败。失败后换一个随机围栏 / 随机坐标，
 * 每隔 [RETRY_DELAY_MS] 秒再试一次，直到成功或本时间窗结束（手动测试给 10 分钟上限）。
 * 每次尝试都单独写一条日志（失败也留痕），最后一次成功那条记 ok。
 *
 * 会话失效（被别处登录挤掉、超时）时由 OaClient 自动换一次 cookie 再重试，不再整轮重新登录。
 */
object OaCheckinRunner {

    /** 失败后换点重试的间隔：用户口径「每隔 5 秒尝试一次」 */
    private const val RETRY_DELAY_MS = 5_000L

    /** 手动测试没有时间窗，给 2 分钟上限，别让测试按钮在后台无限跑 */
    private const val MANUAL_RETRY_LIMIT_MS = 2 * 60_000L

    /** 单次尝试的结果（成功 / 失败 + 错误码 + 文案） */
    private class Try(val ok: Boolean, val code: String, val msg: String)

    suspend fun run(
        ctx: Context,
        windowIndex: Int,
        manual: Boolean = false,
        plannedAt: Long = 0L,
        /** >0 时给这一轮加个总时长上限（JobScheduler 补跑用：job 本身不能跑太久） */
        budgetMs: Long = 0L
    ): OaRunResult =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val date = OaTime.dateKey()
            // 跨天后先把前几天的记录清掉，库里只留当天
            OaLogStore.pruneOtherDays(ctx)
            // 日志里的窗口号统一口径：手动测试固定 -1，自动打卡用真实窗口
            val logIndex = if (manual) -1 else windowIndex
            val planned = when {
                plannedAt > 0 -> plannedAt
                windowIndex in OaWindows.all(ctx).indices -> OaPlanStore.today(ctx).times.getOrNull(windowIndex) ?: now
                else -> now
            }

            // 重试截止时间：自动打卡到本时间窗结束（留 90 秒容差），手动测试 2 分钟；
            // 传了 budgetMs 的再夹一层，保证补跑任务能在系统给的执行窗口内收尾
            var deadline =
                if (!manual && windowIndex in OaWindows.all(ctx).indices) {
                    OaTime.end(OaTime.today(), OaWindows.all(ctx)[windowIndex]) + 90_000L
                } else {
                    now + MANUAL_RETRY_LIMIT_MS
                }
            if (budgetMs > 0) deadline = deadline.coerceAtMost(now + budgetMs)

            // 「一击就退」的失败（机器码 / 没账号 / 没围栏 / 已过窗）不重试
            suspend fun failWith(accountId: Long, message: String, code: String): OaRunResult {
                OaLogStore.insert(
                    ctx, OaLog(
                        0, accountId, date, logIndex, planned, System.currentTimeMillis(),
                        0L, 0.0, 0.0, false, code, message
                    )
                )
                return OaRunResult(false, message, code, message)
            }

            if (!OaDeviceCode.allowed(ctx)) {
                return@withContext failWith(0, "机器码不匹配，功能已隐藏", "MACHINE")
            }
            val account = OaAccountStore.current(ctx)
                ?: return@withContext failWith(0, "没有可用的 OA 账号", "NO_ACCOUNT")
            val fences = OaFenceStore.list(ctx).filter { it.enabled && it.points.size >= 3 }
            if (fences.isEmpty()) {
                return@withContext failWith(account.id, "没有启用的电子围栏", "NO_FENCE")
            }
            if (now > deadline && !manual) {
                return@withContext failWith(account.id, "已超过本时间窗", "LATE")
            }

            // ── 重试循环：失败就换随机围栏 / 随机点，5 秒后再来，直到成功或用完时间窗 ──
            var attempt = 0
            var lastMsg = "打卡失败"
            var lastCode = ""

            while (true) {
                attempt++
                val startedAt = System.currentTimeMillis()
                if (startedAt > deadline) {
                    // 最后一条失败日志已经在循环里写过了，这里只把结论带回去
                    return@withContext OaRunResult(
                        false,
                        "重试到时间窗结束仍未成功（共试 ${attempt - 1} 次）：$lastMsg",
                        lastCode, lastMsg
                    )
                }

                // 每次尝试都用新的围栏 / 新的坐标：同一片区域反复被拒就换个位置
                var fenceId = 0L
                var point = OaPoint(0.0, 0.0)

                suspend fun attemptOnce(): Try {
                    val f = runCatching { OaFenceStore.randomFence(fences) }.getOrNull()
                        ?: return Try(false, "NO_FENCE", "没有可用围栏")
                    fenceId = f.id
                    // 围栏点是地图回传的 WGS-84，OA 按 GCJ-02 判断范围，这里统一转一次再提交
                    val picked = runCatching { OaGeo.randomPoint(f.points) }.getOrNull()
                        ?: return Try(false, "NO_POINT", "围栏随机点失败")
                    point = picked
                    val gcj = com.example.a666.geo.Geo.wgs2gcj(picked.lat, picked.lon)

                    // 与「自动报外出单」共用同一份会话：重叠执行也不会互相把对方踢下线
                    val session = OaSessionKeeper.session(account.account, account.password)
                    val status = OaClient.status(session, gcj.first, gcj.second)
                    val statusCode = OaClient.errcode(status)
                    if (statusCode != "0") {
                        return Try(false, statusCode, "会话/状态失败：${OaClient.errmsg(status)}")
                    }
                    val memberId = OaClient.memberId(status)
                    if (memberId.isBlank()) return Try(false, "NO_MEMBER", "没有取到 member_id")
                    val data = status.optJSONObject("data")
                    if (data?.optString("check_in_able") == "0") {
                        // 最常见的就是「地点不在可打卡范围」：这一轮算失败，下面换点再来
                        val why = data.optString("show_address_str").ifBlank { "OA 未返回可打卡状态" }
                        return Try(false, "NOT_ABLE", "当前 OA 状态不可打卡：$why")
                    }

                    val resp = OaClient.checkIn(
                        session, memberId, account.deviceNo, f.address, gcj.first, gcj.second, OaClient.nowText()
                    )
                    val code = OaClient.errcode(resp)
                    val errmsg = OaClient.errmsg(resp)
                    val ok = code == "0"
                    return Try(ok, code, if (ok) "打卡成功" else "打卡失败：$errmsg")
                }

                val t = try {
                    attemptOnce()
                } catch (e: Throwable) {
                    Try(false, "EXCEPTION", e.message ?: e.javaClass.simpleName)
                }

                // 每次尝试都留一条记录：失败记录便于事后看出「换了几个点才成」
                OaLogStore.insert(
                    ctx, OaLog(
                        0, account.id, date, logIndex, planned, startedAt,
                        fenceId, point.lat, point.lon, t.ok, t.code, t.msg
                    )
                )

                if (t.ok) return@withContext OaRunResult(true, t.msg, t.code, "")

                lastMsg = t.msg
                lastCode = t.code
                if (System.currentTimeMillis() + RETRY_DELAY_MS > deadline) {
                    return@withContext OaRunResult(
                        false,
                        "重试到时间窗结束仍未成功（共试 $attempt 次）：$lastMsg",
                        lastCode, lastMsg
                    )
                }
                delay(RETRY_DELAY_MS)
            }
            // 循环里所有分支都带 return，走不到这里；写上只是为了让 when/while 有返回值
            error("unreachable")
        }
}
