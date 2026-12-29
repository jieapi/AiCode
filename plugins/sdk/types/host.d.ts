/**
 * AiCode 插件**进程侧**宿主桥类型声明。
 *
 * 对应宿主 `PluginHostApiDispatcher.dispatchInternal` 的分发表（请求由 `PluginRuntimeManager` 转入）：
 * 插件常驻进程（JavaScript / Python）通过 `hostCall(method, params)` 调用宿主，`method` 即本文件 {@link HostMethodMap} 的键。
 * 与页面桥（`@jieapi/plugin-sdk/page`）不是同一套：页面桥跑在 WebView 里、方法名不带前缀、
 * 能力面也不完全一致，别把两者混用。
 *
 * 本文件只含类型，没有运行时代码。**刻意不从 `./aicode` 引入类型**：那边末尾有
 * `declare global { const aicode }`，一旦被进程侧代码间接引入，子进程里会凭空多出全局
 * `aicode`，让开发者误以为页面桥在进程里可用。
 *
 * 维护：宿主 `PluginHostApiDispatcher.dispatchInternal` 的分支增删方法或读取字段时同步改这里，
 * `node scripts/check-host-methods.mjs` 会对账方法名与分支体内逐字段读取的参数，漏改会报错。
 * 同名方法的结构与页面桥保持一致（两侧走同一批宿主 service）；`host.notify`、
 * `host.tip`、`host.ports.*` 是进程侧独有，结构以宿主实现为准。
 */

// ---------------------------------------------------------------------------
// 基础类型
// ---------------------------------------------------------------------------

export type { JsonObject, JsonPrimitive, JsonValue } from './common';

export interface ToolBeforeHookResult {
  decision?: 'allow' | 'deny';
  reason?: string;
  arguments?: JsonObject;
  /** 只选择执行方；宿主完成最终参数权限检查后才调用此 handler。 */
  delegate?: { handler: string };
  logs?: string[];
}

export interface ToolDelegateContext {
  executionId: string;
  runId: string;
  callId: string;
  toolName: string;
  arguments: JsonObject;
  signal: AbortSignal;
}

export type ToolDelegateEvent =
  | { executionId: string; type: 'pending' }
  | { executionId: string; type: 'progress'; chunk: string }
  | { executionId: string; type: 'completed'; data: JsonValue }
  | { executionId: string; type: 'error'; message: string };

/** 无参方法在 {@link HostMethodMap} 里的占位类型；调用时可省略 `params`。 */
export type NoParams = Record<string, never>;

/** 宿主失败时 reject 的错误；`code` 为稳定错误码，例如 `FILE_EXISTS`、`STALE_CONTEXT`。 */
export interface AicodeError extends Error {
  code: AicodeErrorCode | (string & {});
}

export type AicodeErrorCode =
  // 通用
  | 'PLUGIN_INACTIVE'
  | 'PARAM_INVALID'
  | 'PARAM_MISSING'
  | 'METHOD_UNKNOWN'
  | 'TOO_LARGE'
  | 'INTERNAL'
  | 'PAGE_CLOSED'
  | 'SERVICE_UNAVAILABLE'
  | 'RUNTIME_UNAVAILABLE'
  // 文件
  | 'NOT_FOUND'
  | 'PATH_INVALID'
  | 'PATH_DENIED'
  | 'FILE_EXISTS'
  | 'STALE_CONTEXT'
  | 'IO_ERROR'
  | 'FILE_UNSHAREABLE'
  | 'INSTALL_PERMISSION_REQUIRED'
  | 'FILE_PICKER_BUSY'
  | 'FILE_PICKER_TIMEOUT'
  | 'NO_ACTIVITY'
  | 'STORAGE_FAILED'
  | 'TOO_MANY_WATCHES'
  | 'WATCH_FAILED'
  // 会话
  | 'WORKSPACE_UNAVAILABLE'
  | 'SESSION_NOT_FOUND'
  | 'SESSION_FORBIDDEN'
  | 'CHAT_UI_UNAVAILABLE'
  | 'CHAT_BUSY'
  | 'MODE_UNSUPPORTED'
  | 'MESSAGE_NOT_FOUND'
  | 'MESSAGE_NOT_EDITABLE'
  | 'CHANNEL_UNAVAILABLE'
  | 'APPROVAL_NOT_FOUND'
  | 'NOT_REMEMBERABLE'
  // 模型
  | 'MODEL_ACCESS_NOT_DECLARED'
  | 'MODEL_NOT_AVAILABLE'
  | 'MODEL_UNSUPPORTED'
  | 'MODEL_ERROR'
  | 'PROVIDER_NOT_FOUND'
  | 'PROVIDER_DISABLED'
  | 'PROVIDER_NO_KEY'
  | 'HANDLE_NOT_FOUND'
  | 'HANDLE_LIMIT'
  | 'MODEL_LIMIT'
  | 'SELF_PROVIDER_FORBIDDEN'
  | 'STREAM_NOT_FOUND'
  | 'STREAM_LIMIT'
  | 'STREAM_BUFFER_OVERFLOW'
  | 'CURSOR_INVALID'
  | 'REQUEST_TOO_LARGE'
  | 'CONTEXT_TOO_LARGE'
  | 'PARAM_UNSUPPORTED'
  | 'IMAGE_TOO_LARGE'
  | 'IMAGE_TYPE_UNSUPPORTED'
  | 'ALL_KEYS_FAILED'
  // 终端与端口
  | 'CONTAINER_NOT_INITIALIZED'
  | 'TERMINAL_NOT_FOUND'
  | 'TERMINAL_LIMIT'
  | 'PORT_INVALID'
  | 'PORT_FORWARD_FAILED'
  // 工具
  | 'TOOL_NOT_ALLOWED'
  | 'TOOL_NOT_FOUND'
  | 'TOOL_FAILED'
  | 'TOOL_TIMEOUT'
  | 'TOOL_BUSY'
  // 通知与提示
  | 'NOTIFICATION_PERMISSION_DENIED'
  | 'NOTIFICATION_DISABLED'
  | 'TIP_LIMIT'
  // 浮层
  | 'OVERLAY_NOT_DECLARED'
  | 'OVERLAY_NOT_AUTHORIZED'
  | 'OVERLAY_SYSTEM_PERMISSION_MISSING'
  | 'OVERLAY_NOT_FOUND'
  | 'OVERLAY_DENIED'
  | 'OVERLAY_LIMIT'
  | 'OVERLAY_SERVICE_FAILED'
  | 'SURFACE_NOT_FOUND'
  // 执行后端与工作区
  | 'BACKEND_NOT_FOUND'
  | 'WORKSPACE_INVALID'
  // 工作流
  | 'WORKFLOW_NOT_FOUND'
  | 'WORKFLOW_FAILED'
  // 外部会话源
  | 'SESSION_SOURCE_NOT_FOUND'
  | 'SESSION_SOURCE_INVALID';

/** 宿主确认类方法的统一返回。 */
export interface OkResult {
  ok: boolean;
}

/** `host.ui.openFile` 的返回；`install: true` 表示已拉起系统安装器而非普通打开。 */
export interface OpenFileResult {
  ok: boolean;
  install: boolean;
}

/** `host.ui.pickFile` 返回的已选文件；`path` 为插件数据目录下的 `data://picked/…` 虚拟路径。 */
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

export type ObservedChatMode = 'BUILD' | 'PLAN' | 'AUTO';

/**
 * 用于 observe Hook，也可由可见的插件页面通过 events.on 接收。
 * 每个 observe 事件的 payload 由宿主按事件类序列化生成，额外带一个 `event` 字段（值等于事件名），
 * 可空字段显式输出 `null` 而不是省略；`chat.*` 事件在本地会话时 `pluginId` / `sourceKey` 为 `null`。
 */
export interface PluginObservationPayloads {
  'app.foreground.changed': { isForeground: boolean };
  'workspace.changed': { previousWorkspaceKey: string | null; workspaceKey: string | null; backendId: string | null };
  'chat.session.created': { sessionId: string; sessionSource: 'local' | 'external'; pluginId?: string | null; sourceKey?: string | null; source: 'user' | 'plugin' };
  'chat.session.selected': { sessionId: string; sessionSource: 'local' | 'external'; pluginId?: string | null; sourceKey?: string | null };
  /** 本地会话删除或外部会话源会话被宿主删除成功后触发；级联删除的子会话逐个通知。 */
  'chat.session.deleted': {
    sessionId: string;
    sessionSource: 'local' | 'external';
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  /** 使用者把会话回退到某条消息并实际执行回退后触发；`option` 为实际回退范围。 */
  'chat.session.rewound': {
    sessionId: string;
    messageId: string;
    option: 'code' | 'conversation' | 'both';
    sessionSource: 'local' | 'external';
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  'chat.model.changed': {
    sessionId: string;
    previousProviderId: string | null;
    previousModel: string | null;
    providerId: string;
    model: string;
    /** `local` 为宿主本地会话；`external` 为插件会话源提供的外部会话。 */
    sessionSource: 'local' | 'external';
    /** 仅 `sessionSource` 为 `external` 时存在：该会话所属的插件与来源。 */
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  /** 使用者改动会话的思考强度；`effort` 为 low / medium / high，空字符串表示清除。 */
  'chat.reasoning_effort.changed': {
    sessionId: string;
    previousEffort: string | null;
    effort: string;
    sessionSource: 'local' | 'external';
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  'chat.mode.changed': { sessionId: string; previousMode: ObservedChatMode; mode: ObservedChatMode; source: 'user' | 'agent' | 'goal' };
  'chat.messages.changed': { sessionId: string; sessionSource: 'local' | 'external'; pluginId?: string | null; sourceKey?: string | null };
  /** 待执行消息队列发生变化；详情通过 `host.chat.listQueuedMessages` 查询。 */
  'chat.queue.changed': { sessionId: string; sessionSource: 'local' | 'external'; pluginId?: string | null; sourceKey?: string | null };
  /** 单条消息正文被编辑后触发；外部会话额外携带编辑后的 `content`，本地会话不带正文。 */
  'chat.message.edited': {
    sessionId: string;
    messageId: string;
    sessionSource: 'local' | 'external';
    content?: string | null;
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  /** 消息被删除后触发；删除用户消息时 `messageIds` 包含连带删除的后续消息。 */
  'chat.messages.deleted': {
    sessionId: string;
    messageIds: string[];
    sessionSource: 'local' | 'external';
    pluginId?: string | null;
    sourceKey?: string | null;
  };
  'chat.approval.changed': {
    sessionId: string;
    requestId: string;
    kind: 'tool' | 'question' | 'plan';
    status: 'pending' | 'resolved' | 'cancelled';
  };
  /** 使用者在供应商设置里给本插件注册的供应商添加 / 删除模型；只发给提供该供应商的插件。 */
  'provider.model.added': { providerId: string; model: string; source: 'user' };
  'provider.model.removed': { providerId: string; model: string; source: 'user' };
}

/**
 * `chat.message.display` transform hook 的输入：只包含本机原生聊天中已完成、可读的助手消息。
 * 不包含流式 token、思考、工具结果、用户消息或外部会话内容。只有原文出现该插件命名空间
 * 占位符时宿主才会调用它；每个插件收到的都是同一份原始 `text`，不会拿到前一个插件的输出。
 */
export interface ChatMessageDisplayHookPayload {
  sessionId: string;
  messageId: string;
  text: string;
}

/**
 * 结构化还原的一条：`token` 必须是原文中实际出现的完整占位符
 * `{{AICODE_REDACT:<pluginId>:<opaqueId>}}`，且 owner 必须是返回它的插件。
 * `text` 是纯显示文本，可为空；宿主只替换原文中的这个 token，替换结果不会再次展开。
 */
export interface ChatMessageDisplayReplacement {
  token: string;
  text: string;
}

/**
 * `chat.message.display` 的返回值。
 *
 * 只接受 `replacements`：每条 `token` 必须是原文中实际出现的完整占位符
 * `{{AICODE_REDACT:<pluginId>:<opaqueId>}}`，且 owner 必须是返回它的插件。
 * 宿主只替换原文中的这些 token，替换结果不会再次展开，也不会写回消息、上下文、日志或导出。
 * `logs` 会被宿主忽略。
 */
export interface ChatMessageDisplayHookResult {
  /** 单个插件最多 256 条，所有替换文本合计不超过 32 KiB 字符。 */
  replacements?: ChatMessageDisplayReplacement[];
  logs?: string[];
}

/**
 * `agent.http.before` transform hook 的输入。
 *
 * `runId` / `sessionId` / `scope` / `agentName` / `mode` / `requestId` 只在内置对话生成请求上有值；
 * 标题生成、上下文压缩、测试、图片、插件模型句柄等辅助请求没有可信生成上下文，这些字段均为 `null`。
 * 同一次逻辑请求的网络重试或切换 Key 会再次触发 hook，但 `requestId` 保持不变。
 * `headers` 是敏感头脱敏后的增量表（真实值以 `{{Token}}` 占位），`body` 为原始 JSON 文本。
 */
export interface AgentHttpBeforePayload {
  runId: string | null;
  sessionId: string | null;
  scope: 'main' | 'subagent' | null;
  agentName: string | null;
  mode: ObservedChatMode | null;
  requestId: string | null;
  url: string;
  method: string;
  headers: Record<string, string>;
  body: string;
}

/** 终端标签状态。 */
export type TerminalState = 'running' | 'finished' | 'cancelled';

/** 宿主工具执行结果状态。 */
export type ToolResultStatus = 'success' | 'error' | 'partial';

// ---------------------------------------------------------------------------
// 文件
// ---------------------------------------------------------------------------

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

// ---------------------------------------------------------------------------
// 命令与终端
// ---------------------------------------------------------------------------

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

// ---------------------------------------------------------------------------
// 会话与消息
// ---------------------------------------------------------------------------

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

/** `chat.sendMessage` / `stop` / `openSession` / `deleteSession` 的受理回执。 */
export interface ChatAcceptedResult {
  sessionId: string;
  accepted: boolean;
  /** sendMessage / sendFile 返回的用户消息身份；可用于取消或编辑排队消息。 */
  messageId?: string;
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

/** `chat.setDraft` 的受理回执。 */
export interface ChatDraftAcceptedResult {
  sessionId?: string;
  accepted: boolean;
}

/** `chat.getDraft` 返回的输入框文本草稿。 */
export interface ChatDraftResult {
  sessionId: string;
  text: string;
}

// ---------------------------------------------------------------------------
// 模型句柄
// ---------------------------------------------------------------------------

/** 插件自己注册的提供商当前配置的模型列表。 */
export interface ProviderModelsResult {
  providerId: string;
  /** 本次操作的模型；仅 addModel / deleteModel 返回。 */
  model?: string;
  models: string[];
  selectedModel: string;
}

/** `host.providers.register` 的返回。 */
export interface ProviderRegisterResult {
  providerId: string;
  format: 'openai' | 'anthropic' | 'gemini';
  baseUrl: string;
  useResponseApi: boolean;
  useResponseWebSocket: boolean;
  created: boolean;
}

/** `host.providers.addModel` 可一并写入的模型元数据。 */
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
  params: ModelParams;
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

export type ModelStreamEvent =
  | { type: 'text'; text: string }
  | { type: 'reasoning'; text: string }
  | { type: 'toolCall'; name: string }
  | {
      type: 'retry';
      attempt: number;
      maxRetries: number;
      error: { code: string; statusCode?: number };
    }
  | { type: 'keySwitch'; index: number; total: number };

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
  error?: { code: string; message: string; partialContent?: string };
}

// ---------------------------------------------------------------------------
// 工具、MCP 与网络
// ---------------------------------------------------------------------------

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
  context?: { path?: string; selection?: string; language?: string };
  /** 默认 120000，范围 1000–600000。 */
  timeoutMs?: number;
}

export interface ToolsPendingResult {
  /** 没有待审批请求时为 null。 */
  approval: ToolApprovalRequest | null;
}

export interface McpStatusResult {
  servers: Array<{ name: string; state: string; toolCount: number; error: string | null }>;
}

export interface HttpRequestOptions {
  url: string;
  method?: 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' | (string & {});
  headers?: Record<string, string>;
  body?: string;
  /** 单位秒，默认 30。 */
  timeout?: number;
}

export interface PermissionRequest {
  sessionId: string;
  requestId: string;
  title: string;
  description: string;
  operation: { kind: string; command?: string; workingDirectory?: string; [key: string]: JsonValue | undefined };
  timeoutMs?: number;
}

export interface PermissionDecision {
  decision: 'allow' | 'deny' | 'cancel';
  reason?: 'timeout';
}

export interface HttpResponse {
  status: number;
  headers: Record<string, string>;
  /** 响应体，上限 1 MiB。 */
  body: string;
}

// ---------------------------------------------------------------------------
// 系统
// ---------------------------------------------------------------------------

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

export interface OverlayCreateOptions {
  /** 清单 `contributes.overlay.surfaces[].id`；省略时取第一个。 */
  surface?: string;
  width?: number;
  height?: number;
  visibilityPolicy?: OverlayVisibilityPolicy;
  x?: number;
  y?: number;
}

export interface OverlayUpdateOptions {
  overlayId: string;
  /** 相对当前位置的位移，单位为 dp。 */
  dx?: number;
  dy?: number;
  width?: number;
  height?: number;
  visible?: boolean;
  visibilityPolicy?: OverlayVisibilityPolicy;
}

/** 定位浮层：`overlayId` 与 `surface` 二选一。 */
export interface OverlayRef {
  overlayId?: string;
  surface?: string;
}

/** `host.tip` 的受理回执。 */
export interface TipResult {
  tipId: string;
  queued: boolean;
}

export interface TipOptions {
  text: string;
  title?: string;
  /** `handler` 必须是插件清单里声明的 handler。 */
  action?: { label: string; handler: string };
}

export interface NotifyOptions {
  title: string;
  body: string;
  /** 相同 key 会覆盖上一条通知。 */
  key?: string;
}

// ---------------------------------------------------------------------------
// 端口转发
// ---------------------------------------------------------------------------

/** `host.ports.*` 的映射信息。 */
export interface PortForwardInfo {
  id: string;
  /** 手机侧 `127.0.0.1` 上的端口。 */
  localPort: number;
  remoteHost: string;
  remotePort: number;
  /** 可直接打开的地址，一般为 `http://127.0.0.1:<localPort>`。 */
  url: string;
  /** 非 SSH 隧道而是直连时为 true。 */
  direct: boolean;
}

export interface PortForwardOptions {
  /** 目标端口，1–65535。 */
  port: number;
  /** 期望的手机侧端口，省略或占用时由宿主顺延。 */
  localPort?: number;
  /** 从服务器视角解析的目标主机，默认 `127.0.0.1`。 */
  host?: string;
}

// ---------------------------------------------------------------------------
// 执行后端与工作区
// ---------------------------------------------------------------------------

export interface WorkspaceItem {
  id: string;
  name: string;
  path: string;
  group?: string;
  available?: boolean;
  capabilities?: {
    createChild?: boolean;
    delete?: boolean;
    git?: boolean;
  };
}

export type ExecutionBackendFsOp =
  | 'readFile'
  | 'writeFile'
  | 'readBytes'
  | 'writeBytes'
  | 'listFiles'
  | 'listFilesRecursive'
  | 'stat'
  | 'fingerprint'
  | 'permissions'
  | 'resolvePath'
  | 'delete'
  | 'deleteRecursively'
  | 'rename'
  | 'copy'
  | 'move'
  | 'mkdirs';

/** 写入内容通过 IPC 二进制 payload 传输，不放在参数对象中。 */
export type ExecutionBackendFsParams = { backendId: string; path: string } & (
  | { op: 'readFile' | 'listFiles' | 'stat' | 'fingerprint' | 'permissions' | 'delete' | 'deleteRecursively' | 'mkdirs' }
  | { op: 'readBytes'; maxBytes?: number }
  | { op: 'writeFile'; overwrite: boolean; encoding: string }
  | { op: 'writeBytes'; overwrite: boolean }
  | { op: 'listFilesRecursive'; maxDepth: number }
  | { op: 'resolvePath'; followFinalLink: boolean }
  | { op: 'rename'; newPath: string }
  | { op: 'copy' | 'move'; newPath: string; overwrite: boolean }
);

export interface ExecutionBackendExecParams {
  backendId: string;
  command: string;
  projectPath?: string;
  timeoutMs: number;
  unbounded?: boolean;
}

export type ExecutionBackendTerminalOp =
  | 'start'
  | 'status'
  | 'send'
  | 'write'
  | 'writeBytes'
  | 'read'
  | 'stream'
  | 'list'
  | 'close';

export type ExecutionBackendTerminalParams = { backendId: string } & (
  | { op: 'start'; command: string; title?: string; notify?: boolean; sourceSessionId?: string; ownerPluginId?: string }
  | { op: 'status' | 'writeBytes' | 'read' | 'stream' | 'close'; tabId: string }
  | { op: 'send'; tabId: string; input: string; appendNewline: boolean }
  | { op: 'write'; tabId: string; text: string }
  | { op: 'list' }
);

export interface ExecutionBackendWorkspaceParams {
  backendId?: string;
  workspaceId?: string;
  name?: string;
  path?: string;
  group?: string;
  parentId?: string;
  [key: string]: JsonValue | undefined;
}

export interface ExecutionBackendHealthResult {
  ok: boolean;
  message?: string;
  latencyMs?: number;
  details?: JsonObject;
}

export interface ExecutionBackendInvokeParams<TArgs = JsonObject> {
  backendId?: string;
  handler?: string;
  capability?: string;
  args?: TArgs;
}

// ---------------------------------------------------------------------------
// 工作流
// ---------------------------------------------------------------------------

export interface WorkflowCapabilities {
  streaming?: boolean;
  tools?: boolean;
  compaction?: boolean;
  titleGeneration?: boolean;
  /** 声明后宿主会在 `startTurn.attachments` 传入本轮附件描述，并允许调用 `host.workflows.readAttachment`。 */
  attachments?: boolean;
}

/** `startTurn` 收到的单个附件描述；`id` 仅用于本轮经 `host.workflows.readAttachment` 分块读取。 */
export interface WorkflowTurnAttachment {
  id: string;
  name: string;
  mimeType: string;
  /** 实际可读字节数。 */
  size: number;
  isImage?: boolean;
}

/** `host.workflows.readAttachment` 的单块返回。 */
export interface WorkflowAttachmentChunk {
  /** 本块 Base64；`eof` 为 true 时可能为空。 */
  data: string;
  /** 本块起始偏移。 */
  offset: number;
  /** 附件总字节数。 */
  size: number;
  eof: boolean;
  name?: string;
  mimeType?: string;
}

export interface WorkflowHistoryMessage {
  id?: string;
  role: 'user' | 'assistant' | 'tool' | 'system' | (string & {});
  content: string;
  timestamp?: number;
  toolName?: string;
  toolCallId?: string;
  toolCalls?: ChatToolCall[];
  reasoning?: string;
  isError?: boolean;
}

export interface WorkflowTurnRequest {
  sessionId: string;
  turnId: string;
  userRequest: string;
  mode: ChatMode | (string & {});
  workspacePath: string;
  providerId?: string;
  model?: string;
  reasoningEffort?: string;
  workflowState?: JsonObject;
  recentMessages?: WorkflowHistoryMessage[];
  /** 仅工作流声明 `capabilities.attachments: true` 时出现；不含真实路径。 */
  attachments?: WorkflowTurnAttachment[];
}

export interface WorkflowTurnCancelParams {
  sessionId: string;
  turnId: string;
  reason?: string;
}

export interface WorkflowCompactParams {
  sessionId: string;
  workspacePath?: string;
  providerId?: string;
  model?: string;
  workflowState?: JsonObject;
  messages?: WorkflowHistoryMessage[];
  targetTokens?: number;
  reason?: string;
}

export interface WorkflowGenerateTitleParams {
  sessionId: string;
  userRequest?: string;
  messages?: WorkflowHistoryMessage[];
  providerId?: string;
  model?: string;
  workspacePath?: string;
}

// ---------------------------------------------------------------------------
// 外部会话源
// ---------------------------------------------------------------------------

export interface ExternalSessionSummary {
  sessionId: string;
  title?: string;
  status?: string;
  running?: boolean;
  updatedAt?: number | null;
  group?: string;
  isPinned?: boolean;
  workflowId?: string;
  backendId?: string;
  workspaceId?: string;
  providerId?: string;
  model?: string;
  /** 使用者在宿主里为该会话选择的思考强度（low / medium / high）；回传后宿主选择器显示该值。 */
  reasoningEffort?: string;
}

export interface ExternalSessionMessage {
  id: string;
  role: 'user' | 'assistant' | 'tool';
  createdAt?: number;
  status?: string;
  blocks: Array<Record<string, unknown> & { type: string }>;
}

/** `readMessages` 中附件块的约定字段；`id` 供 `handlers.readAttachment` 定位，缺省时宿主降级为文本。 */
export interface ExternalSessionAttachmentBlock {
  type: 'attachment' | 'file' | 'image';
  id: string;
  name?: string;
  mimeType?: string;
  /** 实际字节数。 */
  size?: number;
}

/** `sessions.handlers.readAttachment` 的入参。 */
export interface ExternalSessionReadAttachmentParams {
  sourceId: string;
  sourceKey: string;
  sessionId: string;
  messageId: string;
  attachmentId: string;
  offset?: number;
  maxBytes?: number;
}

/** `sessions.handlers.readAttachment` 的单块返回；`data` 为 Base64。 */
export interface ExternalSessionAttachmentChunk {
  data: string;
  offset: number;
  size: number;
  eof: boolean;
  mimeType?: string;
}

export interface ExternalSessionPage {
  sessionId?: string;
  title?: string;
  status?: string;
  messages: ExternalSessionMessage[];
  hasMore?: boolean;
  nextCursor?: JsonValue;
  /** 被动订阅起点，与向前翻页的 nextCursor 相互独立；watchMessages 重连时作为 afterCursor 回传。 */
  watchCursor?: JsonValue;
}

export interface ExternalSessionQuestionOption {
  label: string;
  description?: string;
}

export interface ExternalSessionQuestionItem {
  question: string;
  header?: string;
  options: ExternalSessionQuestionOption[];
  multiSelect?: boolean;
}

export interface ExternalSessionQuestionAnswer {
  question: string;
  selected: string[];
  customText?: string;
}

export type ExternalSessionQuestionStatus = 'answered' | 'dismissed' | 'cancelled' | 'timeout';

/** `host.sessions.requestQuestion` 首次完成时的结果。 */
export interface ExternalSessionQuestionResult {
  requestId: string;
  sessionId: string;
  status: ExternalSessionQuestionStatus;
  answers?: ExternalSessionQuestionAnswer[];
  reason?: string;
}

/** 相同 requestId 已完成后的幂等回执；不重发答案。 */
export interface ExternalSessionQuestionReplayResult {
  requestId: string;
  sessionId: string;
  status: 'already_resolved';
  previousStatus: ExternalSessionQuestionStatus;
  reason?: string;
}

export interface ExternalSessionQuestionRequestParams {
  /** 外部会话 composite id：`<sourceKey>|<sessionId>`。 */
  sessionId: string;
  requestId: string;
  /** 1-4 个问题，每题 2-4 个选项；宿主会追加「其他」自由输入。 */
  questions: ExternalSessionQuestionItem[];
  /** 等待上限，宿主会收紧到 5s-10min。 */
  timeoutMs?: number;
}

export interface ExternalSessionQuestionCancelParams {
  /** 外部会话 composite id：`<sourceKey>|<sessionId>`。 */
  sessionId: string;
  requestId: string;
}

export interface ExternalSessionQuestionCancelResult {
  requestId: string;
  sessionId: string;
  status: ExternalSessionQuestionStatus | 'not_found';
  cancelled: boolean;
}

/** `handlers.watchMessages` 的入参；sourceId/sessionId 由宿主按来源身份绑定。 */
export interface ExternalSessionWatchParams {
  sourceId: string;
  sourceKey: string;
  sessionId: string;
  /** 上一订阅块或 readMessages.watchCursor 给出的顺序游标；首次可省略。 */
  afterCursor?: JsonValue;
}

/**
 * `handlers.watchMessages` 的流式单块。type 必填，当前仅支持 upsert；
 * message.id 必须是稳定 ID，正文可以是累积中的快照；cursor 建议每个事件唯一。
 */
export interface ExternalSessionWatchEvent {
  type: 'upsert';
  message: ExternalSessionMessage;
  /** 该事件之后的位置；宿主只保存不解释，断流重连时原样回传。 */
  cursor?: JsonValue;
}

export type WorkflowStreamEvent =
  | { type: 'assistant.delta'; text: string; messageId?: string }
  | { type: 'reasoning.delta'; text: string; messageId?: string }
  | {
      type: 'assistant.message';
      content: string;
      reasoning?: string;
      messageId?: string;
      toolCalls?: ChatToolCall[];
      /** 本条消息的模型用量；宿主用它显示消息级 token 统计。 */
      inputTokens?: number;
      outputTokens?: number;
      cachedInputTokens?: number;
    }
  | { type: 'tool.preparing'; callId: string; toolName: string }
  | {
      type: 'tool.started';
      callId: string;
      toolName: string;
      arguments?: JsonObject | string;
    }
  | { type: 'tool.progress'; callId: string; toolName?: string; chunk: string }
  | {
      type: 'tool.finished';
      callId: string;
      toolName?: string;
      status: ToolResultStatus;
      result?: JsonValue;
      error?: string;
      durationMs?: number;
    }
  | {
      type: 'retrying';
      attempt: number;
      maxRetries: number;
      code?: string;
      message?: string;
      statusCode?: number;
      delayMs?: number;
    }
  | { type: 'keySwitched'; index: number; total: number; providerId?: string }
  | {
      type: 'contextUsage';
      inputTokens: number;
      outputTokens?: number;
      cachedInputTokens?: number;
      contextLimit?: number;
    }
  | { type: 'compaction.started'; reason?: string }
  | {
      type: 'compaction.finished';
      summary?: string;
      compactedCount?: number;
      workflowState?: JsonObject;
    }
  | { type: 'compaction.failed'; message: string; code?: string }
  | { type: 'modeChanged'; mode: ChatMode | (string & {}); reason?: string }
  | {
      type: 'completed';
      content?: string;
      workflowState?: JsonObject;
      usage?: {
        input: number;
        output: number;
        cachedInput?: number;
        cacheCreation?: number;
      };
      durationMs?: number;
    }
  | {
      type: 'failed';
      message: string;
      code?: string;
      recoverable?: boolean;
      partialContent?: string;
    };

// ---------------------------------------------------------------------------
// 方法表
// ---------------------------------------------------------------------------

/**
 * 进程侧可调用的宿主方法。
 *
 * 键即 `hostCall` 的第一个参数；`params` 为 `NoParams` 的方法可以省略第二个参数。
 * 新增方法必须同时改宿主 `PluginHostApiDispatcher.dispatchInternal` 与本表。
 */
export interface HostMethodMap {
  // 文件
  'host.fs.read': { params: { path: string; channel?: ExecutionChannel }; result: FsReadResult };
  'host.fs.write': { params: { path: string; content: string; channel?: ExecutionChannel }; result: OkResult };
  'host.fs.list': { params: { path: string; channel?: ExecutionChannel }; result: FsListResult };
  'host.fs.delete': { params: { path: string; channel?: ExecutionChannel }; result: OkResult };
  'host.fs.stat': { params: { path: string; channel?: ExecutionChannel }; result: FsStatResult };
  'host.fs.mkdir': { params: { path: string; channel?: ExecutionChannel }; result: OkResult };
  'host.fs.rename': { params: { from: string; to: string; channel?: ExecutionChannel }; result: OkResult };
  'host.fs.copy': {
    params: { from: string; to: string; overwrite?: boolean; channel?: ExecutionChannel };
    result: OkResult;
  };
  'host.fs.append': { params: { path: string; content: string; channel?: ExecutionChannel }; result: OkResult };
  'host.fs.readBinary': { params: { path: string; channel?: ExecutionChannel }; result: FsBinaryResult };
  'host.fs.writeBinary': { params: { path: string; base64: string; channel?: ExecutionChannel }; result: OkResult };

  // App 与命令
  'host.app.isForeground': { params: NoParams; result: boolean };
  'host.app.info': { params: NoParams; result: AppInfo };
  /** `timeout` 单位秒，默认 30、上限 300。 */
  'host.bash': { params: { command: string; timeout?: number; channel?: ExecutionChannel }; result: BashResult };
  'host.shizuku.exec': {
    params: {
      command: string;
      timeout?: number;
      push?: ShizukuTransferFile[];
      pull?: ShizukuTransferFile[];
    };
    result: BashResult;
  };
  'host.notify': { params: NotifyOptions; result: OkResult };
  'host.tip': { params: TipOptions; result: TipResult };

  // 系统浮层
  'host.overlay.create': { params: OverlayCreateOptions; result: OverlayInfo };
  'host.overlay.update': { params: OverlayUpdateOptions; result: OkResult };
  'host.overlay.close': { params: OverlayRef; result: OkResult };
  'host.overlay.postMessage': {
    /** `payload` 由宿主原样透传给浮层页面，结构由插件自行约定。 */
    params: OverlayRef & { payload?: unknown };
    result: OkResult;
  };

  // 终端
  'host.terminal.run': {
    params: { command: string; title?: string; channel?: ExecutionChannel };
    result: TerminalRunResult;
  };
  'host.terminal.poll': {
    params: { tabId: string; offset: number };
    result: TerminalPollResult;
  };
  'host.terminal.stop': { params: { tabId: string }; result: OkResult };
  'host.terminal.close': { params: { tabId: string }; result: OkResult };
  /** `appendNewline` 默认 true。 */
  'host.terminal.write': {
    params: { tabId: string; text: string; appendNewline?: boolean };
    result: OkResult;
  };
  'host.terminal.list': { params: NoParams; result: TerminalTab[] };

  // 会话
  'host.chat.listSessions': {
    params: { includeSubagents?: boolean; limit?: number };
    result: ChatSessionListResult;
  };
  'host.chat.createSession': {
    params: { title?: string; mode?: ChatMode };
    result: ChatSessionResult;
  };
  'host.chat.listMessages': {
    params: { sessionId: string; limit?: number; before?: number; after?: number };
    result: ChatMessageListResult;
  };
  'host.chat.sendMessage': {
    /** `interject` 为 true 且目标会话忙碌时不进入队列，作为用户插话搭车注入当前轮次。 */
    params: { sessionId: string; text: string; interject?: boolean };
    result: ChatAcceptedResult;
  };
  'host.chat.listQueuedMessages': {
    params: { sessionId: string };
    result: ChatQueuedMessagesResult;
  };
  'host.chat.cancelMessage': {
    params: { sessionId: string; messageId?: string; all?: boolean };
    result: { sessionId: string; cancelled: number };
  };
  'host.chat.editMessage': {
    params: { sessionId: string; messageId: string; text: string };
    result: { sessionId: string; messageId: string; queued: boolean; ok: boolean };
  };
  'host.chat.sendFile': {
    params: {
      sessionId: string;
      path: string;
      name?: string;
      mimeType?: string;
      text?: string;
      channel?: ExecutionChannel;
    };
    result: ChatFileResult;
  };
  'host.chat.setDraft': {
    params: { text: string; sessionId?: string; append?: boolean };
    result: ChatDraftAcceptedResult;
  };
  'host.chat.getDraft': {
    params: { sessionId?: string };
    result: ChatDraftResult;
  };
  'host.chat.stop': { params: { sessionId: string }; result: ChatAcceptedResult };
  'host.chat.openSession': { params: { sessionId: string }; result: ChatAcceptedResult };
  'host.chat.getSession': { params: { sessionId: string }; result: ChatSessionResult };
  'host.chat.renameSession': {
    params: { sessionId: string; title: string };
    result: OkResult;
  };
  'host.chat.pinSession': {
    params: { sessionId: string; pinned: boolean };
    result: OkResult;
  };
  'host.chat.deleteSession': {
    params: { sessionId: string };
    result: ChatAcceptedResult;
  };
  'host.chat.getRunState': { params: { sessionId: string }; result: ChatRunStateResult };
  'host.chat.waitForRun': {
    params: { sessionId: string; timeoutMs?: number };
    result: ChatWaitForRunResult;
  };
  'host.chat.listApprovals': {
    params: { sessionId: string };
    result: ChatApprovalsResult;
  };
  'host.chat.resolveToolApproval': {
    params: { sessionId: string; requestId: string; choice: ApprovalChoice };
    result: OkResult;
  };
  'host.chat.resolveQuestion': {
    params: { sessionId: string; requestId: string; answers: UserQuestionAnswer[] };
    result: OkResult;
  };
  'host.chat.resolvePlanApproval': {
    params: { sessionId: string; requestId: string; choice: PlanApprovalChoice };
    result: OkResult;
  };

  // 工作流附件（仅进程侧; 句柄绑定本轮与声明该能力的工作流）
  'host.workflows.readAttachment': {
    params: { attachmentId: string; turnId: string; offset?: number; maxBytes?: number };
    result: WorkflowAttachmentChunk;
  };

  // 模型句柄（需清单声明 contributes.modelAccess）
  'host.model.listProviders': {
    params: NoParams;
    result: { providers: ModelProviderInfo[] };
  };
  'host.model.listModels': {
    params: { providerId: string };
    result: { providerId: string; models: ModelInfo[] };
  };
  'host.model.create': { params: ModelCreateOptions; result: { handle: ModelHandle } };
  'host.model.close': { params: { handleId: string }; result: OkResult };
  'host.model.start': { params: ModelStartOptions; result: { streamId: string } };
  'host.model.read': { params: ModelReadOptions; result: ModelReadResult };
  'host.model.cancel': { params: { streamId: string }; result: OkResult };

  // 本插件运行时注册的提供商
  'host.providers.register': {
    params: {
      providerId: string;
      name: string;
      format: 'openai' | 'anthropic' | 'gemini';
      baseUrl: string;
      options?: { useResponseApi?: boolean; useResponseWebSocket?: boolean };
    };
    result: ProviderRegisterResult;
  };
  'host.providers.unregister': {
    params: { providerId: string };
    result: { providerId: string; removed: boolean };
  };
  'host.providers.setBaseUrl': {
    params: { providerId: string; baseUrl: string };
    result: { providerId: string; baseUrl: string };
  };
  'host.providers.listModels': {
    params: { providerId: string };
    result: ProviderModelsResult;
  };
  'host.providers.addModel': {
    params: { providerId: string; model: string } & ProviderModelMetadata;
    result: ProviderModelsResult;
  };
  'host.providers.deleteModel': {
    params: { providerId: string; model: string };
    result: ProviderModelsResult & { removed: boolean };
  };
  'host.providers.setModelContext': {
    params: { providerId: string; model: string; contextTokens: number };
    result: { providerId: string; model: string; contextTokens: number };
  };
  'host.providers.setApiKey': {
    params: { providerId: string; apiKey: string };
    result: { providerId: string; hasKey: boolean };
  };

  // 剪贴板、分享与打开链接
  'host.clipboard.read': { params: NoParams; result: { text: string } };
  'host.clipboard.write': { params: { text: string }; result: OkResult };
  'host.share.text': { params: { text: string; title?: string }; result: OkResult };
  'host.ui.openUrl': { params: { url: string }; result: OkResult };
  'host.ui.openFile': {
    params: { path: string; name?: string; mimeType?: string; channel?: ExecutionChannel };
    result: OpenFileResult;
  };
  /** 拉起系统文件选择器；用户取消返回空 `files`。 */
  'host.ui.pickFile': {
    params: { multiple?: boolean; mimeTypes?: string[] };
    result: PickFileResult;
  };

  // 日志
  'host.log': {
    params: { level: LogLevel; message: string; tag?: string };
    result: OkResult;
  };

  // 私有加密键值存储；值上限 64 KiB
  'host.secrets.get': { params: { key: string }; result: { value: string } };
  'host.secrets.set': { params: { key: string; value: string }; result: OkResult };
  'host.secrets.delete': { params: { key: string }; result: OkResult };
  'host.secrets.list': { params: NoParams; result: { keys: string[] } };

  // 宿主工具目录与执行；只允许内置 / MCP 工具。
  // 执行 `Shizuku` 工具需清单声明 `contributes.shizuku` 且使用者已在插件详情中授权，
  // 否则返回 SHIZUKU_NOT_DECLARED / SHIZUKU_NOT_AUTHORIZED。
  'host.tools.list': {
    params: { includeSchema?: boolean };
    result: ToolsListResult;
  };
  'host.permissions.request': { params: PermissionRequest; result: PermissionDecision };
  'host.permissions.cancel': { params: { requestId: string }; result: { cancelled: boolean } };
  'host.tools.execute': {
    params: {
      name: string;
      arguments?: Record<string, unknown>;
    } & ToolExecuteOptions;
    result: ToolExecuteResult;
  };
  'host.tools.pending': { params: { sessionId?: string }; result: ToolsPendingResult };
  'host.tools.resolve': {
    params: { requestId: string; choice: ApprovalChoice };
    result: OkResult;
  };
  'host.mcp.status': { params: NoParams; result: McpStatusResult };

  // 网络与端口
  'host.http.request': { params: HttpRequestOptions; result: HttpResponse };
  'host.ports.forward': { params: PortForwardOptions; result: PortForwardInfo };
  'host.ports.close': { params: { id: string }; result: { closed: boolean } };
  'host.ports.list': { params: NoParams; result: PortForwardInfo[] };

  // 工作区（执行后端）
  'host.workspaces.upsert': {
    params: { backendId: string; workspaces: WorkspaceItem[] };
    result: OkResult;
  };
  'host.workspaces.remove': {
    params: { backendId: string; workspaceIds: string[] };
    result: OkResult;
  };
  'host.workspaces.set': {
    params: { backendId: string; workspaces: WorkspaceItem[] };
    result: OkResult;
  };
  /** 为本插件的一个执行后端（或其下单个工作区）声明默认模型；providerId 必须是本插件注册的供应商。 */
  'host.workspaces.setDefaultModel': {
    params: { backendId: string; workspaceId?: string; providerId: string; model: string };
    result: OkResult;
  };

  // 外部会话源
  'host.sessions.upsert': {
    params: { sourceId: string; sessions: ExternalSessionSummary[] };
    result: OkResult;
  };
  'host.sessions.remove': {
    params: { sourceId: string; sessionIds: string[] };
    result: OkResult;
  };
  'host.sessions.replaceAll': {
    params: { sourceId: string; sessions: ExternalSessionSummary[] };
    result: OkResult;
  };
  'host.sessions.setLoading': {
    params: { sourceId: string; loading: boolean };
    result: OkResult;
  };
  'host.sessions.setError': {
    params: { sourceId: string; error?: string | null };
    result: OkResult;
  };
  'host.sessions.setThinking': {
    params: { sourceId: string; sessionId: string; visible: boolean; text?: string };
    result: OkResult;
  };
  // 外部会话原生问答（仅进程侧）
  'host.sessions.requestQuestion': {
    params: ExternalSessionQuestionRequestParams;
    result: ExternalSessionQuestionResult | ExternalSessionQuestionReplayResult;
  };
  'host.sessions.cancelQuestion': {
    params: ExternalSessionQuestionCancelParams;
    result: ExternalSessionQuestionCancelResult;
  };
}

/**
 * 已废弃、但仍处于过渡期的宿主方法。
 *
 * 宿主删方法时**不要直接从 `HostMethodMap` 里删**：插件是独立发版、已装插件不会重新编译，
 * 直接删会让存量 author 只看到一句 `No overload matches this call`。正确做法是逐层搬家：
 *
 * 1. 从 `HostMethodMap` 搬到本表，用 `DeprecatedHostMethodEntry` 填齐 `replacedBy` / `removedIn`；
 * 2. 宿主 `PluginRuntimeManager` 暂时保留该 `host.*` 分支（行为可以转调新方法）；
 * 3. 到下一个小版本再删宿主分支与本表条目——这一步才是真不兼容的。
 *
 * 调用本表的方法照常能编译、类型仍正确推导，但编辑器会在调用处标删除线，悬停能看到
 * `replacedBy` / `removedIn`。这是有意为之：不阻断存量插件，但不会让新代码继续用。
 *
 * 注意：删除线靠“重载函数带 @deprecated”生效，不是靠给属性加 JSDoc——`keyof` 会丢掉
 * 符号级标记，文案里的补全列表不会显示弃用样式。
 */
export interface DeprecatedHostMethodMap {
  // 当前没有废弃方法。新增条目长这样（保留注释作模板，别直接放开）：
  // 'host.fs.readText': DeprecatedHostMethodEntry<{ path: string }, FsReadResult>;
}

/** 废弃方法的元数据；两项都必填，逼着写清楚迁移路径。 */
export interface DeprecatedMethodMeta {
  /**
   * 取代它的现行方法；确实没有替代品时写 `null`。
   *
   * 故意用 `keyof HostMethodMap` 而非 `HostMethod`：一是避免 `HostMethod` →
   * `AllHostMethodMap` → 本表 → `HostMethod` 的循环引用，二是禁止“废弃方法指向
   * 另一个废弃方法”这种迁不完的链。
   */
  replacedBy: keyof HostMethodMap | null;
  /** 计划移除的宿主 API 版本，例如 `1.4.0`。 */
  removedIn: string;
}

/** 废弃方法的条目形状。 */
export type DeprecatedHostMethodEntry<P, R> = { params: P; result: R } & DeprecatedMethodMeta;

/** 现行与废弃方法的合集，派生类型统一基于它。 */
export type AllHostMethodMap = HostMethodMap & DeprecatedHostMethodMap;

/** 可调用的宿主方法名（含过渡期的废弃方法）。 */
export type HostMethod = keyof AllHostMethodMap;

/** 指定方法的入参类型。 */
export type HostParamsOf<M extends HostMethod> = AllHostMethodMap[M]['params'];

/** 指定方法的返回类型。 */
export type HostResultOf<M extends HostMethod> = AllHostMethodMap[M]['result'];

/**
 * 调用 `hostCall` 时第二个参数的元组形状：`NoParams` 方法可省略，其余必须传。
 * 供 `hostCall` 的重载签名使用。
 */
export type HostCallArgs<M extends HostMethod> = [HostParamsOf<M>] extends [NoParams]
  ? [params?: HostParamsOf<M>]
  : [params: HostParamsOf<M>];
