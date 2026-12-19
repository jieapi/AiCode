package com.aicode.feature.agent.domain.skill

/**
 * 插件等外部贡献的技能来源：生效技能照常注入提示词，全部技能（含未生效）供设置页展示。
 */
interface SkillContributionSource : SkillSource {

    /** 该来源提供的全部技能，不论是否生效，供设置页全量展示。 */
    fun listAllSkills(): List<Skill>
}
