package com.example.a666.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 用户库标识（1.9.10 起只剩一套）。
 *
 * 用户扫描功能与配套的 `all_heating.db` / `wh_all_heating.db` 已下线，整个 App 只有一套用户库：
 * `heating.db`（物化库 `wh_heating.db`）。这里保留对象与旧方法签名，是为了让各页面里
 * 「当前库别称 / 按库重建」的判断不需要重写一遍——它们现在恒返回同一个值。
 */
object DbTarget {

    enum class Kind(val title: String, val dbName: String, val whName: String) {
        DEPT("部门用户库", "heating.db", "wh_heating.db")
    }

    private val _active = MutableStateFlow(Kind.DEPT)

    /** 界面观察它（单库后恒为 [Kind.DEPT]，不再变化） */
    val active: StateFlow<Kind> = _active.asStateFlow()

    fun init(@Suppress("UNUSED_PARAMETER") ctx: Context) = Unit

    fun now(@Suppress("UNUSED_PARAMETER") ctx: Context): Kind = Kind.DEPT


    fun dbName(@Suppress("UNUSED_PARAMETER") ctx: Context): String = Kind.DEPT.dbName

    fun whName(@Suppress("UNUSED_PARAMETER") ctx: Context): String = Kind.DEPT.whName

}
