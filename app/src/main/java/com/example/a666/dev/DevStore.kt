package com.example.a666.dev

import android.content.Context
import android.content.SharedPreferences

/**
 * 参数读写：把 [DevParam] 映射到它真正落盘的那份 SharedPreferences。
 *
 *  - [PStore.SETTINGS] → app_settings（显示开关 / 并发 / 字号等业务设置）
 *  - [PStore.LOCK]     → app_lock（触感、加锁策略）
 *  - [PStore.DEV]      → dev_settings（源码常量的后备值）
 *
 * 读取时若键不存在，返回参数台账里的默认值——即代码原值，保证没改过的项行为不变。
 */
object DevStore {

    private fun sp(ctx: Context, store: PStore): SharedPreferences = when (store) {
        PStore.SETTINGS -> ctx.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        PStore.LOCK -> ctx.applicationContext.getSharedPreferences("app_lock", Context.MODE_PRIVATE)
        PStore.DEV -> ctx.applicationContext.getSharedPreferences("dev_settings", Context.MODE_PRIVATE)
    }

    private fun all(ctx: Context, p: DevParam): Any? = runCatching { sp(ctx, p.store).all[p.key] }.getOrNull()

    /** 当前生效值（用于回显） */
    fun display(ctx: Context, p: DevParam): String {
        if (p.type == PType.READONLY) {
            val v = all(ctx, p)?.toString().orEmpty()
            return when {
                p.key == "token" -> if (v.isBlank()) "(空)" else "已保存（${v.length} 字符）"
                p.key == "display_profiles" -> if (v.isBlank()) "[]" else "已存 ${countProfiles(v)} 份"
                p.key == "bg_image_name" -> v.ifBlank { "(默认背景)" }
                v.length > 60 -> v.take(60) + "…"
                else -> v.ifBlank { "—" }
            }
        }
        val v = all(ctx, p) ?: return p.def
        return v.toString()
    }

    fun text(ctx: Context, p: DevParam): String = all(ctx, p)?.toString() ?: p.def

    fun writeBool(ctx: Context, p: DevParam, v: Boolean) {
        sp(ctx, p.store).edit().putBoolean(p.key, v).apply()
    }

    fun writeNumber(ctx: Context, p: DevParam, v: Double) {
        val e = sp(ctx, p.store).edit()
        when (p.type) {
            PType.FLOAT -> e.putFloat(p.key, v.toFloat())
            else -> e.putInt(p.key, v.toInt())
        }
        e.apply()
    }

    fun writeText(ctx: Context, p: DevParam, v: String) {
        sp(ctx, p.store).edit().putString(p.key, v).apply()
    }

    fun reset(ctx: Context, p: DevParam) {
        sp(ctx, p.store).edit().remove(p.key).apply()
    }

    /** 与默认值不同（含被显式写成默认值以外的值） */
    fun changed(ctx: Context, p: DevParam): Boolean {
        val v = all(ctx, p) ?: return false
        return when (p.type) {
            PType.BOOL -> (v as? Boolean) != p.def.toBoolean()
            PType.INT -> (v as? Int) != p.def.toIntOrNull()
            PType.FLOAT -> ((v as? Float)?.toDouble()) != p.def.toDoubleOrNull()
            PType.TEXT, PType.ENUM -> v.toString() != p.def
            PType.READONLY -> false
        }
    }

    private fun countProfiles(json: String): Int =
        Regex("\"id\"").findAll(json).count().takeIf { it > 0 } ?: 0
}
