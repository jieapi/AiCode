package com.aicode.core.plugin

/** 插件页可挂载的宿主槽位。插件只能取这里的值，不能自定义插入位置，避免第三方入口打乱宿主布局；新增槽位属于宿主插件 API 变更。 */
object PluginUiSlots {
    const val SETTINGS_GENERAL = "settings.general"
    const val SETTINGS_AI = "settings.ai"
    const val SETTINGS_ENVIRONMENT = "settings.environment"
    const val SETTINGS_PERMISSIONS = "settings.permissions"
    const val SETTINGS_DATA = "settings.data"
    const val SETTINGS_HELP = "settings.help"

    /** 侧栏底部、浏览器与设置之上。 */
    const val DRAWER_FOOTER = "drawer.footer"

    /** 聊天顶栏「更多」菜单底部。 */
    const val CHAT_HEADER_MENU = "chat.header.menu"

    /** 聊天输入框底部工具栏（附件按钮左侧）：只接受动作入口，以图标按钮呈现；handler 可返回卡片由宿主弹层渲染。 */
    const val CHAT_INPUT_TOOLBAR = "chat.input.toolbar"

    /** 聊天空态建议区。 */
    const val CHAT_WELCOME = "chat.welcome"

    /** 会话长按菜单。 */
    const val CHAT_SESSION_MENU = "chat.session.menu"

    /** 文件树文件/目录长按菜单。 */
    const val FILES_TREE_MENU = "files.tree.menu"

    /** 代码编辑器选中文本后的浮动菜单。 */
    const val EDITOR_SELECTION_MENU = "editor.selection.menu"

    /** 备份页「选择导出数据」组末尾，用于插件提供额外数据选项。 */
    const val BACKUP_DATA = "backup.data"

    val ALL = setOf(
        SETTINGS_GENERAL, SETTINGS_AI, SETTINGS_ENVIRONMENT, SETTINGS_PERMISSIONS, SETTINGS_DATA, SETTINGS_HELP,
        DRAWER_FOOTER, CHAT_HEADER_MENU, CHAT_INPUT_TOOLBAR, CHAT_WELCOME, CHAT_SESSION_MENU, FILES_TREE_MENU, EDITOR_SELECTION_MENU,
        BACKUP_DATA
    )

    /** 这些槽位只接受动作入口，不提供页面或提示词。 */
    val ACTION_ONLY = setOf(FILES_TREE_MENU, EDITOR_SELECTION_MENU, CHAT_INPUT_TOOLBAR)

    /** 这些槽位只接受数据选项：没有页面、没有 handler，由宿主渲染开关。 */
    val DATA_ONLY = setOf(BACKUP_DATA)

    /** 单插件在每个槽位可声明的入口数；超出在安装时拒绝，避免一个插件挤满列表。 */
    const val MAX_ENTRIES_PER_PLUGIN = 2

    /** 设置页槽位：只接受页面入口，交互型入口在聊天上下文里使用。 */
    fun isSettingsSlot(slot: String): Boolean = slot.startsWith("settings.")
}

/** 槽位入口的三种形态：HTML 页面、调用插件 runtime 的动作，或宿主渲染的数据选项。 */
enum class PluginUiEntryKind { PAGE, ACTION, DATA }

/** `uiEntries[].when` 的文件过滤条件；目前只用于编辑器选区菜单。 */
data class PluginUiEntryWhenRef(
    val extensions: List<String> = emptyList(),
    val filenames: List<String> = emptyList()
)
