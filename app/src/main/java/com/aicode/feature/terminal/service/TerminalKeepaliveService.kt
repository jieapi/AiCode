package com.aicode.feature.terminal.service

import android.app.ActivityManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.aicode.MainActivity
import com.aicode.core.util.FileLogger
import com.aicode.R
import com.aicode.feature.terminal.domain.KeepalivePreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class TerminalKeepaliveService : Service() {
    private val binder = LocalBinder()

    /** 已登记的后台会话来源（调用方自定义 key，重复登记同一 key 不重复计数）。 */
    private val sessionKeys = mutableSetOf<String>()

    /** 当前是否已成功进入前台。 */
    private var inForeground = false

    /** 用户在设置页开启的常驻保活：为 true 时即便没有后台会话也保持前台通知。 */
    private var persistent = false

    @Inject
    lateinit var keepaliveSettings: KeepalivePreferences

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 前台保活期间持有的单把 Wi-Fi 锁（API 29+ 用低延迟锁，低版本回退兼容锁），避免双锁并持触发厂商功耗治理。 */
    private var wifiLock: WifiManager.WifiLock? = null
    private var wifiLockInitialized = false

    inner class LocalBinder : Binder() {
        fun getService(): TerminalKeepaliveService = this@TerminalKeepaliveService
    }

    override fun onCreate() {
        super.onCreate()
        FileLogger.i(TAG, "Service created")
        // 进程被系统回收后 START_STICKY 重建：persistent 是内存态会丢失，从持久化开关恢复常驻前台。
        // Android 14+ 重启后已失去前台服务身份，这里的 startForeground 会被后台启动限制拒绝并走
        // ensureForeground 的停服务分支，常驻前台实际要等 App 回到前台后由 KeepaliveInitStep / MainActivity 恢复。
        serviceScope.launch {
            if (keepaliveSettings.isEnabled()) {
                persistent = true
                ensureForeground()
                FileLogger.i(TAG, "Restored persistent keepalive after restart")
            }
        }
    }

    override fun onDestroy() {
        startRequested = false
        inForeground = false
        serviceScope.cancel()
        releaseWifiLocks()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // 用户从最近任务划掉 app = 明确不要后台运行：停掉前台服务并取消 WorkManager 周期兜底，
        // 否则进程被杀后服务会被 START_STICKY 或 KeepaliveWorker 重新拉起并弹通知。
        // 开关本身保持不变，下次打开 app 时由 MainActivity / AIEditorApp 自动恢复。
        KeepaliveWorker.cancel(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        inForeground = false
        stopSelf()
        FileLogger.i(TAG, "Task removed, keepalive stopped")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService() 拉起的服务必须先于系统超时调用 startForeground()，否则进程会被
        // ForegroundServiceDidNotStartInTimeException 直接杀掉。进程若在进前台前被杀，系统不会清掉
        // fgRequired 标记：START_STICKY 重启时会以 null intent 重新投递并重新计时，而此时 Android 14+
        // 不允许后台启动前台服务，直接 stopSelf 同样会被判定为违规。所以无论 intent 是什么都先进前台，
        // 再由下方分支决定去留。
        ensureForeground()
        when (intent?.action) {
            ACTION_START_SESSION -> {
                registerSession(intent?.getStringExtra(EXTRA_SESSION_KEY))
            }
            ACTION_STOP_SESSION -> {
                unregisterSession(intent?.getStringExtra(EXTRA_SESSION_KEY), startId)
            }
            ACTION_ENABLE_PERSISTENT -> {
                persistent = true
                ensureForeground()
                FileLogger.i(TAG, "Persistent keepalive enabled")
            }
            ACTION_DISABLE_PERSISTENT -> {
                persistent = false
                if (sessionKeys.isEmpty()) {
                    stopSelf(startId)
                    FileLogger.i(TAG, "Persistent keepalive disabled, no sessions, stopping service")
                } else {
                    ensureForeground()
                    FileLogger.i(TAG, "Persistent keepalive disabled, sessions still running count=${sessionKeys.size}")
                }
            }
            else -> {
                // START_STICKY 重启（intent 为 null）：persistent / sessionKeys 内存态已丢失，
                // 常驻开关由 onCreate 恢复；开关关闭且没有会话时停掉刚进入前台的空壳。
                serviceScope.launch {
                    if (!keepaliveSettings.isEnabled() && sessionKeys.isEmpty() && !persistent) {
                        stopSelf()
                        FileLogger.i(TAG, "Restarted without keepalive, stopping service")
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun registerSession(key: String?) {
        if (key == null) {
            FileLogger.w(TAG, "START_SESSION without key, ignored")
            return
        }
        sessionKeys.add(key)
        ensureForeground()
        FileLogger.i(TAG, "Session registered, key=$key, count=${sessionKeys.size}")
    }

    private fun unregisterSession(key: String?, startId: Int) {
        if (key == null) {
            FileLogger.w(TAG, "STOP_SESSION without key, ignored")
            return
        }
        sessionKeys.remove(key)
        if (sessionKeys.isEmpty() && !persistent) {
            stopSelf(startId)
            FileLogger.i(TAG, "All sessions ended, stopping service")
        } else {
            ensureForeground()
            FileLogger.i(TAG, "Session ended, key=$key, count=${sessionKeys.size}, persistent=$persistent")
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /**
     * 进入前台并刷新通知；文案随「常驻保活 / 后台会话」组合变化。
     *
     * startForeground 在 Android 12+ 从后台启动前台服务时可能抛
     * ForegroundServiceStartNotAllowedException，此处捕获仅记录——常驻通知本次未能展示，
     * 不应让进程崩溃（设置页的开关仍是开启态，下次前台时由 [com.aicode.MainActivity] 恢复）。
     *
     * 经 startForegroundService 拉起的服务若始终没调用 startForeground，系统到期会抛
     * ForegroundServiceDidNotStartInTimeException 直接杀进程，[onStartCommand] 对任何 intent
     * （含 START_STICKY 重启的 null）都先调用本方法履约；尚未进前台时失败则立刻停掉服务。
     */
    private fun ensureForeground() {
        val text = when {
            sessionKeys.isNotEmpty() && persistent ->
                getString(R.string.notification_keepalive_persistent_sessions, sessionKeys.size)
            sessionKeys.isNotEmpty() ->
                getString(R.string.notification_keepalive_running_sessions, sessionKeys.size)
            else -> getString(R.string.notification_keepalive_enabled)
        }
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()

        runCatching { startForeground(NOTIFICATION_ID, notification) }
            .onSuccess {
                inForeground = true
                acquireWifiLocks()
            }
            .onFailure {
                FileLogger.e(TAG, "startForeground failed", it)
                if (!inForeground) {
                    startRequested = false
                    stopSelf()
                }
            }
    }

    /**
     * 获取单把 Wi-Fi 锁，尽量保持 Wi-Fi 不休眠。延后到首次进入前台时惰性创建：
     * API 29+ `WIFI_MODE_FULL_LOW_LATENCY` 已取代旧的 `WIFI_MODE_FULL_HIGH_PERF`，
     * 不再双锁并持以降低后台功耗查杀概率。
     */
    private fun acquireWifiLocks() {
        runCatching {
            if (!wifiLockInitialized) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
                wifiLock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "AiCode:Keepalive:low-latency")
                } else {
                    @Suppress("DEPRECATION")
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AiCode:Keepalive")
                }.apply { setReferenceCounted(false) }
                wifiLockInitialized = true
            }
            wifiLock?.let { lock -> if (!lock.isHeld) lock.acquire() }
        }.onFailure { FileLogger.w(TAG, "acquireWifiLock failed", it) }
    }

    private fun releaseWifiLocks() {
        wifiLock?.let { lock ->
            runCatching { if (lock.isHeld) lock.release() }
        }
    }

    companion object {
        private const val TAG = "TerminalKeepaliveService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "terminal_service"
        const val ACTION_START_SESSION = "com.aicode.action.START_SESSION"
        const val ACTION_STOP_SESSION = "com.aicode.action.STOP_SESSION"
        const val ACTION_ENABLE_PERSISTENT = "com.aicode.action.ENABLE_PERSISTENT"
        const val ACTION_DISABLE_PERSISTENT = "com.aicode.action.DISABLE_PERSISTENT"
        const val EXTRA_SESSION_KEY = "com.aicode.extra.SESSION_KEY"

        @Volatile
        private var startRequested = false

        /**
         * 开启常驻保活（幂等）。返回是否已把启动请求投递到系统，不代表服务已进入前台：
         * Android 12+ 从后台调用时系统会直接拒绝且对 targetSdk 31 以下不抛异常，服务不会创建，
         * 需等回到前台后由 KeepaliveInitStep / MainActivity 恢复。
         */
        fun enablePersistent(context: Context): Boolean {
            val intent = Intent(context, TerminalKeepaliveService::class.java).apply {
                action = ACTION_ENABLE_PERSISTENT
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                startRequested = true
                true
            }.onFailure {
                if (isBackgroundStartRestriction(it)) {
                    FileLogger.i(TAG, "enablePersistent skipped: app in background, keepalive deferred")
                } else {
                    FileLogger.e(TAG, "enablePersistent startService failed", it)
                }
            }.getOrDefault(false)
        }

        /** 关闭常驻保活（幂等）。仅在确曾启动或服务运行中时发送停止动作，避免后台凭空拉起服务。 */
        fun disablePersistent(context: Context) {
            if (!startRequested && !isRunning(context)) return
            val intent = Intent(context, TerminalKeepaliveService::class.java).apply {
                action = ACTION_DISABLE_PERSISTENT
            }
            runCatching { context.startService(intent) }
                .onFailure {
                    if (isBackgroundStartRestriction(it)) {
                        startRequested = false
                    } else {
                        FileLogger.e(TAG, "disablePersistent startService failed", it)
                    }
                }
        }

        /**
         * 登记一个后台会话来源（不改变用户常驻开关）。同一 key 重复登记幂等，调用方可随时重发；
         * 返回是否已把启动请求投递到系统，不代表服务已进入前台，后台被拒时的行为同 [enablePersistent]，
         * 可用 [isRunning] 判断是否需要重发。
         */
        fun startSession(context: Context, key: String): Boolean {
            val intent = Intent(context, TerminalKeepaliveService::class.java).apply {
                action = ACTION_START_SESSION
                putExtra(EXTRA_SESSION_KEY, key)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                startRequested = true
                true
            }.onFailure {
                if (isBackgroundStartRestriction(it)) {
                    FileLogger.i(TAG, "startSession skipped: app in background, deferred")
                } else {
                    FileLogger.e(TAG, "startSession startService failed", it)
                }
            }.getOrDefault(false)
        }

        /** 撤销一个后台会话来源的登记。服务未启动且未运行中时跳过，避免在后台拉起已停止服务。 */
        fun stopSession(context: Context, key: String) {
            if (!startRequested && !isRunning(context)) return
            val intent = Intent(context, TerminalKeepaliveService::class.java).apply {
                action = ACTION_STOP_SESSION
                putExtra(EXTRA_SESSION_KEY, key)
            }
            runCatching { context.startService(intent) }
                .onFailure {
                    if (isBackgroundStartRestriction(it)) {
                        startRequested = false
                    } else {
                        FileLogger.e(TAG, "stopSession startService failed", it)
                    }
                }
        }

        private fun isBackgroundStartRestriction(error: Throwable): Boolean =
            error.message?.contains("app is in background") == true ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    error is android.app.ForegroundServiceStartNotAllowedException)

        /** 判断保活服务当前是否在运行。WorkManager 兜底拉起前先探测，避免反复 startService。 */
        @Suppress("DEPRECATION")
        fun isRunning(context: Context): Boolean = runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            val serviceName = TerminalKeepaliveService::class.java.name
            am.getRunningServices(Int.MAX_VALUE)
                .any { it.service.packageName == context.packageName && it.service.className == serviceName }
        }.getOrDefault(false)
    }
}
