package com.aicode.feature.terminal.domain

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.agent.domain.tool.explorer.shellQuote
import com.aicode.feature.settings.data.repository.ExecutionMode
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.execution.domain.RunState
import com.aicode.feature.execution.domain.TAIL_LINES
import com.aicode.feature.execution.domain.takeTailLines
import com.aicode.feature.execution.domain.TabFinishedEvent
import com.aicode.feature.execution.domain.TabInfo
import com.aicode.feature.execution.domain.TerminalTabStatus

private const val TAG = "RemoteTerminalSessionManager"
private const val TRANSCRIPT_ROWS = 2000
private const val DEFAULT_COLUMNS = 80
private const val DEFAULT_ROWS = 24
private const val OUTPUT_CHANNEL_CAPACITY = 64
private const val EXIT_MARKER_PREFIX = "[command exited: "
private const val EXIT_MARKER_POLL_MS = 1_000L
private const val EXIT_MARKER_GRACE_MS = 1_500L

/**
 * 构造 SSH shell 启动后要写入的首行脚本：先继承 Git 凭据环境，再 cd 到调用时固定的工作区路径。
 * cd 失败必须 `exit 1`，不允许回退到共享的 ~/workspace，也不运行后续命令。
 */
internal fun buildRemoteShellInit(
    workspacePath: String,
    command: String?,
    environmentPrefix: String,
    notify: Boolean,
    exitOnFinish: Boolean
): String {
    val env = environmentPrefix.trimEnd()
    val prefix = when {
        env.isEmpty() -> ""
        env.endsWith(";") -> "$env "
        else -> "$env; "
    }
    val cd = "cd ${shellQuote(workspacePath)} || exit 1"
    if (command == null) return prefix + cd + "\n"
    val after = if (notify || exitOnFinish) "exit \$ec" else "exec /bin/sh"
    return prefix + cd + "; " + command +
        "; ec=\$?; echo \"$EXIT_MARKER_PREFIX\$ec]\"; " + after + "\n"
}

/**
 * 远程 SSH 终端会话管理器：用 sshj shell channel 驱动 [TerminalSession]（接 [SshShellBackend]），
 * 与本地 [TerminalSessionManager]（fork PTY 进程）共用同一套 UI/工具接口。
 *
 * 生命周期、tab 管理、事件流与本地版对齐；区别仅在 backend。
 */
@Singleton
class RemoteTerminalSessionManager @Inject constructor(
    private val connection: RemoteSshConnection,
    private val modeHolder: ExecutionModeHolder,
    private val workspaceRepository: WorkspaceRepository,
    @param:ApplicationContext private val context: Context
) : TerminalSessionProvider {

    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    val tabs: StateFlow<List<TerminalTab>> = _tabs.asStateFlow()

    private val _activeTabIds = MutableStateFlow<Map<String, String?>>(emptyMap())
    /** 每个工作区各自的 active 标签（按 WorkspaceRef.stableKey 隔离）。 */
    val activeTabIds: StateFlow<Map<String, String?>> = _activeTabIds.asStateFlow()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val _tabFinishedEvents = MutableSharedFlow<TabFinishedEvent>(extraBufferCapacity = 16)
    override val tabFinishedEvents: SharedFlow<TabFinishedEvent> = _tabFinishedEvents.asSharedFlow()

    private val idCounter = AtomicInteger(0)

    /** 每个标签的原始输出有界队列，由 [tabOutput] 暴露给日志消费端。 */
    private val outputChannels = ConcurrentHashMap<String, Channel<ByteArray>>()

    // 后台命令退出兜底监控（见 monitorBackgroundExit），随单例生命周期常驻。
    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun activeTab(ref: WorkspaceRef?): TerminalTab? {
        val key = ref?.stableKey ?: return null
        val id = _activeTabIds.value[key] ?: return null
        return _tabs.value.firstOrNull { it.id == id }
    }

    fun tab(id: String): TerminalTab? = _tabs.value.firstOrNull { it.id == id }

    fun activeTabId(ref: WorkspaceRef?): String? = ref?.let { _activeTabIds.value[it.stableKey] }

    /** 仅当当前模式是 REMOTE_SSH 且已连接时才可使用。 */
    private fun ensureRemote(): Boolean =
        modeHolder.currentMode() == ExecutionMode.REMOTE_SSH && connection.isConnected()

    /** 终端页进入时调用：该工作区没有用户标签则建一个交互 shell。幂等；不会把插件标签设为当前。 */
    suspend fun ensureInitialTab(workspace: Workspace? = null) {
        val target = workspace ?: resolveWorkspace()
        val firstUserTab = _tabs.value.firstOrNull {
            it.ownerPluginId == null && it.workspaceRef == target.ref
        }
        if (firstUserTab == null) {
            createInteractiveTab(target)
        } else if (activeTabId(target.ref) == null) {
            setActive(target.ref, firstUserTab.id)
        }
    }

    /** 新建一个交互 shell 标签并设为该工作区的当前标签。返回新标签 id。 */
    suspend fun createInteractiveTab(workspace: Workspace? = null): String {
        val target = workspace ?: resolveWorkspace()
        if (!ensureRemote()) throw IllegalStateException("非远程模式或 SSH 未连接")
        return openShellTab(
            command = null,
            isBackground = false,
            notify = false,
            title = null,
            sourceSessionId = null,
            workspace = target
        ).also { id ->
            setActive(target.ref, id)
            FileLogger.i(TAG, "新建交互远程终端标签 $id workspace=${target.ref.workspaceId}")
        }
    }

    override suspend fun startBackgroundCommand(
        command: String,
        title: String?,
        notify: Boolean,
        sourceSessionId: String?
    ): String {
        val workspace = resolveWorkspace()
        if (!ensureRemote()) throw IllegalStateException("非远程模式或 SSH 未连接")
        val id = openShellTab(
            command, isBackground = true, notify = notify, title = title,
            sourceSessionId = sourceSessionId, exitOnFinish = notify, workspace = workspace
        )
        if (activeTabId(workspace.ref) == null) setActive(workspace.ref, id)
        if (notify) monitorBackgroundExit(id)
        FileLogger.i(TAG, "后台命令标签 $id: $command")
        return id
    }

    /** 插件命令标签：执行完命令后退出 shell，标签保留为 Finished，由插件关闭。 */
    override suspend fun startPluginCommand(command: String, title: String?, pluginId: String): String {
        val workspace = resolveWorkspace()
        if (!ensureRemote()) throw IllegalStateException("非远程模式或 SSH 未连接")
        val id = openShellTab(
            command, isBackground = true, notify = false, title = title,
            sourceSessionId = null, ownerPluginId = pluginId, exitOnFinish = true, workspace = workspace
        )
        monitorBackgroundExit(id)
        FileLogger.i(TAG, "插件命令标签 $id（$pluginId）: $command")
        return id
    }

    override fun tabStatus(id: String): TerminalTabStatus? {
        val tab = tabForCall(id) ?: return null
        return when (val state = tab.runState) {
            is RunState.Running -> TerminalTabStatus(running = true, exitCode = null)
            is RunState.Finished -> TerminalTabStatus(running = false, exitCode = state.exitCode)
        }
    }

    /**
     * 开一个 SSH shell channel，分配 PTY，构造 [TerminalSession]（接 [SshShellBackend]），
     * 加入标签列表。交互标签与后台命令共用此路径，区别仅在元数据。
     * [workspace] 在调用前固定，避免网络 suspend 后再读取已经切换的前台工作区。
     */
    private suspend fun openShellTab(
        command: String?,
        isBackground: Boolean,
        notify: Boolean,
        title: String?,
        sourceSessionId: String?,
        workspace: Workspace,
        ownerPluginId: String? = null,
        exitOnFinish: Boolean = false
    ): String {
        val workspaceRef = workspace.ref
        val workspacePath = workspace.path
        require(workspacePath.isNotBlank()) { "终端缺少工作区路径" }
        val id = nextId()
        val connectionGeneration = connection.connectionGeneration
        // sshj startSession/startShell 走网络 I/O，必须离开主线程，否则 NetworkOnMainThreadException。
        // 但 TerminalSession 构造时会 new Handler()（绑当前线程 Looper），必须在有 Looper 的线程（主线程）构造，
        // 所以只把 sshj channel 建立切到 IO，拿到 shell 句柄后回主线程构造 session。
        val shell = withContext(Dispatchers.IO) {
            connection.startShellSession().also { it.allocateDefaultPTY() }.startShell()
        }
        // 网络等待期间 SSH 已断开/重连或模式已切走：不能把旧 channel 挂成新标签。
        if (!ensureRemote() || connection.connectionGeneration != connectionGeneration) {
            withContext(Dispatchers.IO) { runCatching { shell.close() } }
            throw IllegalStateException("SSH 连接已变更，取消创建终端标签")
        }
        currentCoroutineContext().ensureActive()
        val backend = SshShellBackend(shell)
        val termSession = TerminalSession(TRANSCRIPT_ROWS, AppRemoteSessionClient(), backend)
        termSession.updateSize(DEFAULT_COLUMNS, DEFAULT_ROWS)
        val outputChannel = Channel<ByteArray>(OUTPUT_CHANNEL_CAPACITY, BufferOverflow.DROP_OLDEST)
        outputChannels.remove(id)?.close()
        outputChannels[id] = outputChannel
        termSession.setRawOutputListener { _, data, length ->
            outputChannel.trySend(data.copyOf(length))
        }
        // shell 登录后默认在 home：先继承当前固定工作区的 Git 凭据配置环境，再 cd 到该实际路径；
        // cd 失败立即退出，绝不回退 ~/workspace 或继续执行后续命令。
        val envPrefix = connection.gitCredentialEnvironmentPrefix(workspacePath)
        termSession.write(buildRemoteShellInit(workspacePath, command, envPrefix, notify, exitOnFinish))
        val tab = TerminalTab(
            id = id,
            title = title ?: id,
            session = termSession,
            isBackground = isBackground,
            command = command,
            notifyOnExit = notify,
            sourceSessionId = sourceSessionId,
            ownerPluginId = ownerPluginId,
            workspaceRef = workspaceRef,
            workspacePath = workspacePath,
            runState = RunState.Running
        )
        addTabChecked(tab)
        if (ownerPluginId == null && activeTabId(workspaceRef) == null) setActive(workspaceRef, id)
        return id
    }

    override fun sendInput(id: String, input: String, appendNewline: Boolean): Boolean {
        val tab = tabForCall(id) ?: return false
        if (tab.runState !is RunState.Running) return false
        val text = if (appendNewline && !input.endsWith("\n")) input + "\n" else input
        val bytes = text.toByteArray(Charsets.UTF_8)
        tab.session.write(bytes, 0, bytes.size)
        return true
    }

    override fun writeToTab(id: String, text: String): Boolean {
        val tab = tabForCall(id) ?: return false
        if (tab.runState !is RunState.Running) return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        tab.session.write(bytes, 0, bytes.size)
        return true
    }

    override fun writeBytesToTab(id: String, vararg bytes: Int): Boolean {
        val tab = tabForCall(id) ?: return false
        if (tab.runState !is RunState.Running) return false
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
        return true
    }

    override fun getTabOutput(id: String): String? {
        val tab = tabForCall(id) ?: return null
        return runCatching {
            tab.session.emulator?.screen?.transcriptText?.trimEnd('\n')
        }.getOrNull() ?: ""
    }

    override fun tabOutput(id: String): Flow<ByteArray>? =
        tabForCall(id)?.let { outputChannels[id]?.receiveAsFlow() }

    override fun listTabs(): List<TabInfo> {
        val binding = BackendExecutionContext.binding()
        val boundRef = binding?.workspace?.ref
        return _tabs.value
            .filter { it.ownerPluginId == null && (binding == null || it.workspaceRef == boundRef) }
            .map {
                TabInfo(
                    id = it.id,
                    title = it.title,
                    isBackground = it.isBackground,
                    running = it.runState is RunState.Running,
                    command = it.command,
                    ownerPluginId = it.ownerPluginId
                )
            }
    }

    override fun closeTab(id: String): Boolean {
        val tab = tabForCall(id) ?: return false
        runCatching { tab.session.finishIfRunning() }
        outputChannels.remove(id)?.close()
        tab.view = null
        val remaining = _tabs.value.filterNot { it.id == id }
        _tabs.value = remaining
        val ref = tab.workspaceRef
        val key = ref?.stableKey
        if (key != null && _activeTabIds.value[key] == id) {
            val next = remaining.lastOrNull { it.workspaceRef == ref }?.id
            _activeTabIds.value = _activeTabIds.value.toMutableMap().apply {
                if (next != null) put(key, next) else remove(key)
            }
        }
        bumpRevision()
        FileLogger.i(TAG, "关闭远程终端标签 $id")
        return true
    }

    fun activate(id: String) {
        val tab = tab(id) ?: return
        val ref = tab.workspaceRef ?: return
        setActive(ref, id)
    }

    fun rename(id: String, title: String) {
        tab(id)?.let {
            it.title = title
            bumpRevision()
        }
    }

    /** 向指定工作区的当前活动标签写入文本（额外按键行：方向键/Tab 等）。 */
    fun writeToActive(ref: WorkspaceRef?, text: String) {
        activeTab(ref)?.let { tab ->
            if (tab.runState !is RunState.Running) return
            val bytes = text.toByteArray(Charsets.UTF_8)
            tab.session.write(bytes, 0, bytes.size)
        }
    }

    /** 向指定工作区的当前活动标签写入原始字节（控制字符，如 Ctrl-C=0x03）。 */
    fun writeBytesToActive(ref: WorkspaceRef?, vararg bytes: Int) {
        val tab = activeTab(ref) ?: return
        if (tab.runState !is RunState.Running) return
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
    }

    private fun nextId(): String = "term-${idCounter.incrementAndGet()}"

    private fun addTab(tab: TerminalTab) {
        _tabs.value = _tabs.value + tab
        bumpRevision()
    }

    /** 添加标签前再检查协程是否已被取消（SSH 建链竞态）；取消则销毁刚建好的会话。 */
    private suspend fun addTabChecked(tab: TerminalTab) {
        try {
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            outputChannels.remove(tab.id)?.close()
            runCatching { tab.session.finishIfRunning() }
            throw e
        }
        addTab(tab)
    }

    private fun setActive(ref: WorkspaceRef, id: String) {
        _activeTabIds.value = _activeTabIds.value + (ref.stableKey to id)
    }

    private fun resolveWorkspace(): Workspace {
        BackendExecutionContext.binding()?.let { binding ->
            val workspace = binding.workspace
                ?: throw IllegalStateException("终端缺少工作区绑定")
            check(workspace.instanceId == binding.instanceId) { "终端工作区不属于当前执行后端" }
            return workspace
        }
        return workspaceRepository.activeWorkspace()
            ?: throw IllegalStateException("终端缺少当前工作区")
    }

    private fun tabForCall(id: String): TerminalTab? {
        val tab = tab(id) ?: return null
        val binding = BackendExecutionContext.binding() ?: return tab
        return tab.takeIf { it.workspaceRef == binding.workspace?.ref }
    }

    private fun bumpRevision() {
        _revision.value = _revision.value + 1
    }

    /**
     * 远程后台命令的退出兜底：交互式 shell channel 不保证在命令结束时及时关闭，单靠
     * onSessionFinished 可能永远收不到；轮询输出中的退出标记强制收尾（与本地实现对齐）。
     */
    private fun monitorBackgroundExit(tabId: String) {
        monitorScope.launch {
            var seenMarker = false
            var lastOutputLen = -1
            while (true) {
                val current = tab(tabId) ?: return@launch
                if (current.runState !is RunState.Running) return@launch
                val output = getTabOutput(tabId) ?: return@launch
                if (!seenMarker) {
                    if (output.length != lastOutputLen) {
                        lastOutputLen = output.length
                        if (extractExitCode(output) != null) seenMarker = true
                    }
                } else {
                    delay(EXIT_MARKER_GRACE_MS)
                    val tab2 = tab(tabId) ?: return@launch
                    if (tab2.runState is RunState.Running) {
                        val exitCode = extractExitCode(getTabOutput(tabId) ?: "") ?: 0
                        tab2.runState = RunState.Finished(exitCode)
                        outputChannels.remove(tabId)?.close()
                        bumpRevision()
                        FileLogger.i(TAG, "兜底：远程标签 $tabId 检测到退出标记，强制收尾 exit=$exitCode")
                        if (tab2.notifyOnExit && !tab2.finishedNotified) {
                            tab2.finishedNotified = true
                            _tabFinishedEvents.tryEmit(
                                TabFinishedEvent(
                                    tab2.id, tab2.title, tab2.command, exitCode, tab2.sourceSessionId,
                                    tailOutput = getTabOutput(tab2.id)?.takeTailLines(TAIL_LINES)
                                )
                            )
                        }
                    }
                    return@launch
                }
                delay(EXIT_MARKER_POLL_MS)
            }
        }
    }

    private fun extractExitCode(output: String): Int? {
        val tail = output.takeLast(1000)
        val idx = tail.lastIndexOf(EXIT_MARKER_PREFIX)
        if (idx < 0) return null
        if (idx > 0 && tail[idx - 1] != '\n' && tail[idx - 1] != '\r') return null
        var end = idx + EXIT_MARKER_PREFIX.length
        if (end >= tail.length || !tail[end].isDigit()) return null
        var code = 0
        while (end < tail.length && tail[end].isDigit()) {
            code = code * 10 + (tail[end] - '0')
            end++
        }
        return if (end < tail.length && tail[end] == ']') code else null
    }

    /** 远程模式的 [TerminalSessionClient] 实现，回调与本地一致。 */
    private inner class AppRemoteSessionClient : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            _tabs.value.firstOrNull { it.session === changedSession }?.view?.onScreenUpdated()
        }

        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {
            _tabs.value.firstOrNull { it.session === finishedSession }?.let { target ->
                val exitCode = extractExitCode(getTabOutput(target.id) ?: "") ?: 0
                target.runState = RunState.Finished(exitCode)
                outputChannels.remove(target.id)?.close()
                bumpRevision()
                if (target.notifyOnExit && !target.finishedNotified) {
                    target.finishedNotified = true
                    _tabFinishedEvents.tryEmit(
                        TabFinishedEvent(
                            target.id, target.title, target.command, exitCode, target.sourceSessionId,
                            tailOutput = getTabOutput(target.id)?.takeTailLines(TAIL_LINES)
                        )
                    )
                }
            }
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
            if (text.isNullOrEmpty()) return
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("terminal", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
            if (text.isNotEmpty()) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                session?.write(bytes, 0, bytes.size)
            }
        }
        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) { FileLogger.e(tag ?: TAG, message ?: "") }
        override fun logWarn(tag: String?, message: String?) { FileLogger.w(tag ?: TAG, message ?: "") }
        override fun logInfo(tag: String?, message: String?) { FileLogger.i(tag ?: TAG, message ?: "") }
        override fun logDebug(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
        override fun logVerbose(tag: String?, message: String?) { FileLogger.d(tag ?: TAG, message ?: "") }
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { FileLogger.e(tag ?: TAG, message ?: "", e) }
        override fun logStackTrace(tag: String?, e: Exception?) { FileLogger.e(tag ?: TAG, "", e) }
    }
}
