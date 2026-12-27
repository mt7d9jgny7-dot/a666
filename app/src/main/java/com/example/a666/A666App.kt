package com.example.a666

import android.app.Application
import android.content.Context
import android.util.Log
import com.example.a666.data.DbRekey
import com.example.a666.data.wh.WhHeatingDatabase
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseLevel
import com.example.a666.license.LicenseStore
import com.example.a666.logic.OnlineQueryRunner
import com.example.a666.logic.QueryForegroundService
import com.example.a666.logic.RoomTempQueryRunner
import com.example.a666.security.AppLock
import com.example.a666.security.Guard
import com.example.a666.ui.Haptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File

/**
 * Application 里做四件事：
 *
 * 0. 运行环境自检（[Guard]）：签名 / 可调试 / 注入框架 / 调试器。命中就置 `blocked`，
 *    下面的数据库初始化**全部不做**——被改过的包连打开库的机会都没有。
 * 1. 数据库口令换钥（[DbRekey]）：只有 violation.db 走「备份 + 回滚」，
 *    其余库换钥失败直接清空，由主界面弹框提示重新导入 / 重新在线查询。
 *    换钥 + 明文库加密迁移 + 四库拆分都在后台线程，不阻塞启动；取库时按标记等它。
 * 2. 一次性清掉已下线的「全网用户库」相关文件（幂等）。
 * 3. 跟着查询的运行状态自动开关保活前台服务：在线查询 / 室温查询
 *    任何一个在跑就起前台服务（WakeLock + WifiLock，息屏也继续），全停了就关掉。
 */
class A666App : Application() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var dataStarted = false

    override fun onCreate() {
        super.onCreate()
        INSTANCE = this
        // 崩溃落盘要最先装：后面这些初始化任何一步抛异常，也要能在应用内看到栈
        runCatching { com.example.a666.security.CrashLog.install(this) }
            .onFailure { Log.w("A666App", "崩溃抓取安装失败", it) }
        // 授权镜像先于开发者初始化：非开发者级别不排 OA/脚本闹钟
        runCatching { com.example.a666.license.LicenseStore.bootstrap(this) }
            .onFailure { Log.e("A666App", "授权镜像读取失败", it) }
        // 开发者模式：存储层与入口开关镜像（截屏开关在 MainActivity 读）
        runCatching {
            com.example.a666.dev.DevCfg.init(this)
            com.example.a666.dev.DevState.init(this)
        }.onFailure { Log.e("A666App", "开发者模式初始化失败", it) }
        // 脚本仓库载入 / 脚本定时重排 / OA 闹钟重排：只碰 SharedPreferences 与 AlarmManager，
        // 首帧完全用不到。原来这些都在 onCreate 里同步跑，冷启动要多等几次 binder 往返，
        // 现在统一挪到后台；闹钟晚几十毫秒排上不影响触发时刻。
        val level = runCatching { LicenseStore.currentLevel() }.getOrDefault(LicenseLevel.BASIC)
        scope.launch {
            // 更新装完第一次启动时，把上一版留在 Download / cacheDir 的安装包（含刚装完的这一版）
            // 和 databases 下的明文库备份一起清掉
            runCatching { com.example.a666.update.UpdateCleaner.sweep(this@A666App) }
                .onFailure { Log.w("A666App", "历史安装包清理失败", it) }
            runCatching {
                com.example.a666.script.ScriptStore.load(this@A666App)
                if (AccessPolicy.allows(level, LicenseFeature.LAB_SCRIPT)) {
                    com.example.a666.script.ScriptScheduler.scheduleAll(this@A666App)
                }
                // OA 自动打卡：只有开发者 / 所有者才排；其余级别确保闹钟被清掉
                if (AccessPolicy.allows(level, LicenseFeature.LAB_OA)) {
                    com.example.a666.oa.OaAlarmScheduler.scheduleAll(this@A666App)
                } else {
                    com.example.a666.oa.OaAlarmScheduler.cancelAll(this@A666App)
                }
            }.onFailure { Log.e("A666App", "脚本/闹钟初始化失败", it) }
        }
        // 自动检查更新：只读一次红点状态；真正的联网检查放到下面延迟 3s 的后台任务里
        runCatching { com.example.a666.update.AutoUpdate.init(this) }
            .onFailure { Log.w("A666App", "自动更新状态读取失败", it) }
        scope.launch {
            kotlinx.coroutines.delay(3000)
            runCatching { com.example.a666.update.AutoUpdate.maybeCheck(this@A666App) }
                .onFailure { Log.i("A666App", "自动检查更新跳过：${it.message}") }
        }
        // 触觉反馈：读应用内开关、取系统 Vibrator（参数由系统决定）
        runCatching { Haptics.init(this) }.onFailure { Log.e("A666App", "触觉反馈初始化失败", it) }

        // ⓪ 防破解自检：不合格的安装包到此为止
        runCatching { Guard.install(this) }.onFailure { Log.e("A666App", "Guard 初始化失败", it) }
        if (Guard.blocked) {
            Log.e("A666App", "自检未通过：${Guard.reason}，跳过数据库初始化")
            return
        }

        // 设了应用密码：数据层推迟到「解锁成功」之后再初始化
        // （锁屏期间不碰库、不起查询，少一层攻击面，冷启动也更快）
        if (AppLock.mirrorSet(this)) {
            Log.i("A666App", "已设置应用密码：解锁后再初始化数据层")
            return
        }
        startData()
    }

    /** 数据层初始化（可重入，只跑一次）：解锁成功时由 [AppLock.unlock] 调用 */
    fun startData() {
        if (dataStarted) return
        dataStarted = true

        // ① 换钥（含明文库加密迁移、四库拆分）：后台线程，第一次升级启动时做，之后只剩标记判断
        runCatching { DbRekey.start(this) }.onFailure { Log.e("A666App", "换钥启动失败", it) }

        // ①.2 下线库清理（只做一次）：全网用户库 / 老 v2 留档 / 全网物化库 / 用户扫描库（含物化）
        scope.launch { runCatching { dropQuanwangFiles(this@A666App) } }

        // ①.6 物化库就位：wh_heating.db 在后台建好（首次启动时只是建库，不预计算任何矩阵）
        scope.launch {
            runCatching { WhHeatingDatabase.get(this@A666App).whDao().meta() }
                .onFailure { Log.e("A666App", "物化库打开失败", it) }
        }

        // ② 查询保活前台服务（在线查询 / 室温查询，任意一个在跑就开着）
        scope.launch {
            combine(
                OnlineQueryRunner.running,
                RoomTempQueryRunner.running
            ) { a, b -> a || b }
                .collect { anyRunning ->
                    if (anyRunning) {
                        QueryForegroundService.start(this@A666App)
                    } else {
                        QueryForegroundService.stop(this@A666App)
                        // 顺带清一次：上一次进程被系统强杀时可能留下一条摘不掉的常驻通知
                        QueryForegroundService.clearStale(this@A666App)
                    }
                }
        }
    }

    /**
     * 删掉已下线功能的库文件（幂等，跑过一次就置标记）：
     *  - `quanwang.db`（+ wal/shm）：全网用户库
     *  - `quanwang_v2_legacy.db`：1.3.31 重建时留档的老库
     *  - `wh_quanwang.db`（+ wal/shm）：全网口径物化库
     *  - `all_heating.db` / `wh_all_heating.db`（+ wal/shm）：1.9.10 下线的用户扫描库与它的物化库
     *
     * 扫描库及其物化库是**直接删**（不迁移、不备份）：扫描功能本身已移除，留下的数据没有入口可用。
     */
    private fun dropQuanwangFiles(app: Context) {
        val p = app.getSharedPreferences("db_drop", Context.MODE_PRIVATE)
        if (p.getBoolean("retired_dropped", false)) return
        val names = listOf(
            "quanwang.db", "quanwang.db-wal", "quanwang.db-shm",
            "quanwang_v2_legacy.db", "quanwang_v2_legacy.db-wal", "quanwang_v2_legacy.db-shm",
            "wh_quanwang.db", "wh_quanwang.db-wal", "wh_quanwang.db-shm",
            "all_heating.db", "all_heating.db-wal", "all_heating.db-shm",
            "wh_all_heating.db", "wh_all_heating.db-wal", "wh_all_heating.db-shm"
        )
        for (n in names) {
            runCatching { File(app.getDatabasePath(n).absolutePath).delete() }
        }
        p.edit().putBoolean("retired_dropped", true).apply()
        Log.i("A666App", "已清理下线库：全网用户库、全网物化库、用户扫描库（含物化）")
    }

    companion object {
        @Volatile
        private var INSTANCE: A666App? = null

        /** 解锁成功时调用（[com.example.a666.security.AppLock.unlock]）：把推迟的数据层补上 */
        fun startDataIfNeeded() {
            INSTANCE?.let { app ->
                if (Guard.blocked) return
                runCatching { app.startData() }
                    .onFailure { Log.e("A666App", "解锁后初始化数据层失败", it) }
            }
        }
    }
}




