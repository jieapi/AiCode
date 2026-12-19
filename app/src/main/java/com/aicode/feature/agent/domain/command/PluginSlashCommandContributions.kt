package com.aicode.feature.agent.domain.command

import kotlinx.coroutines.flow.Flow

/**
 * 插件对斜杠命令的贡献变化通知：插件提供的技能以命令形式出现在 `/` 菜单里，
 * 插件集合变化时重新扫描技能清单；技能正文本身仍经 SkillRepository 读取。
 */
interface PluginSlashCommandContributions {

    /** 收集时先发出一次当前状态，之后插件集合每次变化再发出。 */
    val changes: Flow<Unit>
}
