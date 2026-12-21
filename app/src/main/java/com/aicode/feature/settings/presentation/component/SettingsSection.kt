package com.aicode.feature.settings.presentation.component

import androidx.annotation.StringRes
import com.aicode.R
import com.aicode.core.plugin.PluginPage

/** 设置页内部二级菜单分区。Menu 为首页菜单，其余为各自的二级页。 */
internal enum class SettingsSection(@param:StringRes val titleRes: Int) {
    Menu(R.string.settings_title),
    General(R.string.settings_general),
    Appearance(R.string.settings_theme_title),
    ThemePacks(R.string.appearance_pack_title),
    Providers(R.string.settings_providers),
    ProviderEditor(R.string.settings_provider_editor),
    DefaultModels(R.string.settings_default_models),
    Mcp(R.string.settings_mcp),
    Skills(R.string.settings_skills),
    Prompts(R.string.prompts_title),
    PromptDetail(R.string.prompts_title),
    PromptEditor(R.string.prompts_title),
    SkillDetail(R.string.settings_skills),
    SkillEditor(R.string.settings_skills),
    SubAgents(R.string.settings_subagents),
    SubAgentDetail(R.string.settings_subagents),
    SubAgentEditor(R.string.settings_subagents),
    Plugins(R.string.settings_plugins),
    PluginDetail(R.string.settings_plugins),
    PluginStoreDetail(R.string.settings_plugins),
    PluginDevDetail(R.string.settings_plugins),
    PluginPage(R.string.settings_plugin_page_title),
    Container(R.string.settings_container),
    ContainerDownloads(R.string.container_download_image),
    Proxy(R.string.proxy_title),
    Log(R.string.settings_log),
    Permissions(R.string.settings_permissions),
    AppPermissions(R.string.settings_app_permissions),
    BackgroundRun(R.string.settings_category_background),
    RemoteServers(R.string.settings_remote_servers),
    SessionManagement(R.string.settings_session_management),
    SessionDetail(R.string.settings_session_detail),
    Storage(R.string.settings_storage),
    TokenStats(R.string.settings_token_stats_title),
    Backup(R.string.settings_backup),
    Sponsor(R.string.settings_sponsor),
    About(R.string.settings_about)
}

/**
 * 分区层级：0 首页菜单，1 一级分区，2 分区里再翻一层的详情 / 编辑页，3 详情页之上的编辑页。
 *
 * 只用于判定切换方向（变浅算返回）。[SettingsSection.Log] 的上一层是动态的（见 logReturnSection），
 * 层级数字对它不生效：进/出日志页的方向在 SettingsScreen 的 transitionSpec 里单独判定。
 */
internal fun SettingsSection.depth(): Int = when (this) {
    SettingsSection.Menu -> 0
    // 技能/子代理编辑页既可从列表(1) 进也可从详情页(2) 进，必须比详情页更深：
    // 同深度会让「编辑 → 详情」也被当成前进，返回时页面从右侧滑入，方向是反的。
    SettingsSection.SkillEditor,
    SettingsSection.SubAgentEditor,
    SettingsSection.PromptEditor -> 3
    SettingsSection.ThemePacks,
    SettingsSection.ProviderEditor,
    SettingsSection.PromptDetail,
    SettingsSection.SkillDetail,
    SettingsSection.SubAgentDetail,
    SettingsSection.SessionDetail,
    SettingsSection.PluginDetail,
    SettingsSection.PluginStoreDetail,
    SettingsSection.PluginDevDetail,
    SettingsSection.ContainerDownloads,
    SettingsSection.Log -> 2
    else -> 1
}
