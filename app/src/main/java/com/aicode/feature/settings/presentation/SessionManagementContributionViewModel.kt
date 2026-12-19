package com.aicode.feature.settings.presentation

import androidx.lifecycle.ViewModel
import com.aicode.feature.settings.plugin.SessionManagementContribution
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** 把 agent 侧的会话管理页面端口带进设置页组合树；页面状态仍由 agent 自己的 ViewModel 持有。 */
@HiltViewModel
class SessionManagementContributionViewModel @Inject constructor(
    val contribution: SessionManagementContribution
) : ViewModel()
