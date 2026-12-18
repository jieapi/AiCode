package com.aicode.init

import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.aicode.AIEditorApp
import com.aicode.R

/** 创建应用全部通知渠道。 */
class NotificationInitStep : AppInitStep {
    override fun execute(app: AIEditorApp) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = app.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                "terminal_service",
                app.getString(R.string.notification_channel_terminal_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = app.getString(R.string.notification_channel_terminal_service_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)

            // Agent 完成通知：需要弹窗+声音，区别于 terminal_service 的静默常驻通知。
            val agentChannel = NotificationChannel(
                "agent_complete",
                app.getString(R.string.notification_channel_agent_complete),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = app.getString(R.string.notification_channel_agent_complete_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(agentChannel)

            // AI 工作期间的实时通知（Android 16 Live Updates）：静默，由系统决定是否提升到状态栏/锁屏。
            val liveChannel = NotificationChannel(
                "agent_live",
                app.getString(R.string.notification_channel_agent_live),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = app.getString(R.string.notification_channel_agent_live_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(liveChannel)

            // 授权审批通知：AI 在后台阻塞等待授权/提问/计划审批时弹出，需要弹窗+声音。
            val approvalChannel = NotificationChannel(
                "agent_approval",
                app.getString(R.string.notification_channel_agent_approval),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = app.getString(R.string.notification_channel_agent_approval_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(approvalChannel)

            // 插件通知：由插件进程通过 host.notify 发起，默认优先级，可单独关闭。
            val pluginChannel = NotificationChannel(
                "plugin_events",
                app.getString(R.string.notification_channel_plugin_events),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = app.getString(R.string.notification_channel_plugin_events_desc)
                setShowBadge(true)
            }
            notificationManager.createNotificationChannel(pluginChannel)
        }
    }
}
