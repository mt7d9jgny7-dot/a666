package com.example.a666.oa

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 15 分钟定时核对 + 补跑（JobScheduler，不引第三方库）。
 *
 * 这一层解决的是「闹钟丢了 / 进程被杀 / 手机刚重启」这类没跑到的情况：
 * 每次唤醒只看今天还有哪些时段是「窗口还没结束、但今天没有成功记录」，补一次最靠前的那个。
 * 系统对周期任务的下限就是 15 分钟，Doze 中还会往后推，所以它只做兜底，不当准点用。
 */
object OaCheckJob {

    const val JOB_ID = 7701

    /** JobScheduler 周期任务的最小间隔 */
    private const val INTERVAL_MS = 15 * 60_000L

    /** 单次补跑最多花多久：job 有执行时长上限，留够一次「换点重试」的时间就行 */
    private const val FILL_BUDGET_MS = 4 * 60_000L

    fun schedule(ctx: Context) {
        runCatching {
            val jm = ctx.getSystemService(JobScheduler::class.java) ?: return
            val levelOk = com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_OA
            )
            // 打卡关掉、只留外出单时也要注册：这层现在兼着外出单的自愈补跑
            val anyOn = OaPrefs.enabled(ctx) || OaOutingPrefs.enabled(ctx)
            if (!anyOn || !OaDeviceCode.allowed(ctx) || !KeepAliveConfig.checkJob(ctx) || !levelOk) {
                jm.cancel(JOB_ID)
                return
            }
            val info = JobInfo.Builder(
                JOB_ID, ComponentName(ctx, OaCheckJobService::class.java)
            )
                .setPeriodic(INTERVAL_MS)
                .setPersisted(true)
                .build()
            jm.schedule(info)
        }
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
    }

    fun scheduled(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(JobScheduler::class.java)?.getPendingJob(JOB_ID) != null
    }.getOrDefault(false)

    /**
     * 找出今天最靠前的一个「还没成功、窗口没过」的时段补跑；返回成功补上的是哪个时段（没有则 null）。
     * 一次只补一个：周期任务 15 分钟一轮，四个时段够用，也避免把 job 撑爆。
     */
    suspend fun fillFirstMissing(ctx: Context, budgetMs: Long = FILL_BUDGET_MS): Int? {
        val now = System.currentTimeMillis()
        val today = OaTime.today()
        val accId = runCatching { OaAccountStore.current(ctx)?.id ?: -1L }.getOrDefault(-1L)
        for (w in OaWindows.all(ctx)) {
            val start = OaTime.start(today, w)
            // 窗口还没开始就不是「漏打」：这一层原来只挡了「窗口已结束」，结果 15 分钟核对
            // 会在上午就把下午、晚上的时段提前打掉（OA 对提前打卡是放行的）。
            if (now < start) continue
            val end = OaTime.end(today, w)
            if (now > end) continue                         // 窗口已结束，窗口外不打卡
            if (accId > 0L && OaLogStore.hasSettledToday(ctx, accId, w.index)) continue
            // 1.9.39：到计划时刻才补跑。计划时刻是当天在窗口内随机抽的（OaPlanStore 落盘，重启不重抽），
            // 15 分钟核对若恰好在「窗口开始 ~ 计划时刻」之间醒来，原来会当场打卡——等于把随机时间
            // 拉回到窗口起点，每天打卡时间都贴着窗口开始。没到计划时刻就继续交给主闹钟。
            val planned = OaPlanStore.today(ctx).times.getOrNull(w.index) ?: 0L
            if (planned > 0L && now < planned) continue
            val r = OaCheckinRunner.run(ctx, w.index, budgetMs = budgetMs)
            if (r.success) return w.index
            // 这个时段已经有别的路径在跑（闹钟那一路刚触发），本轮不再插手
            if (r.errcode == "BUSY") return null
        }
        return null
    }
}

class OaCheckJobService : JobService() {

    private var jobScope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val allowed = runCatching {
            OaDeviceCode.allowed(this) && KeepAliveConfig.checkJob(this) &&
                (OaPrefs.enabled(this) || OaOutingPrefs.enabled(this)) &&
                com.example.a666.license.AccessPolicy.allows(
                    com.example.a666.license.LicenseStore.currentLevel(),
                    com.example.a666.license.LicenseFeature.LAB_OA
                )
        }.getOrDefault(false)
        if (!allowed) {
            OaCheckJob.cancel(this)
            return false
        }
        // JobService 实例可能被系统复用：每次 onStartJob 新建独立作用域，避免复用已取消的旧 scope
        val js = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        jobScope = js
        js.launch {
            try {
                // 外出单先自愈：闹钟被系统吞掉 / 手机重启过 / 进程被杀过，
                // 原来这一层完全不碰外出单，导致当天整段空白，只有进页面才会重排（那时窗口已经过了）。
                runCatching { OaOutingScheduler.scheduleAll(this@OaCheckJobService) }
                runCatching { OaOutingScheduler.fillMissedToday(this@OaCheckJobService) }
                runCatching { OaCheckJob.fillFirstMissing(this@OaCheckJobService) }
            } finally {
                jobFinished(params, false)
                js.cancel()
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        jobScope?.cancel()
        jobScope = null
        return false
    }
}
