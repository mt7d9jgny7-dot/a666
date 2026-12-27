package com.example.a666.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 数据库口令就位（1.4.6 起只有一个来源：本机密钥，见 [DbKey]）。
 *
 * 历史版本的动作（老口令 → 本机密钥的 SQLCipher `rekey`）已经在 1.4.5 完成，
 * 1.4.6 删掉了老口令常量，所以这里只剩「认领 / 验库 / 收尾」三件事：
 *
 *  - 本机能开 → 打标记，之后所有库都用这把密钥；
 *  - 打不开 → 按「数据丢了能不能重建」收尾：
 *      · **必须保住**的 `violation.db`（违规台账 + 平台账号）先整份留档
 *        `violation.db.unread.bak`，再清空重建并提示；
 *      · **Token 独立库** `user_token_all.db` 同样走留档 + 回滚，不能把票弄丢；
 *      · 其余可重建库（用户库、扫描库、室温库、物化库、全网快照库）直接清空，
 *        同时把库名记到 [lost]，由主界面提示「请重新导入初始内容，并重新在线查询」。
 *
 * 每个库独立处理、独立标记，所以「部分库打不开被清空」不会连坐其它库。
 * 执行时机：[com.example.a666.A666App] 启动时丢到后台线程跑，
 * 期间任何取库口令的调用会通过 [awaitReKey] 等这一刻（最多 90 秒）。
 */
object DbRekey {

    private const val TAG = "DbRekey"
    private const val PREFS = "db_key_v2"
    private const val KEY_LOST = "lost"

    /**
     * 需要换钥的库（顺序无依赖）。
     * 1.9.10：用户扫描库那一对（all_heating.db / wh_all_heating.db）已下线，文件在启动时直接删掉。
     */
    val DBS = listOf(
        "heating.db", "violation.db", "user_token_all.db", "quanwang_rtis.db", "wh_heating.db",
        // 1.4.4 起：全网小区快照库（可重建，刷新一次就有了）
        "all_rezhan.db"
    )

    /** 这些库走「备份 + 回滚」，其余库换钥失败直接清空 */
    private val PROTECTED = setOf("violation.db", "user_token_all.db")

    /**
     * 已下线的全网库：文件在第 ①.2 步就被删，这里只补标记，
     * 保证万一还有哪条路径把它建出来，用的也是本机密钥而不是旧口令。
     */
    private val DISCARDED = listOf("wh_quanwang.db", "quanwang.db")

    private val latches = ConcurrentHashMap<String, CountDownLatch>()

    private val _lost = MutableStateFlow<Set<String>>(emptySet())

    /** 换钥失败被清空的库名；界面观察它弹提示框，[clearLost] 后归空 */
    val lost: StateFlow<Set<String>> = _lost.asStateFlow()

    /** 库名 → 界面用的中文名 */
    fun label(name: String): String = when (name) {
        "heating.db" -> "用户库（初始导入 + 在线查询结果）"
        "violation.db" -> "违规记录库"
        "user_token_all.db" -> "Token 库（独立）"
        "quanwang_rtis.db" -> "室温表库"
        "wh_heating.db" -> "用户库的大楼矩阵缓存"
        "all_rezhan.db" -> "全网小区快照库"
        else -> "其他库"
    }

    fun isMigrated(ctx: Context, name: String): Boolean =
        prefs(ctx).getBoolean("done:$name", false)

    /** 本次 / 历次被清空的库（落盘，重启后仍能提示一次） */
    fun lostNow(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_LOST, emptySet())?.toSet() ?: emptySet()

    /** 用户点掉提示框后调用：清标记，不再重复弹 */
    fun clearLost(ctx: Context) {
        prefs(ctx).edit().remove(KEY_LOST).commit()
        _lost.value = emptySet()
    }

    /** 换钥没跑完就等（最多 90 秒）；跑完了就是空操作 */
    fun awaitReKey(name: String) {
        latches[name]?.let { runCatching { it.await(90, TimeUnit.SECONDS) } }
    }

    /**
     * **应用密码 3 次错误触发**：把所有业务库整份删掉（保留本机密钥与 `us.db` 里的密码）。
     * 与换钥失败不同，这里是"主动清空"，不写 lost 标记、不留档（违规库的 `.unread.bak` 也删）。
     *
     * 调用前请先 `UsDatabase.close()`；调用完应当立刻结束进程，避免内存里还挂着已删除的库。
     */
    @Synchronized
    fun wipeAllForSecurity(ctx: Context) {
        val app = ctx.applicationContext
        for (name in DBS + DISCARDED) {
            val file = app.getDatabasePath(name)
            dbFiles(file).forEach { runCatching { it.delete() } }
            runCatching { File(file.parentFile, "$name.unread.bak").delete() }
            runCatching { File(file.parentFile, "$name.unread.bak-wal").delete() }
            runCatching { File(file.parentFile, "$name.unread.bak-shm").delete() }
        }
        // 换钥标记整份清掉后重新打：本机密钥没变，新库仍按同一把钥匙建
        prefs(app).edit().clear().commit()
        for (name in DBS) mark(app, name)
        _lost.value = emptySet()
        Log.w(TAG, "应用密码连续错误：全部业务库已清空（密码与密钥保留）")
    }

    /** 启动时调一次：后台线程里换钥 + 收遗留表，全程不占主线程 */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        (DBS + DISCARDED).forEach { latches.putIfAbsent(it, CountDownLatch(1)) }
        _lost.value = lostNow(app)
        Thread({ runJob(app) }, "db-rekey").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
            start()
        }
    }

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun mark(ctx: Context, name: String) {
        // commit 而不是 apply：后面马上要按标记选口令，不能等异步落盘
        prefs(ctx).edit().putBoolean("done:$name", true).commit()
    }

    private fun noteLost(ctx: Context, name: String) {
        val now = lostNow(ctx) + name
        prefs(ctx).edit().putStringSet(KEY_LOST, now).commit()
        _lost.value = now
    }

    private fun runJob(app: Context) {
        try {
            DbEncryptor.loadLibrary()
            rekeyAll(app)
        } catch (e: Throwable) {
            Log.e(TAG, "换钥流程异常（各库按标记各自回退）", e)
        } finally {
            (DBS + DISCARDED).forEach { latches[it]?.countDown() }
        }

        // 换钥结束之后：收掉 1.3.50 时代的遗留表（`*_legacy`，早已无人写入，只做最后一遍兜底）
        runCatching { DbSplitMigrator.runIfNeeded(app) }
            .onFailure { Log.e(TAG, "四库拆分迁移失败", it) }
    }

    private fun rekeyAll(app: Context) {
        // ⓪ 本机密钥丢失（dbkey.v2 解不开）：四个库都打不开，内容已不可恢复。
        //    这里一次性全部清空并提示，而不是让每个库各自报错、留下半旧半新的文件。
        if (DbKey.keyLost) {
            Log.e(TAG, "本机密钥丢失，各库内容不可恢复：清空后重建一把新钥匙")
            // 解不开的密钥文件留着只会让每次启动都判"丢失"，直接丢掉重新生成
            DbKey.reset(app)
            val fresh = DbKey.deviceBytes(app)
            for (name in DBS) {
                val file = app.getDatabasePath(name)
                dbFiles(file).forEach { runCatching { it.delete() } }
                noteLost(app, name)
                if (fresh != null) mark(app, name) else prefs(app).edit().remove("done:$name").commit()
                Log.e(TAG, "$name 已清空（密钥丢失）")
            }
            if (fresh == null) Log.e(TAG, "Keystore 仍不可用：新库继续用老口令兜底")
            return
        }

        // ① 全网库整体下线：文件删掉、补标记（「全网小区」页已改为每次实时抓取、不落盘）
        for (name in DISCARDED) {
            val file = app.getDatabasePath(name)
            dbFiles(file).forEach { runCatching { it.delete() } }
            mark(app, name)
            Log.i(TAG, "$name 已下线并删除")
        }

        for (name in DBS) {
            try {
                val file = app.getDatabasePath(name)
                when {
                    !file.exists() || file.length() <= 0L -> {
                        mark(app, name)
                        Log.i(TAG, "$name 还不存在，之后按本机密钥新建")
                    }
                    isPlainHeader(file) -> {
                        mark(app, name)
                        Log.i(TAG, "$name 是明文库，交给加密迁移用本机密钥重建")
                    }
                    isMigrated(app, name) -> verifyOrRepair(app, name, file)
                    else -> rekeyOne(app, name, file)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "处理 $name 失败", e)
            } finally {
                latches[name]?.countDown()
            }
        }
    }

    /**
     * 已标记可开的库，启动时快速验一次能不能开。
     *
     * 换钥成功过、后来文件被替换/损坏（清理软件、断电写坏、拷贝了半截）时，
     * 如果不验，打开库的就是各页面自己，表现是"页面一点就崩"。
     *
     * 1.4.6 起只有本机密钥一把：验不过就按「可重建 / 受保护」各自的规矩收尾。
     */
    private fun verifyOrRepair(app: Context, name: String, file: File) {
        val key = DbKey.deviceBytes(app) ?: return
        if (opensWith(file, key)) return
        Log.e(TAG, "$name 已标记可开但本机密钥打不开（文件被替换或损坏）")
        failUnreadable(app, name, file)
    }

    /**
     * 还没标记的库：本机密钥能开就补标记；打不开说明它不是本机密钥加密的。
     *
     * 1.4.6 已删掉历史口令，所以这里**不再尝试用老口令换钥**——
     * 老口令库只能通过 1.4.5 过渡过来，直接跨版升级会走到 [failUnreadable]。
     */
    private fun rekeyOne(app: Context, name: String, file: File) {
        val newKey = DbKey.deviceBytes(app)
        if (newKey == null) {
            Log.w(TAG, "$name 跳过：本机密钥不可用")
            return
        }
        if (opensWith(file, newKey)) {
            mark(app, name)
            return
        }
        Log.e(TAG, "$name 本机密钥打不开（老口令库，本版已不支持）")
        failUnreadable(app, name, file)
    }

    /**
     * 打不开的库统一收尾：
     *  - `violation.db` 是没法重建的台账，先整份留档 `violation.db.unread.bak`（人工可救）；
     *  - 其余可重建库直接删，之后按本机密钥新建空库，并记下「需要重新导入 / 重新扫描」。
     */
    private fun failUnreadable(app: Context, name: String, file: File) {
        if (name in PROTECTED) {
            runCatching {
                val bak = File(file.parentFile, "$name.unread.bak")
                file.copyTo(bak, overwrite = true)
                Log.e(TAG, "$name 原文件已留档 ${bak.name}")
            }
        }
        wipe(app, name, file, IllegalStateException("本机密钥打不开，库文件不可用"))
    }

    /** 换钥失败：整份删掉，之后按本机密钥新建空库，并记下「需要重新导入/查询」 */
    private fun wipe(app: Context, name: String, file: File, cause: Throwable) {
        dbFiles(file).forEach { runCatching { it.delete() } }
        mark(app, name)
        noteLost(app, name)
        Log.e(TAG, "$name 换钥失败，已清空（等待用户重新导入/查询）", cause)
    }

    /** 一个库的全部落盘文件（主文件 + wal + shm + 备份 / 日志残留） */
    private fun dbFiles(file: File): List<File> = listOf(
        file,
        File(file.path + "-wal"),
        File(file.path + "-shm"),
        File(file.path + "-journal"),
        File(file.parentFile, file.name + ".rekeybak"),
        File(file.path + ".rekeybak-wal"),
        File(file.path + ".rekeybak-shm")
    )

    private fun opensWith(file: File, key: ByteArray): Boolean = try {
        val db = SQLiteDatabase.openDatabase(
            file.absolutePath, key, null, SQLiteDatabase.OPEN_READWRITE, null
        )
        try {
            db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() }
        } finally {
            db.close()
        }
        true
    } catch (e: Throwable) {
        false
    }


    /** 文件头是不是明文 SQLite（密文库的头 16 字节是随机 salt） */
    private fun isPlainHeader(file: File): Boolean {
        if (file.length() < 16L) return true
        return try {
            FileInputStream(file).use { input ->
                val head = ByteArray(16)
                val n = input.read(head)
                n == 16 && String(head, Charsets.US_ASCII) == "SQLite format 3\u0000"
            }
        } catch (e: Exception) {
            true
        }
    }
}
