package com.aicode.feature.settings.di

import com.aicode.feature.agent.domain.preferences.AgentNotificationPreferences
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/** 把 agent 提示音、实时通知与审批通知三个开关按 agent 侧端口暴露。 */
@Singleton
class PreferenceAgentNotificationPreferences @Inject constructor(
    private val sound: AgentSoundSettingsRepository,
    live: LiveNotificationSettingsRepository,
    approval: ApprovalNotificationSettingsRepository
) : AgentNotificationPreferences {

    override val liveNotificationEnabled: Flow<Boolean> = live.enabledFlow

    override val approvalNotificationEnabled: Flow<Boolean> = approval.enabledFlow

    override val soundEnabled: Flow<Boolean> = sound.enabledFlow

    override suspend fun isSoundEnabled(): Boolean = sound.isEnabled()
}
