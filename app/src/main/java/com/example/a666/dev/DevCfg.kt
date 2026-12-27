package com.example.a666.dev

import android.content.Context
import android.content.SharedPreferences

/**
 * 开发者模式的存储层。
 *
 * 三件事：
 *  1. 开发者模式总开关（控制主页入口显隐）；
 *  2. 屏幕截图 / 录屏放开开关（对应窗口的 FLAG_SECURE）；
 *  3. 所有「源码常量」的后备值：读不到自定义值就返回代码里的原默认值，
 *     因此任何一项被清空/从未改过时，行为与 1.4.25 完全一致。
 *
 * 独立文件 dev_settings，不污染用户设置（app_settings）。
 */
object DevCfg {

    private const val FILE = "dev_settings"

    const val K_ENABLED = "dev_enabled"
    const val K_SHOT = "allow_screenshot"
    const val K_REC = "allow_record"

    @Volatile
    private var appCtx: Context? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    private fun p(): SharedPreferences {
        val c = appCtx ?: error("DevCfg 未初始化")
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    private fun p(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    // ── 总开关与截图 / 录屏 ────────────────────────────────────
    fun enabled(ctx: Context): Boolean = p(ctx).getBoolean(K_ENABLED, false)
    fun setEnabled(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean(K_ENABLED, on).apply()

    /** 合并后的单一开关：截屏与录屏一起放开 / 一起禁止 */
    fun allowScreenBoth(ctx: Context): Boolean =
        p(ctx).getBoolean(K_SHOT, false) || p(ctx).getBoolean(K_REC, false)

    fun setAllowScreenBoth(ctx: Context, on: Boolean) =
        p(ctx).edit().putBoolean(K_SHOT, on).putBoolean(K_REC, on).apply()

    // ── 类型化读取（未设置 = 代码原默认值）────────────────────────
    fun b(key: String, def: Boolean): Boolean =
        runCatching { p().getBoolean(key, def) }.getOrDefault(def)

    fun i(key: String, def: Int): Int =
        runCatching { p().getInt(key, def) }.getOrDefault(def)

    fun l(key: String, def: Long): Long =
        runCatching { p().getLong(key, def) }.getOrDefault(def)

    fun f(key: String, def: Float): Float =
        runCatching { p().getFloat(key, def) }.getOrDefault(def)

    fun s(key: String, def: String): String =
        runCatching { p().getString(key, def) ?: def }.getOrDefault(def)

    fun set(key: String, value: Any?) {
        val e = p().edit()
        when (value) {
            is Boolean -> e.putBoolean(key, value)
            is Int -> e.putInt(key, value)
            is Long -> e.putLong(key, value)
            is Float -> e.putFloat(key, value)
            is String -> e.putString(key, value)
            else -> e.remove(key)
        }
        e.apply()
    }

    fun reset(key: String) {
        p().edit().remove(key).apply()
    }

    fun overridden(key: String): Boolean = runCatching { p().contains(key) }.getOrDefault(false)

    fun overridden(ctx: Context, key: String): Boolean = p(ctx).contains(key)

    /** 通用「任意类型」读取，给参数页回显当前值用 */
    fun raw(ctx: Context, key: String): Any? = runCatching { p(ctx).all[key] }.getOrNull()
}
