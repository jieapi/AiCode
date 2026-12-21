package com.aicode.feature.terminal.service

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.aicode.feature.terminal.domain.KeepalivePreferences
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * 保活兜底 Worker：周期内检查常驻保活服务是否存活，未运行则尝试重新拉起。
 *
 * Android 12+ 从后台启动前台服务会被系统拒绝（targetSdk 31 以下静默返回），所以本任务并不能保证
 * 在后台恢复前台通知；它实际能做的是拉起进程、并在系统豁免的时机（如 App 刚离开前台的宽限期）补上通知，
 * 常驻前台主要还是靠 App 回到前台后由 KeepaliveInitStep / MainActivity 恢复。
 * 仅在用户开启后台保活开关时被调度（见 [com.aicode.AIEditorApp]），关闭后任务取消，
 * 故这里仍复查一次开关，避免调度后用户又关闭导致的误拉起。
 */
@HiltWorker
class KeepaliveWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParameters: WorkerParameters,
    private val keepaliveSettings: KeepalivePreferences
) : CoroutineWorker(context, workerParameters) {

    override suspend fun doWork(): Result {
        if (!keepaliveSettings.isEnabled()) return Result.success()
        if (!TerminalKeepaliveService.isRunning(applicationContext)) {
            TerminalKeepaliveService.enablePersistent(applicationContext)
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "keepalive-check"
        /** WorkManager 允许的最小周期。 */
        private const val PERIOD_MINUTES = 15L

        /** 调度周期兜底任务（幂等）。保活开关开启时调用。 */
        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<KeepaliveWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        /** 取消周期兜底任务。保活开关关闭时调用。 */
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }
    }
}