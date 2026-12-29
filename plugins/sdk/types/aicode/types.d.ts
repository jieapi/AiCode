/**
 * AiCode 页面桥类型声明；由 `node plugins/page-sdk/build.mjs --types` 生成到
 * `plugins/sdk/types/aicode/`，页面经 `@jieapi/plugin-sdk/page` 引入。
 */
import type { JsonObject, JsonValue } from '../common';
import type { PermissionDecision, PermissionRequest, PluginObservationPayloads } from '../host';
/** 宿主失败时 reject 的错误；`code` 为稳定错误码，例如 `FILE_EXISTS`、`STALE_CONTEXT`。 */
export interface AicodeError extends Error {
    code: AicodeErrorCode | (string & {});
}
export type AicodeErrorCode = 'PLUGIN_INACTIVE' | 'PARAM_INVALID' | 'PARAM_MISSING' | 'METHOD_UNKNOWN' | 'TOO_LARGE' | 'INTERNAL' | 'PAGE_CLOSED' | 'SERVICE_UNAVAILABLE' | 'RUNTIME_UNAVAILABLE' | 'PATH_INVALID' | 'PATH_DENIED' | 'FILE_EXISTS' | 'STALE_CONTEXT' | 'IO_ERROR' | 'STORAGE_FAILED' | 'TOO_MANY_WATCHES' | 'WATCH_FAILED' | 'WORKSPACE_UNAVAILABLE' | 'SESSION_NOT_FOUND' | 'SESSION_FORBIDDEN' | 'CHAT_UI_UNAVAILABLE' | 'CHAT_BUSY' | 'MODE_UNSUPPORTED' | 'APPROVAL_NOT_FOUND' | 'NOT_REMEMBERABLE' | 'MODEL_ACCESS_NOT_DECLARED' | 'MODEL_NOT_AVAILABLE' | 'MODEL_UNSUPPORTED' | 'MODEL_ERROR' | 'PROVIDER_NOT_FOUND' | 'PROVIDER_DISABLED' | 'PROVIDER_NO_KEY' | 'HANDLE_NOT_FOUND' | 'HANDLE_LIMIT' | 'MODEL_LIMIT' | 'SELF_PROVIDER_FORBIDDEN' | 'STREAM_NOT_FOUND' | 'STREAM_LIMIT' | 'STREAM_BUFFER_OVERFLOW' | 'CURSOR_INVALID' | 'REQUEST_TOO_LARGE' | 'CONTEXT_TOO_LARGE' | 'PARAM_UNSUPPORTED' | 'IMAGE_TOO_LARGE' | 'IMAGE_TYPE_UNSUPPORTED' | 'ALL_KEYS_FAILED' | 'CONTAINER_NOT_INITIALIZED' | 'TOOL_NOT_ALLOWED' | 'TOOL_NOT_FOUND' | 'TOOL_ERROR' | 'TOOL_TIMEOUT' | 'TOOL_APPROVAL_TIMEOUT' | 'TOOL_USER_REJECTED' | 'TOOL_DENIED' | 'HTTP_FAILED' | 'NO_ACTIVITY' | 'APP_INFO_UNAVAILABLE' | 'OVERLAY_NOT_DECLARED' | 'OVERLAY_NOT_AUTHORIZED' | 'OVERLAY_SYSTEM_PERMISSION_MISSING' | 'OVERLAY_NOT_FOUND' | 'OVERLAY_DENIED' | 'OVERLAY_LIMIT' | 'OVERLAY_SERVICE_FAILED' | 'SURFACE_NOT_FOUND';
/** 页面主题，跟随 App 的明暗设置。 */
export type AicodeTheme = 'light' | 'dark' | (string & {});
/** 浮层的可见性策略。 */
export type OverlayVisibilityPolicy = 'always' | 'foreground' | 'background';
/** 工具审批选择。 */
export type ApprovalChoice = 'once' | 'always' | 'reject';
/** 计划审批选择。 */
export type PlanApprovalChoice = 'approve' | 'refine';
/** 新建会话可用的模式。 */
export type ChatMode = 'build' | 'plan' | 'auto';
/** 插件命令、终端和文件操作使用的执行通道；省略时跟随当前执行模式。 */
export type ExecutionChannel = 'follow' | 'local' | 'remote';
/** 终端标签状态。 */
export type TerminalState = 'running' | 'finished' | 'cancelled';
/** 宿主工具执行结果状态。 */
export type ToolResultStatus = 'success' | 'error' | 'partial';
export interface AicodePageContext {
    /** 当前页面所属插件 ID。 */
    pluginId: string;
    /** 页面实例 ID；同一入口多次打开时不同。 */
    pageId: string;
    /** 页面入口的槽位，配置页为 `config`。 */
    slot?: string;
    /** 从聊天页打开的会话 ID。 */
    sessionId?: string;
    /** 从编辑器或文件树打开时的文件路径。 */
    path?: string;
    isDirectory?: boolean;
    /** 编辑器选区文本。 */
    selection?: string;
    /** 选区语言标识，如 `kotlin`、`typescript`。 */
    language?: string;
    lineStart?: number;
    lineEnd?: number;
    /** 插件版本号。 */
    version: string;
    /** 宿主插件 API 版本，如 `1.1.0`。 */
    pluginApi: string;
    /** 当前系统语言，如 `zh-CN`。 */
    languageTag: string;
    theme: AicodeTheme;
    workspaceName: string;
    /** 工作区标识；工作区切换后旧页面调用文件方法会得到 `STALE_CONTEXT`。 */
    contextKey: string;
    /** 页面当前是否可见。 */
    visible: boolean;
    /** 当前执行环境的 home 目录。 */
    home: string;
    /** 当前工作区根目录。 */
    workspace: string;
    /** 插件私有数据目录的真实路径，对应虚拟根 `data://`。 */
    dataDir: string;
}
export interface AicodeOverlayContext {
    pluginId: string;
    overlayId: string;
    pageId: string;
    version: string;
    /** 宿主插件 API 版本，如 `1.1.0`。 */
    pluginApi: string;
    density: number;
}
export type AicodeContext = AicodePageContext | AicodeOverlayContext;
/**
 * 已知事件的 payload 形状。`events.on` 的回调拿到的是通用 `AicodeEvent`；
 * 可按事件名取这里的类型断言 payload，或在调用 `on` 时显式指定泛型参数。
 */
export interface AicodeEventPayloads extends PluginObservationPayloads {
    'fs.changed': FsChangeEvent;
    'ui.lifecycle': {
        visible: boolean;
        reason: string;
        contextKey: string;
    };
    'chat.run.started': {
        sessionId: string;
        startedAt: number;
    };
    'chat.run.finished': {
        sessionId: string;
        status: string;
        error?: string;
        finishedAt: number;
    };
    'chat.queue.changed': {
        sessionId: string;
        sessionSource: 'local' | 'external';
        pluginId?: string | null;
        sourceKey?: string | null;
    };
}
/** 页面收到的宿主或插件事件。 */
export interface AicodeEvent<T = JsonValue> {
    name: string;
    payload: T;
}
/** 文件方法共用的选项。 */
export interface FsOptions {
    /**
     * 调用方持有的 `context().contextKey`。工作区已经切换时请求返回 `STALE_CONTEXT`，
     * 用于拦截仍在排队的旧项目操作。
     */
    contextKey?: string;
    /** 执行通道；远程模式下可指定 `local` 使用本地 PRoot。 */
    channel?: ExecutionChannel;
}
export interface FsWatchOptions extends FsOptions {
    /** 递归监听子目录，默认 false。 */
    recursive?: boolean;
}
export interface FsReadResult {
    content: string;
    size: number;
}
export interface FsBinaryResult {
    base64: string;
    size: number;
}
export interface FsEntry {
    name: string;
    isDir: boolean;
    size: number;
}
export interface FsListResult {
    entries: FsEntry[];
}
export interface FsStatResult {
    exists: boolean;
    isDir: boolean;
    size: number;
}
export interface FsChange {
    path: string;
    kind: 'created' | 'modified' | 'deleted';
}
export type FsChangeEvent = {
    subscriptionId: string;
    path: string;
} & ({
    contextKey: string;
    changes: FsChange[];
    truncated: boolean;
    error?: never;
} | {
    error: {
        code: string;
        message: string;
    };
    contextKey?: never;
    changes?: never;
    truncated?: never;
});
export interface BashResult {
    output: string;
    /** 命令无法启动时为 null。 */
    exitCode: number | null;
    truncated: boolean;
}
/** Shizuku 宿主与工作区互传的文件；命令中用 `/data/local/tmp/aicode-shizuku/<name>` 引用。 */
export interface ShizukuTransferFile {
    /** 工作区文件路径，支持工作区路径、`~` 与 `data://`。 */
    path: string;
    /** 宿主临时目录下的文件名，不含路径分隔符；省略时取 path 的文件名。 */
    name?: string;
}
export interface TerminalRunResult {
    tabId: string;
    state: TerminalState;
}
export interface TerminalPollResult {
    output: string;
    /** 下次轮询应传入的偏移。 */
    offset: number;
    state: TerminalState;
    exitCode?: number;
    /** 超出宿主保留的最近 128 KiB 时为 true。 */
    truncated: boolean;
}
export interface TerminalTab {
    tabId: string;
    title: string;
    command: string;
    state: TerminalState;
}
export interface ChatSession {
    id: string;
    title: string;
    createdAt: number;
    updatedAt: number;
    mode: ChatMode | (string & {});
    isPinned: boolean;
    parentId?: string;
    subagentType?: string;
    providerId?: string;
    model?: string;
    goal?: string;
    goalStatus?: string;
    reasoningEffort: string;
    totalInputTokens: number;
    totalOutputTokens: number;
    lastInputTokens: number;
}
export interface ChatToolCall {
    id: string;
    name: string;
    /** 参数超过 4000 字符时转为截断字符串并带 `argumentsTruncated`。 */
    arguments: JsonObject | string;
    argumentsTruncated?: boolean;
}
export interface ChatAttachment {
    fileName: string;
    containerPath: string;
    mimeType: string;
    sizeBytes: number;
    isImage: boolean;
}
export interface ChatMessage {
    id: string;
    role: 'user' | 'assistant' | 'tool' | (string & {});
    content: string;
    timestamp: number;
    toolName?: string;
    isError: boolean;
    isCompacted: boolean;
    isContextSummary: boolean;
    isCompactionMarker: boolean;
    inputTokens: number;
    outputTokens: number;
    cachedInputTokens: number;
    /** 思考文本，最多 8000 字符。 */
    reasoning?: string;
    reasoningTruncated?: boolean;
    /** 最多 50 条。 */
    toolCalls?: ChatToolCall[];
    /** 最多 20 条。 */
    attachments?: ChatAttachment[];
}
export interface ChatRun {
    running: boolean;
    /** `running` / `success` / `error` / `cancelled` / `idle` 等。 */
    status: string;
    error?: string;
    startedAt?: number;
    finishedAt?: number;
}
export interface ChatSessionListResult {
    sessions: ChatSession[];
}
export interface ChatSessionResult {
    session: ChatSession;
}
export interface ChatMessageListResult {
    sessionId: string;
    messages: ChatMessage[];
    hasMore: boolean;
}
export interface ChatQueuedMessage {
    messageId: string;
    text: string;
    createdAt: number;
    position: number;
}
export interface ChatQueuedMessagesResult {
    sessionId: string;
    messages: ChatQueuedMessage[];
}
export interface ChatFileResult {
    sessionId: string;
    messageId: string;
    fileName: string;
    path: string;
    sizeBytes: number;
    accepted: boolean;
}
/** `aicode.ui.pickFile` 返回的已选文件；`path` 为 `data://picked/…` 虚拟路径。 */
export interface PickedFile {
    name: string;
    path: string;
    size: number;
    mimeType: string;
}
export interface PickFileResult {
    /** 用户取消时为空数组。 */
    files: PickedFile[];
}
export interface ChatRunStateResult {
    sessionId: string;
    run: ChatRun;
    queuedCount?: number;
}
export interface ChatWaitForRunResult {
    sessionId: string;
    timedOut: boolean;
    run: ChatRun;
}
/** 待确认的工具调用。 */
export interface ToolApprovalRequest {
    id: string;
    toolName: string;
    title: string;
    summary: string;
    details: string;
    argsPreview: string;
    sessionId: string;
    /** 非空时才能提交 `always`。 */
    rememberablePatterns: string[];
    rememberDisabledReason?: string;
}
export interface UserQuestionOption {
    label: string;
    description: string;
}
export interface UserQuestionItem {
    question: string;
    header: string;
    multiSelect: boolean;
    options: UserQuestionOption[];
}
export interface PendingUserQuestion {
    id: string;
    sessionId: string;
    questions: UserQuestionItem[];
}
export interface PlanApprovalRequest {
    id: string;
    sessionId?: string;
    reason: string;
}
export interface ChatApprovalsResult {
    sessionId: string;
    /** 没有待处理项时为 null。 */
    tool: ToolApprovalRequest | null;
    question: PendingUserQuestion | null;
    plan: PlanApprovalRequest | null;
}
/** `chat.resolveQuestion` 的答案项。 */
export interface UserQuestionAnswer {
    question: string;
    selected: string[];
    customText?: string;
}
/** 插件自己注册的提供商当前配置的模型列表。 */
export interface ProviderModelsResult {
    providerId: string;
    /** 本次操作的模型；仅 addModel / deleteModel 返回。 */
    model?: string;
    models: string[];
    selectedModel: string;
}
/** `providers.register` 的参数；同一 ID 再次注册会刷新路由字段。 */
export interface ProviderRegisterOptions {
    /** 本插件内的局部 ID。 */
    providerId: string;
    name: string;
    /** 上游格式；分别复用宿主现有的 OpenAI / Anthropic / Gemini 适配器。 */
    format: 'openai' | 'anthropic' | 'gemini';
    /** `http` / `https` 绝对地址。 */
    baseUrl: string;
    /** 新版统一端点：OpenAI 为 Responses API，Gemini 为 Interactions API。 */
    useResponseApi?: boolean;
    /** OpenAI Responses 的持久 WebSocket 续传，仅在 `useResponseApi` 开启时可用。 */
    useResponseWebSocket?: boolean;
}
export interface ProviderRegisterResult {
    providerId: string;
    format: 'openai' | 'anthropic' | 'gemini';
    baseUrl: string;
    useResponseApi: boolean;
    useResponseWebSocket: boolean;
    created: boolean;
}
/** `providers.addModel` 可一并写入的模型元数据；未提供的字段保留自动解析值。 */
export interface ProviderModelMetadata {
    contextTokens?: number;
    displayName?: string;
    inputTokens?: number | null;
    outputTokens?: number | null;
    supportsTools?: boolean;
    supportsVision?: boolean;
    supportsReasoning?: boolean;
    supportsCustomTemperature?: boolean;
    supportsImageOutput?: boolean;
    modelType?: 'chat' | 'embedding';
    reasoningLevels?: string[] | null;
    reasoningCanDisable?: boolean;
    reasoningBudgetMin?: number | null;
    reasoningBudgetMax?: number | null;
    reasoningDefaultLevel?: string | null;
    inputCostUsdPerM?: number | null;
    outputCostUsdPerM?: number | null;
    cacheReadCostUsdPerM?: number | null;
    cacheWriteCostUsdPerM?: number | null;
}
export interface ModelProviderInfo {
    id: string;
    name: string;
    type: string;
    enabled: boolean;
    hasKey: boolean;
    isPlugin: boolean;
    isDefault: boolean;
    defaultModel: string;
    selectedModel: string;
    modelCount: number;
}
export interface ModelInfo {
    id: string;
    displayName: string;
    contextTokens: number;
    inputTokens: number | null;
    outputTokens: number | null;
    supportsTools: boolean;
    supportsVision: boolean;
    supportsReasoning: boolean;
    supportsCustomTemperature: boolean;
    supportsImageOutput: boolean;
    modelType: string;
    reasoningLevels?: string[];
    reasoningDefaultLevel?: string;
    inputCostUsdPerM?: number;
    outputCostUsdPerM?: number;
    cacheReadCostUsdPerM?: number;
    cacheWriteCostUsdPerM?: number;
    source: string;
}
export interface ModelHandle {
    id: string;
    providerId: string;
    model: string;
    name?: string;
    params: {
        reasoningEffort?: string;
        maxOutputTokens?: number;
        temperature?: number;
    };
    createdAt: number;
}
export interface ModelProviderState {
    signature?: string;
    thinkingBlocksJson?: string;
}
export interface ModelToolCall {
    id: string;
    name: string;
    /** 单条超过 64 KiB 时转为截断字符串并带 `argumentsTruncated`。 */
    arguments: JsonObject | string;
    argumentsTruncated?: boolean;
}
export interface ModelImage {
    mimeType: string;
    /** 输出图片为 base64；输入图片也可用 `path` 指定文件。 */
    base64?: string;
    path?: string;
}
export interface ModelMessage {
    role: 'user' | 'assistant' | 'tool';
    content: string;
    /** `user` 可带图片。 */
    images?: ModelImage[];
    /** `assistant` 上一轮的工具调用。 */
    toolCalls?: ModelToolCall[];
    reasoning?: string;
    providerState?: ModelProviderState;
    /** `tool` 消息必填，需匹配前面 assistant 的某个 `toolCalls[].id`。 */
    toolCallId?: string;
    /** `tool` 消息必填。 */
    name?: string;
}
export interface ModelToolDefinition {
    /** `app` 引用宿主内置 / MCP 工具，`custom` 由插件自己执行。 */
    type: 'app' | 'custom';
    name: string;
    description?: string;
    inputSchema?: JsonObject;
}
export interface ModelParams {
    reasoningEffort?: string;
    maxOutputTokens?: number;
    temperature?: number;
}
export interface ModelCreateOptions {
    providerId: string;
    model: string;
    name?: string;
    systemPrompt?: string;
    params?: ModelParams;
}
export interface ModelStartOptions {
    handleId: string;
    messages: ModelMessage[];
    tools?: ModelToolDefinition[];
    systemPrompt?: string;
    params?: ModelParams;
}
export interface ModelReadOptions {
    streamId: string;
    /** 上次读取返回的 cursor；首次省略或传 0。 */
    cursor?: number;
    maxEvents?: number;
    /** 没有新事件时的最长等待，默认 10000。 */
    waitMs?: number;
}
export type ModelStreamEvent = {
    type: 'text';
    text: string;
} | {
    type: 'reasoning';
    text: string;
} | {
    type: 'toolCall';
    name: string;
} | {
    type: 'retry';
    attempt: number;
    maxRetries: number;
    error: {
        code: string;
        statusCode?: number;
    };
} | {
    type: 'keySwitch';
    index: number;
    total: number;
};
export interface ModelFinal {
    content: string;
    contentTruncated?: boolean;
    reasoning?: string;
    reasoningTruncated?: boolean;
    /** 最多 32 条。 */
    toolCalls?: ModelToolCall[];
    toolCallsTruncated?: boolean;
    providerState?: ModelProviderState;
    images?: ModelImage[];
    imageCount?: number;
    imagesTruncated?: boolean;
    stopReason?: string;
    stopDetail?: string;
    usage: {
        input: number;
        output: number;
        cachedInput: number;
        cacheCreation: number;
    };
    durationMs: number;
}
export interface ModelReadResult {
    streamId: string;
    events: ModelStreamEvent[];
    cursor: number;
    done: boolean;
    status?: 'success' | 'error' | 'cancelled';
    final?: ModelFinal;
    error?: {
        code: string;
        message: string;
        partialContent?: string;
    };
}
export interface HostToolInfo {
    name: string;
    description: string;
    /** `builtin` / `mcp` 等。 */
    type: string;
    permissionPolicy: string;
    capabilities: string[];
    /** 仅 `includeSchema` 为 true 时出现。 */
    inputSchema?: JsonObject;
}
export interface ToolsListResult {
    tools: HostToolInfo[];
}
export interface ToolExecuteResult {
    status: ToolResultStatus;
    data?: JsonValue;
    message?: string;
    code?: string;
    images?: ModelImage[];
    imagesTruncated?: boolean;
    dataTruncated?: boolean;
}
export interface ToolExecuteOptions {
    sessionId?: string;
    context?: {
        path?: string;
        selection?: string;
        language?: string;
    };
    /** 默认 120000，范围 1000–600000。 */
    timeoutMs?: number;
}
export interface ToolsPendingResult {
    /** 没有待审批请求时为 null。 */
    approval: ToolApprovalRequest | null;
}
export interface McpStatusResult {
    servers: Array<{
        name: string;
        state: string;
        toolCount: number;
        error: string | null;
    }>;
}
export interface HttpRequestOptions {
    url: string;
    method?: 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' | (string & {});
    headers?: Record<string, string>;
    body?: string;
    /** 单位秒，默认 30。 */
    timeout?: number;
}
export interface HttpResponse {
    status: number;
    headers: Record<string, string>;
    /** 响应体，上限 1 MiB。 */
    body: string;
}
export interface AppInfo {
    packageName: string;
    versionName: string;
    versionCode: number;
    /** 宿主插件 API 版本，如 `1.1.0`。 */
    pluginApi: string;
    sdkInt: number;
    languageTag: string;
    isForeground: boolean;
}
export type LogLevel = 'debug' | 'info' | 'warn' | 'error';
export interface OverlayInfo {
    overlayId: string;
    pluginId: string;
    width: number;
    height: number;
    /** 创建结果的位置，单位为屏幕像素。 */
    x: number;
    y: number;
    draggable: boolean;
    snap: string;
    visibilityPolicy: OverlayVisibilityPolicy;
}
export interface OverlaySelfInfo extends OverlayInfo {
    /** 当前显示位置，单位为 dp。 */
    x: number;
    y: number;
    density: number;
    foreground: boolean;
}
export interface OverlayRect {
    left: number;
    top: number;
    width: number;
    height: number;
    topRadius?: number;
    bottomRadius?: number;
    coversBottom?: boolean;
}
export interface OverlayCreateOptions {
    /** 清单 `contributes.overlay.surfaces[].id`；省略时取第一个。 */
    surface?: string;
    width?: number;
    height?: number;
    visibilityPolicy?: OverlayVisibilityPolicy;
    x?: number;
    y?: number;
}
export interface OverlayMessage {
    type: string;
    [key: string]: JsonValue;
}
/** 宿主注入的页面桥；页面脚本加载 `/__aicode/aicode.js` 后可用。 */
export interface AicodeBridge {
    /** 读取当前页面上下文；未使用的字段不出现。 */
    context(): Promise<AicodeContext>;
    /** 轻量 Toast 提示。 */
    toast(message: string): Promise<{
        ok: boolean;
    }>;
    /** 在对话中显示可关闭提示条；按钮点击回调同插件进程的 handler。 */
    tip(options: {
        title?: string;
        text: string;
        action?: {
            label: string;
            handler: string;
        };
    }): Promise<{
        /** 提示条实例 ID。 */
        tipId: string;
        /** 是否已入队；宿主同一时刻只展示有限条提示。 */
        queued: boolean;
    }>;
    app: {
        /** App 是否有 Activity 处于 STARTED。 */
        isForeground(): Promise<boolean>;
        info(): Promise<AppInfo>;
    };
    ui: {
        /** 关闭插件页并回到打开前的位置。 */
        close(): Promise<{
            ok: boolean;
        }>;
        /** 用系统浏览器打开 http/https 链接。 */
        openUrl(url: string): Promise<{
            ok: boolean;
        }>;
        /**
         * 用系统对应 App 打开文件：APK（含 .apks / .xapk）走系统安装器，其余按 MIME 打开。
         * 返回 `install: true` 表示已拉起系统安装器。
         */
        openFile(path: string, options?: {
            name?: string;
            mimeType?: string;
            channel?: ExecutionChannel;
        }): Promise<{
            ok: boolean;
            install: boolean;
        }>;
        /**
         * 拉起系统文件选择器，把选中的文件复制到插件数据目录 `data://picked/` 下。
         * `options.multiple` 为 true 时允许多选（最多返回 20 个）；用户取消返回空数组。
         */
        pickFile(options?: {
            multiple?: boolean;
            mimeTypes?: string[];
        }): Promise<PickFileResult>;
        /** 打开或关闭页面内全屏弹层，并上报挖孔矩形。 */
        setOverlay(visible: boolean, rect?: OverlayRect): Promise<{
            ok: boolean;
        }>;
        /**
         * 接管页面内返回；handler 同步返回 true 表示已处理。
         * 解析为注销函数。
         */
        onBack(handler: () => boolean): Promise<() => void>;
    };
    /** 订阅宿主与插件进程事件，返回取消订阅函数。 */
    events: {
        on<T = JsonValue>(handler: (event: AicodeEvent<T>) => void): () => void;
    };
    /** 宿主托管的系统浮层。 */
    overlay: {
        create(options?: OverlayCreateOptions): Promise<OverlayInfo>;
        update(overlayId: string, options: {
            dx?: number;
            dy?: number;
            width?: number;
            height?: number;
            visible?: boolean;
            visibilityPolicy?: OverlayVisibilityPolicy;
        }): Promise<{
            ok: boolean;
        }>;
        close(overlayId: string): Promise<{
            ok: boolean;
        }>;
        /** 浮层页面关闭自身。 */
        close(): Promise<null>;
        self(): Promise<OverlaySelfInfo>;
        /** 浮层页面上报拖拽区域，单位为 CSS 像素。 */
        setDragRegion(rect: {
            left: number;
            top: number;
            width: number;
            height: number;
        }): Promise<void>;
        moveBy(dx: number, dy: number): Promise<void>;
        resize(width: number, height: number, options?: {
            animate?: boolean;
            x?: number;
            y?: number;
        }): Promise<{
            width: number;
            height: number;
        }>;
        setVisibilityPolicy(policy: OverlayVisibilityPolicy): Promise<void>;
        /** 接收宿主消息：state / click / dragStart / dragEnd / longPress / snap。 */
        onMessage(handler: (message: OverlayMessage) => void): () => void;
        /** 把交互或状态回传给插件进程；需要插件实现 overlay.message handler。 */
        postMessage(payload?: JsonValue): Promise<void>;
    };
    /** 调用同一插件常驻进程的 handler；不支持跨插件调用。 */
    invoke<T = unknown>(handler: string, args?: Record<string, unknown>): Promise<T>;
    /** 在当前工作区执行一次性命令；`timeout` 单位秒，默认 30、上限 300。 */
    bash(command: string, options?: {
        timeout?: number;
        channel?: ExecutionChannel;
    }): Promise<BashResult>;
    /** 通过 Shizuku 在 Android 系统执行命令；需插件声明范围且使用者已单独授权。 */
    shizuku: {
        exec(command: string, options?: {
            timeout?: number;
            /** 执行命令前从工作区推送到宿主临时目录的文件。 */
            push?: ShizukuTransferFile[];
            /** 命令执行后从宿主临时目录拉回工作区的文件。 */
            pull?: ShizukuTransferFile[];
        }): Promise<BashResult>;
    };
    terminal: {
        run(command: string, options?: {
            title?: string;
            channel?: ExecutionChannel;
        }): Promise<TerminalRunResult>;
        poll(tabId: string, offset: number): Promise<TerminalPollResult>;
        stop(tabId: string): Promise<{
            ok: boolean;
        }>;
        close(tabId: string): Promise<{
            ok: boolean;
        }>;
        /** `appendNewline` 默认 true。 */
        write(tabId: string, text: string, options?: {
            appendNewline?: boolean;
        }): Promise<{
            ok: boolean;
        }>;
        list(): Promise<TerminalTab[]>;
    };
    chat: {
        listSessions(options?: {
            includeSubagents?: boolean;
            limit?: number;
        }): Promise<ChatSessionListResult>;
        createSession(options?: {
            title?: string;
            mode?: ChatMode;
        }): Promise<ChatSessionResult>;
        listMessages(sessionId: string, options?: {
            limit?: number;
            before?: number;
            after?: number;
        }): Promise<ChatMessageListResult>;
        /** 只表示请求已受理；需要聊天页存活。`options.interject` 为 true 时目标会话忙碌则不进队列，改为用户插话搭车送达。 */
        sendMessage(sessionId: string, text: string, options?: {
            interject?: boolean;
        }): Promise<{
            sessionId: string;
            accepted: boolean;
            messageId?: string;
        }>;
        listQueuedMessages(sessionId: string): Promise<ChatQueuedMessagesResult>;
        cancelMessage(sessionId: string, options?: {
            messageId?: string;
            all?: boolean;
        }): Promise<{
            sessionId: string;
            cancelled: number;
        }>;
        editMessage(sessionId: string, messageId: string, text: string): Promise<{
            sessionId: string;
            messageId: string;
            queued: boolean;
            ok: boolean;
        }>;
        sendFile(sessionId: string, path: string, options?: {
            name?: string;
            mimeType?: string;
            text?: string;
            channel?: ExecutionChannel;
        }): Promise<ChatFileResult>;
        setDraft(text: string, options?: {
            sessionId?: string;
            append?: boolean;
        }): Promise<{
            sessionId?: string;
            accepted: boolean;
        }>;
        /** 读取输入框文本草稿（不含附件）；`options.sessionId` 缺省当前会话，不要求聊天页存活。 */
        getDraft(options?: {
            sessionId?: string;
        }): Promise<{
            sessionId: string;
            text: string;
        }>;
        stop(sessionId: string): Promise<{
            sessionId: string;
            accepted: boolean;
        }>;
        openSession(sessionId: string): Promise<{
            sessionId: string;
            accepted: boolean;
        }>;
        getSession(sessionId: string): Promise<ChatSessionResult>;
        renameSession(sessionId: string, title: string): Promise<{
            ok: boolean;
        }>;
        pinSession(sessionId: string, pinned: boolean): Promise<{
            ok: boolean;
        }>;
        /** 提交删除请求；accepted 表示已入队。 */
        deleteSession(sessionId: string): Promise<{
            sessionId: string;
            accepted: boolean;
        }>;
        getRunState(sessionId: string): Promise<ChatRunStateResult>;
        waitForRun(sessionId: string, options?: {
            timeoutMs?: number;
        }): Promise<ChatWaitForRunResult>;
        listApprovals(sessionId: string): Promise<ChatApprovalsResult>;
        /** `always` 仅在 `rememberablePatterns` 非空时可用。 */
        resolveToolApproval(sessionId: string, requestId: string, choice: ApprovalChoice): Promise<{
            ok: boolean;
        }>;
        resolveQuestion(sessionId: string, requestId: string, answers: UserQuestionAnswer[]): Promise<{
            ok: boolean;
        }>;
        resolvePlanApproval(sessionId: string, requestId: string, choice: PlanApprovalChoice): Promise<{
            ok: boolean;
        }>;
    };
    /**
     * 在运行时注册与维护本插件自己的提供商。
     * 其它插件或用户自建的条目一律按不存在处理。
     */
    providers: {
        /** 注册或更新一个提供商；同一局部 ID 再次注册会刷新格式、地址与新端点开关。 */
        register(providerId: string, options: Omit<ProviderRegisterOptions, 'providerId'>): Promise<ProviderRegisterResult>;
        /** 注销本插件注册过的一个提供商。 */
        unregister(providerId: string): Promise<{
            providerId: string;
            removed: boolean;
        }>;
        /** 更新服务地址；本机服务端口变化时不必重传完整注册信息。 */
        setBaseUrl(providerId: string, baseUrl: string): Promise<{
            providerId: string;
            baseUrl: string;
        }>;
        /** 读取当前配置的模型列表；不访问上游服务。 */
        listModels(providerId: string): Promise<ProviderModelsResult>;
        /** 追加模型；重复添加视为成功，尚无选中模型时自动选中该模型。 */
        addModel(providerId: string, model: string, options?: ProviderModelMetadata): Promise<ProviderModelsResult>;
        /** 删除模型；不存在视为成功，删除的是选中模型时回退到剩余模型。 */
        deleteModel(providerId: string, model: string): Promise<ProviderModelsResult & {
            removed: boolean;
        }>;
        /** 修改模型上下文窗口，用于自动识别不到的模型。 */
        setModelContext(providerId: string, model: string, contextTokens: number): Promise<{
            providerId: string;
            model: string;
            contextTokens: number;
        }>;
        /** 设置插件提供商的 API Key；空串清除，旧值不会返回。 */
        setApiKey(providerId: string, apiKey: string): Promise<{
            providerId: string;
            hasKey: boolean;
        }>;
    };
    /** 模型句柄；需要清单声明 `contributes.modelAccess`。 */
    model: {
        listProviders(): Promise<{
            providers: ModelProviderInfo[];
        }>;
        listModels(providerId: string | {
            providerId: string;
        }): Promise<{
            providerId: string;
            models: ModelInfo[];
        }>;
        create(options: ModelCreateOptions): Promise<{
            handle: ModelHandle;
        }>;
        close(handleId: string | {
            handleId: string;
        }): Promise<{
            ok: boolean;
        }>;
        start(options: ModelStartOptions): Promise<{
            streamId: string;
        }>;
        read(options: ModelReadOptions): Promise<ModelReadResult>;
        cancel(streamId: string | {
            streamId: string;
        }): Promise<{
            ok: boolean;
        }>;
        /** `start` + `read` 循环，逐条回调事件并返回最终 read 结果。 */
        stream(options: Omit<ModelStartOptions, 'waitMs'> & {
            waitMs?: number;
        }, onEvent: (event: ModelStreamEvent) => void): Promise<ModelReadResult>;
    };
    fs: {
        read(path: string, options?: FsOptions): Promise<FsReadResult>;
        write(path: string, content: string, options?: FsOptions): Promise<void>;
        list(path: string, options?: FsOptions): Promise<FsListResult>;
        delete(path: string, options?: FsOptions): Promise<void>;
        stat(path: string, options?: FsOptions): Promise<FsStatResult>;
        mkdir(path: string, options?: FsOptions): Promise<void>;
        /** 目标已存在时返回 `FILE_EXISTS`。 */
        rename(from: string, to: string, options?: FsOptions): Promise<void>;
        copy(from: string, to: string, options?: FsOptions & {
            overwrite?: boolean;
        }): Promise<void>;
        append(path: string, content: string, options?: FsOptions): Promise<void>;
        readBinary(path: string, options?: FsOptions): Promise<FsBinaryResult>;
        writeBinary(path: string, base64: string, options?: FsOptions): Promise<void>;
        /** 订阅文件来源变化；解析为取消订阅函数。 */
        watch(path: string, options: FsWatchOptions, handler: (event: FsChangeEvent) => void): Promise<() => Promise<void>>;
        watch(path: string, handler: (event: FsChangeEvent) => void): Promise<() => Promise<void>>;
    };
    clipboard: {
        read(): Promise<{
            text: string;
        }>;
        write(text: string): Promise<{
            ok: boolean;
        }>;
    };
    share: {
        text(text: string, options?: {
            title?: string;
        }): Promise<{
            ok: boolean;
        }>;
    };
    /** 插件私有加密键值存储；值上限 64 KiB。 */
    secrets: {
        get(key: string): Promise<{
            value: string;
        }>;
        set(key: string, value: string): Promise<{
            ok: boolean;
        }>;
        delete(key: string): Promise<{
            ok: boolean;
        }>;
        list(): Promise<{
            keys: string[];
        }>;
    };
    /** 仅本次用户决定；不会覆盖宿主权限策略或记忆授权。 */
    permissions: {
        request(options: PermissionRequest): Promise<PermissionDecision>;
        cancel(requestId: string): Promise<{
            cancelled: boolean;
        }>;
    };
    /**
     * 宿主工具目录与执行；只允许内置 / MCP 工具。
     * 执行 `Shizuku` 工具需清单声明 `contributes.shizuku` 且使用者已在插件详情中授权，
     * 否则返回 SHIZUKU_NOT_DECLARED / SHIZUKU_NOT_AUTHORIZED。
     */
    tools: {
        list(options?: {
            includeSchema?: boolean;
        }): Promise<ToolsListResult>;
        execute(name: string, args: Record<string, unknown>, options?: ToolExecuteOptions): Promise<ToolExecuteResult>;
        pending(sessionId?: string): Promise<ToolsPendingResult>;
        resolve(requestId: string, choice: ApprovalChoice): Promise<{
            ok: boolean;
        }>;
    };
    mcp: {
        status(): Promise<McpStatusResult>;
    };
    /** 宿主代理 HTTP 请求；不跟随重定向、不注入宿主凭据。 */
    http: {
        request(options: HttpRequestOptions): Promise<HttpResponse>;
    };
    log: {
        write(level: LogLevel, message: string, options?: {
            tag?: string;
        }): Promise<{
            ok: boolean;
        }>;
    };
    /** 设置 CSS 变量并派发 `aicode:theme` 事件。 */
    applyTheme(variables: Record<string, string | number>): void;
}
/** 宿主注入的组件库全局对象（`/__aicode/aicode-ui-vue.js`）。 */
export interface AicodeUI {
    install(app: unknown): void;
    renderMarkdown(text: string): string;
    icons: Record<string, string>;
    components: Record<string, unknown>;
}
