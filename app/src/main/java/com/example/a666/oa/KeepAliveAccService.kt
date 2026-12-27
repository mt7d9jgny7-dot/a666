package com.example.a666.oa

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 「高权限保活」其一：无障碍服务，只当心跳。
 *
 * 这里刻意什么都不做：不读屏（XML 里 canRetrieveWindowContent=false）、不处理事件、不代替点击。
 * 唯一的价值是「被系统重新绑定」这个信号——系统 bind 到本进程后，onServiceConnected 会再回调一次，
 * 那时把闹钟重排一遍、把 15 分钟核对任务登记好，就等于系统帮我们做了一次自愈。
 */
class KeepAliveAccService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!KeepAliveConfig.acc(this)) return
        runCatching { OaAlarmScheduler.scheduleAll(this) }
        runCatching { OaCheckJob.schedule(this) }
    }

    /** 不消费任何事件，仅保活用 */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit
}
