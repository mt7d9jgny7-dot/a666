package com.example.a666.security

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃抓取：进程级 `UncaughtExceptionHandler`，把最后一次崩溃写进 `filesDir/crash-last.txt`。
 *
 * 为什么需要它：真机（尤其 ColorOS 这类会把日志收走的 ROM）没开 USB 调试时，`adb logcat`
 * 拿不到现场；界面上的「应用已停止」也不给栈。有了这个文件，用户在应用内「设置 → 崩溃记录」
 * 直接把栈复制 / 分享出来，定位不用再靠猜。
 *
 * 只做三件事：写文件、读文件、清文件。不吞异常——写完照旧交给原 handler，
 * 系统的崩溃行为（弹窗、进程退出）完全不变。
 */
object CrashLog {

    private const val FILE = "crash-last.txt"

    /** 单份留 200KB 上限，栈再长也不会把文件写到失控 */
    private const val MAX_CHARS = 200_000

    @Volatile
    private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(app, e, t.name) }
            prev?.uncaughtException(t, e)
        }
    }

    /** 手动记录一次（用于不想崩但也需要留痕的场景，例如本地库打不开） */
    fun write(ctx: Context, e: Throwable, threadName: String = Thread.currentThread().name) {
        runCatching {
            val text = buildString {
                append("时间 ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())).append('\n')
                append("版本 ").append(versionName(ctx)).append('\n')
                append("机型 ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                append("线程 ").append(threadName).append('\n')
                append(e.stackTraceToString())
            }.take(MAX_CHARS)
            File(ctx.filesDir, FILE).writeText(text)
        }
    }

    fun read(ctx: Context): String =
        runCatching { File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText().orEmpty() }
            .getOrDefault("")

    fun has(ctx: Context): Boolean =
        runCatching { File(ctx.filesDir, FILE).let { it.exists() && it.length() > 0 } }.getOrDefault(false)

    fun clear(ctx: Context) {
        runCatching { File(ctx.filesDir, FILE).delete() }
    }

    private fun versionName(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty()
    }.getOrDefault("")
}
