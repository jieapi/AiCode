package com.aicode.feature.plugin.presentation

import com.aicode.feature.plugin.data.index.PluginReleaseAsset
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginPreview

/** 导入插件包的界面状态。 */
sealed interface PluginImportState {
    data object Idle : PluginImportState

    data object Reading : PluginImportState

    /**
     * 包已通过校验，等待使用者确认。
     */
    data class Preview(
        val preview: PluginPreview,
        val installing: Boolean = false,
        val error: PluginError? = null,
        /** 在线安装的来源；本地导入保持默认 local。 */
        val origin: PluginInstallOrigin = PluginInstallOrigin(),
        /** 非官方在线安装需要使用者手动输入该插件的源码仓库地址。 */
        val expectedRepository: String? = null,
        /** 展示用来源名称，例如「AiCode Plugins」。 */
        val sourceLabel: String? = null,
        /** 来源是否在宿主官方白名单内；只有它为 true 时跳过手输仓库。 */
        val officialSource: Boolean = false,
        /** 官方商店插件通过包校验后自动安装。 */
        val installImmediately: Boolean = false
    ) : PluginImportState

    /**
     * 校验或登记失败；[devProject] 为 true 时表示是「开发中」里打开开关或重载失败，对话框标题相应不同。
     */
    data class Failed(val errors: List<PluginError>, val devProject: Boolean = false) : PluginImportState
}

/** 「添加插件」里按仓库地址查找可安装插件包的进度。 */
sealed interface PluginRepositoryResolveState {
    data object Idle : PluginRepositoryResolveState

    data object Resolving : PluginRepositoryResolveState

    /** 仓库里发布了多个插件包，等待使用者选择；选定后进入下载与预览。 */
    data class Choose(
        val repository: String,
        val assets: List<PluginReleaseAsset>
    ) : PluginRepositoryResolveState

    data class Failed(val error: PluginError) : PluginRepositoryResolveState
}

/**
 * 同 ID 替换时来源是否变化：索引来源、源码仓库或官方标记任一不同，
 * 以及本地导入与在线来源互换，都算换了来源。
 */
internal fun installSourceChanged(preview: PluginPreview, origin: PluginInstallOrigin): Boolean {
    if (preview.installedVersion == null) return false
    val installedFromIndex = preview.installedSourceId != null
    val installFromIndex = origin.kind == PluginInstallOrigin.KIND_INDEX
    return installedFromIndex != installFromIndex ||
        preview.installedSourceId != origin.sourceId ||
        preview.installedRepository != origin.repository ||
        (preview.installedOfficial ?: false) != origin.official
}
