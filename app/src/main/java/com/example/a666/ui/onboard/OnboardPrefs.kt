package com.example.a666.ui.onboard

import android.content.Context
import com.example.a666.license.LicenseFeature
import com.example.a666.license.LicenseLevel
import com.example.a666.license.AccessPolicy

/**
 * 首次使用向导的本地开关与步骤游标（只碰 SharedPreferences，不碰任何库）。
 *
 * 三个键：
 *  - `done_v1`：向导已完成（只有走到第 6 步「进入主页」，或老用户静默放行时才写）；
 *  - `step_v1`：上次停在哪个步骤（存步骤 id，不存下标 —— 级别一变步骤集合会变，存下标会错位）；
 *  - `done_level`：完成时的级别，用于「级别提升后提示有新配置」。
 */
object OnboardPrefs {

    private const val FILE = "onboard"
    private const val K_DONE = "done_v1"
    private const val K_STEP = "step_v1"
    private const val K_LEVEL = "done_level"
    /** 右上「跳过」走掉的标记：主页顶部据此显示一行「向导还没走完」的提示条 */
    private const val K_SKIP = "skip_v1"
    /** 用户把那条提示条关掉过 */
    private const val K_HINT_OFF = "hint_off_v1"

    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun done(ctx: Context): Boolean = p(ctx).getBoolean(K_DONE, false)

    /** done_v1 是否写过（写过就代表「这台机器已经做过决定」，老用户静默放行也写它） */
    fun everDecided(ctx: Context): Boolean = p(ctx).contains(K_DONE)

    fun markDone(ctx: Context, level: LicenseLevel) {
        p(ctx).edit().putBoolean(K_DONE, true).putString(K_LEVEL, level.name).apply()
    }

    fun doneLevel(ctx: Context): LicenseLevel? =
        runCatching { LicenseLevel.valueOf(p(ctx).getString(K_LEVEL, null) ?: return null) }.getOrNull()

    fun step(ctx: Context): String? = p(ctx).getString(K_STEP, null)?.takeIf { it.isNotBlank() }

    fun saveStep(ctx: Context, id: String) {
        p(ctx).edit().putString(K_STEP, id).apply()
    }

    /** 调试/重跑用：清掉全部标记，下次启动会重新进向导 */
    fun reset(ctx: Context) {
        p(ctx).edit().clear().apply()
    }

    /**
     * 「跳过」= 这次不再看，但记下一笔：主页顶部保留一行提示条，
     * 想补配置时一键回到向导（关掉提示条就不再显示，设置页入口永远在）。
     */
    fun markSkipped(ctx: Context, level: LicenseLevel) {
        p(ctx).edit()
            .putBoolean(K_DONE, true)
            .putBoolean(K_SKIP, true)
            .putString(K_LEVEL, level.name)
            .apply()
    }

    fun skipped(ctx: Context): Boolean = p(ctx).getBoolean(K_SKIP, false)

    fun hintOff(ctx: Context): Boolean = p(ctx).getBoolean(K_HINT_OFF, false)

    fun setHintOff(ctx: Context, off: Boolean) {
        p(ctx).edit().putBoolean(K_HINT_OFF, off).apply()
    }

    /** 主页要不要显示「向导没走完」那一行：跳过过、且没被关掉、也没再次走完 */
    fun showHint(ctx: Context): Boolean = skipped(ctx) && !hintOff(ctx)

    /** 走完向导时把跳过标记一并清掉，免得主页还在提示 */
    fun clearSkip(ctx: Context) {
        p(ctx).edit().putBoolean(K_SKIP, false).apply()
    }

    /**
     * 启动分流：
     *  - 已完成 → 主页；
     *  - 真·首次打开（无 Key、库空、无平台账号、无 OA 账号）→ 向导，从第 2 步开始；
     *  - 中途跳过过（有 step_v1）→ 向导，从上次那步继续；
     *  - 其它（有数据但从未做过决定的老用户）→ 静默写 done，直接主页，不打扰。
     */
    fun decide(ctx: Context, snap: OnboardSnapshot, level: LicenseLevel): Boolean {
        if (done(ctx)) return false
        if (snap.firstRun) return true
        if (!step(ctx).isNullOrBlank()) return true
        markDone(ctx, level)
        return false
    }
}

/** 首启/步骤状态的真值快照：四条都直接读真实存储，不猜 */
data class OnboardSnapshot(
    val hasKey: Boolean = false,
    val users: Int = 0,
    val platformAccounts: Int = 0,
    val oaAccounts: Int = 0
) {
    /** 四个条件全部成立才算首次打开 */
    val firstRun: Boolean get() = !hasKey && users == 0 && platformAccounts == 0 && oaAccounts == 0

    val licenseOk: Boolean get() = hasKey
    val importOk: Boolean get() = users > 0
    val platformOk: Boolean get() = platformAccounts > 0
    val oaOk: Boolean get() = oaAccounts > 0
}

enum class OnboardStep(val id: String) {
    LICENSE("license"),
    IMPORT("import"),
    PLATFORM("platform"),
    OA("oa"),
    WELCOME("welcome")
}

/**
 * 按当前级别裁剪步骤：级别不到的步骤整步消失，进度段数同步变化。
 * 基础级 = 授权 / 导入 / 欢迎（3 步可见，含自动的「首启检查」共 4 段）。
 */
fun stepsFor(level: LicenseLevel): List<OnboardStep> {
    val steps = mutableListOf(OnboardStep.LICENSE)
    if (AccessPolicy.allows(level, LicenseFeature.DATA_MANAGE)) steps += OnboardStep.IMPORT
    if (AccessPolicy.allows(level, LicenseFeature.PLATFORM_ACCOUNTS)) steps += OnboardStep.PLATFORM
    if (AccessPolicy.allows(level, LicenseFeature.LAB_OA)) steps += OnboardStep.OA
    steps += OnboardStep.WELCOME
    return steps
}

/** 这一步是否已经有真实数据（用于自动跳过已完成步骤、状态胶囊） */
fun satisfied(step: OnboardStep, snap: OnboardSnapshot): Boolean = when (step) {
    OnboardStep.LICENSE -> snap.licenseOk
    OnboardStep.IMPORT -> snap.importOk
    OnboardStep.PLATFORM -> snap.platformOk
    OnboardStep.OA -> snap.oaOk
    OnboardStep.WELCOME -> false
}

/**
 * 游标落点：先按上次存下的步骤 id 找回位置，再往后跳过「已经满足」的步骤。
 * 级别在向导里被提升（第 2 步导入了更高 Key）时，新的步骤会插到中间，游标自然停在第一件还没做的事上。
 */
fun resolveCursor(steps: List<OnboardStep>, savedId: String?, snap: OnboardSnapshot): Int {
    if (steps.isEmpty()) return 0
    var idx = steps.indexOfFirst { it.id == savedId }.let { if (it < 0) 0 else it }
    // 只有「本来就满足」的步骤才跳过；欢迎页永远停住
    while (idx < steps.lastIndex && satisfied(steps[idx], snap)) idx++
    return idx
}
