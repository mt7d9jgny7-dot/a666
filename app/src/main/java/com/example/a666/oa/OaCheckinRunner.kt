package com.example.a666.oa

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class OaRunResult(
    val success: Boolean,
    val message: String,
    val errcode: String = "",
    val errmsg: String = ""
)

/**
 * 一次完整的 OA 打卡，口径是「一个时段只成功一次，且必须在时段窗口内」：
 *
 * 1. **窗口**：只在 [OaTime.start, OaTime.end] 闭区间内提交，提前（EARLY）和超窗（LATE）都不打；
 *    手动测试同样只能在某个时段窗口内提交，窗口外点测试只提示、不发送；
 * 2. **一次即止**：本地这一时段已成功 → 直接返回；OA 当日流水里本时段**硬边界**内已有记录
 *    （任意打卡方式，含考勤机/考勤服务器/地址签到）→ 直接算成功不提交；
 *    同一时段还有执行门锁，主闹钟 / 15 分钟核对 / 窗口末核对 / 手动测试不会同时进两条提交；
 * 3. **固定点**：同一时段只用 [OaPinStore] 落盘的「一个围栏 + 一个点」，重试不换围栏、不换点；
 * 4. **提交后回查**：提交完立刻用 getAppUserCheckIn 复查本时段硬边界内是否真的多了一条打卡，
 *    查到才算成功（记下 OA 的时间）；提交返回成功但没查到 / 提交请求抛任何异常（含超时、5xx）
 *    都按「结果未知」处理：本轮**不再重发**，交给下一轮先查流水再决定，
 *    避免「请求其实已经落库、又被当失败重发」造成同一分钟两条记录；
 * 5. **留痕**：每条记录都带计划时间、首次提交时间、OA 确认的成功时间、打卡地点。
 *
 * 会话失效时写操作不自动重发（[OaClient.checkIn] 的 retryOnDead=false），只换会话后下一轮先查再打。
 */
object OaCheckinRunner {

    /** 明确的失败（如地点不在范围）才换时间重来；写请求本身不重发 */
    private const val RETRY_DELAY_MS = 5_000L

    /** 手动测试没有时间窗，给 2 分钟上限，别让测试按钮在后台无限跑 */
    private const val MANUAL_RETRY_LIMIT_MS = 2 * 60_000L

    /** 提交后回查 OA：次数与间隔（最坏 ~8 秒，只为等 OA 落库，不影响窗口判定） */
    private const val VERIFY_TRIES = 5
    private const val VERIFY_GAP_MS = 2_000L

    /** 同一时段两次真正提交之间的冷却：跨触发路径防手抖/极短间隔重发 */
    private const val SUBMIT_COOLDOWN_MS = 20_000L

    /** 单次尝试的结果 */
    private class Try(
        val ok: Boolean,
        val code: String,
        val msg: String,
        /** 这一次有没有真的把提交请求发给 OA */
        val submitted: Boolean = false,
        /** OA 侧记录的打卡时间 HH:mm:ss */
        val oaTime: String = "",
        /** 提交了但没查回来 / 请求异常结果未知：本轮必须停手，不能重发 */
        val uncertain: Boolean = false
    )

    /**
     * 同一个时段的执行门锁。主闹钟、窗口结束前核对、15 分钟核对补跑、页面手动测试
     * 都可能在同一分钟内撞到一起，两路同时「查完发现没打」就会各提交一次（OA 那边就成了两条）。
     * 抢不到锁的一路直接退出，把这一次交给正在跑的那一路。
     */
    private val gates = ConcurrentHashMap<String, Mutex>()

    /** 每个「日期#时段#账号」最近一次真正提交的时刻（进程内），配合 [SUBMIT_COOLDOWN_MS] */
    private val lastSubmitAt = ConcurrentHashMap<String, Long>()

    private fun gateFor(ctx: Context, windowIndex: Int, manual: Boolean): Mutex {
        val today = OaTime.dateKey()
        gates.keys.removeAll { !it.startsWith("$today#") }
        lastSubmitAt.keys.removeAll { !it.startsWith("$today#") }
        // 1.9.39：手动测试落在某个时段窗口内时，和这个时段共用一把锁。
        // 原来手动固定用 "manual" 这个独立 key，于是「手动点一下」和「闹钟到点」可以同时进
        // runImpl——两边都查到流水里没记录、各提交一次，同一时段就打出两条。
        val effective = if (manual) {
            val now = System.currentTimeMillis()
            val day = OaTime.today()
            OaWindows.all(ctx).firstOrNull {
                now in OaTime.start(day, it)..OaTime.end(day, it)
            }?.index ?: -1
        } else windowIndex
        val key = "$today#w$effective"
        return gates.getOrPut(key) { Mutex() }
    }

    suspend fun run(
        ctx: Context,
        windowIndex: Int,
        manual: Boolean = false,
        plannedAt: Long = 0L,
        /** >0 时给这一轮加个总时长上限（JobScheduler 补跑用：job 本身不能跑太久） */
        budgetMs: Long = 0L
    ): OaRunResult {
        if (!com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
        ) {
            return OaRunResult(false, "当前授权不可用此功能", "NO_LEVEL", "")
        }
        val gate = gateFor(ctx, windowIndex, manual)
        if (!gate.tryLock()) return OaRunResult(false, "本时段已有一次执行在进行，本次跳过", "BUSY", "")
        return try {
            runImpl(ctx, windowIndex, manual, plannedAt, budgetMs)
        } finally {
            gate.unlock()
        }
    }

    private suspend fun runImpl(
        ctx: Context,
        windowIndex: Int,
        manual: Boolean,
        plannedAt: Long,
        budgetMs: Long
    ): OaRunResult =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val date = OaTime.dateKey()
            // 跨天后先把前几天的记录、固定点清掉，库里只留当天
            OaLogStore.pruneOtherDays(ctx)
            OaPinStore.pruneOtherDays(ctx)
            // 日志里的窗口号统一口径：手动测试固定 -1，自动打卡用真实窗口
            val logIndex = if (manual) -1 else windowIndex
            val windows = OaWindows.all(ctx)

            // 手动测试也只允许在某个打卡时段窗口内提交：窗口外点「测试」不发送、不留记录，
            // 避免凭空多出一条不属于任何时段的打卡记录。
            if (manual) {
                val day = OaTime.today()
                val inWindow = windows.any {
                    now in OaTime.start(day, it)..OaTime.end(day, it)
                }
                if (!inWindow) {
                    return@withContext OaRunResult(
                        false,
                        "当前不在任何打卡时段内，未提交（时段：" +
                            windows.joinToString(" / ") { OaTime.windowText(it) } + "）",
                        "OUT_OF_WINDOW", ""
                    )
                }
            }

            val planned = when {
                plannedAt > 0 -> plannedAt
                windowIndex in windows.indices -> OaPlanStore.today(ctx).times.getOrNull(windowIndex) ?: now
                else -> now
            }

            // 判重/回查用的时间窗：一律取该时段的**硬边界**（06:00–08:29 等），不是收窄后的自定义时段。
            // 用户在自定义时段外（如 06:50）用考勤机/考勤服务器/OA App 等任意方式打过卡，硬边界内也算已有记录；
            // 提交时机仍受自定义窗口约束（见上面的 EARLY/LATE 与 deadline）。
            val dayBase = OaTime.today()
            val guardWindow: OaWindow? = when {
                !manual && windowIndex in windows.indices ->
                    OaWindows.boundOf(windowIndex) ?: windows[windowIndex]
                manual -> windows.firstOrNull {
                    now in OaTime.start(dayBase, it)..OaTime.end(dayBase, it)
                }?.let { OaWindows.boundOf(it.index) ?: it }
                else -> null
            }
            val guardStart = guardWindow?.let { OaTime.start(dayBase, it) } ?: 0L
            val guardEnd = guardWindow?.let { OaTime.end(dayBase, it) } ?: 0L

            // 重试截止时间：自动打卡严格到本时段窗口结束（窗口外一律不打）；
            // 手动测试 2 分钟；传了 budgetMs 的再夹一层，保证补跑任务能在系统给的执行窗口内收尾
            var deadline =
                if (!manual && windowIndex in windows.indices) {
                    OaTime.end(OaTime.today(), windows[windowIndex])
                } else {
                    now + MANUAL_RETRY_LIMIT_MS
                }
            if (budgetMs > 0) deadline = deadline.coerceAtMost(now + budgetMs)

            // 首次提交时刻：整轮只记最早那一次
            var firstSubmitAt = 0L

            // 「一击就退」的失败（机器码 / 没账号 / 没围栏 / 已过窗）不重试
            suspend fun failWith(accountId: Long, message: String, code: String): OaRunResult {
                OaLogStore.insertAttempt(
                    ctx, OaLog(
                        0, accountId, date, logIndex, planned, System.currentTimeMillis(),
                        0L, 0.0, 0.0, false, code, message,
                        submittedAt = firstSubmitAt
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
                return@withContext failWith(account.id, "已过本时段，窗口外不打卡", "LATE")
            }
            // 反过来也得拦：窗口还没开始就不是「漏打」，不能提前把卡打了。
            // OA 服务端对提前打卡是放行的（check_in_able 仍为 1），漏了这一层就会出现
            // 「13:05 的时段在 11:02 打成功」这种记录，一天看起来打了一堆、时间全乱。
            val windowStart = if (!manual && windowIndex in windows.indices) {
                OaTime.start(OaTime.today(), windows[windowIndex])
            } else 0L
            if (!manual && windowIndex in windows.indices && now < windowStart) {
                return@withContext failWith(account.id, "还没到本时段窗口", "EARLY")
            }

            // ① 本地「一次即止」：这个账号这个时段今天已经成功过一次，后面任何触发都不再提交；
            //    已因外出报告单覆盖而跳过，也按本时段已处理，不再重复联网。
            if (logIndex >= 0) {
                val settled = OaLogStore.todayLog(ctx, account.id, logIndex)
                if (settled?.success == true) {
                    return@withContext OaRunResult(
                        true, "本时段今天已经打卡成功，不再重复提交", "ALREADY_LOCAL", ""
                    )
                }
                if (settled?.errcode == OaLogStore.CODE_SKIPPED_OUTING) {
                    val msg = settled.errmsg.ifBlank { "今日外出报告单覆盖当前时刻，已跳过本时段打卡" }
                    return@withContext OaRunResult(
                        false, msg, OaLogStore.CODE_SKIPPED_OUTING, msg
                    )
                }
            }

            // ①.5 外出报告单覆盖时跳过：每次执行前在线核对今日已发外出单，
            //       当前时刻落在任一张报告单的外出时段内就不打卡；查询失败/超时/读不到时段都不拦，按原流程打卡。
            if (OaPrefs.skipWhenOuting(ctx)) {
                val hitIndex = if (manual) guardWindow?.index else -1
                val manualAlreadySuccess = manual && hitIndex != null && hitIndex >= 0 &&
                    OaLogStore.hasSuccessToday(ctx, account.id, hitIndex)
                if (!manualAlreadySuccess) {
                    val remote = try {
                        OaOutingRemote.check(ctx, timeoutMs = 10_000L)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        OaOutingRemote.Result(null, summary = e.message ?: e.javaClass.simpleName)
                    }
                    val checkedAt = System.currentTimeMillis()
                    val covering = remote.covering(checkedAt)
                    if (covering != null) {
                        val node = if (remote.nodeName.isNotBlank()) " · 节点：${remote.nodeName}" else ""
                        val hm = OaTime.format(checkedAt).take(5)
                        val msg = "已跳过：今日已提报外出报告单（外出 ${covering.text}$node），" +
                            "当前 $hm 在报告单时段内，不打卡"
                        OaLogStore.insertAttempt(
                            ctx, OaLog(
                                0, account.id, date, logIndex, planned, checkedAt,
                                0L, 0.0, 0.0, false, OaLogStore.CODE_SKIPPED_OUTING, msg
                            )
                        )
                        // 手动测试落在时段内：同时把这个时段标成「已跳过」，自动/兜底核对不再重复查询或补打
                        if (manual && hitIndex != null && hitIndex >= 0) {
                            val hitPlanned = OaPlanStore.plannedAt(ctx, hitIndex)
                                .let { if (it > 0L) it else planned }
                            OaLogStore.insertAttempt(
                                ctx, OaLog(
                                    0, account.id, date, hitIndex, hitPlanned, checkedAt,
                                    0L, 0.0, 0.0, false, OaLogStore.CODE_SKIPPED_OUTING, msg
                                )
                            )
                        }
                        return@withContext OaRunResult(
                            false, msg, OaLogStore.CODE_SKIPPED_OUTING, msg
                        )
                    }
                }
            }

            // ② 固定围栏 + 固定点：同一时段整轮只用这一个点（落盘复用，重启也不变）
            val pin = OaPinStore.pinFor(ctx, logIndex, fences)
                ?: return@withContext failWith(account.id, "围栏取点失败，请检查围栏顶点是否正常", "NO_POINT")
            // 围栏点是地图回传的 WGS-84，OA 按 GCJ-02 判断范围，这里统一转一次再提交
            val gcj = com.example.a666.geo.Geo.wgs2gcj(pin.point.lat, pin.point.lon)

            var attempt = 0
            var lastMsg = "打卡失败"
            var lastCode = ""
            var hardFailStreak = 0

            while (true) {
                attempt++
                val startedAt = System.currentTimeMillis()
                if (startedAt > deadline) {
                    return@withContext OaRunResult(
                        false,
                        "重试到时间窗结束仍未成功（共试 ${attempt - 1} 次）：$lastMsg",
                        lastCode, lastMsg
                    )
                }

                suspend fun attemptOnce(): Try {
                    // 与「自动报外出单」共用同一份会话：重叠执行也不会互相把对方踢下线
                    val session = OaSessionKeeper.session(account.account, account.password)
                    // 读状态就会撞上 401：OA 的会话 Cookie 过期或被别处登录顶掉。
                    // 这里给一条能直接照做的提示，而不是把「HTTP 401（attMobileManager.getAppUserCheckIn）」原样甩给用户。
                    val status = try {
                        OaClient.status(session, gcj.first, gcj.second)
                    } catch (e: OaClient.SessionDeadException) {
                        return Try(
                            false, "SESSION",
                            "OA 登录态失效（401）：到「OA 账号」点「测试登录」重建会话；" +
                                "若在手机 OA App 上重新登过，会把这里的会话踢掉"
                        )
                    }
                    val statusCode = OaClient.errcode(status)
                    if (statusCode != "0") {
                        return Try(false, statusCode, "会话/状态失败：${OaClient.errmsg(status)}")
                    }
                    // 全部打卡条数（含地址、考勤机/考勤服务器等任意方式），供无窗口时判断「是否多了一条」
                    val beforePunches = runCatching { OaSigns.punches(status).size }.getOrDefault(0)

                    // ③ 提交前先查 OA 当天流水：本时段**硬边界**内已经有一条（地址打卡、考勤机/考勤服务器等
                    // 任意打卡方式都算），就说明这个卡打过了（可能是另一条触发路径刚打的，也可能是用户
                    // 自己在 OA 或考勤机上打的），直接算成功、不再提交。
                    // 这一步必须放在 check_in_able 之前：已经打过卡时 OA 会把 check_in_able 置 0，
                    // 放后面就会被当成「不可打卡」去换点重试，正是重复打卡的来源之一。
                    if (guardEnd > 0L) {
                        val hits = runCatching { OaSigns.hitsInWindow(status, guardStart, guardEnd) }
                            .getOrDefault(emptyList())
                        if (hits.isNotEmpty()) {
                            val extra = if (hits.size > 1) "（共 ${hits.size} 条：${hits.joinToString("/")}）" else ""
                            val scope = guardWindow?.let { "硬边界（${OaTime.windowText(it)}）内 " }.orEmpty()
                            return Try(
                                true, "ALREADY",
                                "本时段${scope}OA 已有打卡（${hits.first()}）$extra，不重复提交",
                                oaTime = hits.first()
                            )
                        }
                    }

                    val memberId = OaClient.memberId(status)
                    if (memberId.isBlank()) return Try(false, "NO_MEMBER", "没有取到 member_id")
                    val data = status.optJSONObject("data")
                    if (data?.optString("check_in_able") == "0") {
                        // 最常见的就是「地点不在可打卡范围」：这一轮算失败，下面隔几秒用同一个点再来
                        val why = data.optString("show_address_str").ifBlank { "OA 未返回可打卡状态" }
                        return Try(false, "NOT_ABLE", "当前 OA 状态不可打卡：$why")
                    }

                    // ④ 提交是一次「写」操作：会话失效时不自动重发（OaClient.checkIn 传了 retryOnDead=false）。
                    // 同一时段两次真正提交之间加冷却：别的触发路径刚提交过、还没等到 OA 落库时，不再立刻重发。
                    val submitAt = System.currentTimeMillis()
                    val cooldownKey = "$date#$guardStart#${account.id}"
                    val prevSubmit = lastSubmitAt[cooldownKey] ?: 0L
                    if (prevSubmit > 0L && submitAt - prevSubmit in 0 until SUBMIT_COOLDOWN_MS) {
                        return Try(
                            false, "COOLDOWN", "刚刚提交过，等 OA 落库确认，本轮不重复提交",
                            submitted = true, uncertain = true
                        )
                    }
                    if (firstSubmitAt <= 0L) firstSubmitAt = submitAt
                    lastSubmitAt[cooldownKey] = submitAt
                    val resp = try {
                        OaClient.checkIn(
                            session, memberId, account.deviceNo, pin.address, gcj.first, gcj.second,
                            OaClient.nowText()
                        )
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: OaClient.SessionDeadException) {
                        return Try(
                            false, "SESSION", "提交时会话失效，本轮不重发，下一轮先复查是否已打上",
                            submitted = true, uncertain = true
                        )
                    } catch (e: Throwable) {
                        // 网络异常/超时/HTTP 5xx/响应解析失败：请求可能已到 OA，结果未知。
                        // 不能当普通失败 5 秒后重试（会打出两条），本轮立即停手，下一轮先查流水。
                        return Try(
                            false, "UNKNOWN",
                            "提交请求异常，结果未知（${e.message ?: e.javaClass.simpleName}），" +
                                "本轮不重发，等待下一轮先查流水",
                            submitted = true, uncertain = true
                        )
                    }
                    val code = OaClient.errcode(resp)
                    val errmsg = OaClient.errmsg(resp)
                    if (code != "0") {
                        // 服务端明确拒绝：没落库，可以按 5 秒节奏再试（同一个点）
                        return Try(false, code, "打卡失败：$errmsg", submitted = true)
                    }

                    // ⑤ 提交后回查：OA 上本时段是不是真的多了一条，查到才算成功
                    val hits = verify(session, gcj.first, gcj.second, guardStart, guardEnd, beforePunches)
                    if (hits.isNotEmpty()) {
                        val extra = if (hits.size > 1) "（OA 本时段共 ${hits.size} 条：${hits.joinToString("/")}）" else ""
                        return Try(
                            true, "OK", "打卡成功，OA 已确认 ${hits.first()}$extra",
                            submitted = true, oaTime = hits.first()
                        )
                    }
                    // 提交被接受但没查回来：可能刚落库还没刷新，也可能请求其实没生效。
                    // 两种情况都不能立刻重发（重发就可能两条），本轮停手，下一轮先查流水再决定。
                    return Try(
                        false, "UNVERIFIED", "已提交但 OA 尚未查到本时段记录，本轮不重发，等待下一轮复查",
                        submitted = true, uncertain = true
                    )
                }

                val t = try {
                    attemptOnce()
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Try(false, "EXCEPTION", e.message ?: e.javaClass.simpleName)
                }

                // 每次尝试都写同一条记录：提交时刻取最早，成功即锁定
                OaLogStore.insertAttempt(
                    ctx, OaLog(
                        0, account.id, date, logIndex, planned, startedAt,
                        pin.fenceId, pin.point.lat, pin.point.lon, t.ok, t.code, t.msg,
                        submittedAt = firstSubmitAt,
                        successAt = if (t.ok) System.currentTimeMillis() else 0L,
                        address = pin.address,
                        oaTime = t.oaTime
                    )
                )

                if (t.ok) {
                    // 手动测试落在某个时段窗口内：这一下就是该时段的真实打卡，
                    // 额外记一条挂到这个时段名下，自动打卡看到「已成功」就不会再来一次（成功一次即止）
                    if (manual) {
                        val at = System.currentTimeMillis()
                        val hit = OaWindows.all(ctx).firstOrNull { w ->
                            at in OaTime.start(OaTime.today(), w)..OaTime.end(OaTime.today(), w)
                        }
                        if (hit != null) {
                            OaLogStore.insertAttempt(
                                ctx, OaLog(
                                    0, account.id, date, hit.index, OaPlanStore.plannedAt(ctx, hit.index),
                                    startedAt, pin.fenceId, pin.point.lat, pin.point.lon,
                                    true, t.code, t.msg,
                                    submittedAt = firstSubmitAt,
                                    successAt = at,
                                    address = pin.address,
                                    oaTime = t.oaTime
                                )
                            )
                        }
                    }
                    return@withContext OaRunResult(true, t.msg, t.code, "")
                }

                lastMsg = t.msg
                lastCode = t.code

                // 提交结果不可知（会话断 / 没查回来 / 请求异常）：本轮立即停手，绝不重发
                if (t.uncertain) {
                    return@withContext OaRunResult(false, t.msg, t.code, t.msg)
                }

                // 成员 ID 缺失是结构性异常，重试到窗口结束也拿不到，立刻交还上层提示用户
                if (t.code == "NO_MEMBER") {
                    return@withContext OaRunResult(false, "成员信息异常，已停止本轮：$lastMsg", t.code, t.msg)
                }

                // 会话 401 / 网络异常做有限次数重试与指数退避，避免死会话每 5 秒空转到窗口结束
                if (t.code == "SESSION" || t.code == "EXCEPTION") {
                    hardFailStreak++
                    if (hardFailStreak >= 8) {
                        return@withContext OaRunResult(
                            false,
                            "连续多次认证/网络失败，本轮先停交由下轮核对（共试 $attempt 次）：$lastMsg",
                            lastCode, lastMsg
                        )
                    }
                } else {
                    hardFailStreak = 0
                }

                val waitMs = if (t.code == "SESSION" && hardFailStreak > 1) {
                    minOf(30_000L, RETRY_DELAY_MS * (1L shl (hardFailStreak - 1).coerceIn(0, 3)))
                } else RETRY_DELAY_MS
                if (System.currentTimeMillis() + waitMs > deadline) {
                    return@withContext OaRunResult(
                        false,
                        "重试到时间窗结束仍未成功（共试 $attempt 次）：$lastMsg",
                        lastCode, lastMsg
                    )
                }
                delay(waitMs)
            }
            // 循环内所有分支都以 return@withContext 结束，这里仅为满足 lambda 返回值类型检查
            throw IllegalStateException("unreachable")
        }

    /**
     * 提交后回查 OA 打卡流水。
     *
     * - 有窗口（guardEnd > 0）：复查本时段**硬边界**内是否出现打卡记录（任意打卡方式都算），出现即确认；
     * - 无窗口（手动测试落在时段外）：没有窗口可比，改用「全部打卡条数是否比提交前多一条」判断。
     * 每次查询都会自动换失效会话，不会影响刚提交的那一次。
     */
    private suspend fun verify(
        session: OaClient.Session,
        lat: Double,
        lon: Double,
        guardStart: Long,
        guardEnd: Long,
        beforeCount: Int
    ): List<String> {
        var lastHits: List<String> = emptyList()
        for (i in 0 until VERIFY_TRIES) {
            if (i > 0) delay(VERIFY_GAP_MS)
            val st = runCatching { OaClient.status(session, lat, lon) }.getOrNull() ?: continue
            if (guardEnd > 0L) {
                lastHits = runCatching { OaSigns.hitsInWindow(st, guardStart, guardEnd) }
                    .getOrDefault(emptyList())
                if (lastHits.isNotEmpty()) return lastHits
            } else {
                val punches = runCatching { OaSigns.punches(st) }.getOrDefault(emptyList())
                if (punches.size > beforeCount) {
                    val newest = punches.maxByOrNull { it.toSecondOfDay() }
                    val text = newest?.let { "%02d:%02d:%02d".format(it.hour, it.minute, it.second) }.orEmpty()
                    return listOf(text)
                }
            }
        }
        return lastHits
    }
}