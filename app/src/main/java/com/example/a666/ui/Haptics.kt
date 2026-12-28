package com.example.a666.ui

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 全应用统一的触觉反馈。
 *
 * 原则：**力度、时长、波形全部交给系统**，这里不出现任何自定义毫秒数或振幅。
 *  - 轻点（按键 / 开关）用 [HapticFeedbackConstants.KEYBOARD_TAP]，和系统键盘同一套手感；
 *  - 长按用 LONG_PRESS；
 *  - 成功 / 失败 / 危险操作用系统预设波形（EFFECT_CLICK / EFFECT_DOUBLE_CLICK / EFFECT_HEAVY_CLICK，
 *    Android 10 起），老机型退回到 CONFIRM / REJECT / LONG_PRESS 常量。
 *
 * 两道闸门：应用内「触感反馈」开关（默认开）+ 系统「触摸震动」开关（view.isHapticFeedbackEnabled）。
 * 系统关掉就全静，不绕过系统做「安全例外」。
 */
@Suppress("DEPRECATION")
object Haptics {

    private const val TAG = "Haptics"
    private const val PREFS = "app_lock"
    private const val K_ON = "haptic"

    private var vibrator: Vibrator? = null

    /** 应用上下文，用于读系统的「触摸震动」开关（弹窗/菜单窗口里的 View 拿不到可靠状态） */
    private var appContext: Context? = null

    /** 应用内总开关：关掉后连系统预设波形也不调用（Compose 可观察，设置页开关直接用） */
    var enabled by mutableStateOf(true)
        private set

    /** Application 启动时调用一次 */
    fun init(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        enabled = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(K_ON, true)
        vibrator = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }.getOrNull()
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        enabled = on
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(K_ON, on).apply()
    }

    /** 轻点：数字键、返回键、开关、普通点击 */
    fun key(view: View?) = tap(view, HapticFeedbackConstants.KEYBOARD_TAP)

    /** 长按生效（大楼矩阵等） */
    fun longPress(view: View?) = tap(view, HapticFeedbackConstants.LONG_PRESS)

    /** 成功 / 确认（解锁、绑定完成）：系统预设「单击」 */
    fun confirm(view: View?) {
        if (!predefined(view, VibrationEffect.EFFECT_CLICK)) {
            tap(view, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else HapticFeedbackConstants.LONG_PRESS)
        }
    }

    /** 失败 / 拒绝（密码错、生物识别失败）：系统预设「双击」 */
    fun reject(view: View?) {
        if (!predefined(view, VibrationEffect.EFFECT_DOUBLE_CLICK)) {
            tap(view, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else HapticFeedbackConstants.LONG_PRESS)
        }
    }

    /** 最重一档：清库、危险操作确认：系统预设「重击」 */
    fun heavy(view: View?) {
        if (!predefined(view, VibrationEffect.EFFECT_HEAVY_CLICK)) {
            tap(view, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else HapticFeedbackConstants.LONG_PRESS)
        }
    }

    // ───────────────────────── 内部 ─────────────────────────

    private fun tap(view: View?, constant: Int) {
        if (!enabled) return
        // 长按优先走系统长按触感（活动窗口里可靠）
        if (constant == HapticFeedbackConstants.LONG_PRESS && view != null &&
            view.isHapticFeedbackEnabled &&
            runCatching { view.performHapticFeedback(constant) }.getOrDefault(false)
        ) return
        // Android 9 及更早没有系统预设波形，退回 View 的经典触觉常量
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && view != null &&
            view.isHapticFeedbackEnabled &&
            runCatching { view.performHapticFeedback(constant) }.getOrDefault(false)
        ) return
        // 轻点统一走振动器的系统预设「单击」：
        // 弹窗 / 弹层（Dialog、Popup、下拉菜单）里 View 的 performHapticFeedback 会被窗口吞掉，
        // 只有振动器这条通道在所有窗口都有效；力度与时长仍由系统触感强度决定
        fallbackTap()
    }

    /** 系统「触摸震动」总开关是否打开（弹窗里没法靠 View 判断） */
    private fun systemHapticsOn(): Boolean {
        val c = appContext ?: return false
        return runCatching {
            Settings.System.getInt(c.contentResolver, "haptic_feedback_enabled", 1) == 1
        }.getOrDefault(true)
    }

    private fun fallbackTap() {
        if (!systemHapticsOn()) return
        if (predefined(null, VibrationEffect.EFFECT_CLICK)) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                v.vibrate(
                    VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK),
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
                )
            } else {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            }
        }.onFailure { Log.w(TAG, "弹窗触觉退回失败", it) }
    }

    /** 用系统预设波形震一次；机型不支持或调用失败时返回 false，交给调用方退回常量 */
    private fun predefined(view: View?, effectId: Int): Boolean {
        if (!enabled) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val v = vibrator ?: return false
        if (!v.hasVibrator()) return false
        if (view != null && !view.isHapticFeedbackEnabled) return false
        val effect = runCatching { VibrationEffect.createPredefined(effectId) }.getOrNull() ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // 标成「触摸」用途：系统的触觉强度设置对它生效
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                v.vibrate(effect)
            }
            true
        }.getOrElse {
            Log.w(TAG, "预设触觉调用失败", it)
            false
        }
    }
}
