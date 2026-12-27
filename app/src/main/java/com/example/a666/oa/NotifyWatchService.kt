package com.example.a666.oa

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 「高权限保活」其二：通知监听，同样只当心跳。
 *
 * 刻意不覆写 onNotificationPosted 读取内容——本应用不需要任何通知正文。
 * 唯一用到的是 onListenerConnected：系统重新绑定后重排闹钟、登记核对任务。
 */
class NotifyWatchService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (!KeepAliveConfig.notifyListener(this)) return
        runCatching { OaAlarmScheduler.scheduleAll(this) }
        runCatching { OaCheckJob.schedule(this) }
    }

    /** 不读通知标题与正文；只保留签到用的连接回调 */
    override fun onNotificationPosted(sbn: StatusBarNotification?) = Unit
}
