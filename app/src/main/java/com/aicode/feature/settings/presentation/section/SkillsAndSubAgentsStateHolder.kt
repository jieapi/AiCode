package com.aicode.feature.settings.presentation.section

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ConnectionState
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.agent.domain.skill.SkillConfigRepository
import com.aicode.feature.agent.domain.skill.SkillForm
import com.aicode.feature.agent.domain.skill.SkillImportError
import com.aicode.feature.agent.domain.skill.SkillImportReport
import com.aicode.feature.agent.domain.skill.SkillRepository
import com.aicode.feature.agent.domain.skill.SkillScope
import com.aicode.feature.agent.domain.subagent.AgentDefinitionConfigRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionForm
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionScope
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.settings.presentation.SkillImportState
import com.aicode.feature.settings.presentation.SkillSaveState
import com.aicode.feature.settings.presentation.SkillUiEntry
import com.aicode.feature.settings.presentation.SubAgentSaveState
import com.aicode.feature.settings.presentation.SubAgentUiEntry
import com.aicode.feature.workspace.domain.RemoteAgentConfigIdentityChangedException
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SkillsAndSubAgentsStateHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val skillRepository: SkillRepository,
    private val skillConfigRepository: SkillConfigRepository,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val agentDefinitionConfigRepository: AgentDefinitionConfigRepository,
    private val toolRegistry: ToolRegistry,
    private val executionBackendRegistry: ExecutionBackendRegistry,
    private val remoteSshConnection: RemoteSshConnection
) : SectionStateHolder() {
    private companion object {
        /** 技能文件导入接受的扩展名（小写，不含点）。 */
        val MARKDOWN_EXTENSIONS = setOf("md", "markdown", "txt")

        /** 技能压缩包导入接受的扩展名（小写，不含点）。 */
        val ZIP_EXTENSIONS = setOf("zip")
    }

    private val connectionState: StateFlow<ConnectionState> = remoteSshConnection.connectionState

    private val _skills = MutableStateFlow<List<SkillUiEntry>>(emptyList())
    val skills: StateFlow<List<SkillUiEntry>> = _skills.asStateFlow()

    private val _skillSaveState = MutableStateFlow<SkillSaveState>(SkillSaveState.Idle)
    val skillSaveState: StateFlow<SkillSaveState> = _skillSaveState.asStateFlow()

    private val _skillImportState = MutableStateFlow<SkillImportState>(SkillImportState.Idle)
    val skillImportState: StateFlow<SkillImportState> = _skillImportState.asStateFlow()

    /**
     * 正在删除的技能名集合（空集合表示没有删除在进行）。
     * 用集合而非单个名字：批量删除时逐条删除、逐条移除，UI 可据此显示进度并保持弹窗转圈。
     */
    private val _skillDeleting = MutableStateFlow<Set<String>>(emptySet())
    val skillDeleting: StateFlow<Set<String>> = _skillDeleting.asStateFlow()

    private val _subAgents = MutableStateFlow<List<SubAgentUiEntry>>(emptyList())
    val subAgents: StateFlow<List<SubAgentUiEntry>> = _subAgents.asStateFlow()

    private val _subAgentSaveState = MutableStateFlow<SubAgentSaveState>(SubAgentSaveState.Idle)
    val subAgentSaveState: StateFlow<SubAgentSaveState> = _subAgentSaveState.asStateFlow()

    /** 正在删除的子代理名集合（空集合表示没有删除在进行，语义同 [skillDeleting]）。 */
    private val _subAgentDeleting = MutableStateFlow<Set<String>>(emptySet())
    val subAgentDeleting: StateFlow<Set<String>> = _subAgentDeleting.asStateFlow()

    override fun onAttached() {
        viewModelScope.launch {
            skillConfigRepository.changes.collectLatest {
                refreshSkills()
            }
        }

        viewModelScope.launch {
            agentDefinitionConfigRepository.changes.collectLatest {
                refreshSubAgents()
            }
        }

        viewModelScope.launch {
            refreshSkills()
        }

        viewModelScope.launch {
            combine(
                executionBackendRegistry.activeBackend,
                connectionState
            ) { backend, state ->
                Triple(
                    backend,
                    state.takeIf { backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID },
                    backend.environmentCacheKey()
                )
            }
                .distinctUntilChanged { old, new ->
                    old.first === new.first &&
                        old.first.id == new.first.id &&
                        old.first.instanceId == new.first.instanceId &&
                        old.second == new.second &&
                        old.third == new.third
                }
                .collectLatest { (backend, state, _) ->
                    if (backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID &&
                        state != ConnectionState.CONNECTED
                    ) {
                        _skills.value = emptyList()
                        _subAgents.value = emptyList()
                        return@collectLatest
                    }
                    refreshSkillsNow()
                    refreshSubAgentsNow()
                }
        }
    }

    /** 重新扫描技能（进入设置页 / 启停切换后调用，反映磁盘上增删改）。 */
    fun refreshSkills() {
        viewModelScope.launch { refreshSkillsNow() }
    }

    private suspend fun refreshSkillsNow() {
        val backend = executionBackendRegistry.currentBackend()
        val refreshed = try {
            withContext(Dispatchers.IO) {
                skillRepository.refreshDirectoryCache()
                val disabled = skillRepository.disabledNames()
                skillRepository.listAllSkills().map { entry ->
                    SkillUiEntry(
                        name = entry.skill.name,
                        description = entry.skill.description,
                        scope = entry.scope,
                        disabled = entry.skill.name.lowercase() in disabled,
                        instructions = entry.skill.instructions,
                        requiredTools = entry.skill.requiredTools
                    )
                }
            }
        } catch (error: java.io.IOException) {
            if (error is java.io.InterruptedIOException) throw error
            if (isTransientRemoteConfigError(error)) {
                FileLogger.d("Settings", "技能清单等待 SSH 就绪")
            } else {
                FileLogger.w("Settings", "技能清单读取失败", error)
            }
            emptyList()
        }
        if (executionBackendRegistry.currentBackend() !== backend) return
        if (backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID &&
            connectionState.value != ConnectionState.CONNECTED
        ) return
        _skills.value = refreshed
    }

    /** 切换技能的启用/禁用状态（写入对应作用域的 skills.json）。 */
    fun setSkillEnabled(name: String, enabled: Boolean, scope: SkillScope) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { skillRepository.setSkillDisabled(name, !enabled, scope) }
            refreshSkills()
        }
    }

    /** 批量启用 / 停用技能（列表多选批量操作）：一次 IO 写完后只刷新一次列表。 */
    fun setSkillsEnabled(targets: List<Pair<String, SkillScope>>, enabled: Boolean) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                targets.forEach { (name, scope) -> skillRepository.setSkillDisabled(name, !enabled, scope) }
            }
            refreshSkills()
        }
    }

    /**
     * 删除指定作用域的技能（删除其目录，不可恢复），完成后刷新列表。
     * 删除本体在 IO 线程跑（远程模式经 SFTP 递归删，不能在主线程）；期间 [skillDeleting] 置名供 UI 转圈。
     */
    fun deleteSkill(name: String, scope: SkillScope) = deleteSkills(listOf(name to scope))

    /**
     * 批量删除技能（列表多选批量操作）。逐条串行删除，每删完一条从 [skillDeleting] 集合里移出；
     * 远程模式下 SFTP 递归删除较慢，串行可避免把连接压满，界面也能看出删到哪了。
     */
    fun deleteSkills(targets: List<Pair<String, SkillScope>>) {
        if (targets.isEmpty() || _skillDeleting.value.isNotEmpty()) return
        _skillDeleting.value = targets.map { it.first }.toSet()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    targets.forEach { (name, scope) ->
                        skillRepository.deleteSkill(name, scope)
                        _skillDeleting.value = _skillDeleting.value - name
                    }
                }
                refreshSkills()
            } finally {
                _skillDeleting.value = emptySet()
            }
        }
    }

    /**
     * 保存技能。[originalName] 为编辑前的名称，新建时为 null；
     * 结果转成 [skillSaveState]，编辑页据此退回列表或就地报错。
     */
    fun saveSkill(form: SkillForm, scope: SkillScope, originalName: String? = null) {
        if (_skillSaveState.value is SkillSaveState.Saving) return
        _skillSaveState.value = SkillSaveState.Saving
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                skillRepository.save(form, scope, originalName)
            }
            _skillSaveState.value = if (error == null) {
                SkillSaveState.Saved
            } else {
                SkillSaveState.Failed(error)
            }
            if (error == null) refreshSkills()
        }
    }

    fun clearSkillSaveState() {
        _skillSaveState.value = SkillSaveState.Idle
    }

    /**
     * 从所选 Markdown 文件导入技能：读取文本并写入指定作用域。
     * 扩展名不在白名单内直接报「类型不支持」，不落盘。
     */
    fun importSkillFromMarkdown(uri: Uri, scope: SkillScope) {
        if (_skillImportState.value is SkillImportState.Running) return
        _skillImportState.value = SkillImportState.Running
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val name = queryDisplayName(uri)
                if (!name.hasExtension(MARKDOWN_EXTENSIONS)) {
                    SkillImportReport(emptyList(), fatal = SkillImportError.UNSUPPORTED_FILE)
                } else {
                    runCatching {
                        val text = context.contentResolver.openInputStream(uri)
                            ?.bufferedReader()?.use { it.readText() }
                            ?: throw java.io.IOException("openInputStream returned null")
                        skillRepository.importMarkdown(text, name.substringBeforeLast('.'), scope)
                    }.getOrElse { SkillImportReport(emptyList(), fatal = SkillImportError.IO_FAILED) }
                }
            }
            finishSkillImport(report)
        }
    }

    /** 从所选 zip 压缩包导入技能（可含多个技能），写入指定作用域。 */
    fun importSkillsFromZip(uri: Uri, scope: SkillScope) {
        if (_skillImportState.value is SkillImportState.Running) return
        _skillImportState.value = SkillImportState.Running
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                val name = queryDisplayName(uri)
                if (!name.hasExtension(ZIP_EXTENSIONS)) {
                    SkillImportReport(emptyList(), fatal = SkillImportError.UNSUPPORTED_FILE)
                } else {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            skillRepository.importZip(input, name.substringBeforeLast('.'), scope)
                        } ?: throw java.io.IOException("openInputStream returned null")
                    }.getOrElse { SkillImportReport(emptyList(), fatal = SkillImportError.INVALID_ARCHIVE) }
                }
            }
            finishSkillImport(report)
        }
    }

    private suspend fun finishSkillImport(report: SkillImportReport) {
        _skillImportState.value = SkillImportState.Done(report)
        if (report.imported.isNotEmpty()) refreshSkills()
    }

    fun clearSkillImportState() {
        _skillImportState.value = SkillImportState.Idle
    }

    /** 查询所选文件的显示名（含扩展名）；取不到时回退到 URI 末段。 */
    private fun queryDisplayName(uri: Uri): String {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return queried ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty()
    }

    /** 重新扫描子代理定义（进入设置页 / 删除后调用，反映盘上增删改）。 */
    fun refreshSubAgents() {
        viewModelScope.launch { refreshSubAgentsNow() }
    }

    private suspend fun refreshSubAgentsNow() {
        val backend = executionBackendRegistry.currentBackend()
        val refreshed = try {
            withContext(Dispatchers.IO) {
                agentDefinitionRepository.refreshDirectoryCache()
                val disabled = agentDefinitionRepository.disabledNames()
                agentDefinitionRepository.listAll().map { entry ->
                    SubAgentUiEntry(
                        name = entry.definition.name,
                        description = entry.definition.description,
                        scope = entry.scope,
                        disabled = entry.definition.name.lowercase() in disabled,
                        providerId = entry.definition.providerId,
                        model = entry.definition.model,
                        reasoningEffort = entry.definition.reasoningEffort,
                        mode = entry.definition.mode,
                        allowedTools = entry.definition.allowedTools,
                        disallowedTools = entry.definition.disallowedTools,
                        inject = entry.definition.inject,
                        prompt = entry.definition.prompt,
                        filePath = entry.definition.filePath
                    )
                }
            }
        } catch (error: java.io.IOException) {
            if (error is java.io.InterruptedIOException) throw error
            if (isTransientRemoteConfigError(error)) {
                FileLogger.d("Settings", "子代理清单等待 SSH 就绪")
            } else {
                FileLogger.w("Settings", "子代理清单读取失败", error)
            }
            emptyList()
        }
        if (executionBackendRegistry.currentBackend() !== backend) return
        if (backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID &&
            connectionState.value != ConnectionState.CONNECTED
        ) return
        _subAgents.value = refreshed
    }

    /** 切换子代理启用/禁用（写入对应作用域的 agents.json）；禁用后不再进主代理的可派发清单。 */
    fun setSubAgentEnabled(name: String, enabled: Boolean, scope: AgentDefinitionScope) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { agentDefinitionRepository.setDisabled(name, !enabled, scope) }
            refreshSubAgents()
        }
    }

    /** 批量启用 / 停用子代理（列表多选批量操作）：一次 IO 写完后只刷新一次列表。 */
    fun setSubAgentsEnabled(targets: List<Pair<String, AgentDefinitionScope>>, enabled: Boolean) {
        if (targets.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                targets.forEach { (name, scope) -> agentDefinitionRepository.setDisabled(name, !enabled, scope) }
            }
            refreshSubAgents()
        }
    }

    /**
     * 保存子代理定义。[originalName] 为编辑前的名称，新建时为 null；
     * 结果转成 [subAgentSaveState]，编辑页据此退回列表或就地报错。
     */
    fun saveSubAgent(
        form: AgentDefinitionForm,
        scope: AgentDefinitionScope,
        originalName: String? = null
    ) {
        if (_subAgentSaveState.value is SubAgentSaveState.Saving) return
        _subAgentSaveState.value = SubAgentSaveState.Saving
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                agentDefinitionRepository.save(form, scope, originalName)
            }
            _subAgentSaveState.value = if (error == null) {
                SubAgentSaveState.Saved
            } else {
                SubAgentSaveState.Failed(error)
            }
            if (error == null) refreshSubAgents()
        }
    }

    fun clearSubAgentSaveState() {
        _subAgentSaveState.value = SubAgentSaveState.Idle
    }

    /** 当前已注册的全部工具名（含 MCP 动态工具），供编辑页勾选工具白名单与黑名单。 */
    fun availableToolNames(): List<String> = toolRegistry.getAvailableTools().map { it.name }

    /** 删除指定作用域的子代理定义文件（不可恢复），随后立即刷新列表。 */
    fun deleteSubAgent(name: String, scope: AgentDefinitionScope) = deleteSubAgents(listOf(name to scope))

    /**
     * 批量删除子代理（列表多选批量操作）。语义同 [deleteSkills]：串行删、逐条报进度。
     */
    fun deleteSubAgents(targets: List<Pair<String, AgentDefinitionScope>>) {
        if (targets.isEmpty() || _subAgentDeleting.value.isNotEmpty()) return
        _subAgentDeleting.value = targets.map { it.first }.toSet()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    targets.forEach { (name, scope) ->
                        agentDefinitionRepository.delete(name, scope)
                        _subAgentDeleting.value = _subAgentDeleting.value - name
                    }
                }
                refreshSubAgents()
            } finally {
                _subAgentDeleting.value = emptySet()
            }
        }
    }
}

/**
 * 远程模式下技能/子代理清单的“暂不可用”是否属于瞬态：
 * - 刚启动/刚切换模式时 SSH 配置或主目录尚未就绪（异常文案标识）；
 * - 读取过程中连接身份变化（刚好连上或重连，见 [RemoteAgentConfigIdentityChangedException]）。
 * 这两类后续会被连接就绪/文件变更监听重扫补齐，不应按故障打 WARN。
 */
private fun isTransientRemoteConfigError(error: java.io.IOException): Boolean =
    error is RemoteAgentConfigIdentityChangedException ||
        error.message == "SSH configuration unavailable" ||
        error.message == "SSH home unavailable"

/** 文件名的扩展名（小写，不含点）是否在 [exts] 白名单内。 */
private fun String.hasExtension(exts: Set<String>): Boolean {
    val dot = lastIndexOf('.')
    if (dot < 0 || dot == length - 1) return false
    return substring(dot + 1).lowercase() in exts
}
