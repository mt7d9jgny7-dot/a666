package com.example.a666.script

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
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.a666.MainActivity
import com.example.a666.PrefsManager
import com.example.a666.dev.mock.Cruise
import com.example.a666.dev.mock.MockEngine
import com.example.a666.dev.mock.MockService
import com.example.a666.dev.mock.MockStore
import com.example.a666.logic.OnlineQueryRunner
import com.example.a666.logic.QueryStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * DSL 执行器：按顺序跑动作。
 *
 * 只调用 App 已有的能力（在线查询、通知、日志），不碰数据库写入路径，
 * 所以脚本再怎么写也不会绕过应用的业务规则。
 */
object ScriptEngine {

    val running = MutableStateFlow(false)
    private val runMutex = kotlinx.coroutines.sync.Mutex()

    /** 执行一个脚本；返回最后一行结果摘要（同时写进运行日志）。plannedAt = 定时触发的计划时刻（手动运行为 0） */
    suspend fun run(ctx: Context, entry: ScriptEntry, plannedAt: Long = 0L, waitTurn: Boolean = false): String {
        val app = ctx.applicationContext
        if (!com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_SCRIPT
            )
        ) {
            runCatching { ScriptScheduler.scheduleAll(app) }
            return "当前授权不可用此功能，本次跳过"
        }
        // 手动触发：已有脚本在跑直接告知；定时触发（waitTurn）：排队等前一个跑完，不丢这一轮定时任务
        if (!runMutex.tryLock()) {
            if (!waitTurn) return "已有脚本在运行，本次跳过"
            val got = withTimeoutOrNull(30 * 60_000L) {
                runMutex.lock()
                true
            } ?: false
            if (!got) {
                val msg = "排队等待超过 30 分钟未轮到，本次跳过"
                ScriptStore.appendLog(app, "[${entry.name}] $msg")
                return msg
            }
        }
        try {
            if (running.value) return "已有脚本在运行，本次跳过"
            // 脚本和位置模拟前台服务互斥：先开始的占住，后来的让路
            if (MockEngine.running.value) {
                val msg = "位置模拟正在运行，脚本未启动（先停止位置模拟再跑脚本）"
                ScriptStore.appendLog(app, "[${entry.name}] $msg")
                return msg
            }
            running.value = true
            try {
                val program = runCatching { DslParser.parse(entry.body) }
                    .getOrElse { e ->
                        val msg = "语法错误：" + (e.message ?: "未知")
                        ScriptStore.appendLog(app, "[${entry.name}] $msg")
                        return msg
                    }
                ScriptStore.appendLog(app, "[${entry.name}] 开始执行")
                // 定时触发的这一轮把「计划 / 实际 / 偏差」写清楚：提前两分钟是闹钟送达偏了，
                // 还是脚本自己算早了，看这一行就能分清
                if (plannedAt > 0) {
                    ScriptStore.appendLog(app, "[${entry.name}] 定时触发：计划 ${hmText(plannedAt)}，实际 ${hmText(System.currentTimeMillis())}${driftText(plannedAt)}")
                }
                var summary = "完成"
                for (a in program.actions) {
                    // 协程被取消（服务销毁/超时）：立刻停止后续动作，不再继续执行剩下的查询或模拟开关
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    summary = when (a) {
                        is DslAction.Log -> {
                            ScriptStore.appendLog(app, "[${entry.name}] ${a.text}"); a.text
                        }
                        is DslAction.Notify -> {
                            notify(app, entry.name, a.text); ScriptStore.appendLog(app, "[${entry.name}] 通知：${a.text}"); a.text
                        }
                        is DslAction.SetConcurrency -> {
                            val p = PrefsManager(app)
                            p.updateInt("query_concurrency", a.value.coerceIn(8, 256))
                            p.concurrency = a.value.coerceIn(8, 256)
                            ScriptStore.appendLog(app, "[${entry.name}] 并发设为 ${a.value}")
                            "并发 ${a.value}"
                        }
                        is DslAction.QueryOnline -> runQuery(app, entry, a)
                        is DslAction.MockSet -> {
                            MockStore.setTarget(app, a.lat, a.lon)
                            MockStore.appendLog(app, "[${entry.name}] 模拟坐标设为 %.6f, %.6f".format(a.lat, a.lon))
                            "坐标 %.5f,%.5f".format(a.lat, a.lon)
                        }
                        is DslAction.MockStart -> {
                            val la = a.lat ?: MockStore.lat(app)
                            val lo = a.lon ?: MockStore.lon(app)
                            MockService.start(app, la, lo, null, fromScript = true)
                            ScriptStore.appendLog(app, "[${entry.name}] 开始位置模拟 → %.6f, %.6f".format(la, lo))
                            "模拟已开始"
                        }
                        is DslAction.MockCruise -> {
                            MockService.start(
                                app, a.fromLat, a.fromLon,
                                Cruise(a.fromLat, a.fromLon, a.toLat, a.toLon, a.speed, true),
                                fromScript = true
                            )
                            ScriptStore.appendLog(
                                app,
                                "[${entry.name}] 开始巡航 %.5f,%.5f → %.5f,%.5f @%.1fm/s".format(
                                    a.fromLat, a.fromLon, a.toLat, a.toLon, a.speed
                                )
                            )
                            "巡航已开始"
                        }
                        is DslAction.MockStop -> {
                            MockService.stop(app)
                            ScriptStore.appendLog(app, "[${entry.name}] 已停止位置模拟")
                            "模拟已停止"
                        }
                        is DslAction.When -> {
                            val hit = test(OnlineQueryRunner.stats.value, a)
                            if (hit) {
                                when (val inner = a.action) {
                                    is DslAction.Log -> {
                                        ScriptStore.appendLog(app, "[${entry.name}] 条件命中：${inner.text}")
                                        inner.text
                                    }
                                    is DslAction.Notify -> {
                                        notify(app, entry.name, inner.text)
                                        ScriptStore.appendLog(app, "[${entry.name}] 条件命中，通知：${inner.text}")
                                        inner.text
                                    }
                                    else -> "条件命中"
                                }
                            } else "条件未命中"
                        }
                    }
                }
                ScriptStore.appendLog(app, "[${entry.name}] 执行结束：$summary")
                return summary
            } finally {
                running.value = false
            }
        } finally {
            runMutex.unlock()
            runCatching { ScriptScheduler.reschedule(app) }
        }
    }

    private suspend fun runQuery(ctx: Context, entry: ScriptEntry, a: DslAction.QueryOnline): String {
        val prefs = PrefsManager(ctx)
        if (OnlineQueryRunner.running.value) {
            ScriptStore.appendLog(ctx, "[${entry.name}] 已有查询在跑，本次跳过")
            return "查询已在运行，跳过"
        }
        val token = prefs.token
        if (token.isBlank()) {
            ScriptStore.appendLog(ctx, "[${entry.name}] 没有可用 Token，先到在线查询页授权")
            notify(ctx, entry.name, "没有可用 Token，脚本未执行")
            return "缺少 Token"
        }
        // 只在 DSL 显式给了 limit 时临时改并发，跑完恢复原值（不影响脚本里 SetConcurrency 已设的值）
        val oldConcurrency = prefs.concurrency
        val tempLimit = a.limit
        if (tempLimit != null) {
            val c = tempLimit.coerceIn(8, 256)
            prefs.updateInt("query_concurrency", c)
            prefs.concurrency = c
        }
        val concurrency = a.limit?.coerceIn(8, 256) ?: oldConcurrency
        try {
            val communities = a.communities.split(',', '，')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()

            ScriptStore.appendLog(ctx, "[${entry.name}] 开始在线查询（并发 $concurrency）")
            val started = OnlineQueryRunner.start(ctx, prefs, token, communities)
            if (!started) {
                ScriptStore.appendLog(ctx, "[${entry.name}] 在线查询启动失败（可能已有查询在跑），本次跳过")
                return "查询未启动（已有查询在跑或启动失败）"
            }

            // 最多等 40 分钟：超长跑批也不会把脚本协程挂死；超时或取消时主动停掉查询
            val finished = withTimeoutOrNull(40 * 60 * 1000L) {
                while (OnlineQueryRunner.running.value) delay(700)
                true
            } ?: false
            val s = OnlineQueryRunner.stats.value
            val text = if (!finished) {
                OnlineQueryRunner.stop(prefs)
                "查询超时未结束（已查 ${s.done}/${s.total}），已停止本次脚本查询"
            } else {
                "查询完成：已查 ${s.done}/${s.total}，欠费 ${s.owed}，已缴 ${s.paid}" +
                    if (s.failed > 0) "，失败 ${s.failed}" else ""
            }
            ScriptStore.appendLog(ctx, "[${entry.name}] $text")
            return text
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { OnlineQueryRunner.stop(prefs) }
            throw ce
        } finally {
            if (tempLimit != null) {
                prefs.updateInt("query_concurrency", oldConcurrency)
                prefs.concurrency = oldConcurrency
            }
        }
    }

    private fun test(s: QueryStats, w: DslAction.When): Boolean {
        if (w.field == "token_invalid") return s.tokenInvalid
        if (w.field == "mock") return MockEngine.running.value
        val actual = when (w.field) {
            "owed" -> s.owed
            "paid" -> s.paid
            "blocked" -> s.blocked
            "failed" -> s.failed
            "done" -> s.done
            "total" -> s.total
            else -> return false
        }.toDouble()
        val target = w.value ?: return false
        return when (w.op) {
            ">" -> actual > target
            ">=" -> actual >= target
            "<" -> actual < target
            "<=" -> actual <= target
            "==" -> actual == target
            "!=" -> actual != target
            else -> false
        }
    }

    /** HH:mm:ss（每次新建 SimpleDateFormat：它本身不是线程安全的） */
    private fun hmText(at: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(at))

    /** 实际比计划早/晚多少；5 秒以内算准点 */
    private fun driftText(plannedAt: Long): String {
        val d = System.currentTimeMillis() - plannedAt
        val abs = kotlin.math.abs(d)
        if (abs < 5_000) return "，准点"
        val text = if (abs < 60_000) "${abs / 1000} 秒" else "${abs / 60_000} 分 ${(abs % 60_000) / 1000} 秒"
        return if (d < 0) "，提前 $text" else "，延后 $text"
    }

    private fun notify(ctx: Context, scriptName: String, text: String) {
        runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "自动化脚本", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val pi = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("脚本：$scriptName")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFY_ID, n)
        }
    }

    const val CHANNEL = "a666_script"
    const val NOTIFY_ID = 6610
}

/** 定时调度：AlarmManager 精确闹钟 + 开机重排（进程被杀/重启后仍然生效） */
object ScriptScheduler {

    private const val ACTION_RUN = "com.example.a666.script.RUN"

    /** 「本次计划触发时刻」的落盘位置：重排时要靠它跨过已经跑掉的那一轮 */
    private const val PREFS = "script_armed"

    /** 排钟基准至少要比上一次的计划时刻晚这么久，避免提前送达的闹钟把孩子又算成「今天这一轮」 */
    private const val GAP = 60_000L

    fun reschedule(ctx: Context) = scheduleAll(ctx)

    /**
     * 精确闹钟（系统里的「闹钟和提醒」）是否已允许。
     * 没允许时只能排非精确闹钟：系统会在目标时刻附近挑时机唤醒，实际触发可能提前、
     * 也可能延后几分钟，界面上要把这个状态直说，别让人以为是脚本自己跑早了。
     */
    fun exactAllowed(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    /** 上一次的计划触发时刻（0 = 没跑过） */
    private fun lastFire(ctx: Context, id: Long): Long =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("fire_$id", 0L)

    /** 闹钟已经送达：把「本轮计划时刻」记下来，后续重排以它为基准 */
    fun markFired(ctx: Context, id: Long, plannedAt: Long) {
        if (id <= 0 || plannedAt <= 0) return
        runCatching {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong("fire_$id", plannedAt).apply()
        }
    }

    fun scheduleAll(ctx: Context) {
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            ScriptStore.load(ctx)
            // 先清掉列表内全部脚本（含已禁用项与旧版 requestCode）的闹钟，再按当前级别与启用状态重排（已删脚本在 delete 时已单独取消）
            ScriptStore.scripts.value.forEach { cancel(ctx, it.id) }
            if (!com.example.a666.license.AccessPolicy.allows(
                    com.example.a666.license.LicenseStore.currentLevel(),
                    com.example.a666.license.LicenseFeature.LAB_SCRIPT
                )
            ) {
                return
            }
            val now = System.currentTimeMillis()
            val exact = exactAllowed(ctx)
            ScriptStore.scripts.value.filter { it.enabled }.forEach { s ->
                val trigger = runCatching { DslParser.parse(s.body).trigger }.getOrNull() ?: return@forEach
                // 把「上一轮的计划时刻」交给 nextTriggerAt 当基准：以上一轮计划时刻为锚点网格推进，不累计漂移
                val at = nextTriggerAt(now, trigger, lastFire(ctx, s.id)) ?: return@forEach
                val pi = pendingIntent(ctx, s.id, at)
                if (!exact) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                } else {
                    runCatching { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                        .onFailure { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
                }
            }
        }
    }

    fun cancel(ctx: Context, id: Long) {
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val pi = pendingIntent(ctx, id)
            am.cancel(pi)
            pi.cancel()
            // 兼容清理旧版 (id % 1000) + 200 requestCode 的残留闹钟（只匹配已存在的 PI，不新建）
            val legacyIntent = Intent(ctx, ScriptAlarmReceiver::class.java).setAction(ACTION_RUN)
            val legacy = PendingIntent.getBroadcast(
                ctx, (id % 1000).toInt() + 200, legacyIntent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (legacy != null) {
                am.cancel(legacy)
                legacy.cancel()
            }
        }
    }

    /**
     * 算下一次触发时刻。floor = 上一轮的计划时刻（0 = 没有），只用于两件事：
     * ① 每天定时：跨过「刚刚已经跑掉的那一轮」，避免同一天排两次；
     * ② 每 N 分钟：以上一轮的计划时刻为锚点，不让提前送达的几秒钟一轮一轮攒成漂移。
     */
    fun nextTriggerAt(now: Long, t: DslTrigger, floor: Long = 0L): Long? = when (t.kind) {
        DslTrigger.Kind.EVERY_MINUTES -> {
            val step = (t.everyMinutes.coerceAtLeast(1)) * 60_000L
            // 锚定上一轮计划时刻的等距网格：跨过卡顿/休眠错过的轮次，不把错过的轮次挪到 now 导致永久累计漂移
            val base = if (floor > 0L) floor else now
            if (base + step > now) base + step
            else base + ((now - base) / step + 1L) * step
        }
        DslTrigger.Kind.DAILY -> {
            val next = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, t.hour)
                set(Calendar.MINUTE, t.minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (next.timeInMillis <= maxOf(now, floor + GAP)) next.add(Calendar.DAY_OF_YEAR, 1)
            next.timeInMillis
        }
    }

    fun describe(trigger: DslTrigger?): String = when (trigger?.kind) {
        DslTrigger.Kind.DAILY -> "每天 %02d:%02d".format(trigger.hour, trigger.minute)
        DslTrigger.Kind.EVERY_MINUTES -> "每 ${trigger.everyMinutes} 分钟"
        null -> "未设置触发"
    }

    private fun pendingIntent(ctx: Context, id: Long, plannedAt: Long = 0L): PendingIntent {
        val i = Intent(ctx, ScriptAlarmReceiver::class.java).apply {
            action = ACTION_RUN
            putExtra("script_id", id)
            // 计划时刻随闹钟带走：到点后用来算偏差（提前/延后几秒、几分钟都能看出来）
            putExtra("armed_at", plannedAt)
        }
        // requestCode 直接用脚本 id：旧版 (id % 1000) + 200 会让相差 1000 的 id 共用同一个 PendingIntent 互相覆盖
        return PendingIntent.getBroadcast(
            ctx, id.toInt(), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** 闹钟到点：起前台服务执行脚本，然后把下一次排上 */
class ScriptAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val id = intent.getLongExtra("script_id", -1L)
        if (id <= 0) return
        val planned = intent.getLongExtra("armed_at", 0L)
        if (!com.example.a666.license.AccessPolicy.allows(
                com.example.a666.license.LicenseStore.currentLevel(),
                com.example.a666.license.LicenseFeature.LAB_SCRIPT
            )
        ) {
            ScriptScheduler.cancel(ctx, id)
            return
        }
        // 先把「本轮计划时刻」记账，再重排：否则提前送达的闹钟会把今天这一轮又算成下一次
        ScriptScheduler.markFired(ctx, id, planned)
        val startedOk = runCatching {
            ContextCompat.startForegroundService(ctx, ScriptRunnerService.intent(ctx, id, planned))
        }.isSuccess
        if (!startedOk) {
            runCatching { ScriptStore.appendLog(ctx, "脚本 #$id 到点但系统拦截了后台前台服务启动，本次未能拉起") }
        }
        ScriptScheduler.scheduleAll(ctx)
    }
}

/** 开机 / 应用被更新后重排所有定时 */
class ScriptBootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            runCatching { com.example.a666.license.LicenseStore.bootstrap(ctx) }
            if (com.example.a666.license.AccessPolicy.allows(
                    com.example.a666.license.LicenseStore.currentLevel(),
                    com.example.a666.license.LicenseFeature.LAB_SCRIPT
                )
            ) {
                ScriptScheduler.scheduleAll(ctx)
            } else {
                runCatching {
                    ScriptStore.load(ctx)
                    ScriptStore.scripts.value.forEach { ScriptScheduler.cancel(ctx, it.id) }
                }
            }
        }
    }
}

/** 脚本执行的前台服务：切后台、息屏也能跑完（与在线查询共用 dataSync 类型） */
class ScriptRunnerService : Service() {

    companion object {
        private const val CH = "a666_script_run"
        private const val NID = 6611
        private const val WAKE_TAG = "a666:script-run"

        fun intent(ctx: Context, id: Long, plannedAt: Long = 0L): Intent =
            Intent(ctx, ScriptRunnerService::class.java)
                .putExtra("script_id", id)
                .putExtra("armed_at", plannedAt)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    @Volatile private var wake: android.os.PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureForeground() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH, "脚本运行中", NotificationManager.IMPORTANCE_LOW)
                )
            }
            startForeground(
                NID,
                NotificationCompat.Builder(this, CH)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setContentTitle("自动化脚本执行中")
                    .setContentText("定时任务正在运行，完成后自动结束")
                    .setOngoing(true)
                    .setSilent(true)
                    .build()
            )
        }
    }

    private fun acquireWakeIfNeeded() {
        if (wake?.isHeld == true) return
        runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            wake = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
                setReferenceCounted(false)
                acquire(45 * 60_000L)
            }
        }
    }

    /** 只有所有已收下的脚本都结束后才退前台、释放锁并销毁服务；绝不误杀正在跑的兄弟任务 */
    private fun finishOne(startId: Int) {
        synchronized(activeIds) {
            if (activeIds.isEmpty()) {
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                runCatching { wake?.takeIf { it.isHeld }?.release() }
                wake = null
                stopSelfResult(startId)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()
        val id = intent?.getLongExtra("script_id", -1L) ?: -1L
        val allowed = com.example.a666.license.AccessPolicy.allows(
            com.example.a666.license.LicenseStore.currentLevel(),
            com.example.a666.license.LicenseFeature.LAB_SCRIPT
        )
        if (!allowed) {
            runCatching { ScriptScheduler.scheduleAll(this) }
            finishOne(startId)
            return START_NOT_STICKY
        }
        ScriptStore.load(this)
        val entry = ScriptStore.scripts.value.firstOrNull { it.id == id && it.enabled }
        if (id <= 0L || entry == null) {
            finishOne(startId)
            return START_NOT_STICKY
        }
        synchronized(activeIds) {
            // 同一脚本上一轮还没跑完（含排队中）：不叠加相同实例，重排下一轮即可；正在跑的那轮继续
            if (!activeIds.add(id)) {
                runCatching { ScriptScheduler.scheduleAll(this) }
                finishOne(startId)
                return START_NOT_STICKY
            }
        }
        acquireWakeIfNeeded()
        val planned = intent?.getLongExtra("armed_at", 0L) ?: 0L
        scope.launch {
            try {
                ScriptEngine.run(this@ScriptRunnerService, entry, planned, waitTurn = true)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching {
                    ScriptStore.appendLog(
                        this@ScriptRunnerService,
                        "[${entry.name}] 运行异常中断：${t.message ?: t.javaClass.simpleName}"
                    )
                }
            } finally {
                synchronized(activeIds) { activeIds.remove(id) }
                finishOne(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        synchronized(activeIds) { activeIds.clear() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }
}
