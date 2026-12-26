package com.aicode.feature.plugin.data.index

/** 官方插件判定只看插件源码仓库是否归属 AiCode 官方 GitHub 账号/组织。 */
object PluginOfficialRepositories {
    val GITHUB_OWNERS = setOf("jieapi")

    fun ownerOf(repository: String): String? = parseGitHubRepository(repository)?.first?.lowercase()

    fun isOfficial(repository: String): Boolean = ownerOf(repository) in GITHUB_OWNERS
}
