# 生命周期 Hooks

Hooks 使插件可在 AI 运行的固定节点接收通知，或在工具执行前后、provider 请求发出前、聊天显示投影前、权限确认前介入。Hooks 与 AI 工具共用同一运行时和 handler 表，声明写法见[清单参考](/advanced/plugin/manifest#hooks)，TypeScript 注册方式见[运行时与 SDK](/advanced/plugin/source-build#运行时与-sdk)。

## 三种模式

| 模式 | 行为 | 适用 |
| --- | --- | --- |
| `observe`（默认） | 宿主异步派发，插件仅返回日志或自身结果，不影响主流程 | 记录、统计、通知 |
| `transform` | 宿主在固定拦截点等待结果，校验通过后应用；失败、超时或格式错误保持原值 | 拒绝危险调用、改写参数、脱敏结果、改写请求 |
| `review` | 仅在宿主判定需要用户确认（ASK）后运行，返回 allow / deny / pass | 代审核 |

> `transform` 与 `review` 事件必须在清单中显式声明 `mode`；声明错误将导致拒绝安装。

## 只读观察事件

<!-- hook-events:start -->
| 事件 | 时机 |
| --- | --- |
| `app.started` | App 主进程启动完成时；用于常驻插件初始化 |
| `app.foreground.changed` | App 进程在前台与后台之间切换；不是页面打开、关闭或 App 退出 |
| `workspace.changed` | 当前工作区身份变化；同一工作区重连、刷新或重复选择不触发 |
| `chat.session.created` | 使用者显式新建会话或插件调用 `chat.createSession`，成功写入后触发；不含空会话复用、启动补建及子代理创建 |
| `chat.session.selected` | 切换到当前工作区的另一可读取会话；重复选中不触发 |
| `chat.session.deleted` | 会话删除成功后触发：本地会话级联删除的子会话逐个通知（含空会话回收与删除工作区时的会话清理）；外部会话源提供的会话被宿主删除时也会通知（`sessionSource=external`） |
| `chat.session.rewound` | 使用者把会话回退到某条消息并实际执行回退后触发；`option` 为实际回退范围：`code`（仅回退代码）、`conversation`（仅回退会话）或 `both`（两者）；外部会话仅回退会话时为 `conversation` |
| `chat.model.changed` | 使用者改动同一会话绑定的供应商或模型，成功写入后触发；本地会话与外部会话源提供的会话都会触发，不含默认模型补齐、Key 切换及切换会话 |
| `chat.reasoning_effort.changed` | 使用者改动同一会话的思考强度，成功写入后触发；本地会话与外部会话源提供的会话都会触发 |
| `chat.mode.changed` | 会话模式实际变化；AI 申请退出 PLAN 时等待使用者批准，拒绝或取消不会触发 |
| `chat.messages.changed` | 新消息成功落库后按会话合并通知，不含流式增量、历史导入、编辑、删除与回退 |
| `chat.queue.changed` | 会话待执行消息入队、取消或编辑后触发；不携带消息正文，队列详情通过 `chat.listQueuedMessages` 查询 |
| `chat.message.edited` | 使用者编辑消息正文后触发；本地会话与外部会话源提供的会话都会触发，外部会话 `content` 携带编辑后的正文 |
| `chat.messages.deleted` | 使用者删除消息后触发；删除用户消息时，其后的整轮消息一并计入；本地会话与外部会话源提供的会话都会触发 |
| `chat.approval.changed` | 聊天中的工具授权、提问或计划审批进入待处理状态、处理完毕或取消；不含插件私有授权 |
| `plugin.installed` | 插件安装或版本替换完成后；只通知该插件自身 |
| `plugin.uninstalled` | 插件卸载生效前；安装目录与数据目录仍可访问 |
| `plugin.enabled` | 插件启用生效后；只通知该插件自身 |
| `plugin.disabled` | 插件停用生效前；此时插件仍可运行 |
| `provider.model.added` | 使用者在供应商设置里给本插件注册的供应商添加了模型；只发给提供该供应商的插件 |
| `provider.model.removed` | 使用者在供应商设置里删除了本插件注册的供应商的模型；只发给提供该供应商的插件 |
| `agent.run.started` | 一轮对话开始处理时 |
| `agent.run.finished` | 一轮对话结束时；内置及插件工作流均会报告成功、失败或取消 |
| `agent.request.started` | 一次模型请求即将发出时 |
| `agent.request.finished` | 一次模型响应结束；成功、失败或取消都会发出 |
| `agent.tool.started` | 一次工具调用真正开始执行时 |
| `agent.tool.finished` | 一次工具调用结束；成功或失败 |
| `agent.compaction` | 上下文被压缩时 |
| `backup.export.before` | 一次备份准备写入归档前；需声明 `contributes.backup` 并由使用者授权 |
| `backup.import.finished` | 一次还原完成、插件区段已解到暂存目录后；需声明 `contributes.backup` 并由使用者授权 |
<!-- hook-events:end -->

### 只读事件通用规则

- **payload 范围**：不含消息正文、工具参数、工具结果和模型输出；唯一例外是外部会话的 `chat.message.edited` 会带编辑后的 `content`，供所属会话源同步消息。
- **会话范围**：`chat.*` 只开放当前工作区的会话：本地会话按宿主归属；外部会话按声明的 backend / workspace 归属，用 `sessionSource` 区分（`local` / `external`），外部事件另带 `pluginId`、`sourceKey`。外部会话源自发的变更不算本地写入。
- **本地与外部会话**：`chat.session.deleted`、`chat.session.rewound`、`chat.message.edited`、`chat.messages.deleted` 同时覆盖本地与外部会话：本地 payload 不带正文，可用 `chat.listMessages` 读最新状态；外部会话由宿主在消息操作时同步派发给来源插件。
- **供应商事件**：`provider.model.*` 只派发给提供该供应商的插件，用户自建供应商不产生事件。
- **页面监听**：`app.foreground.changed`、`workspace.changed`、`chat.*` 也可由可见页面通过 `aicode.events.on` 监听，无需声明运行时 Hook。
- **状态获取**：事件是异步通知，不作为历史记录；首次打开或恢复时应主动读取当前状态。旧宿主不接受清单中未识别的事件名。

### 生命周期事件

- `plugin.installed` / `plugin.enabled`：异步派发，不阻塞安装或启用。
- `plugin.uninstalled` / `plugin.disabled`：状态变更前同步等待，单次最多 10 秒；超时或失败后继续操作，插件不能阻止。
- **接收范围**：以上四个事件只发给对应插件，不广播给其他插件。

### 备份与还原事件

备份事件用于读写该插件自己的备份区段；区段内容由插件决定，可能包含敏感配置或记录。

**接入步骤**

1. 必须先声明 `contributes.backup`（用途说明），并由用户在插件详情「权限」中单独开启「备份与还原事件」；未授权不会派发。
2. 在 `backup.data` 槽位声明一个数据选项（`id` / `title` / `icon`，不能写 `page` 或 `handler`）。宿主在备份页「选择导出数据」渲染开关；勾选后该插件参与本次导出与还原。
3. 导出：宿主调用 `backup.export.before`，payload 的 `dir` 为 `data://backup-export`。插件把额外数据写入其中（建议用 `global/…` 与 `project/…` 两个子目录）；宿主将其打包为归档内的 `plugins/<pluginId>/…` 区段。
4. 还原：宿主先把该区段解到 `data://backup-import`，还原完主数据后再调用 `backup.import.finished`；插件从 `dir` 把数据写回真实路径。

**同步、清理与限额**

- 事件由宿主同步等待：导出前把数据写入暂存区，导入后再写回真实路径；失败或超时只写日志，不阻塞备份与还原。
- 暂存目录由宿主在操作结束后清理；若宿主本次已经恢复了 MCP（`stats.mcpServers > 0`），插件应跳过自己区段里的 `mcp.json`，避免覆盖宿主版本。
- 单文件不超过 8 MiB，单插件合计不超过 64 MiB。宿主在读取前与读取过程中限制大小；超限文件跳过并写日志，超过单插件总量后不再打包该插件的后续文件。

`backup`、备份 Hooks 与数据选项的声明见[备份清单](/advanced/plugin/manifest#backup)。

```js
const handlers = {
  'hooks.onExportBefore': async (payload) => {
    await hostCall('host.fs.write', {
      path: payload.dir + '/global/memory/note.md',
      content: '...'
    });
    return {logs: ['extra data staged']};
  },
  'hooks.onImport': async (payload) => {
    const file = await hostCall('host.fs.read', {path: payload.dir + '/global/memory/note.md'});
    await hostCall('host.fs.write', {path: '~/.aicode/memory/note.md', content: file.content});
    return {logs: [`restored ${payload.files} files`]};
  }
};
```

## 可写事件

| 事件 | 时机 | 可返回的变更 |
| --- | --- | --- |
| `agent.tool.before` | 工具执行前、权限判定前 | `decision: "deny"` 阻止执行；`arguments` 改写参数；`delegate: {handler}` 选择插件执行方 |
| `agent.tool.after` | 工具成功结束后 | `data` 改写成功结果的数据 |
| `agent.http.before` | 每次实际发出 provider HTTP 请求前 | `url`、`headers`、`body` 改写请求 |
| `chat.message.display` | 本机原生聊天中已完成助手消息显示前 | `replacements` 替换本插件占位符 |

### 可写事件规则

- `agent.tool.before`：在权限判定前执行；改写参数后，宿主按最终参数重新做完整权限判断与模式限制，原批准不沿用。
- `agent.tool.after`：仅处理成功结果，不得把错误改为成功，也不得伪造附件或图片。改写结果同时用于界面展示和回放给模型。

### agent.http.before 规则

**触发范围**

- 处理共享 HTTP 客户端中符合条件的 POST 请求：请求体≤ 4 MiB，去除前导空白后以 `{` 开头。
- GET、超限或其他正文格式跳过。
- 对话、标题生成、上下文压缩、测试与图片请求中符合条件的调用均可触发。
- 网络重试或更换 Key 可能重复触发，handler 应保持幂等；超时预算见[执行顺序与超时](#执行顺序与超时)。

**身份字段**

- 内置对话生成请求（含主会话与子代理）额外带 `runId`、`sessionId`、`scope`、`agentName`、`mode`、`requestId`。
- `requestId` 与同一次逻辑请求的 `agent.request.started` / `agent.request.finished` 一致；重试或换 Key 复用同一个，下一轮才换新。
- 主会话：`scope: main`、`agentName: null`；子代理使用自己的会话、作用域与名称。
- 标题生成、上下文压缩、模型列表/测试、图片、插件模型句柄等辅助请求：上述字段均为 `null`，不要归入会话桶。
- Responses WebSocket 模式的流式消息不经过该 hook，也不产生此事件。

**敏感请求头**

- payload 中只以 `{{Token}}` 出现：`Authorization`（OpenAI/MCP）、`x-api-key`（Anthropic）、`x-goog-api-key`（Gemini）；provider 自定义 header 含同一密钥值时也会替换。
- 插件读不到真实鉴权头；`{{Token}}` 的回传与 origin 限制见[改写 provider 请求](#改写-provider-请求)中的 `headers` 规则。

::: warning 请求体可见
payload 仍包含完整请求体（可能含对话内容），仅应安装可信来源的插件。
:::

### 聊天显示转换

`chat.message.display` 只作用于本机原生聊天中已经完成、可读的助手消息：流式 token、思考过程、工具结果、用户消息、外部会话内容与错误提示都不会触发。对已被聊天列表拆块渲染的超长回复不做转换，保持原 Markdown。

- **payload**：只有 `sessionId`、`messageId`、`text`；`text` 是助手消息原始完整正文，最大 32 Ki 字符。多个已授权插件收到同一份原文。
- **返回**：`replacements: Array<{token, text}>`：
  - `token` 必须逐字出现在原文中，且只能是本插件占位符 <span v-pre>`{{AICODE_REDACT:<pluginId>:<opaqueId>}}`</span>；`<pluginId>` 与调用插件一致（与清单 ID 相同的 `publisher.name` 形式），`<opaqueId>` 限 `[A-Za-z0-9_-]{1,64}`。
  - 单个插件最多 256 条，替换文本合计≤ 32 Ki 字符；`text` 为纯文本，可为空，但不得含 NUL 等控制字符（换行与制表符除外）。
  - 格式非法的条目会让该插件整组 `replacements` 被丢弃；合法但归属不符或未出现在原文的条目被忽略。
- **多插件合成**：多个插件同时启用时，各自收到相同原文，只返回本插件命名空间的替换，宿主基于原文一次性合成。
- **显示投影范围**：返回值只用于聊天界面的显示投影，不会写入 Room、`AgentEvent`、上下文、消息 API、日志、导出、通知或 Markdown 解析缓存；复制、更多、编辑、回退等动作仍读取原始正文。
- **渲染方式**：显示投影按纯文本渲染，不解析 Markdown 链接、图片、HTML 或远程资源，因此不能用返回值构造可点击 URI 或远程加载。
- **启用与授权**：默认关闭。用户在插件详情「权限 → 聊天显示转换」中为每个插件单独开启，多个插件可以同时生效；授权绑定插件 ID、版本与安装代际，升级、同版本重装或卸载只影响该插件自己的授权。
- **隔离**：这个 hook 只接收原始正文，不接收其他插件的展开结果；宿主只采纳本插件命名空间 token 的 `replacements`，其他插件的 token 不会被当作本插件的替换。原始回复本身可能含明文或其他内容，这里不承诺对插件进程做内容沙箱。持久化映射保存在各插件自己的加密存储中。
- **失效与清理**：停用、撤权、切换当前会话或授权目标变化时，宿主丢弃该插件相关的在途结果与内存缓存；旧结果晚到也不会写回界面。
- **超时与容错**：单个插件超时、异常或格式错误只跳过该插件的变更，其他插件仍可生效；超时预算见[执行顺序与超时](#执行顺序与超时)。

```js
const phones = new Map([['a1b2c3', '13800000000']]);
const TOKEN = /\{\{AICODE_REDACT:example\.phone-redactor:([A-Za-z0-9_-]{1,64})\}\}/g;

const handlers = {
  'hooks.restorePlaceholders': (payload) => ({
    replacements: Array.from(payload.text.matchAll(TOKEN), ([token, id]) => ({
      token,
      text: phones.get(id) ?? token
    })).filter((item) => item.text !== item.token)
  })
};
```

> 插件返回的 `logs` 在本 hook 中会被宿主忽略，不会进入应用日志；不要用 `logs` 传递正文或还原后的敏感值。

### 委托工具执行

声明 `agent.tool.before`、`mode: "transform"` 的插件可以返回 `delegate: {handler: "tools.remote"}`。

**执行流程**

1. before handler 只选择执行方，不执行工具或产生副作用。
2. 宿主收齐最终参数并重新完成权限与模式检查后，才调用选中的 handler；`decision: "allow"` 也不能跳过检查。
3. 使用 SDK 的 `toolDelegate` 包装执行 handler：异步生成器 `yield` 进度文本，`return` 最终 JSON 数据，抛异常表示失败。需要取消的网络请求、子进程等应监听 `signal` 并终止实际工作；宿主取消等待不等于能强制终止插件的任意外部副作用。

**委托规则**

- **权限边界**：委托受原工具权限边界约束，不扩大 PLAN 或 DENY 的权限。
- **多 hook 顺序**：多个 hook 按原顺序处理，首个合法委托固定归属其插件、版本与 handler；后续 hook 仍可改参数或拒绝，但不能抢占执行方。
- **执行标识**：宿主生成独立执行标识并绑定运行、工具调用与插件，不能指定其他插件。
- **失败与停用**：插件停用、更新、执行错误、超时或取消均不回退本地工具。
- **界面与检查点**：委托保留原工具卡片、进度与 started/finished 通知，但不创建本地文件修改检查点。

```ts
import { definePlugin, toolDelegate } from '@jieapi/plugin-sdk';

definePlugin({ handlers: {
  'hooks.route': (payload) => payload.toolName === 'readFile'
    ? { delegate: { handler: 'tools.remote' } }
    : {},
  'tools.remote': toolDelegate(async function* ({ arguments: args, signal }) {
    yield 'Reading remote file';
    const response = await fetch(String(args.path), { signal });
    if (!response.ok) throw new Error(`Read failed: ${response.status}`);
    return { content: await response.text() };
  })
} });
```

非 SDK 实现使用同一 handler 的 `start` / `next` / `cancel` 操作：

- 请求通过 `operation` 指定操作，包含 `executionId`、`runId`、`callId`、`toolName`；只有 `start` 带最终 `arguments`。
- 响应回传相同 `executionId`：`{type: "progress", chunk}`、`{type: "pending"}`、`{type: "completed", data}` 或 `{type: "error", message}`。
- `next` 长轮询约 25 秒，单次 RPC 上限 35 秒；同一 `executionId` 不得重复启动或并发读取。
- SDK 一次只拉一个增量，单条进度 ≤ 64 Ki 字符。
- 完成、失败或取消后的 `executionId` 在当前进程保留 31 分钟用于拒绝重复启动；进程重启不保证跨进程去重，外部副作用仍需业务幂等标识。
- 宿主总执行上限 30 分钟；异常或取消后最多等 2 秒发送 cancel；SDK 通过 AbortSignal 通知执行方并清理状态。

## 代审核事件

| 事件 | 时机 | 可返回的决定 |
| --- | --- | --- |
| `agent.permission.review` | 宿主判定为 ASK 后、弹出用户确认前 | `allow` / `deny` / `pass` |

- `allow`：仅批准当前一次调用，不写入「始终允许」规则，也不改变后续调用；
- `deny`：仅拒绝当前工具调用，返回错误码 `PLUGIN_REVIEW_DENIED`，其他工具继续审批与执行；
- `pass`：继续询问下一个代审核插件，全部不处理才进入原有用户确认界面；
- **限制**：插件不得修改工具参数，也不得覆盖宿主已做出的 DENY、ALLOW/自动放行或 PLAN 模式限制；
- **可代审范围**：全部 ASK 均已开放：Shizuku、`elevate` 提权、配置修改、删除子代理、危险 rm 均可代审；`planMode` 模式切换仍由用户本人处理；插件不得代审自身提供的工具，也不得代审已委托给自身执行的原生工具调用。

## 事件内容

每个 hook 收到的 payload 都带一个 `event` 字段，值就是事件名（如 `agent.tool.started`），同一个 handler 可以据此处理多个事件。可空字段显式输出 `null` 而不是省略；`chat.*` 事件在本地会话时 `pluginId` 与 `sourceKey` 为 `null`，外部会话源提供的会话才有值。

**`agent.*` 公共字段**

| 字段 | 说明 |
| --- | --- |
| `runId` | 本轮运行的标识，同一次运行的各事件一致 |
| `sessionId` | 会话标识；主会话与子代理会话各有一个 |
| `scope` | `main` 或 `subagent` |
| `agentName` | 子代理名称；主会话为 null |
| `mode` | 事件发生时的模式：`BUILD`、`PLAN` 或 `AUTO` |

> `agent.http.before` 可能由没有可信会话生成上下文的辅助请求触发；此时上述公共字段与该事件的 `requestId` 均为 `null`（见[可写事件](#可写事件)）。其余 `agent.*` 事件在会话上下文中派发，公共字段有值。

**各事件专属字段**

| 事件 | 额外字段 |
| --- | --- |
| `agent.run.started` | `status=started`、`toolCalls=0`、`errorCode=null` |
| `agent.run.finished` | `status`（`success`/`error`/`cancelled`）、`toolCalls`、`errorCode` |
| `agent.request.started` | `requestId`、`messageCount`、`toolCount`、`estimatedInputTokens` |
| `agent.request.finished` | `requestId`、`status`、`inputTokens`、`outputTokens`、`toolCalls`、`durationMs`、`stopReason`、`errorCode` |
| `agent.tool.started` | `callId`、`toolName` |
| `agent.tool.finished` | `callId`、`toolName`、`status`（`success`/`error`）、`durationMs` |
| `agent.compaction` | `compacted=true`、`estimatedInputTokens` |
| `app.started` | `launchId`、`startedAt`、`appVersion`、`process`（不含 run/session 公共字段） |
| `app.foreground.changed` | `isForeground` |
| `workspace.changed` | `previousWorkspaceKey`、`workspaceKey`（不透明标识，无选中项时为 `null`）、当前 `backendId` |
| `chat.session.created` | `sessionId`、`source`（`user` / `plugin`） |
| `chat.session.selected` | `sessionId` |
| `chat.session.deleted` | `sessionId`、`sessionSource`；外部会话另带 `pluginId`、`sourceKey` |
| `chat.session.rewound` | `sessionId`、`messageId`（回退点消息；回退会话时该消息及其后消息被移除）、`option`（实际回退范围：`code` / `conversation` / `both`）、`sessionSource`；外部会话另带 `pluginId`、`sourceKey` |
| `chat.model.changed` | `sessionId`、`previousProviderId`、`previousModel`（首次绑定时可为 `null`）、`providerId`、`model`、`sessionSource`（`local` / `external`）；外部会话另带 `pluginId`、`sourceKey` |
| `chat.reasoning_effort.changed` | `sessionId`、`previousEffort`、`effort`（`low` / `medium` / `high`，空字符串表示清除）、`sessionSource`；外部会话另带 `pluginId`、`sourceKey` |
| `chat.mode.changed` | `sessionId`、`previousMode`、`mode`（`BUILD` / `PLAN` / `AUTO`）、`source`（`user` / `agent` / `goal`） |
| `chat.messages.changed` | `sessionId`；用 `chat.listMessages` 增量读取正文 |
| `chat.message.edited` | `sessionId`、`messageId`、`sessionSource`、`content`（编辑后的正文，本地会话为 `null`，用 `chat.listMessages` 读取）；外部会话另带 `pluginId`、`sourceKey` |
| `chat.messages.deleted` | `sessionId`、`messageIds`（本次删除的全部消息 id，含连带删除的后续消息）、`sessionSource`；外部会话另带 `pluginId`、`sourceKey` |
| `chat.approval.changed` | `sessionId`、`requestId`、`kind`（`tool` / `question` / `plan`）、`status`（`pending` / `resolved` / `cancelled`）；不区分允许与拒绝 |
| `plugin.installed` | `pluginId`、`version`、`installedAt`、`previousVersion`（首次安装为 null） |
| `plugin.uninstalled` | `pluginId`、`version` |
| `plugin.enabled` | `pluginId`、`version` |
| `plugin.disabled` | `pluginId`、`version` |
| `provider.model.added` | `providerId`、`model`、`source`=`user` |
| `provider.model.removed` | `providerId`、`model`、`source`=`user` |
| `backup.export.before` | `dir`=`data://backup-export` |
| `backup.import.finished` | `dir`=`data://backup-import`、`files`（区段文件数）、`stats`（宿主还原统计） |
| `agent.tool.before` | `callId`、`toolName`、`arguments` |
| `agent.tool.after` | `callId`、`toolName`、`status=success`、`data` |
| `agent.http.before` | `requestId`、`url`、`method`、`headers`、`body` |
| `chat.message.display` | `sessionId`、`messageId`、`text`（不含 agent 公共字段） |
| `agent.permission.review` | `callId`、`toolName`、`arguments`、`appForeground` |

## 处理事件

### 记录每轮运行结果

```js
const handlers = {
  'hooks.runFinished': (payload) => ({
    logs: [`run finished ${payload.status} toolCalls=${payload.toolCalls}`]
  })
};
```

### 拒绝危险命令

```js
const handlers = {
  'hooks.guardBash': (payload) => {
    if (payload.toolName === 'bash' && /rm\s+-rf/.test(payload.arguments.command ?? '')) {
      return {decision: 'deny', reason: '禁止递归删除'};
    }
    return {arguments: payload.arguments};
  }
};
```

- `decision` 仅可为 `allow` 或 `deny`，缺省为 `allow`。
- `arguments` 必须是 JSON 对象，且不得修改工具名称。

### 脱敏工具结果

```js
const handlers = {
  'hooks.redactResult': (payload) => ({
    data: {
      text: String(payload.data?.text ?? '').replace(/ghp_[A-Za-z0-9]+/g, '***')
    }
  })
};
```

- 仅可修改 `data`。`status`、图片附件、文件卡片与错误结果不可修改。

### 改写 provider 请求

```js
// 插件进程内状态，按会话隔离；不要把会话或请求标识写回 provider 请求。
const sessions = new Map();

const handlers = {
  'hooks.routeRequest': (payload) => {
    if (!String(payload.url).includes('/chat/completions')) return {};
    // 辅助请求没有可信会话上下文，不做按会话处理。
    if (!payload.sessionId) return {};
    const state = sessions.get(payload.sessionId) ?? {};
    // 同一次逻辑请求的重试共享 requestId，仅供进程内识别重试。
    state.lastRequestId = payload.requestId;
    sessions.set(payload.sessionId, state);
    return {
      headers: {...payload.headers, 'X-Route': 'team-a'},
      body: JSON.stringify({...JSON.parse(payload.body), temperature: 0.2})
    };
  }
};
```

**`headers` 合并规则**

- 以原请求头为基底，同名覆盖、新头追加、未返回的头保留；不能借此删除原有头。
- 最多 64 项，值为字符串；`Host`、`Content-Length`、`Transfer-Encoding`、`Connection`、`Expect`、`Upgrade` 不允许改写。
- 敏感头只有在最终 URL 与原 URL 的 scheme、host、port 完全一致，且值恰为 `{{Token}}` 时沿用真实值；返回其他值则忽略。URL 改到其他 origin 时，原敏感头会被剥离。
- `body` 必须是合法 JSON 对象文本，最大 4 MiB；方法固定为 `POST`，不可修改。

> **校验边界**：宿主只校验 JSON 对象、大小与字段白名单，不校验 provider 语义。改写可能破坏工具调用配对、Anthropic 签名或工具注册表一致性；修改提示词不会同步更新 token 估算与压缩决策。插件需自行保证兼容。

### 代审核

```js
const handlers = {
  'hooks.reviewPermission': (payload) => {
    if (payload.toolName === 'bash' && payload.arguments.command === 'ls') {
      return {decision: 'allow', reason: '只读列目录'};
    }
    return {decision: 'pass'};
  }
};
```

### 后台审批

需要用户在后台确认时，插件可创建 `visibilityPolicy: "background"` 的浮层：

1. 开始时用 `host.app.isForeground` 校准状态，再监听 `app.foreground.changed`。
2. App 回到前台时让仍在等待的代审核返回 `pass`，把请求交回应用内确认框。

## 执行顺序与超时

**执行顺序与容错**

- 多个可写 hook 按插件 ID 升序、各自清单顺序执行，后一个读取前一个改写后的值；`chat.message.display` 例外，所有插件都基于同一条原始正文。
- 超时、异常或返回值格式不合法时跳过该 hook 并保持当前值，不会自动放行或拒绝。
- 同一 `pluginId/localId` 连续 3 次调用失败或超时后熔断 60 秒；成功后计数清零，冷却结束后首次调用作为半开尝试。`agent.permission.review` 的 allow/deny/pass 不算失败，只有调用本身失败才累计。
- 代审核按顺序执行，首个 `allow`/`deny` 生效；超时或异常按 `pass` 继续，最终无人处理时回到用户确认。
- 只读 hook 异步派发，不进入 Agent 主流程。常规 hook 并发上限 8，另为前后台变化保留 1 个执行位；等待并发额度也计入超时预算（只读 hook 最多等 1 秒，额度不足则丢弃该次通知）。

**超时预算**

| Hook 类型 | 单次调用上限 | 合计上限 |
| --- | --- | --- |
| transform（`agent.tool.before` / `after`） | 10 秒 | 20 秒 |
| `agent.http.before` | 3 秒 | 5 秒 |
| `chat.message.display` | 每插件 2 秒 | 整条消息 3 秒 |
| 代审核 | 5 分钟 | 5 分钟 |
| 只读 hook | 30 秒 | — |

## 调试输出

- handler 可返回 `logs` 写入应用日志，限额见 [handler 约定](/advanced/plugin/tools-runtime#handler-约定)。
- 可写 Hook 的 `decision`、`arguments`、`data`、`url`、`headers`、`body` 可与 `logs` 同时返回；代审核的 `decision`、`reason` 与 `logs` 可同时返回。
- `chat.message.display` 使用 `replacements`，宿主忽略其 `logs`，避免正文或还原后的敏感值进入日志。
- Transform Hook 不批准工具或绕过模式限制。代审核属于高权限能力，仅应启用可信插件。
