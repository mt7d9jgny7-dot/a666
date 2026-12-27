package com.example.a666

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.a666.logic.MatrixCellStatus

/**
 * 全局设置（SharedPreferences 的 Compose 镜像）。
 *
 * 本文件只放：字段、嵌套类型、对外方法（多数是一行转发）。实现分在：
 *  - PrefsStateColors.kt —— 六状态配色的读 / 写 / 重置
 *  - PrefsProfiles.kt    —— 显示配置存档的增删改与应用
 * 对外 API 与拆分前完全一致，调用方无需改动。
 */
class PrefsManager(context: Context) {
    internal val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    // ── 1. 户号显示开关与标记开关（颜色本身由 StateColorKey/StateColorSpec 统一管理）
    var showCardNoPaid26 by mutableStateOf(prefs.getBoolean("show_card_paid_26", true))
    var showCardNoOwed26 by mutableStateOf(prefs.getBoolean("show_card_owed_26", true))
    var showCardNoOwed26Paid25 by mutableStateOf(prefs.getBoolean("show_card_owed_26_paid_25", true))
    var showCardNoNewUser by mutableStateOf(prefs.getBoolean("show_card_new_user", true))
    var showNewTag by mutableStateOf(prefs.getBoolean("show_new_tag", true))
    var showCardNoViolation by mutableStateOf(prefs.getBoolean("show_card_violation", true))
    var showViolationTag by mutableStateOf(prefs.getBoolean("show_violation_tag", true))

    // ── 显示设置 ────────────────────────────────────────────────
    /** 显示设置总开关：关闭后全站使用内置默认配色，本页所有自定义一律不生效 */
    var displayMasterEnabled by mutableStateOf(prefs.getBoolean("display_master_enabled", true))

    /**
     * 一个状态配色项目：交 / 新 / 未 / 欠 / 违 / 禁 各有一套。
     * 每套含五个颜色分项（各带分项开关）：
     *  单元格背景 cellBg  —— 大楼矩阵格子底色
     *  房间号颜色 roomFont—— 大楼矩阵格子里的文字色
     *  标识       tag     —— 卡片右上角状态字、矩阵后缀
     *  卡片背景   cardBg  —— 用户卡片底色
     *  卡片字体   cardFont—— 用户卡片正文文字色
     * 另有「用户卡片」「大楼矩阵」两个范围开关，以及项目自己的总开关。
     */
    data class StateColorSpec(
        val title: String,
        val cellBg: Int,
        val roomFont: Int,
        val tag: Int,
        val cardBg: Int,
        val cardFont: Int,
        val enabled: Boolean,
        val cellBgOn: Boolean,
        val roomFontOn: Boolean,
        val tagOn: Boolean,
        val cardBgOn: Boolean,
        val cardFontOn: Boolean,
        val inCard: Boolean,
        val inMatrix: Boolean,
        /** 大楼矩阵格子是否显示标识（[禁] / [新] / [违] 这类后缀） */
        val tagInMatrix: Boolean = true,
        /** 用户卡片右上角是否显示标识（交 / 新 / 未 / 欠 / 违） */
        val tagInCard: Boolean = true
    )

    /**
     * 六个状态。legacyBg / legacyFont 指向旧版本已有的颜色键，
     * 升级后自动沿用用户之前调过的颜色，不会跳回默认值。
     */
    enum class StateColorKey(
        val key: String,
        val defTitle: String,
        val defBg: Int,
        val defFont: Int,
        val defTag: Int,
        val legacyBg: String,
        val legacyFont: String,
        val enabledByDefault: Boolean
    ) {
        PAID("paid", "当年已缴费", 0xFF4CAF50.toInt(), 0xFF000000.toInt(), 0xFF1B5E20.toInt(), "color_paid_26_bg", "color_paid_26_text", true),
        NEW("new", "今年新用户", 0xFF4CAF50.toInt(), 0xFF000000.toInt(), 0xFF1B5E20.toInt(), "color_new_user_bg", "color_new_user_text", true),
        OWED("owed", "当年欠费", 0xFFC0C0C0.toInt(), 0xFF000000.toInt(), 0xFFE57373.toInt(), "color_owed_26_bg", "color_owed_26_text", true),
        OWED_PAID_LAST("owed_paid_last", "去年缴当年未缴", 0xFFF44336.toInt(), 0xFF000000.toInt(), 0xFFD32F2F.toInt(), "color_owed_26_paid_25_bg", "color_owed_26_paid_25_text", true),
        VIOLATION("violation", "违规用户", 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFB71C1C.toInt(), "color_violation_bg", "color_violation_text", true),
        FORBIDDEN("forbidden", "禁止缴费", 0xFFE0E0E0.toInt(), 0xFF000000.toInt(), 0xFFD32F2F.toInt(), "", "", false);
    }

    internal val specs = mutableStateMapOf<String, StateColorSpec>()

    init {
        StateColorKey.values().forEach { specs[it.key] = readSpecImpl(it) }
    }

    fun specOf(k: StateColorKey): StateColorSpec = specs[k.key] ?: readSpecImpl(k)

    /** 状态 → 配色项目。禁止缴费优先于其它状态 */
    fun stateKeyOf(status: MatrixCellStatus, forbidden: Boolean = false): StateColorKey =
        if (forbidden) StateColorKey.FORBIDDEN else when (status) {
            MatrixCellStatus.PAID_CURRENT -> StateColorKey.PAID
            MatrixCellStatus.NEW_USER -> StateColorKey.NEW
            MatrixCellStatus.OWED_CURRENT -> StateColorKey.OWED
            MatrixCellStatus.OWED_CURRENT_PAID_LAST -> StateColorKey.OWED_PAID_LAST
            MatrixCellStatus.VIOLATION -> StateColorKey.VIOLATION
        }

    /** 卡片用：该状态此刻生效的颜色（总开关 + 项目开关 + 渲染范围全开才算） */
    fun cardColorOf(k: StateColorKey, spec: StateColorSpec = specOf(k)): StateColorSpec? =
        spec.takeIf { displayMasterEnabled && it.enabled && it.inCard }

    /** 矩阵用 */
    fun matrixColorOf(k: StateColorKey, spec: StateColorSpec = specOf(k)): StateColorSpec? =
        spec.takeIf { displayMasterEnabled && it.enabled && it.inMatrix }

    fun updateSpec(k: StateColorKey, block: (StateColorSpec) -> StateColorSpec) = updateSpecImpl(k, block)

    fun updateSpecTitle(k: StateColorKey, value: String) = updateSpecTitleImpl(k, value)

    fun resetSpec(k: StateColorKey) = resetSpecImpl(k)

    // ── 显示设置：配置存档 ─────────────────────────────────────
    /** 一份存档：整套显示配置（总开关 + 六状态五色与各开关 + 矩阵字号）的 JSON 快照 */
    data class DisplayProfile(
        val id: Long,
        val name: String,
        val savedAt: Long,
        val payload: String
    )

    companion object {
        /** 最多允许的存档数量 */
        const val MAX_PROFILES = 10
        /** 存档名称只允许常规汉字、大小写字母、数字，1–12 位 */
        internal val PROFILE_NAME_REGEX = Regex("^[\\u4e00-\\u9fa5A-Za-z0-9]{1,12}$")
    }

    internal var profileSeq by mutableStateOf(prefs.getLong("display_profile_seq", 0L))

    val displayProfiles = mutableStateListOf<DisplayProfile>()

    init {
        loadProfilesImpl()
    }

    /** 名称校验：只允许常规汉字、大小写字母、数字，1–12 位 */
    fun checkProfileName(name: String, exceptId: Long? = null): String? = checkProfileNameImpl(name, exceptId)

    /**
     * 保存当前配置为存档。
     * @param overwriteId 非空则覆盖该存档（保留原名与 id），为空则新建
     * @return null 表示成功，否则为错误提示
     */
    fun saveDisplayProfile(name: String, overwriteId: Long? = null): String? = saveDisplayProfileImpl(name, overwriteId)

    /** 用存档覆盖当前显示配置 */
    fun applyDisplayProfile(id: Long): Boolean = applyDisplayProfileImpl(id)

    /** 存档下拉里的「默认」项：把整套显示配置恢复成内置默认值 */
    fun applyBuiltinDefaults() = applyBuiltinDefaultsImpl()

    fun deleteDisplayProfile(id: Long) = deleteDisplayProfileImpl(id)

    /** 重命名存档 */
    fun renameDisplayProfile(id: Long, newName: String): String? = renameDisplayProfileImpl(id, newName)

    // ── 字体大小与背景 ─────────────────────────────────────────
    var matrixFontSize by mutableFloatStateOf(prefs.getFloat("matrix_font_size", 11f))
    var bgImageName by mutableStateOf(prefs.getString("bg_image_name", "") ?: "")
    var bgAlpha by mutableFloatStateOf(prefs.getFloat("bg_alpha", 1f))

    /** 在线查询用的 token（微信授权后获得，过期需重新获取） */
    var token by mutableStateOf(prefs.getString("token", "") ?: "")

    /** 在线查询并行数（8–256，只影响下一次开始的批量查询） */
    var concurrency by mutableIntStateOf(prefs.getInt("query_concurrency", 32).coerceIn(8, 256))

    /**
     * 用暖率排行的「不参与排名的楼栋户数」阈值（0–50，默认 3）。
     * 总户数不超过该值的楼栋不进名次，单独列在榜单末尾；0 表示全部参与排名。
     */
    var rankMinTotal by mutableIntStateOf(prefs.getInt("rank_min_total", 3).coerceIn(0, 50))

    fun updateRankMinTotal(value: Int) {
        val v = value.coerceIn(0, 50)
        rankMinTotal = v
        prefs.edit().putInt("rank_min_total", v).apply()
    }

    // ── 在线查询的「暂停 / 继续」与查询范围 ──────────────────────────
    /** 有一批查询没跑完（暂停、token 失效或 App 被杀），进页面时给「继续」入口 */
    var queryBatchOpen by mutableStateOf(prefs.getBoolean("query_batch_open", false))
        private set

    /** 进度快照：total,done,owed,paid,blocked,failed（重启 App 后恢复进度条用） */
    var querySnapshot by mutableStateOf(prefs.getString("query_snapshot", "") ?: "")
        private set

    /** 勾选的小区（换行分隔，空 = 全部小区） */
    var queryCommunities by mutableStateOf(prefs.getString("query_communities", "") ?: "")
        private set

    /** 这一批是不是因为 token 失效停下的（重启 App 后仍要提示「请重新授权」） */
    var queryTokenInvalid by mutableStateOf(prefs.getBoolean("query_token_invalid", false))
        private set

    fun updateQueryBatchOpen(value: Boolean) {
        queryBatchOpen = value
        prefs.edit().putBoolean("query_batch_open", value).apply()
    }

    fun updateQueryTokenInvalid(value: Boolean) {
        if (queryTokenInvalid == value) return
        queryTokenInvalid = value
        prefs.edit().putBoolean("query_token_invalid", value).apply()
    }

    fun updateQuerySnapshot(value: String) {
        querySnapshot = value
        prefs.edit().putString("query_snapshot", value).apply()
    }

    fun updateQueryCommunities(value: String) {
        queryCommunities = value
        prefs.edit().putString("query_communities", value).apply()
    }

    // ── 通用写入（背景设置等处使用）──────────────────────────────
    fun updateBool(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }
    fun updateFloat(key: String, value: Float) { prefs.edit().putFloat(key, value).apply() }
    fun updateInt(key: String, value: Int) { prefs.edit().putInt(key, value).apply() }
    fun updateString(key: String, value: String) { prefs.edit().putString(key, value).apply() }

    // ── 通用读取（用户扫描的断点 / 快照存档用）──────────────────
    fun getInt(key: String, def: Int = 0): Int = prefs.getInt(key, def)
    fun getString(key: String, def: String = ""): String = prefs.getString(key, def) ?: def
}
