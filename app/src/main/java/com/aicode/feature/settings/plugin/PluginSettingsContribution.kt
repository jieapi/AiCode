package com.aicode.feature.settings.plugin

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.aicode.core.plugin.LocalizedText
import com.aicode.core.plugin.PluginPage
import com.aicode.feature.plugin.domain.InstalledPlugin
import kotlinx.coroutines.flow.StateFlow

/** 设置页可见的开发项目摘要：只带身份与标题，完整项目数据由插件侧按 dirName 回查。 */
data class PluginDevProjectRef(
    val dirName: String,
    val name: LocalizedText?
)

/** 设置页可见的商店条目摘要：按来源 ID 与插件 ID 回查。 */
data class PluginStoreItemRef(
    val sourceId: String,
    val pluginId: String,
    val name: LocalizedText?
)

/**
 * 插件 feature 向设置页提供的 UI 贡献入口，实现由插件侧经 Hilt 绑定。
 *
 * 不放在 presentation 包下：插件侧实现必须引用这个端口，放进去会被 ArchitectureRulesTest 的 R4
 * 算成「引用其他 feature 的 presentation」。
 */
interface PluginSettingsContribution {
    /** 绑定当前导航目标下插件 ViewModel 的控制器；设置页各处共用同一实例。 */
    @Composable
    fun rememberController(): PluginSettingsController
}

/** 设置页用得到的插件状态、操作与 Composable 入口；设置页不接触插件内部 ViewModel 与页面类型。 */
interface PluginSettingsController {
    val plugins: StateFlow<List<InstalledPlugin>>
    val loaded: StateFlow<Boolean>
    val backupGrantedPluginIds: StateFlow<Set<String>>

    @Composable
    fun devProjects(): List<PluginDevProjectRef>

    fun import(uri: Uri)

    fun uninstall(id: String)

    /** 重新读取已登记的开发插件并重启其运行时。 */
    fun reloadDevelopment(dirName: String)

    fun displayName(plugin: InstalledPlugin, languageTag: String): String

    @Composable
    fun RuntimeStatusAction()

    @Composable
    fun PageHost(page: PluginPage, onClose: () -> Unit, modifier: Modifier)

    @Composable
    fun ImportHost()

    /** 「添加插件」弹层：本地导入经 [onImportFile] 拉起文件选择器，其余原因关闭时回调 [onDismiss]。 */
    @Composable
    fun AddSheet(onImportFile: () -> Unit, onDismiss: () -> Unit)

    /** 关闭时插件侧先把弹层里的输入落盘，再回调 [onDismiss]。 */
    @Composable
    fun SettingsSheet(onDismiss: () -> Unit)

    @Composable
    fun Section(
        onOpenDevDetail: (PluginDevProjectRef) -> Unit,
        onOpenDetail: (InstalledPlugin) -> Unit,
        onOpenStoreDetail: (PluginStoreItemRef) -> Unit
    )

    @Composable
    fun DetailSection(plugin: InstalledPlugin, onClosePage: () -> Unit)

    @Composable
    fun StoreDetailSection(item: PluginStoreItemRef)

    @Composable
    fun DevDetailSection(project: PluginDevProjectRef)

    @Composable
    fun PrewarmLastPage(loaded: Boolean, pages: List<PluginPage>)
}
