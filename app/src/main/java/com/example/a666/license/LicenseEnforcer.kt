package com.example.a666.license

import android.content.Context
import com.example.a666.dev.applyScreenFlag
import com.example.a666.dev.mock.MockService
import com.example.a666.oa.OaAlarmScheduler
import com.example.a666.oa.OaHoldService
import com.example.a666.oa.OaOutingScheduler
import com.example.a666.oa.OaPersistService
import com.example.a666.script.ScriptScheduler
import com.example.a666.script.ScriptStore

/**
 * 级别变化后的「立即生效」动作：
 * - 无 LAB_OA：停 OA 闹钟；无 LAB_SCRIPT：停脚本闹钟；无 LAB_MOCK：停位置模拟；
 * - 有 LAB_OA / LAB_SCRIPT：补排 OA/脚本闹钟；
 * - 非所有者：强制关掉截屏 / 录屏放开并重新加回 FLAG_SECURE。
 *
 * UI 隐藏只是第一层，后台任务/数据层也要在这里收口，避免降级后旧闹钟继续跑。
 *
 * 1.9.10 起用户扫描与「部门库/全部库」切换都已下线（只剩 heating.db 一套库），
 * 这里不再有停扫描、强制部门库两件事。
 */
object LicenseEnforcer {

    fun apply(ctx: Context, newLevel: LicenseLevel) {
        apply(ctx, LicenseStore.currentLevel(), newLevel)
    }

    fun apply(ctx: Context, oldLevel: LicenseLevel, newLevel: LicenseLevel) {
        if (!AccessPolicy.allows(newLevel, LicenseFeature.LAB_OA)) {
            runCatching { OaAlarmScheduler.cancelAll(ctx) }
            // 1.9.39：外出单闹钟与「窗口内常驻」服务也是 LAB_OA 能力，降级时原来没一起收口——
            // 闹钟还留在系统里（到点被 Receiver 的级别判断拦下），常驻服务则一直占着通知栏到窗口结束。
            runCatching { OaOutingScheduler.cancelAll(ctx) }
            runCatching { OaHoldService.stop(ctx) }
            runCatching { OaPersistService.stop(ctx) }
        } else {
            runCatching { OaAlarmScheduler.scheduleAll(ctx) }
            runCatching { OaOutingScheduler.scheduleAll(ctx) }
            runCatching { OaPersistService.start(ctx) }
        }

        if (!AccessPolicy.allows(newLevel, LicenseFeature.LAB_SCRIPT)) {
            runCatching {
                ScriptStore.load(ctx)
                ScriptStore.scripts.value.forEach { ScriptScheduler.cancel(ctx, it.id) }
            }
        } else {
            runCatching { ScriptScheduler.scheduleAll(ctx) }
        }

        if (!AccessPolicy.allows(newLevel, LicenseFeature.LAB_MOCK)) {
            runCatching { MockService.stop(ctx) }
        }

        // 截屏 / 录屏只给所有者；从所有者降下来时把开关复位，避免下次再升回去自动放开
        if (!AccessPolicy.allows(newLevel, LicenseFeature.DEV_SCREEN_CAPTURE)) {
            runCatching { com.example.a666.dev.DevCfg.setAllowScreenBoth(ctx, false) }
        }

        runCatching { applyScreenFlag(ctx) }
    }
}
