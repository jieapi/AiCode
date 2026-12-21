package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginBackupRef
import com.aicode.feature.plugin.domain.PluginCompletionRef
import com.aicode.feature.plugin.domain.PluginContributionRef
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginExecutionBackendRef
import com.aicode.feature.plugin.domain.PluginExternalSessionRef
import com.aicode.feature.plugin.domain.PluginHookRef
import com.aicode.feature.plugin.domain.PluginLanguageRef
import com.aicode.feature.plugin.domain.PluginLanguageServerRef
import com.aicode.feature.plugin.domain.PluginMcpRef
import com.aicode.feature.plugin.domain.PluginModelAccessRef
import com.aicode.feature.plugin.domain.PluginDashboardRef
import com.aicode.feature.plugin.domain.PluginOverlayRef
import com.aicode.feature.plugin.domain.PluginShizukuRef
import com.aicode.feature.plugin.domain.PluginToolRef
import com.aicode.feature.plugin.domain.PluginUiEntryRef
import com.aicode.core.plugin.PluginUiSlots
import com.aicode.feature.plugin.domain.PluginWorkspaceToolRef
import com.aicode.feature.plugin.domain.PluginWorkflowRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

private val CONTRIBUTION_KEYS = setOf("id", "file")
private val CONTRIBUTES_KEYS = setOf(
    "themes", "skills", "agents", "languages", "completions", "languageServers",
    "workspaceTools", "uiEntries", "dashboards", "tools", "hooks", "mcp", "executionBackends",
    "workflows", "sessions", "shizuku", "overlay", "backup", "modelAccess", "configPage"
)
private const val MAX_THEMES = 8

internal class Contributes(
    val skills: List<PluginContributionRef>,
    val agents: List<PluginContributionRef>,
    val languages: List<PluginLanguageRef>,
    val completions: List<PluginCompletionRef>,
    val languageServers: List<PluginLanguageServerRef>,
    val workspaceTools: List<PluginWorkspaceToolRef>,
    val uiEntries: List<PluginUiEntryRef>,
    val dashboards: List<PluginDashboardRef>,
    val tools: List<PluginToolRef>,
    val hooks: List<PluginHookRef>,
    val mcp: List<PluginMcpRef>,
    val executionBackends: List<PluginExecutionBackendRef>,
    val workflows: List<PluginWorkflowRef>,
    val sessions: List<PluginExternalSessionRef>,
    val shizuku: PluginShizukuRef?,
    val overlay: PluginOverlayRef?,
    val backup: PluginBackupRef?,
    val modelAccess: PluginModelAccessRef?,
    val themes: List<PluginContributionRef>,
    val configPage: String?
)

internal class ContributesManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    private val toolsParser = ToolsManifestParser(ctx)

    private val hooksParser = HooksAndPermissionsManifestParser(ctx)

    private val executionBackendsParser = ExecutionBackendsManifestParser(ctx)

    private val workflowsParser = WorkflowsAndSessionsManifestParser(ctx)

    private val uiEntriesParser = UiEntriesManifestParser(ctx)

    private val dashboardsParser = DashboardsManifestParser(ctx)

    private val overlayParser = OverlayManifestParser(ctx)



    fun readContributes(obj: JsonObject): Contributes? {
        val raw = obj["contributes"] ?: return null.also { missing("contributes") }
        val contributes = raw as? JsonObject ?: return null.also { invalid("contributes") }
        var ok = true
        var hasUnknownContribution = false
        if ("themes" in contributes) {
            listOf("runtime", "configPage").filter { it in obj }.forEach {
                invalid(it)
                ok = false
            }
            contributes.keys.filter { it != "themes" && it in CONTRIBUTES_KEYS }.forEach {
                err(PluginErrorCode.UNSUPPORTED_CONTRIBUTION, "contributes.$it")
                ok = false
            }
            if (!ok) return null
        }
        contributes.keys.filter { it !in CONTRIBUTES_KEYS }.forEach { hasUnknownContribution = true }
        val skills = readContributionList(contributes["skills"], "contributes.skills") ?: run { ok = false; emptyList() }
        val agents = readContributionList(contributes["agents"], "contributes.agents") ?: run { ok = false; emptyList() }
        val languages = readLanguages(contributes["languages"], "contributes.languages")
            ?: run { ok = false; emptyList() }
        val completions = readCompletions(contributes["completions"], "contributes.completions")
            ?: run { ok = false; emptyList() }
        val languageServers = readLanguageServers(contributes["languageServers"], "contributes.languageServers")
            ?: run { ok = false; emptyList() }
        val workspaceTools = toolsParser.readWorkspaceTools(contributes["workspaceTools"], "contributes.workspaceTools") ?: run { ok = false; emptyList() }
        val uiEntries = uiEntriesParser.readUiEntries(contributes["uiEntries"], "contributes.uiEntries")
            ?: run { ok = false; emptyList() }
        val dashboards = dashboardsParser.readDashboards(contributes["dashboards"], "contributes.dashboards")
            ?: run { ok = false; emptyList() }
        val tools = toolsParser.readTools(contributes["tools"], "contributes.tools") ?: run { ok = false; emptyList() }
        val hooks = hooksParser.readHooks(contributes["hooks"], "contributes.hooks") ?: run { ok = false; emptyList() }
        val mcpRefs = readContributionList(contributes["mcp"], "contributes.mcp", extension = ".json")
            ?: run { ok = false; emptyList() }
        val mcp = mcpRefs.map { PluginMcpRef(it.id, it.file) }
        val executionBackends = executionBackendsParser.readExecutionBackends(contributes["executionBackends"], "contributes.executionBackends")
            ?: run { ok = false; emptyList() }
        val workflows = workflowsParser.readWorkflows(contributes["workflows"], "contributes.workflows")
            ?: run { ok = false; emptyList() }
        val sessions = workflowsParser.readSessions(contributes["sessions"], "contributes.sessions")
            ?: run { ok = false; emptyList() }
        val shizuku = hooksParser.readShizuku(contributes["shizuku"], "contributes.shizuku")
            ?: run {
                if (contributes["shizuku"] != null) ok = false
                null
            }
        val overlay = overlayParser.readOverlay(contributes["overlay"], "contributes.overlay")
            ?: run {
                if (contributes["overlay"] != null) ok = false
                null
            }
        val backup = hooksParser.readBackup(contributes["backup"], "contributes.backup")
            ?: run {
                if (contributes["backup"] != null) ok = false
                null
            }
        val modelAccess = hooksParser.readModelAccess(contributes["modelAccess"], "contributes.modelAccess")
            ?: run {
                if (contributes["modelAccess"] != null) ok = false
                null
            }
        if (hooks.any { it.event in HookEventSpec.BACKUP_EVENTS } && backup == null) {
            missing("contributes.backup")
            ok = false
        }
        if (uiEntries.any { it.slot == PluginUiSlots.BACKUP_DATA }) {
            if (backup == null) {
                missing("contributes.backup")
                ok = false
            }
            if (hooks.none { it.event == HookEventSpec.BACKUP_EXPORT_BEFORE.event }) {
                missing("contributes.hooks")
                ok = false
            }
        }
        val configPage = readConfigPage(contributes["configPage"], "contributes.configPage")
        val themes = readContributionList(contributes["themes"], "contributes.themes", ".json", 1..MAX_THEMES)
            ?: run { ok = false; emptyList() }
        if (ok && !hasUnknownContribution && themes.isEmpty() && skills.isEmpty() && agents.isEmpty() && languages.isEmpty() && completions.isEmpty() &&
            languageServers.isEmpty() && workspaceTools.isEmpty() && uiEntries.isEmpty() &&
            dashboards.isEmpty() &&
            tools.isEmpty() && hooks.isEmpty() && mcp.isEmpty() &&
            executionBackends.isEmpty() && workflows.isEmpty() && sessions.isEmpty() &&
            shizuku == null && overlay == null &&
            backup == null && modelAccess == null && configPage == null
        ) {
            invalid("contributes")
            ok = false
        }
        return if (ok) Contributes(
            skills, agents, languages, completions, languageServers, workspaceTools, uiEntries, dashboards, tools, hooks, mcp,
            executionBackends, workflows, sessions, shizuku, overlay, backup, modelAccess, themes, configPage
        ) else null
    }

    fun readConfigPage(raw: JsonElement?, path: String): String? {
        if (raw == null) return null
        val value = raw.stringOrNull() ?: return null.also { invalid(path) }
        if (value.isBlank() || !isSafeRelativePath(value)) return null.also { invalid(path) }
        val lower = value.lowercase()
        if (!lower.endsWith(".html") && !lower.endsWith(".htm")) return null.also { invalid(path) }
        return value
    }

    /** 缺省视为空列表；每项声明合法 scope 与包内 grammar，扩展名/文件名至少有一个。 */
    private fun readLanguages(raw: JsonElement?, path: String): List<PluginLanguageRef>? =
        ctx.languageContributions.readLanguages(raw, path)

    /**
     * `contributes.completions`：每项指定一份包内 JSON 词表，并按扩展名 / 文件名匹配文件。
     * 词表不绑定 grammar，插件也可以给内置语言补充候选。
     */
    private fun readCompletions(raw: JsonElement?, path: String): List<PluginCompletionRef>? =
        ctx.languageContributions.readCompletions(raw, path)

    /**
     * `contributes.languageServers`：纯声明式本地 LSP server，不需要 runtime。
     * 命令只接受容器 PATH 中的简单可执行名与不含路径的 argv，避免借清单启动包内文件。
     */
    private fun readLanguageServers(raw: JsonElement?, path: String): List<PluginLanguageServerRef>? =
        ctx.languageContributions.readLanguageServers(raw, path)

    /** 缺省视为空列表；存在但格式不合法返回 null。 */
    private fun readContributionList(
        raw: JsonElement?,
        path: String,
        extension: String = ".md",
        size: IntRange = 0..MAX_IDS_PER_TYPE
    ): List<PluginContributionRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size !in size) return null.also { invalid(path) }
        val result = mutableListOf<PluginContributionRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            val id = item["id"]?.stringOrNull()?.takeIf { LOCAL_ID.matches(it) }
            val file = item["file"]?.stringOrNull()
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (file == null || !isSafeRelativePath(file) || !file.endsWith(extension, ignoreCase = true)) {
                invalid("$itemPath.file")
                ok = false
            }
            if (id != null && file != null && ok) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginContributionRef(id, file)
                }
            }
        }
        return if (ok) result else null
    }
}
