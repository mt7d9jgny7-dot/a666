package com.example.a666.oa

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.a666.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 四个窗口的准点触发，两级闹钟：
 *
 * 1. 预热闹钟（[ACTION_WARM]）：计划时刻前 [WARM_LEAD_MS] 把前台服务拉起来，握住 wakelock、
 *    顺手把 OA 会话热好，然后在醒着的进程里等到计划时刻再提交。误差只看 delay 的几百毫秒，
 *    不再受「闹钟被系统合并 / 进程被冻结」影响。
 * 2. 主闹钟（[ACTION_ALARM]）：仍按计划时刻设置，作为兜底——预热服务被 ROM 杀掉时，
 *    主闹钟到点冷启动照样执行。
 *
 * 两边都先抢 [OaPlanStore.markFiredOnce]，同一时段只会真正跑一次，不会双打卡。
 */
object OaAlarmScheduler {
    private const val ACTION = "com.example.a666.oa.ALARM"
    const val ACTION_WARM = "com.example.a666.oa.WARM"
    const val ACTION_CHECK = "com.example.a666.oa.CHECK"
    const val ACTION_HOLD = "com.example.a666.oa.HOLD"
    private const val BASE_REQUEST = 7500
    private const val WARM_REQUEST = 7600
    private const val CHECK_REQUEST = 7550
    /** 明天那一路核对单独起号段：原来用 CHECK_REQUEST+20（7570+index），和 HOLD_REQUEST 撞号 */
    private const val CHECK_NEXT_REQUEST = 7580
    private const val HOLD_REQUEST = 7570
    private const val SHOW_REQUEST = 7900

    /** 预热提前量：够冷启动 + 重新登录，又不至于让前台通知挂太久 */
    const val WARM_LEAD_MS = 120_000L

    /** 没有精确闹钟权限时提前更多，系统把闹钟合并成一堆也还能在计划时刻前醒来 */
    const val WARM_LEAD_INEXACT_MS = 720_000L

    /** 预热服务最多提前这么多等计划时刻，超过就当计划已过期 */
    const val WARM_MAX_LEAD_MS = 900_000L

    /** 第二道保险（外出单用）：填报窗口结束前 4 分钟再查一次有没有报上去（原来 2 分钟，窗口只有 10 分钟时太贴边） */
    const val CHECK_LEAD_MS = 240_000L

    /**
     * 打卡保底：每个时段**最后 5 分钟**再核对一次。
     * 到点时先查 OA 本时段有没有打卡记录，有就什么都不做，没有才补打一次；
     * 补打同样走 OaCheckinRunner 的四道闸门，「一个时段只能成功一次」照旧成立。
     */
    const val CHECKIN_LEAD_MS = 300_000L

    fun scheduleAll(ctx: Context) {
        runCatching {
            val levelOk = com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
            if (!levelOk || !OaDeviceCode.allowed(ctx)) {
                cancelAll(ctx)
                runCatching { OaOutingScheduler.cancelAll(ctx) }
                return
            }
            // 只关了「自动打卡」时不能把外出单一起带走：原来这条分支直接 cancelAll 外出单，
            // 关打卡之后只要没再进外出单页/没重启，外出单就整天没有闹钟（静默漏报）。
            if (!OaPrefs.enabled(ctx)) {
                cancelAll(ctx)
                runCatching { OaOutingScheduler.scheduleAll(ctx) }
                OaCheckJob.schedule(ctx)
                return
            }
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val now = System.currentTimeMillis()
            val today = OaPlanStore.today(ctx)
            val tomorrow = OaPlanStore.tomorrow(ctx)

            OaWindows.all(ctx).forEach { w ->
                val todayAt = today.times.getOrNull(w.index) ?: 0L
                val tomorrowAt = tomorrow.times.getOrNull(w.index) ?: 0L
                val fired = OaPlanStore.isFired(ctx, today.date, w.index)
                val windowStart = OaTime.start(OaTime.today(), w)
                val windowEnd = OaTime.end(OaTime.today(), w)
                // 保底核对排在「本时段最后 5 分钟」的起点：到那时先查这个时段有没有打卡记录，没有就补打。
                // 自定义时段可能被收窄到不足 5 分钟，这时把核对点夹到时段内前 30 秒之后，别跑到窗口前面去。
                val checkAt = (windowEnd - CHECKIN_LEAD_MS).coerceAtLeast(windowStart + 30_000L)
                // 这一路不按「是否触发过」决定，而是每次都排上：主闹钟跑过一次但失败了，同样需要这最后一次核对。
                // 已经成功的情况由执行端先查本地记录挡掉，到点只是白醒一次，不会重复提交。
                if (checkAt > now + 20_000L && checkAt < windowEnd - 20_000L) {
                    scheduleCheck(am, ctx, w.index, checkAt, false)
                } else {
                    cancelCheck(ctx, w.index, false)
                }
                // 明天的兜底也一起排好，免得只有预热和主闹钟、到明天早上没人再核一次
                val nextStart = OaTime.start(OaTime.today().plusDays(1), w)
                val nextEnd = OaTime.end(OaTime.today().plusDays(1), w)
                val nextCheck = (nextEnd - CHECKIN_LEAD_MS).coerceAtLeast(nextStart + 30_000L)
                if (nextCheck > now + 20_000L && nextCheck < nextEnd - 20_000L) {
                    scheduleCheck(am, ctx, w.index, nextCheck, true)
                } else {
                    cancelCheck(ctx, w.index, true)
                }
                val at = when {
                    !fired && todayAt > now -> todayAt
                    !fired && now in windowStart..windowEnd -> now + 5_000L
                    else -> tomorrowAt
                }
                if (at <= now) {
                    cancelWarm(ctx, w.index)
                    cancelHold(ctx, w.index)
                    return@forEach
                }

                // 窗口常驻：时段开始前 30 分钟拉起前台服务，时段结束自己停
                val holdAt = windowStart - OaHoldService.LEAD_MS
                if (KeepAliveConfig.holdWindow(ctx) && !fired && holdAt > now + 20_000L && windowEnd > now) {
                    scheduleHold(am, ctx, w.index, holdAt)
                } else {
                    cancelHold(ctx, w.index)
                }

                schedule(am, ctx, w.index, at)
                val lead = if (exactAllowed(ctx)) WARM_LEAD_MS else WARM_LEAD_INEXACT_MS
                val warmAt = at - lead
                // 预热闹钟本身可以提前很久排（它只在计划时刻前 2 分钟响），
                // 只有「补一次」这种已经贴着当前时刻的情况才不预热。
                val warmable = warmAt > now + 20_000L
                if (warmable) scheduleWarm(am, ctx, w.index, at, warmAt) else cancelWarm(ctx, w.index)
            }
            // 15 分钟核对补跑：JobScheduler 那条独立于闹钟，注册/注销都放在这里统一收口
            OaCheckJob.schedule(ctx)
        }
    }

    fun cancelAll(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            OaWindows.all(ctx).forEach {
                cancelExisting(ctx, am, alarmIntent(ctx, it.index, 0L), BASE_REQUEST + it.index)
                cancelExisting(ctx, am, warmIntent(ctx, it.index, 0L), WARM_REQUEST + it.index)
                cancelExisting(ctx, am, checkIntent(ctx, it.index, 0L), CHECK_REQUEST + it.index)
                cancelExisting(ctx, am, checkIntent(ctx, it.index, 0L), CHECK_NEXT_REQUEST + it.index)
                cancelExisting(ctx, am, holdIntent(ctx, it.index), HOLD_REQUEST + it.index)
            }
            OaCheckJob.cancel(ctx)
        }
    }

    /**
     * 取消一个闹钟：用 FLAG_NO_CREATE 只找已存在的那一个，找不到就什么都不做。
     *
     * 原来的写法是「用 FLAG_UPDATE_CURRENT 造一个 planned_at=0 的 PendingIntent 再 cancel」，
     * 而 FLAG_UPDATE_CURRENT 会顺手把**已经排着、还没响的那个闹钟**的 extras 刷成 0。
     * 于是「取消 / 重排」一发生，等着响的闹钟到点拿到的 planned_at 就是 0，
     * 执行端只能回落到计划表，或者干脆当「没有计划」立刻执行 —— 2026-12-29 上午下班
     * 计划 12:07:17 却在 12:02:40 打掉，就是这条路径。
     */
    private fun cancelExisting(ctx: Context, am: AlarmManager, intent: Intent, request: Int) {
        runCatching {
            val pi = PendingIntent.getBroadcast(
                ctx, request, intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            ) ?: return
            am.cancel(pi)
        }
    }

    /** 系统是否允许精确闹钟（Android 12 起需要授权，被关掉就只能用不精确闹钟） */
    fun exactAllowed(ctx: Context): Boolean = OaAlarmUtil.exactAllowed(ctx)

    private fun schedule(am: AlarmManager, ctx: Context, index: Int, at: Long) {
        val pi = existingOrCreate(ctx, BASE_REQUEST + index, alarmIntent(ctx, index, at))
        // ① 系统闹钟级别（setAlarmClock）：Doze 下也准点、不受「每 9 分钟一次」配额限制，
        // 代价是锁屏/状态栏会显示一个闹钟图标；开关在保活向导里，关掉就退回普通精确闹钟。
        val exactOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (KeepAliveConfig.alarmClock(ctx) && exactOk) {
            val show = PendingIntent.getActivity(
                ctx, SHOW_REQUEST + index,
                Intent(ctx, com.example.a666.MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val ok = runCatching { am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi) }.isSuccess
            if (ok) return
        }
        OaAlarmUtil.setExact(am, at, pi)
    }

    private fun existingOrCreate(ctx: Context, request: Int, intent: Intent): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, request, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun alarmIntent(ctx: Context, index: Int, plannedAt: Long): Intent =
        Intent(ctx, OaAlarmReceiver::class.java).apply {
            action = ACTION
            putExtra("window_index", index)
            // 计划时刻只是随行信息：执行端一律以落盘计划为准，不会因为 extras 丢了就提前打卡。
            putExtra("planned_at", plannedAt)
        }

    private fun warmIntent(ctx: Context, index: Int, plannedAt: Long): Intent =
        Intent(ctx, OaAlarmReceiver::class.java).apply {
            action = ACTION_WARM
            putExtra("window_index", index)
            putExtra("planned_at", plannedAt)
        }

    private fun checkIntent(ctx: Context, index: Int, at: Long): Intent =
        Intent(ctx, OaAlarmReceiver::class.java).apply {
            action = ACTION_CHECK
            putExtra("window_index", index)
            putExtra("planned_at", at)
        }

    private fun holdIntent(ctx: Context, index: Int): Intent =
        Intent(ctx, OaAlarmReceiver::class.java).apply {
            action = ACTION_HOLD
            putExtra("window_index", index)
        }

    /** 窗口常驻的拉起闹钟：时段开始前 30 分钟 */
    private fun scheduleHold(am: AlarmManager, ctx: Context, index: Int, at: Long) {
        OaAlarmUtil.setExact(am, at, existingOrCreate(ctx, HOLD_REQUEST + index, holdIntent(ctx, index)))
    }

    private fun cancelHold(ctx: Context, index: Int) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.let {
                cancelExisting(ctx, it, holdIntent(ctx, index), HOLD_REQUEST + index)
            }
        }
    }

    private fun scheduleWarm(am: AlarmManager, ctx: Context, index: Int, plannedAt: Long, warmAt: Long) {
        OaAlarmUtil.setExact(am, warmAt, existingOrCreate(ctx, WARM_REQUEST + index, warmIntent(ctx, index, plannedAt)))
    }

    private fun cancelWarm(ctx: Context, index: Int) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.let {
                cancelExisting(ctx, it, warmIntent(ctx, index, 0L), WARM_REQUEST + index)
            }
        }
    }

    /** 窗口结束前的兜底确认闹钟：只有这一时段还没打成才有意义 */
    private fun scheduleCheck(am: AlarmManager, ctx: Context, index: Int, at: Long, next: Boolean) {
        val request = (if (next) CHECK_NEXT_REQUEST else CHECK_REQUEST) + index
        OaAlarmUtil.setExact(am, at, existingOrCreate(ctx, request, checkIntent(ctx, index, at)))
    }

    private fun cancelCheck(ctx: Context, index: Int, next: Boolean) {
        runCatching {
            ctx.getSystemService(AlarmManager::class.java)?.let {
                val request = (if (next) CHECK_NEXT_REQUEST else CHECK_REQUEST) + index
                cancelExisting(ctx, it, checkIntent(ctx, index, 0L), request)
            }
        }
    }

}

class OaAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
        ) {
            runCatching { OaAlarmScheduler.cancelAll(ctx) }
            return
        }
        if (!OaPrefs.enabled(ctx) || !OaDeviceCode.allowed(ctx)) return
        val index = intent.getIntExtra("window_index", -1)
        if (index !in OaWindows.all(ctx).indices) return
        if (intent.action == OaAlarmScheduler.ACTION_HOLD) {
            // 窗口常驻：只在开关打开、且这个时段今天还没成功时拉起
            if (KeepAliveConfig.holdWindow(ctx)) OaHoldService.start(ctx, index)
            return
        }
        val plannedAt = intent.getLongExtra("planned_at", 0L)
        val warm = intent.action == OaAlarmScheduler.ACTION_WARM
        val check = intent.action == OaAlarmScheduler.ACTION_CHECK
        runCatching {
            ContextCompat.startForegroundService(
                ctx, OaCheckinService.intent(ctx, index, plannedAt, warm, check)
            )
        }
    }
}

class OaBootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        runCatching { com.example.a666.license.LicenseStore.bootstrap(ctx) }
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                if (com.example.a666.license.AccessPolicy.allows(
                        com.example.a666.license.LicenseStore.currentLevel(),
                        com.example.a666.license.LicenseFeature.LAB_OA
                    )
                ) {
                    OaAlarmScheduler.scheduleAll(ctx)
                    OaOutingScheduler.scheduleAll(ctx)
                    // 高代价保活是用户显式开过的：开机后把它接回来（系统可能拒绝后台起前台服务，
                    // 那时会在保活向导里显示「未运行」，下次打开 App 再拉起）
                    OaPersistService.start(ctx)
                }
                // 级别读不到（镜像还没就绪、换钥线程没跑完）时不在这里 cancelAll：
                // 覆盖安装本来就会清掉全部闹钟，再取消一次只会把刚排上的也抹掉；
                // 真正的级别拦截在 OaAlarmReceiver / OaCheckinService 每次触发时都会做。
                else {
                    android.util.Log.i("A666Oa", "开机/换包时级别不足，暂不重排 OA 闹钟")
                }
            }
        }
    }
}

class OaCheckinService : Service() {

    companion object {
        private const val CH = "a666_oa_checkin"
        private const val NID = 7700
        private const val WAKE_TAG = "a666:oa-checkin"
        fun intent(ctx: Context, index: Int, plannedAt: Long = 0L, warm: Boolean = false, check: Boolean = false): Intent =
            Intent(ctx, OaCheckinService::class.java)
                .putExtra("window_index", index)
                .putExtra("planned_at", plannedAt)
                .putExtra("warm", warm)
                .putExtra("check", check)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null
    // 预热服务和主闹钟可能先后都 start 同一个 Service，只允许一个协程碰打卡流程，
    // 否则后到的那次会在前一次还没跑完时把前台和 wakelock 收掉。
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "OA 自动打卡", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val index = intent?.getIntExtra("window_index", -1) ?: -1
        val plannedAt = intent?.getLongExtra("planned_at", 0L) ?: 0L
        val warm = intent?.getBooleanExtra("warm", false) ?: false
        val check = intent?.getBooleanExtra("check", false) ?: false

        startForeground(NID, notification(warm, plannedAt, if (check) "兜底核对" else "准备中"))

        if (!busy.compareAndSet(false, true)) {
            // 已经在预热/执行：这次到点只是重复触发，交给在跑的那轮继续
            notifyProgress(notification(warm, plannedAt, if (warm) "准备中" else "执行中"))
            return START_NOT_STICKY
        }
        wake = acquireWake(warm, plannedAt)

        if (index !in OaWindows.all(this).indices || !OaPrefs.enabled(this) || !OaDeviceCode.allowed(this) ||
            !com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
        ) {
            release()
            return START_NOT_STICKY
        }

        // 保底核对：本时段最后 5 分钟到点。先看这个时段今天有没有成功记录，有就什么都不做；
        // 没有就进 OaCheckinRunner —— 它一定先查 OA 本时段的打卡流水，查到了按成功记账、不提交，
        // 只有确实一条都没有才补打一次，所以「一个时段只成功一次」不会被这一路打破。
        scope.launch {
            try {
                if (check) {
                    val accId = runCatching {
                        OaAccountStore.current(this@OaCheckinService)?.id ?: -1L
                    }.getOrDefault(-1L)
                    val done = accId > 0L && runCatching {
                        OaLogStore.hasSettledToday(this@OaCheckinService, accId, index)
                    }.getOrDefault(false)
                    val w = OaWindows.all(this@OaCheckinService).getOrNull(index)
                    val now = System.currentTimeMillis()
                    val inWindow = w != null &&
                        now >= OaTime.start(OaTime.today(), w) && now <= OaTime.end(OaTime.today(), w)
                    if (done || !inWindow) {
                        // 已成功 / 闹钟被系统推迟到窗口外：都不该再补打，直接按当前状态重排
                        runCatching { OaAlarmScheduler.scheduleAll(this@OaCheckinService) }
                        return@launch
                    }
                    // 计划时刻传 0：执行端回落到这个时段原本抽好的时刻，记录里不会把「核对时刻」当计划
                    execute(index, 0L, retry = true)
                    return@launch
                }
                if (warm) {
                    // 预热：先把会话热起来，失败不影响到点再登一次
                    runCatching {
                        val a = OaAccountStore.current(this@OaCheckinService)
                        if (a != null) OaSessionKeeper.session(a.account, a.password)
                    }
                    val waitMs = plannedAt - System.currentTimeMillis()
                    if (waitMs in 1..OaAlarmScheduler.WARM_MAX_LEAD_MS) {
                        notifyProgress(notification(true, plannedAt, "即将执行"))
                        // wakelock 在手，delay 才不会被 Doze 拉长
                        delay(waitMs)
                    }
                }
                execute(index, plannedAt, retry = check)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { OaAlarmScheduler.scheduleAll(this@OaCheckinService) }
            } finally {
                release()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun execute(index: Int, plannedAt: Long, retry: Boolean = false) {
        // 计划时刻一律以落盘计划为准（extras 只是兜底）：闹钟被系统提前、被取消动作刷掉 extras、
        // 或者兜底核对/15 分钟补跑提前醒过来，都不能把「还没到计划的卡」提前打掉。
        val planAt = resolvePlannedAt(index, plannedAt)
        if (planAt > 0L) {
            val wait = planAt - System.currentTimeMillis()
            if (wait > 2_000L) {
                if (wait <= OaAlarmScheduler.WARM_MAX_LEAD_MS) {
                    // 醒早了：握着手里的 wakelock 等到计划时刻再提交（页面/通知都显示等的是哪个时刻）
                    notifyProgress(notification(false, planAt, "等待计划时刻"))
                    delay(wait)
                } else {
                    // 离计划还很远（多半是计划被重抽/闹钟串了号）：不在服务里干等，交给重排后的闹钟
                    runCatching { OaAlarmScheduler.scheduleAll(this) }
                    return
                }
            }
        }
        // 预热、主闹钟、重试可能同时到点：只有抢到「已触发」标记的那一个真正执行；
        // 兜底那一路是「上一轮失败后的重试」，强制再跑一次
        if (retry) {
            OaPlanStore.markFired(this, OaTime.dateKey(), index)
        } else if (!OaPlanStore.markFiredOnce(this, OaTime.dateKey(), index)) {
            // 已触发过但本地还没有成功记录（例如预热服务刚抢到标记就被系统杀掉）：
            // 允许主闹钟/后续触发接管。进来后 OaCheckinRunner 会先查 OA 流水、抢时段门锁并受提交冷却约束，
            // 不会把「一个时段只成功一次」打破；本地已有成功记录则直接跳过。
            val acc = OaAccountStore.current(this) ?: return
            if (OaLogStore.hasSettledToday(this, acc.id, index)) return
        }
        notifyProgress(notification(false, planAt, "执行中"))
        val result = runCatching { OaCheckinRunner.run(this, index, plannedAt = planAt) }
            .getOrElse { OaRunResult(false, it.message ?: "执行异常", "EXCEPTION", it.message.orEmpty()) }
        // 同一时段已有别的路径在跑（抢不到执行门锁）：这一次跳过，不发成功/失败通知，免得吓人
        if (result.errcode != "BUSY") notifyResult(result)
        runCatching { OaAlarmScheduler.scheduleAll(this) }
    }

    /**
     * 这个时段的计划时刻：先看落盘计划（OaPlanStore，按日期固定、重启不重抽），
     * 计划缺失时才用闹钟带来的 extras。
     */
    private fun resolvePlannedAt(index: Int, plannedAt: Long): Long {
        val fromStore = runCatching {
            if (index in OaWindows.all(this).indices) OaPlanStore.plannedAt(this, index) else 0L
        }.getOrDefault(0L)
        return when {
            fromStore > 0L -> fromStore
            plannedAt > 0L -> plannedAt
            else -> 0L
        }
    }

    private fun notification(warm: Boolean, plannedAt: Long, state: String): android.app.Notification {
        val at = if (plannedAt > 0) "（计划 ${OaTime.format(plannedAt)}）" else ""
        val title = if (warm) "OA 打卡$state$at" else "OA 自动打卡$state"
        val body = if (warm) "正在预热登录会话，到点立即提交" else "正在重新登录并提交打卡"
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun notifyProgress(n: android.app.Notification) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NID, n) }
    }

    /**
     * wakelock：预热要握到计划时刻之后；普通触发可能是「失败换点重试到窗口结束」，
     * 不能只握几分钟，否则屏幕熄灭后重试会被 Doze 拖长，直接握满 20 分钟。
     */
    private fun acquireWake(warm: Boolean, plannedAt: Long): PowerManager.WakeLock? =
        OaAlarmUtil.acquireWake(this, WAKE_TAG, warm, plannedAt)

    /** 收尾统一走这里：等通知撤掉再放 wakelock，避免请求还在写库就被叫停 */
    private fun release() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        busy.set(false)
        stopSelf()
    }

    private fun notifyResult(result: OaRunResult) {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            val pi = PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val skipped = result.errcode == OaLogStore.CODE_SKIPPED_OUTING
            val title = when {
                skipped -> "OA 打卡已跳过"
                result.success -> "OA 打卡成功"
                else -> "OA 打卡失败"
            }
            val n = NotificationCompat.Builder(this, CH)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(result.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(result.message))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(7701, n)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        busy.set(false)
        super.onDestroy()
    }
}
