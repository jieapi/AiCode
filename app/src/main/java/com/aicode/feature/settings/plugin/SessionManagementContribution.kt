package com.aicode.feature.settings.plugin

import androidx.compose.runtime.Composable
import com.aicode.core.ui.ListSelectionState
import com.aicode.core.workspace.model.Workspace

/**
 * agent feature 向设置页提供的「会话管理 / 会话详情」页面入口，实现由 agent 侧经 Hilt 绑定。
 *
 * 与 [PluginSettingsContribution] 同理不放在 presentation 包下：agent 侧实现必须引用这个端口，
 * 放进去会被 ArchitectureRulesTest 的 R4 算成「引用其他 feature 的 presentation」。
 */
interface SessionManagementContribution {

    /** 绑定当前导航目标下会话管理 ViewModel 的控制器；设置页顶栏与正文共用同一实例。 */
    @Composable
    fun rememberController(): SessionManagementController
}

/** 设置页用得到的会话管理状态与 Composable 入口；设置页不接触 agent 内部 ViewModel 与页面类型。 */
interface SessionManagementController {

    /** 会话详情页顶栏标题；不在详情页或详情尚未加载时为 null。 */
    @Composable
    fun detailSessionTitle(): String?

    /** 是否存在可勾选的会话，决定顶栏全选按钮是否可用。 */
    @Composable
    fun hasSessions(): Boolean

    @Composable
    fun ManagementSection(
        selection: ListSelectionState,
        onOpenDetail: (String) -> Unit,
        onOpenInChat: (Workspace, String) -> Unit,
        onFollowMovedSession: (Workspace, String) -> Unit,
        onStopAllAndCloseTerminal: () -> Unit,
        onSessionsMutated: () -> Unit
    )

    @Composable
    fun DetailSection(
        onOpenInChat: (Workspace, String) -> Unit,
        onFollowMovedSession: (Workspace, String) -> Unit,
        onStopAllAndCloseTerminal: () -> Unit,
        onSessionsMutated: () -> Unit,
        onDeletedNavigateBack: () -> Unit
    )
}
