package com.aicode.feature.terminal.domain

import android.content.Context
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.ContainerNotInitializedException
import com.aicode.feature.execution.domain.LinuxContainerEngine
import com.aicode.feature.terminal.service.TerminalKeepaliveService
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.termux.terminal.TerminalSession
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

/**
 * 进程内常驻的终端会话池：所有 [TerminalSession] 的唯一所有者。
 *
 * 之所以放在 [Singleton] 而非 ViewModel：终端要「常驻后台」，离开终端页/切到聊天页都不能杀会话。
 * ViewModel 绑定在导航路由上、出栈即 onCleared，会连带 finishIfRunning 杀掉 proot——故把会话
 * 所有权上移到本管理器，ViewModel 退化为只读观察层。只要 App 进程还活着，会话就一直在跑。
 *
 * 每个标签有稳定且对 AI 友好的唯一 id（`term-N`）。AI 可凭 id：
 *  - [startBackgroundCommand] 把 `npm run dev` 之类挂后台并拿到 id；
 *  - [sendInput] 按 id 持续发命令；
 *  - [writeBytesToTab] 按 id 发送控制字符（如 Ctrl-C=0x03）；
 *  - [closeTab] 按 id 关闭并销毁会话；
 *  - [getTabOutput] 按 id 读终端内容（emulator 屏幕缓冲）。
 *
 * 所有可变状态读写都在主线程（UI 事件、AI 工作流派发到主线程的调用），不额外加锁。
 */
@Singleton
class TerminalSessionManager @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val containerEngine: LinuxContainerEngine,
    private val workspaceRepository: WorkspaceRepository
) : TerminalSessionProvider {
    private companion object {
        const val TAG = "TerminalSessionManager"
        const val TRANSCRIPT_ROWS = 2000
        /** 每个标签的原始输出流容量（块数）；消费端不跟随时丢弃最旧块，不在内存里无界累积。 */
        const val OUTPUT_CHANNEL_CAPACITY = 64
        // 无视图挂载时用于「就地启动」会话的默认终端尺寸；视图挂载后会按真实尺寸 resize。
        const val DEFAULT_COLUMNS = 80
        const val DEFAULT_ROWS = 24
        /** 命令打印 `[command exited: N]` 后等待正常 onFinished 回调的缓冲（毫秒）。 */
        const val EXIT_MARKER_GRACE_MS = 1_500L
        /** 完成兜底监控轮询屏幕缓冲的间隔（毫秒）。旧值 200ms 每轮都会构建 2000 行 transcript 字符串，
         *  长命令（构建/安装）期间持续占 CPU；间隔放宽到 1s 并配合「输出无增长跳过扫描」后开销可忽略。 */
        const val EXIT_MARKER_POLL_MS = 1_000L
        /** 匹配命令退出标记 `[command exited: N]` 的定位前缀（配合手工解析退出码，免全量正则扫描）。 */
        const val EXIT_MARKER_PREFIX = "[command exited: "
        /** 交互标签创建后多久仍无任何输出就 dump 容器诊断（proot 没起来/卡住时的主动取证）。 */
        const val SILENT_DIAGNOSTIC_DELAY_MS = 10_000L
        /** 后台命令标签在保活服务里的会话 key：所有标签共用一个，由「是否还有运行中的后台标签」决定登记与撤销。 */
        const val KEEPALIVE_SESSION_KEY = "terminal"
    }

    private val _tabs = MutableStateFlow<List<TerminalTab>>(emptyList())
    val tabs: StateFlow<List<TerminalTab>> = _tabs.asStateFlow()

    private val _activeTabIds = MutableStateFlow<Map<String, String?>>(emptyMap())
    /** 每个工作区各自的 active 标签（按 WorkspaceRef.stableKey 隔离）；切换前台只切换读取项。 */
    val activeTabIds: StateFlow<Map<String, String?>> = _activeTabIds.asStateFlow()

    /** 触发任一标签输出/状态变化时自增，供 Compose 重组拉取最新屏幕内容。 */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    private val _tabFinishedEvents = MutableSharedFlow<TabFinishedEvent>(extraBufferCapacity = 16)
    override val tabFinishedEvents: SharedFlow<TabFinishedEvent> = _tabFinishedEvents.asSharedFlow()

    private val idCounter = AtomicInteger(0)

    /** 每个标签的原始输出有界队列，由 [tabOutput] 暴露给日志消费端。 */
    private val outputChannels = ConcurrentHashMap<String, Channel<ByteArray>>()

    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun activeTab(ref: WorkspaceRef?): TerminalTab? {
        val key = ref?.stableKey ?: return null
        val id = _activeTabIds.value[key] ?: return null
        return _tabs.value.firstOrNull { it.id == id }
    }

    fun tab(id: String): TerminalTab? = _tabs.value.firstOrNull { it.id == id }

    /** 当前工作区绑定的 active 标签 id；无绑定返回 null。 */
    fun activeTabId(ref: WorkspaceRef?): String? = ref?.let { _activeTabIds.value[it.stableKey] }

    /** 是否有后台终端标签仍在运行（用于判断 KeepaliveService 能否停）。 */
    fun hasBackgroundTabs(): Boolean =
        _tabs.value.any { it.isBackground && it.runState is RunState.Running }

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

    /**
     * 新建一个交互 shell 标签并设为该工作区的当前标签。返回新标签 id。
     *
     * 首次会触发 rootfs/proot 解压（幂等）；失败抛异常由调用方处理。
     * [workspace] 在工作区切换竞态下由调用方传入点击时的快照；缺省时读取绑定或前台工作区。
     */
    suspend fun createInteractiveTab(workspace: Workspace? = null): String = createTab(workspace ?: resolveWorkspace())

    private suspend fun createTab(workspace: Workspace): String {
        val workspaceRef = workspace.ref
        val workspacePath = workspace.path
        FileLogger.i(TAG, "新建交互终端标签：开始准备容器 workspace=${workspaceRef.workspaceId}")
        ensureContainer()
        currentCoroutineContext().ensureActive()
        val id = nextId()
        val shellCommand = buildInteractiveCommand()
        FileLogger.i(TAG, "交互 shell 命令（$id）：$shellCommand")
        val (session, client) = try {
            buildSession(id, shellCommand, workspacePath)
        } catch (e: Exception) {
            FileLogger.e(TAG, "创建交互终端会话失败（$id）", e)
            containerEngine.logContainerDiagnostics("创建交互终端会话失败")
            throw e
        }
        addTabChecked(
            TerminalTab(
                id = id,
                title = id,
                session = session,
                isBackground = false,
                command = null,
                client = client,
                workspaceRef = workspaceRef,
                workspacePath = workspacePath,
                runState = RunState.Running
            )
        )
        setActive(workspaceRef, id)
        FileLogger.i(TAG, "新建交互终端标签 $id：pid=${session.pid} 运行中=${session.isRunning}")
        scheduleSilentSessionDiagnostic(id)
        return id
    }

    /**
     * 交互 shell 启动命令。-w 已把 cwd 设为 /root/workspace，cd 仅作兜底；裸 sh/bash 在 tty 上自动进交互模式，
     * 靠 ENV=/etc/profile 加载登录环境；exec 让 shell 取代外层 sh -c 成为前台交互 shell。
     * 启动时跑首次初始化菜单（脚本自行判断已完成/已跳过则秒退）；用 `;` 分隔保证脚本任何失败都不阻塞进入 shell。
     */
    private fun buildInteractiveCommand(): String {
        val startup = "[ -f /root/.aicode/provision.sh ] && sh /root/.aicode/provision.sh; "
        return "cd ~/workspace 2>/dev/null; export ENV=/etc/profile; " +
            startup +
            "export PS1='\\[\\033[01;32m\\]\\u@\\h\\[\\033[00m\\]:\\[\\033[01;34m\\]\\w\\[\\033[00m\\]\\$ '; " +
            "alias ls='ls --color=auto' 2>/dev/null; alias grep='grep --color=auto' 2>/dev/null; alias ll='ls -la --color=auto' 2>/dev/null; " +
            "exec ${containerEngine.defaultShell()}"
    }

    /**
     * 静默会话诊断：交互标签创建后若迟迟没有任何输出，说明 proot 可能没起来或卡在内核态
     * （用户报「解压完成后终端一片空白、卡住」正是这种形态）。主动 dump 一次容器状态，
     * 让日志里留下可定位的证据，而不是只能看到「新建标签」后再无下文。
     */
    private fun scheduleSilentSessionDiagnostic(tabId: String) {
        monitorScope.launch {
            delay(SILENT_DIAGNOSTIC_DELAY_MS)
            val tab = tab(tabId) ?: return@launch
            if (tab.runState !is RunState.Running) return@launch
            if (!getTabOutput(tabId).isNullOrBlank()) return@launch
            FileLogger.w(TAG, "终端标签 $tabId 启动 ${SILENT_DIAGNOSTIC_DELAY_MS}ms 后仍无任何输出，dump 容器状态")
            containerEngine.logContainerDiagnostics("终端标签 $tabId 静默")
        }
    }

    /**
     * 供 AI 预留接口：把一条命令挂后台跑（如 `npm run dev`），返回唯一 tabId。
     *
     * 命令跑完后 `exec /bin/sh` 保活，使该标签仍是一个可继续输入的会话（dev server 退出后也能复用），
     * 且输出全程留在 emulator 缓冲里，用户切过去或 AI 用 [getTabOutput] 都能看到累计输出。
     */
    override suspend fun startBackgroundCommand(
        command: String,
        title: String?,
        notify: Boolean,
        sourceSessionId: String?
    ): String {
        val workspace = resolveWorkspace()
        val workspaceRef = workspace.ref
        val workspacePath = workspace.path
        ensureContainer()
        currentCoroutineContext().ensureActive()
        val id = nextId()
        // 用 `ec=$?` 捕获命令真实退出码后再 echo，否则 echo 本身恒为 0 会覆盖进程退出码，导致
        // onFinished 回调里的 exitStatus 永远是 0、与屏幕上 echo 出来的码对不上。
        // notify=true：echo 后 `exit $ec` 让 shell 以命令真实退出码结束 → proot 透传 → 回调 exitStatus
        //   正确，且 shell 自然退出稳定触发 MSG_PROCESS_EXITED；否则脚本末尾是 echo，进程退出码被
        //   污染成 0，而某些情况下进程不干净退出还会导致回调不触发。
        // notify=false：echo 后 `exec ${shell}` 保活，标签可复用（dev server 退出后也能继续输入）；
        //   此时进程不退出、不回调，退出码无意义，符合 dev server 场景设计。
        val afterCommand = if (notify) "; exit \$ec" else "; exec ${containerEngine.defaultShell()}"
        val shellCommand = "cd ~/workspace 2>/dev/null; export ENV=/etc/profile; " +
            "$command; ec=\$?; echo \"[command exited: \$ec]\"$afterCommand"
        val (session, client) = buildSession(id, shellCommand, workspacePath)
        addTabChecked(
            TerminalTab(
                id = id,
                title = title ?: id,
                session = session,
                isBackground = true,
                command = command,
                notifyOnExit = notify,
                sourceSessionId = sourceSessionId,
                client = client,
                workspaceRef = workspaceRef,
                workspacePath = workspacePath,
                runState = RunState.Running
            )
        )
        // 后台命令不抢占当前标签焦点：仅当该工作区没有活动标签时才设为当前。
        if (activeTabId(workspaceRef) == null) setActive(workspaceRef, id)

        if (notify) monitorBackgroundExit(id)

        startKeepaliveService()
        FileLogger.i(TAG, "后台命令标签 $id: $command")
        return id
    }

    /**
     * 插件命令标签：执行完命令后 exit，标签保留为 Finished，由插件关闭；不设为当前标签。
     */
    override suspend fun startPluginCommand(command: String, title: String?, pluginId: String): String {
        val workspace = resolveWorkspace()
        val workspaceRef = workspace.ref
        val workspacePath = workspace.path
        ensureContainer()
        currentCoroutineContext().ensureActive()
        val id = nextId()
        val shellCommand = "cd ~/workspace 2>/dev/null; export ENV=/etc/profile; " +
            "$command; ec=\$?; echo \"[command exited: \$ec]\"; exit \$ec"
        val (session, client) = buildSession(id, shellCommand, workspacePath)
        addTabChecked(
            TerminalTab(
                id = id,
                title = title ?: id,
                session = session,
                isBackground = true,
                command = command,
                notifyOnExit = false,
                ownerPluginId = pluginId,
                client = client,
                workspaceRef = workspaceRef,
                workspacePath = workspacePath,
                runState = RunState.Running
            )
        )
        monitorBackgroundExit(id)
        startKeepaliveService()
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

    private fun runningTab(id: String): TerminalTab? {
        val t = tabForCall(id) ?: return null
        return if (t.runState is RunState.Running) t else null
    }

    /** 按 id 向标签发送输入并回车执行（AI 持续发命令的入口）。返回是否命中标签且仍活跃。 */
    override fun sendInput(id: String, input: String, appendNewline: Boolean): Boolean {
        val tab = runningTab(id) ?: return false
        val text = if (appendNewline && !input.endsWith("\n")) input + "\n" else input
        writeToSession(tab.session, text)
        return true
    }

    /** 按 id 向标签写入原始文本，不自动追加回车。 */
    override fun writeToTab(id: String, text: String): Boolean {
        val tab = runningTab(id) ?: return false
        writeToSession(tab.session, text)
        return true
    }

    /** 按 id 向标签写入原始字节（控制字符，如 Ctrl-C=0x03）。 */
    override fun writeBytesToTab(id: String, vararg bytes: Int): Boolean {
        val tab = runningTab(id) ?: return false
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
        return true
    }

    /** 向指定工作区的当前活动标签写入文本（额外按键行：方向键/Tab 等）。 */
    fun writeToActive(ref: WorkspaceRef?, text: String) {
        activeTab(ref)?.let { writeToSession(it.session, text) }
    }

    /** 向指定工作区的当前活动标签写入原始字节（控制字符，如 Ctrl-C=0x03）。 */
    fun writeBytesToActive(ref: WorkspaceRef?, vararg bytes: Int) {
        val tab = activeTab(ref) ?: return
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        tab.session.write(arr, 0, arr.size)
    }

    /**
     * 按 id 读取终端内容（emulator 屏幕缓冲的完整 transcript），供 AI 拉取。
     * 返回 null 表示无此标签或该标签不属于当前绑定的工作区。
     */
    override fun getTabOutput(id: String): String? {
        val tab = tabForCall(id) ?: return null
        return runCatching {
            tab.session.emulator?.screen?.transcriptText?.trimEnd('\n')
        }.getOrNull() ?: ""
    }

    override fun tabOutput(id: String): Flow<ByteArray>? =
        tabForCall(id)?.let { outputChannels[id]?.receiveAsFlow() }

    /** 列出当前后端上下文的标签摘要；有工作区绑定时只返回该工作区的标签。 */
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

    /** 切换标签所在工作区的当前标签；不影响其它工作区的 active。 */
    fun activate(id: String) {
        val tab = tab(id) ?: return
        val ref = tab.workspaceRef ?: return
        setActive(ref, id)
    }

    /** 关闭并销毁标签（用户主动关 / AI close）。从列表移除并杀会话。有工作区绑定时拒绝跨区关闭。 */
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

        if (tab.isBackground) maybeStopKeepalive(tab)
        FileLogger.i(TAG, "关闭终端标签 $id")
        return true
    }

    fun rename(id: String, title: String) {
        tab(id)?.let {
            it.title = title
            bumpRevision()
        }
    }

    private suspend fun ensureContainer() {
        val startedAt = System.currentTimeMillis()
        containerEngine.ensureInstalled()
        if (!containerEngine.isContainerInstalled()) {
            throw ContainerNotInitializedException()
        }
        FileLogger.i(TAG, "容器就绪（耗时 ${System.currentTimeMillis() - startedAt}ms）")
    }

    private fun nextId(): String = "term-${idCounter.incrementAndGet()}"

    /**
     * 完成兜底监控：termux 的会话结束依赖 PTY 读到 EOF，而 proot 宿主进程在 Android 上可能
     * 概率性不退出（即使其 bash 已执行 exit，proot 仍攥着 /dev/pts 不释放），导致 onFinished
     * 永不回调、notify=true 的任务不触发通知。bash 在真正退出前必打印 `[command exited: N]`，
     * 以此作为命令结束的可靠信号：监控到后短缓冲（给正常回调留时间），仍 Running 则强制收尾。
     */
    /** 在输出文本的末尾行中定位退出标记 `[command exited: N]` 并解析退出码；未找到返回 null。
     *  要求退出标记必须作为独立行出现（以换行开头或位于文本起始），且从末尾向后定位，避免 PTY 命令行回显误判。 */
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

    private fun monitorBackgroundExit(tabId: String) {
        monitorScope.launch {
            var seenMarker = false
            var lastOutputLen = -1
            while (true) {
                val tab = tab(tabId) ?: return@launch
                if (tab.runState !is RunState.Running) return@launch
                val output = getTabOutput(tabId) ?: return@launch
                if (!seenMarker) {
                    // 输出无增长时跳过扫描：仅比较长度，省去每轮全量定位退出标记。
                    if (output.length != lastOutputLen) {
                        lastOutputLen = output.length
                        if (extractExitCode(output) != null) seenMarker = true
                    }
                } else {
                    delay(EXIT_MARKER_GRACE_MS)
                    // 缓冲后再查：正常 onFinished 回调若已触发，状态不再 Running，此处直接退出。
                    val current = tab(tabId) ?: return@launch
                    if (current.runState is RunState.Running) {
                        val exitCode = extractExitCode(getTabOutput(tabId) ?: "") ?: 0
                        current.runState = RunState.Finished(exitCode)
                        outputChannels.remove(tabId)?.close()
                        bumpRevision()
                        FileLogger.i(TAG, "兜底：标签 $tabId 检测到退出标记，强制收尾 exit=$exitCode")
                        if (current.isBackground) maybeStopKeepalive(current)
                        if (current.notifyOnExit && !current.finishedNotified) {
                            current.finishedNotified = true
                            _tabFinishedEvents.tryEmit(
                                TabFinishedEvent(
                                    current.id, current.title, current.command, exitCode, current.sourceSessionId,
                                    tailOutput = getTabOutput(current.id)?.takeTailLines(TAIL_LINES)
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

    private fun addTab(tab: TerminalTab) {
        _tabs.value = _tabs.value + tab
        bumpRevision()
    }

    /** 添加标签前再检查协程是否已被取消（容器准备/启动竞态）；取消则销毁刚建好的会话。 */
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

    /** 创建标签时固定工作区：有执行上下文绑定时必须命中其工作区，否则退回前台工作区。 */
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

    /** 有工作区绑定时，标签操作只能命中同一工作区；无绑定（宿主清理/UI）不限制。 */
    private fun tabForCall(id: String): TerminalTab? {
        val tab = tab(id) ?: return null
        val binding = BackendExecutionContext.binding() ?: return tab
        return tab.takeIf { it.workspaceRef == binding.workspace?.ref }
    }

    private fun writeToSession(session: TerminalSession, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.write(bytes, 0, bytes.size)
    }

    private fun bumpRevision() {
        _revision.value = _revision.value + 1
    }

    /**
     * 构造一个进入容器的 PTY 会话，并接好输出/结束回调。
     *
     * client 的 viewProvider/onFinished 都以 session 为键回查 [_tabs]：会话与标签一一对应，
     * 故无需把 tab 引用提前注入 client（避免「构造 client 时 tab 还不存在」的先有鸡先有蛋）。
     */
    private fun buildSession(
        tabId: String,
        shellCommand: String,
        workspacePath: String
    ): Pair<TerminalSession, AppTerminalSessionClient> {
        val invocation = containerEngine.buildProotInvocation(shellCommand, workspacePath)
        FileLogger.i(
            TAG,
            "PTY 启动：workspace=$workspacePath 可执行=${invocation.executable}" +
                "（存在=${java.io.File(invocation.executable).exists()}）argv=${invocation.argv.joinToString(" ")}"
        )
        FileLogger.d(TAG, "PTY 环境变量键：${invocation.env.keys.joinToString(",")}")
        lateinit var session: TerminalSession
        val client = AppTerminalSessionClient(
            context = appContext,
            viewProvider = { _tabs.value.firstOrNull { it.session === session }?.view },
            onFinished = { finished ->
                _tabs.value.firstOrNull { it.session === finished }?.let { target ->
                    target.runState = RunState.Finished(finished.exitStatus)
                    outputChannels.remove(target.id)?.close()
                    bumpRevision()
                    FileLogger.i(TAG, "终端标签 ${target.id} 会话结束 exit=${finished.exitStatus}")
                    if (target.isBackground) maybeStopKeepalive(target)
                    if (target.notifyOnExit && !target.finishedNotified) {
                        target.finishedNotified = true
                        _tabFinishedEvents.tryEmit(
                            TabFinishedEvent(
                                target.id, target.title, target.command, finished.exitStatus, target.sourceSessionId,
                                tailOutput = getTabOutput(target.id)?.takeTailLines(TAIL_LINES)
                            )
                        )
                    }
                }
            }
        )
        session = TerminalSession(
            invocation.executable,
            invocation.cwd ?: appContext.filesDir.absolutePath,
            invocation.argv.toTypedArray(),
            invocation.ptyEnvArray,
            TRANSCRIPT_ROWS,
            client
        )
        session.updateSize(DEFAULT_COLUMNS, DEFAULT_ROWS)
        val outputChannel = Channel<ByteArray>(OUTPUT_CHANNEL_CAPACITY, BufferOverflow.DROP_OLDEST)
        outputChannels.remove(tabId)?.close()
        outputChannels[tabId] = outputChannel
        session.setRawOutputListener { _, data, length ->
            outputChannel.trySend(data.copyOf(length))
        }
        FileLogger.i(TAG, "PTY 会话已创建：pid=${session.pid} 运行中=${session.isRunning}")
        return session to client
    }

    private fun startKeepaliveService() {
        TerminalKeepaliveService.startSession(appContext, KEEPALIVE_SESSION_KEY)
    }

    private fun stopKeepaliveService() {
        TerminalKeepaliveService.stopSession(appContext, KEEPALIVE_SESSION_KEY)
        FileLogger.i(TAG, "后台命令标签的保活登记已撤销")
    }

    private fun maybeStopKeepalive(closingTab: TerminalTab) {
        if (closingTab.isBackground && _tabs.value.none { it.isBackground && it.runState is RunState.Running }) {
            stopKeepaliveService()
        }
    }
}
