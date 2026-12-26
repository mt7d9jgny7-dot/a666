package com.example.a666.logic

import android.content.Context
import android.content.SharedPreferences
import com.example.a666.data.TokenCipher

/**
 * 「重点关注」集合 + 关注筛选态。
 *
 * 两件事要跨页面、跨进程记住：
 *  - 哪些卡 / 哪个小区被关注（用户手动长按加的）；
 *  - 当前是不是「只看关注」筛选态（退出页面、杀进程再进来都保持）。
 *
 * 隔离口径：按「用途 + 平台账号 id」分开存（`rt` = 室温查询按卡号，`qw` = 全网小区按系统名）。
 * `accountId = 0` 是「还没选账号」那一份命名空间：没账号时也照样记住，选了账号就跟着账号走，
 * 换账号时各自的关注列表互不串。现在只有一个用户库（[com.example.a666.data.DbTarget] 恒为 DEPT），换库不会串。
 *
 * 内容是卡号 / 小区系统名，属于用户数据，和 [RoomTempScopeStore] 一样用 Keystore 的 AES-GCM
 * 加密后存 SharedPreferences；Keystore 不可用时宁可不记，也不把明文落盘。
 */
object FavStore {

    private const val PREFS = "focus_fav"

    /** 室温查询：按卡号关注 */
    const val KIND_RT = "rt"

    /** 全网小区：按换热系统名（含低区 / 高区）关注 */
    const val KIND_QW = "qw"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun idsKey(kind: String, accountId: Long) = "ids:$kind:$accountId"

    private fun modeKey(kind: String, accountId: Long) = "mode:$kind:$accountId"

    /** 读出关注集合（顺序无关，仅用于包含判断与计数） */
    fun load(ctx: Context, kind: String, accountId: Long): Set<String> {
        val stored = prefs(ctx).getString(idsKey(kind, accountId), null) ?: return emptySet()
        val plain = TokenCipher.decrypt(stored) ?: return emptySet()
        return plain.split('\n').map { it.trim() }.filter { it.isNotBlank() }.toSet()
    }

    /** 整体覆写关注集合；空集合时直接删键 */
    fun save(ctx: Context, kind: String, accountId: Long, ids: Collection<String>) {
        val names = ids.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val p = prefs(ctx)
        if (names.isEmpty()) {
            p.edit().remove(idsKey(kind, accountId)).apply()
            return
        }
        val encrypted = TokenCipher.encrypt(names.joinToString("\n"))
        if (encrypted == null) {
            p.edit().remove(idsKey(kind, accountId)).apply()
        } else {
            p.edit().putString(idsKey(kind, accountId), encrypted).apply()
        }
    }

    /** 加入 / 移出一条；返回操作后的集合 */
    fun toggle(ctx: Context, kind: String, accountId: Long, id: String): Set<String> {
        val cur = load(ctx, kind, accountId)
        val next = if (id in cur) cur - id else cur + id
        save(ctx, kind, accountId, next)
        return next
    }

    /** 是否处于「只看重点关注」筛选态 */
    fun mode(ctx: Context, kind: String, accountId: Long): Boolean =
        prefs(ctx).getBoolean(modeKey(kind, accountId), false)

    /** 记录「只看重点关注」筛选态（退出页面、杀进程都按这一份恢复） */
    fun setMode(ctx: Context, kind: String, accountId: Long, on: Boolean) {
        prefs(ctx).edit().putBoolean(modeKey(kind, accountId), on).apply()
    }

    /** 清掉某个用途的关注与筛选态（账号被删 / 换绑时用） */
    fun clear(ctx: Context, kind: String, accountId: Long) {
        prefs(ctx).edit().remove(idsKey(kind, accountId)).remove(modeKey(kind, accountId)).apply()
    }
}
