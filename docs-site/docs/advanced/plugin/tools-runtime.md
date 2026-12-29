# AI 工具与插件运行时

AI 工具使模型能够调用插件自身代码，同一运行时还可响应 Hook 和页面调用。推荐用 TypeScript + SDK 注册 handler，源码写法见[运行时与 SDK](/advanced/plugin/source-build#运行时与-sdk)；本篇说明工具行为、宿主接口与底层协议。

## 声明工具

在 `contributes.tools` 中声明 `handler` 和 `inputSchema`，并提供 `runtime`；字段写法见[工具清单](/advanced/plugin/manifest#tools)。

`inputSchema` 指向包内 JSON 文件，例如 `schemas/echo.input.json`：

```json
{
  "type": "object",
  "properties": {
    "text": {"type": "string", "description": "要回显的文本"}
  },
  "required": ["text"]
}
```

`handler` 是入口脚本 handler 表中的键。工具对 AI 暴露的名称由宿主生成：

```text
plugin__<清洗后的插件ID>__<清洗后的工具id>
```

例如 `demo.hello` 的 `echo` 显示为 `plugin__demo_hello__echo`。

- **名称清洗**：点号及其他非法字符将被替换为下划线，插件不可覆盖内置工具名称。
- **首次授权**：首次调用会显示工具授权提示；PLAN 模式下按外部工具拦截。
- **每次校验**：每次调用都会重新执行权限判断，不会因上次批准而放行。

## 运行时入口

`runtime` 支持：

| 类型 | 启动命令 | 入口后缀 |
| --- | --- | --- |
| `javascript` | `node <entry>` | `.js`、`.mjs`、`.cjs` |
| `python` | `python3 <entry>` | `.py` |

- **启动命令**：可用 `command` 覆盖；数组直接交给 `execve`，不经 shell。
- **入口限制**：入口文件最大 2 MiB，工作目录为插件自身的安装目录。
- **常驻进程**：`resident: true` 表示进程不参与 10 分钟空闲回收；插件停用、卸载、版本替换或 App 进程结束时仍会关闭。常驻进程会持续占用内存和容器资源，仅在确需常驻服务时启用。
- **调用超时**：工具调用单次超时为 120 秒；超时或进程异常将结束该次调用并返回工具错误，常驻进程不会因该次超时被直接终止。

## 进程协议

TypeScript SDK 负责消息收发；使用其他语言或自行接入协议时，宿主与插件均按行读写 JSON，一行一条消息，不可跨行。

宿主发往插件：

| 方法 | 参数 | 说明 |
| --- | --- | --- |
| `tool.invoke` | `{handler, args}` | 执行 AI 工具 |
| `hook.invoke` | `{handler, args}` | 执行生命周期 hook |
| `ui.invoke` | `{handler, args}` | 页面通过 `aicode.invoke` 调用进程；编辑器动作可返回 `edits`，动作入口也可返回 Adaptive Card |
| `dashboard.invoke` | `{handler, args}` | 渲染 `contributes.dashboards` 面板与处理其 `submit` 回调，见[自定义面板](/advanced/dashboard-cards#插件面板) |
| `backend.invoke` | `{handler, args}` | 执行后端文件、命令、终端与工作区操作 |
| `workflow.invoke` | `{handler, args}` | 执行 Agent 工作流轮次、取消、压缩或标题生成 |
| `sessions.invoke` | `{handler, args}` | 外部会话源的刷新、历史读取、增量订阅、新建/删除/重命名/置顶与附件读取 |

插件使用同一条 `id` 返回 `result` 或 `error`：

```json
{"jsonrpc":"2.0","id":1,"result":{"text":"hello"}}
{"jsonrpc":"2.0","id":2,"error":{"code":"PLUGIN_ERROR","message":"something failed"}}
```

进程调用宿主使用 `host.*` 请求，SDK 的 `hostCall` 会生成 `id` 并匹配响应。自行实现协议时，也需要区分响应与通知。

页面事件使用 SDK 的 `emit`，用法见[插件事件](/advanced/plugin/ui-components#插件事件)。自行实现运行时时，按行输出不带 `id` 的通知：

```json
{"jsonrpc":"2.0","method":"plugin.event","params":{"name":"records.changed","payload":{"count":4}}}
```

### UDS 二进制通道

对于高吞吐场景（`executionBackends` 文件字节传输、流式命令输出、`pty` 终端以及 `workflows` 流式事件），宿主在启动插件进程时会通过环境变量注入 Unix Domain Socket（`AF_UNIX`）通道参数：

| 环境变量 | 说明 |
| --- | --- |
| `AICODE_IPC_SOCKET` | 容器内 Unix Domain Socket 文件路径 |
| `AICODE_IPC_TOKEN` | 建连首帧握手用的鉴权令牌 |

使用 `@jieapi/plugin-sdk` 的 `definePlugin(...)` 时，SDK 会自动处理二进制通道：

1. 在 `AICODE_IPC_SOCKET` 创建监听服务端。
2. 就绪后向 `stdout` 发送 `{"jsonrpc":"2.0","method":"ipc.ready","params":{"socket":...}}`。
3. 宿主连接后发送携带 `{"token":"..."}` 的 `PING` 帧，校验通过回 `PONG` 完成握手。

握手后，`hostCall`、`emit`、`backend.invoke`、`workflow.invoke` 优先复用二进制通道；未连接或不可用时回退到 `stdin`/`stdout` NDJSON。

二进制帧采用 16 字节大端（Big-Endian）帧头，将调度元数据与原始二进制载荷分离（免去 Base64 编码与 JSON 转义开销）：

```text
+------------+---------+------+----------+----------+------------+-------------------+-------------------+
| Magic (2B) | Ver(1B) | Type | StreamId | MetaLen  | PayloadLen | Meta (UTF-8 JSON) | Payload (Raw)     |
| 0x4143     | 0x01    | 1B   | 4B (u32) | 4B (u32) | 4B (u32)   | MetaLen bytes     | PayloadLen bytes  |
+------------+---------+------+----------+----------+------------+-------------------+-------------------+
```

- **帧类型（`Type`）**：`REQ (1)`、`RESP (2)`、`ERR (3)`、`STREAM_DATA (4)`、`STREAM_END (5)`、`EVENT (6)`、`PING (7)`、`PONG (8)`。
- **分片与限额**：`Meta` 上限 `1 MiB`，单帧 `Payload` 上限 `16 MiB`，默认分片大小 `64 KiB`。大流量按 `StreamId` 多路复用并与控制帧分队列写出，避免文件读写或日志流阻塞取消、审批等控制请求。
- **SDK 辅助能力**：
  - `binaryResult(payload, meta)`：直接返回 `Uint8Array` 二进制载荷。
  - `workflow.invoke` handler 支持返回异步生成器（`async function*`），逐条 `yield` 工作流事件。
  - 高频增量输出可使用 `createEventCoalescer` 进行微批合并。

## host API 细节

进程侧统一使用 `hostCall('host.方法', {参数})`；页面桥部分方法使用位置参数，不能直接照搬。

- **类型推导**：SDK 类型声明在 `@jieapi/plugin-sdk` 的 `HostMethodMap`：不写泛型时自动推导参数与返回值；拼错方法名会编译失败。
- **显式泛型**：需要显式返回类型可写 `hostCall<T>('host.方法', {参数})`，但它只校验字段类型，不校验方法与字段是否对应；能用推导就别写泛型。
- **自行实现协议**：此时方法名以宿主支持为准；写错在运行期返回 `METHOD_UNKNOWN`。下表与 SDK 声明一一对应。

### 方法废弃与迁移

宿主移除 `host.*` 方法前会先标废弃：调用仍有效，但编辑器会标删除线，悬停可看到替代方法与计划移除版本（如 `1.4.0`）。

- **过渡期**：废弃期间插件仍可编译、运行；真正删除后调用返回 `METHOD_UNKNOWN`，请尽早迁移。
- **版本门禁**：`engines.pluginApi` 不会因单个方法废弃而升高，避免连带拒绝只使用其他 API 的插件。

### 文件

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.fs.read` | `{path, channel?}` | `{content, size}`；单次最多 512 KiB |
| `host.fs.write` | `{path, content, channel?}` | 原子写；内容最多 1 MiB |
| `host.fs.list` | `{path, channel?}` | `{entries: [{name, isDir, size}]}`；最多 500 条 |
| `host.fs.stat` | `{path, channel?}` | `{exists, isDir, size}` |
| `host.fs.delete` | `{path, channel?}` | 删除文件或目录 |
| `host.fs.mkdir` | `{path, channel?}` | 创建目录（含父目录） |
| `host.fs.rename` | `{from, to, channel?}` | 移动/重命名；目标存在返回 `FILE_EXISTS` |
| `host.fs.copy` | `{from, to, overwrite?, channel?}` | 复制文件或目录；`overwrite` 默认 false |
| `host.fs.append` | `{path, content, channel?}` | 追加文本；总大小不超过 1 MiB |
| `host.fs.readBinary` | `{path, channel?}` | `{base64, size}`；单次最多 512 KiB |
| `host.fs.writeBinary` | `{path, base64, channel?}` | Base64 写入；解码后最多 1 MiB |

- **路径规则**：与[页面文件接口](/advanced/plugin/ui-pages#文件)相同，支持真实路径、`~` 和 `data://`。
- **通道**：`channel` 可选 `follow`、`local`、`remote`，省略为 `follow`（跟随当前执行后端）。远程模式下可用 `local` 让单次操作走本地 PRoot，或显式固定到远程 SSH；`local` 通道不绑定当前工作区。SSH 模式下，插件进程自身的文件操作仍在手机容器。

进程环境变量：

| 变量 | 说明 |
| --- | --- |
| `AICODE_DATA_DIR` / `AICODE_WORKSPACE` | 当前插件数据目录与工作区路径 |
| `AICODE_GITHUB_MIRROR` | 配置了 GitHub 加速镜像时下发，用法见[系统、密钥与网络](#系统、密钥与网络) |

### 命令与终端

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.bash` | `{command, timeout?, channel?}` | `{output, exitCode, truncated}`；默认 30 秒，范围 1–300 秒；命令最长 4000 字符 |
| `host.terminal.run` | `{command, title?, channel?}` | `{tabId, state}`；命令最长 4000 字符 |
| `host.terminal.poll` | `{tabId, offset}` | `{output, offset, state, exitCode?, truncated}`；仅保留最近 128 KiB |
| `host.terminal.stop` | `{tabId}` | 发送 Ctrl-C，2 秒未退出则关闭 |
| `host.terminal.close` | `{tabId}` | 关闭标签 |
| `host.terminal.write` | `{tabId, text, appendNewline?}` | 向标签写入输入；文本最多 4000 字符 |
| `host.terminal.list` | 无 | 列出该插件自己的标签 `{tabId, title, command, state}` |

终端标签的归属、显示和生命周期与[页面终端接口](/advanced/plugin/ui-pages#命令与终端)相同。

### 会话与消息

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.chat.listSessions` | `{includeSubagents?, limit?}` | `{sessions}`；仅当前工作区，`limit` 默认 50、上限 200 |
| `host.chat.createSession` | `{title?, mode?}` | `{session}`；`mode` 支持 `build` / `plan` / `auto` |
| `host.chat.listMessages` | `{sessionId, limit?, before?, after?}` | `{sessionId, messages, hasMore}`；`before` / `after` 互斥 |
| `host.chat.sendMessage` | `{sessionId, text, interject?}` | `{sessionId, messageId, accepted}`；启动 AI 轮次，需要聊天页存活；`interject` 见下方说明 |
| `host.chat.listQueuedMessages` | `{sessionId}` | 返回该会话的排队消息、位置与消息 ID |
| `host.chat.cancelMessage` | `{sessionId, messageId?, all?}` | 取消一条或全部排队消息；返回取消数量 |
| `host.chat.editMessage` | `{sessionId, messageId, text}` | 编辑排队消息，或编辑已落库的用户消息 |
| `host.chat.sendFile` | `{sessionId, path, name?, mimeType?, text?, channel?}` | 把文件复制到目标会话的工作区并作为附件发送；默认跟随文件通道 |
| `host.chat.setDraft` | `{text, sessionId?, append?}` | `{sessionId?, accepted}`；写入输入框，`append` 为 true 时追加，需要聊天页存活 |
| `host.chat.getDraft` | `{sessionId?}` | `{sessionId, text}`；读取输入框文本草稿（不含附件），`sessionId` 缺省当前会话，不要求聊天页存活 |
| `host.chat.stop` | `{sessionId}` | `{sessionId, accepted}`；停止该会话的 AI 轮次 |
| `host.chat.openSession` | `{sessionId}` | `{sessionId, accepted}`；切换聊天页当前会话 |
| `host.chat.getSession` | `{sessionId}` | `{session}` |
| `host.chat.renameSession` | `{sessionId, title}` | 重命名；标题最多 100 字 |
| `host.chat.pinSession` | `{sessionId, pinned}` | 置顶/取消置顶 |
| `host.chat.deleteSession` | `{sessionId}` | 删除会话；需要聊天页存活 |
| `host.chat.getRunState` | `{sessionId}` | `{sessionId, run, queuedCount}`；可用于轮询运行与排队状态 |
| `host.chat.waitForRun` | `{sessionId, timeoutMs?}` | `{timedOut, run}`；默认 120 秒，范围 1–600 秒 |
| `host.chat.listApprovals` | `{sessionId}` | `{tool, question, plan}` |
| `host.chat.resolveToolApproval` | `{sessionId, requestId, choice}` | `once` / `always` / `reject` |
| `host.chat.resolveQuestion` | `{sessionId, requestId, answers}` | 回答 `AskUserQuestion` |
| `host.chat.resolvePlanApproval` | `{sessionId, requestId, choice}` | `approve` / `refine` |

会话范围、消息格式、运行状态与审批行为见[页面会话接口](/advanced/plugin/ui-pages#会话与消息)。

- **等待结果**：`host.chat.waitForRun` 或 `agent.run.finished` Hook。
- **状态通知**：`chat.queue.changed`（排队、取消、编辑）与 `chat.messages.changed`（消息落库）。
- **受理语义**：`sendMessage` 仅表示请求已受理，不等待 AI 完成。
- **插话**：`interject: true` 时目标会话忙碌不排队，改为用户插话搭车送达。
- **页面依赖**：`sendMessage` / `stop` / `openSession` / `deleteSession` / `sendFile` / `setDraft` 需要聊天页存活，否则返回 `CHAT_UI_UNAVAILABLE`。
- **草稿读写**：`setDraft` 的 `accepted` 表示请求已入队，紧接写入调用 `getDraft` 可能读到执行前内容；指定非当前 `sessionId` 会把聊天页切到该会话。`getDraft` 直接读草稿存储，省略 `sessionId` 时解析当前工作区最近选中的会话，无法解析时返回 `SESSION_NOT_FOUND`。

### 系统、密钥与网络

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.notify` | `{title, body, key?}` | 标题最多 100 字，正文最多 1000 字，`key` 最多 64 字；同一 `key` 覆盖上一条 |
| `host.tip` | `{title?, text, action?{label, handler}}` | 标题最多 80 字，正文最多 500 字，按钮文字最多 24 字；同插件仅保留最新一条，队列最多 3 条 |
| `host.app.isForeground` | 无 | App 是否有 Activity 处于 STARTED |
| `host.clipboard.read` / `write` | `{}` / `{text}` | 剪贴板文本，上限 1 MiB |
| `host.share.text` | `{text, title?}` | 拉起系统分享；文本最多 100000 字符 |
| `host.ui.openUrl` | `{url}` | 仅 http/https，最长 4096 字符 |
| `host.ui.openFile` | `{path, name?, mimeType?, channel?}` | 用系统对应 App 打开文件；APK 走系统安装器，返回 `{ok, install}` |
| `host.ui.pickFile` | `{multiple?, mimeTypes?}` | 拉起系统文件选择器，返回 `{files: [{name, path, size, mimeType}]}`；复制到 `data://picked/` |
| `host.app.info` | 无 | 包名、版本、宿主插件 API 版本、SDK、语言、前后台 |
| `host.log` | `{level, message, tag?}` | 写宿主日志；正文最多 2000 字符 |
| `host.secrets.get` / `set` / `delete` | `{key}` / `{key, value}` / `{key}` | 加密键值；值最多 64 KiB |
| `host.secrets.list` | 无 | `{keys}`，只返回键名 |
| `host.http.request` | `{url, method?, headers?, body?, timeout?}` | `{status, headers, body, truncated}`；不跟随重定向、不注入凭据 |

`host.ui.openFile` 与 `host.ui.pickFile`：

- **打开文件**：路径规则与 `host.fs.*` 相同，`channel` 决定从哪个执行环境取文件（远程文件会先下载本地副本）。`.apk` / `.apks` / `.xapk` 走系统安装器（`install: true`），其余按 MIME 拉起系统 App。缺少「安装未知应用」权限时返回 `INSTALL_PERMISSION_REQUIRED` 并跳转系统设置页；没有可处理的应用返回 `NO_ACTIVITY`。
- **文件选择器**：需要 App 在前台，`multiple` 默认 false，`mimeTypes` 默认 `["*/*"]`（最多 20 项）。选中的文件复制到插件数据目录 `data://picked/`（最多 20 个），返回的 `path` 可直接给 `host.fs.*` 或 `host.ui.openFile`；用户取消时 `files` 为空数组。同一时间只允许一个待处理请求（`FILE_PICKER_BUSY`），120 秒未选择返回 `FILE_PICKER_TIMEOUT`。

`host.http.request` 限制：

- **协议与长度**：仅 http/https，URL 最长 4096 字符。
- **请求头**：headers 最多 64 项，禁止 `Host`、`Content-Length` 等受控头。
- **大小与超时**：请求体与响应体各最多 1 MiB；超时 1–60 秒。
- **重定向与凭据**：不跟随重定向，不注入凭据。

插件要从 GitHub 下载文件（Release 资产、raw 文件）时，用 SDK 的 `githubUrl(url)` 套上宿主偏好设置里的加速镜像，不必自己维护镜像列表：

```ts
import { githubUrl } from '@jieapi/plugin-sdk';

const res = await fetch(githubUrl('https://github.com/owner/repo/releases/download/v1.0.0/tool.zip'));
```

- **下发时机**：镜像前缀由 `AICODE_GITHUB_MIRROR` 在进程启动时下发；修改设置后需重启插件进程。
- **未配置**：`githubUrl` 原样返回。
- **改写范围**：仅改写 `github.com`、`raw.githubusercontent.com`、`objects.githubusercontent.com`、`codeload.github.com`；`api.github.com` 不走镜像。

### 工具与 MCP

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.tools.list` | `{includeSchema?}` | `{tools}`；最多 200 项，描述最多 500 字符；`includeSchema` 为 true 时附带参数 schema |
| `host.tools.execute` | `{name, arguments, sessionId?, context?, timeoutMs?}` | 工具结果；只允许内置 / MCP 工具，ASK 时挂起等待审批 |
| `host.tools.pending` | `{sessionId?}` | `{approval}`；没有待审批请求时 `approval` 为 `null` |
| `host.tools.resolve` | `{requestId, choice}` | `{ok}`；`choice` 为 `once` / `always` / `reject` |
| `host.mcp.status` | 无 | `{servers}` 连接状态 |

### 专用能力接口

| 接口 | 参考文档 |
| --- | --- |
| `host.model.*`：模型列表、句柄与流式请求 | [模型句柄与流式调用](/advanced/plugin/model-handles#页面与进程接口) |
| `host.providers.*`：运行时注册提供商并维护模型与凭据 | [运行时注册提供商](/advanced/plugin/shizuku-providers#插件提供商) |
| `host.shizuku.exec`：Android 系统命令 | [Shizuku](/advanced/plugin/shizuku-providers#shizuku) |
| `host.overlay.*`：系统浮层管理与消息 | [进程接口](/advanced/plugin/overlay#进程接口) |

### 端口映射

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.ports.forward` | `{port, host?, localPort?}` | `{id, localPort, remoteHost, remotePort, url, direct}`；`host` 默认 `127.0.0.1`，`localPort` 被占用时向后顺延，以返回值为准 |
| `host.ports.close` | `{id}` | `{closed}`；只能关闭本插件建立的映射 |
| `host.ports.list` | 无 | 本插件的映射数组 |

`host.ports.forward` 把远程服务器视角的 `host:port` 映射到手机 `127.0.0.1:localPort`，复用宿主已有 SSH 连接，插件不接触凭据。

- **绑定**：仅绑定 `127.0.0.1`，不向局域网暴露；同一插件映射同一目标会复用原映射。
- **配额**：每插件最多 8 条，全局 32 条。
- **本地容器模式**：返回 `direct: true`，`url` 可直接访问，无需隧道。
- **SSH 模式**：先探测目标；未监听或 `AllowTcpForwarding no` 时返回 `TARGET_UNREACHABLE`。
- **回收**：连接断开或切换执行环境时，宿主统一回收映射。

### 工作区与外部会话

声明了 `contributes.executionBackends` 或 `contributes.sessions` 的已激活插件，可通过以下方法增量维护自己的工作区与外部会话分组：

> `backendId` / `sourceId` 必须归属当前插件，支持本地 ID 或 `<插件ID>:<局部ID>`。

| 方法 | 参数 | 说明 |
| --- | --- | --- |
| `host.workspaces.upsert` | `{backendId, workspaces}` | 按必填的工作区 `id` 增量插入或更新工作区；单次最多 500 条 |
| `host.workspaces.remove` | `{backendId, workspaceIds}` | 按 ID 批量移除该执行后端下的工作区 |
| `host.workspaces.set` | `{backendId, workspaces}` | 全量替换该执行后端下的工作区列表 |
| `host.workspaces.setDefaultModel` | `{backendId, workspaceId?, providerId, model}` | 声明该后端（或其下单个工作区）的默认模型；`providerId` 必须是本插件注册的供应商。宿主在这些工作区里新建本地会话或会话尚未绑定模型时优先用它，再回退全局「新会话默认模型」；插件停用后随执行后端一起清理 |
| `host.sessions.upsert` | `{sourceId, sessions}` | 按 `sessionId` 增量新增或更新外部会话摘要（局部 Diff 更新） |
| `host.sessions.remove` | `{sourceId, sessionIds}` | 按 `sessionId` 批量移除指定外部会话 |
| `host.sessions.replaceAll` | `{sourceId, sessions}` | 全量替换该会话源的会话列表（首次拉取或重同步使用） |
| `host.sessions.setLoading` | `{sourceId, loading}` | 设置外部会话分组的加载指示状态 |
| `host.sessions.setError` | `{sourceId, error}` | 设置或清除外部会话分组的错误提示（传 `null` 清除） |
| `host.sessions.setThinking` | `{sourceId, sessionId, visible, text?}` | 控制外部会话聊天页的等待思考气泡展示与文案 |

`host.sessions.upsert` / `replaceAll` 的 `sessions` 与 `host.sessions.remove` 的 `sessionIds` 单次最多 500 条。

`workspaces` 数组中的每一项（`WorkspaceItem`）：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` / `name` / `path` | 是 | 工作区标识、显示名与路径 |
| `group` | 否 | 分组名 |
| `available` | 否 | 是否可用，默认 `true` |
| `capabilities` | 否 | 嵌套对象：`createChild`、`delete`、`git`（均为可选布尔值）；不能平铺到条目顶层 |

例如：

```json
{
  "backendId": "cloud-box",
  "workspaces": [{
    "id": "demo",
    "name": "Demo",
    "path": "/srv/demo",
    "group": "cloud",
    "available": true,
    "capabilities": { "createChild": true, "delete": false, "git": true }
  }]
}
```

> 参数注意：`host.workspaces.remove` 的参数名是 `workspaceIds`（不是 `ids`）；`host.sessions.setThinking` 的 `visible` 是必填布尔值。

外部会话摘要可带 `workflowId`、`backendId`、`workspaceId` 等元数据：

- **`backendId`**：可填局部 ID 或 `<插件ID>:<局部ID>`，宿主按当前插件补全。
- **工作区归属**：`backendId` 与 `workspaceId` 同时对应到已注册工作区时，会话归入该工作区并随工作区切换；否则按插件分组。
- **工作流调度**：继续对话时由 `workflowId`（或默认工作流）调度工作流；解析不到工作区则本轮不启动。
- **消息分页**：`readMessages` 的时间字段是 `createdAt`；`nextCursor` 可为对象、数组、字符串、数字、布尔或 `null`，下一页原样作为 `cursor` 传回，不要转成字符串。

```json
{
  "messages": [{
    "id": "m1",
    "role": "assistant",
    "createdAt": 1700000000000,
    "blocks": [{ "type": "text", "text": "Hello" }]
  }],
  "hasMore": true,
  "nextCursor": { "page": 2, "boundary": ["m1", 123] }
}
```

#### 外部会话摘要、消息与 handler 约定

外部会话源的 handler 统一经 `sessions.invoke` 调用；入参公共字段为 `sourceId`（局部 ID）与 `sourceKey`（`<插件ID>:<局部ID>`），`sessionId` 均不带 `sourceKey` 前缀与分隔符。

| handler | 额外入参 | 返回 |
| --- | --- | --- |
| `refresh` | 无 | `{sessions: [摘要]}` 或 `{items: [摘要]}`；宿主全量替换该来源列表 |
| `readMessages` | `cursor?`、`maxMessages?`（默认 50） | `{session?, messages, nextCursor?, watchCursor?, hasMore?}` |
| `createSession` | `title?`、`workspaceId?` | `{session: 摘要}` 或平铺摘要；`{handled: false}` / 空对象表示不接管 |
| `deleteSession` | `sessionId` | `{ok?}` 或 `{deleted?}`（缺省 `true`） |
| `renameSession` | `sessionId`、`title` | `{title?}` 或 `{session: {title, updatedAt?}}` |
| `pinSession` | `sessionId`、`pinned`（同时带 `isPinned`） | `{isPinned?}` / `{pinned?}` 或 `{session: {...}}` |
| `watchMessages` | `afterCursor?` | 异步生成器逐块 yield `{type: "upsert", message, cursor?}`，仅二进制 IPC |
| `readAttachment` | `sessionId`、`messageId`、`attachmentId`、`offset?`、`maxBytes?` | `{data, offset, size, eof, mimeType?}` |

会话摘要字段：

| 字段 | 说明 |
| --- | --- |
| `sessionId` | 必填（也接受 `id`，自动去掉 `sourceKey` 前缀与分隔符），同一来源内唯一 |
| `title?` | 缺省为 `sessionId` |
| `status?` / `running?` | 运行展示状态；`running` 默认 `false` |
| `updatedAt?` | 毫秒时间戳，默认 0 |
| `group?` | 分组名，可空 |
| `isPinned?` | 置顶状态，也接受 `pinned` |
| `workflowId?` | 继续对话时使用的插件工作流 |
| `backendId?` / `workspaceId?` | 归属执行后端与工作区；`backendId` 可填局部 ID（自动补 `<插件ID>:`） |
| `providerId?` / `model?` / `reasoningEffort?` | 会话模型绑定展示元数据 |

消息字段：

| 字段 | 说明 |
| --- | --- |
| `id` | 缺省 `msg-<index>` |
| `role` | 缺省 `assistant` |
| `createdAt?` | 毫秒时间戳 |
| `blocks[]` | 结构化消息块，见下表 |
| `usage?` | `{input, output, cachedInput}` 或平铺 `inputTokens` / `outputTokens` / `cachedInputTokens` |

未提供 `blocks` 时也兼容平铺写法：`content` / `text`、`reasoning` + `signature`、`toolCalls[]`。`blocks` 支持：

| 块类型 | 字段 |
| --- | --- |
| `text` | `text` 或 `content` |
| `reasoning` / `thinking` | `text` 或 `content`，可选 `signature` |
| `tool` / `tool_call` / `toolcall` | `id` 或 `callId`、`name` 或 `toolName`、`arguments` 或 `args`、可选 `result` / `output`、`isError`、`status` |
| `attachment` / `file` / `image` | `id` 或 `attachmentId`、`name` / `fileName`、`mimeType` / `mime`、`size`、`path`、`url`；`type: "image"` 或 `mimeType` 以 `image/` 开头时按图片显示 |
| `notice` / `system` / `info` | `text` / `content` / `message`，可选 `level`（默认 `info`） |

#### 外部会话原生结构化问答（仅 runtime）

`host.sessions.requestQuestion` / `host.sessions.cancelQuestion` 只供插件进程侧使用，页面桥不提供对应调用。

> `sessionId` 必须是已登记的 composite `<sourceKey>|<sessionId>`，不接受裸 `sessionId`。

问题通过宿主原生单选/多选卡展示，用户可对每题追加「其他」自由输入。

| 方法 | 参数 | 返回 |
| --- | --- | --- |
| `host.sessions.requestQuestion` | `{sessionId, requestId, questions, timeoutMs?}` | 等待用户作答；`{requestId, sessionId, status, answers?, reason?}` |
| `host.sessions.cancelQuestion` | `{sessionId, requestId}` | `{requestId, sessionId, status, cancelled}` |

- `questions` 为 1-4 题，每题 2-4 个选项；`multiSelect` 默认为 `false`。`timeoutMs` 会被收紧到 5 秒至 10 分钟，默认 5 分钟。
- 同一插件、同一会话内按 `requestId` 去重。
  - 请求仍在等待时重复调用：`REQUEST_EXISTS`。
  - 终态后短期重试：返回 `already_resolved` 与 `previousStatus`，不重新出卡也不重发答案；缓存约保留 60 秒、最多 128 条。
- 答案只返回给首次挂起的原调用一次。
  - 用户点「补充」：`dismissed`。
  - 超时：`timeout`。
  - 远端撤回、会话被移除、插件停用/重装或会话 backend/workspace 变化：`cancelled`，并带 `reason`。
- `cancelQuestion` 的 `cancelled` 表示本次是否真的撤回；对已答、已超时或已撤回的请求只返回原终态且 `cancelled: false`，不覆盖终态。
- 未知 `requestId` 返回 `not_found`。

```ts
import { sessions } from '@jieapi/plugin-sdk';

const sessionId = 'demo.remote:harness|s1'; // <sourceKey>|<sessionId>
const requestId = 'deploy-choice-1';
const result = await sessions.requestQuestion({
  sessionId,
  requestId,
  questions: [{
    question: '选择部署方式',
    header: '部署',
    options: [
      { label: '覆盖', description: '直接替换当前版本' },
      { label: '灰度', description: '先切换一小部分流量' }
    ]
  }],
  timeoutMs: 120000
});

if (result.status === 'answered') {
  // 只有本次调用会收到 answers；相同 requestId 重试不会重发答案。
}

// 未终态时需要主动撤回：
await sessions.cancelQuestion({ sessionId, requestId });
```

### 新建会话

声明了 `handlers.createSession` 的来源可以接管「新建会话」。用户在侧栏点插件注册的工作区旁的「＋」，或在属于该工作区的聊天页点「新建会话」时，宿主先调用该来源的 handler，而不是直接创建本地会话：

```json
{
  "sourceId": "harness",
  "sourceKey": "demo.remote:harness",
  "workspaceId": "ws-1"
}
```

`workspaceId` 是目标工作区在该执行后端下的 ID（与 `host.workspaces.set` 的 `id` 一致）。

**返回值**

- `{session: {...摘要}}`：接管；宿主写入列表并直接打开。
- `{handled: false}`、`{session: null}` 或 `{}`：不接管，改为本地新建。
- 抛错：提示失败，不创建外部会话，也不回退本地新建。

**调用规则**

- 同一插件的多个来源都声明了 `createSession` 时，已有会话落在该工作区的来源优先，其余按声明顺序依次询问，第一个接管的生效。
- 目标后端不属于任何已激活插件，或该插件没有来源声明 `createSession`，宿主不会发起调用，直接本地新建。
- 返回摘要里的 `backendId` / `workspaceId` 应与请求的工作区一致，否则新会话会落到侧栏的其它分组。

### 只读被动订阅

打开外部会话时，宿主先通过 `readMessages` 拉取最新快照，随后用 `watchMessages` 在二进制 IPC 上建立只读长流：

> `readMessages` 可额外返回 `watchCursor`，表示该快照对应的订阅起点；它与向前翻页的 `nextCursor` 相互独立，不能混用。

```json
{
  "sourceId": "harness",
  "sourceKey": "demo.remote:harness",
  "sessionId": "s1",
  "afterCursor": { "seq": 120 }
}
```

`afterCursor` 来自上一次 `readMessages.watchCursor` 或上一订阅块；首次可省略。handler 返回流式单块：

```json
{
  "type": "upsert",
  "message": {
    "id": "m1",
    "role": "assistant",
    "createdAt": 1700000000000,
    "blocks": [{ "type": "text", "text": "Hello" }]
  },
  "cursor": { "seq": 121 }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `type` | 是 | 当前仅支持 `upsert`；其它类型会被宿主忽略 |
| `message.id` | 是 | 稳定消息 ID，宿主按它合并与去重；缺失或空白的块不会进入聊天 |
| `message` | 是 | 完整消息，正文可以是累积中的快照；同 ID 后到的块原位替换 |
| `cursor` | 否 | 该事件之后的顺序位置，任意 JSON；宿主只保存不解释，断流重连时原样作为 `afterCursor` 回传 |

订阅语义：

- **启用条件**：仅二进制 IPC 可用时启用；通道不可用或未声明 handler 时，宿主退回 `readMessages` 分页，不报错也不影响旧插件。
- **合并与去重**：宿主负责快照与增量合并、同 ID 去重；重复或已应用过的 cursor 不会把已更新正文写回旧值。每个事件建议使用唯一 cursor；批量发送时只在最后一个事件带 cursor。
- **取消订阅**：只取消流（SDK 侧 `context.signal` 会 abort），不会发送或停止远端任务；收到 `signal.aborted` 后请释放远端监听。
- **轮次切换**：本机通过 `startTurn` 发起轮次时，宿主会暂停订阅，结束后重新读取快照并从新 `watchCursor` 重接；离开或切换到其它会话后，旧会话的迟到事件会被丢弃。
- **身份绑定**：来源身份由宿主绑定；会话摘要被移除或 backend/workspace 改变后，宿主不再接收旧正文或登记旧附件。

最小 handler（伪代码，无第三方依赖）：

```js
'sessions.readMessages': async (args) => ({
  messages: await remote.read(args.sessionId, args.cursor),
  nextCursor,
  watchCursor: currentPosition
}),

'sessions.watchMessages': async function* (args, context) {
  const queue = remote.subscribe(args.sessionId, args.afterCursor);
  try {
    while (!context.signal.aborted) {
      const event = await queue.next();
      yield {
        type: 'upsert',
        message: event.message, // { id, role, createdAt, blocks }
        cursor: event.cursor
      };
    }
  } finally {
    queue.close();
  }
}
```

`handlers.watchMessages` 需要包含该接口实现的 App。

### 工作流附件与历史附件

**工作流附件**

工作流声明 `capabilities.attachments: true` 后，`startTurn.attachments` 会传入本轮附件：`[{id, name, mimeType, size, isImage}]`。

- `id` 是不透明句柄，不含真实路径，也不代表任意文件访问权限。
- 用 `host.workflows.readAttachment` 按块读取，必须回传当前轮的 `turnId`。
- 轮次结束、取消或插件停用后句柄立即失效。

| 方法 | 参数 | 返回 / 限制 |
| --- | --- | --- |
| `host.workflows.readAttachment` | `{attachmentId, turnId, offset?, maxBytes?}` | `{data, offset, size, eof, name?, mimeType?}`；`data` 为 Base64，单块最多 256 KiB；`turnId` 必须是当前 `startTurn` 的 `turnId`，`offset` 必须与请求一致，`eof: true` 表示读完 |

- 同一图片同时出现在图片与附件列表时，只生成一个句柄。
- 声明附件能力的会话不会把手机路径写进 `userRequest`。
- 未声明该能力的工作流收到附件会明确失败，不会静默丢弃。

**外部会话历史附件**

外部会话历史中的附件块可带上稳定身份：`{ type: "attachment", id: "a1", name, mimeType, size }`（`file` / `image` 类型同理）。会话源声明 `handlers.readAttachment` 后，原生聊天会把这类块显示为可点击附件卡片，并按用户点击调用 handler：

```json
{
  "sourceId": "harness",
  "sourceKey": "demo.remote:harness",
  "sessionId": "s1",
  "messageId": "m1",
  "attachmentId": "a1",
  "offset": 0,
  "maxBytes": 262144
}
```

handler 返回 `{ data, offset, size, eof, mimeType? }`，规则同上：

- `data` 为 Base64，单块最多 256 KiB；总大小不超过 32 MiB。
- `offset` 必须回传请求值；最后一块必须带 `eof: true` 且长度与 `size` 对齐。
- 宿主只按已加载消息的 `messageId + attachmentId` 调用，不接受 `path` / `url`。
- 未声明 handler 或附件块缺少 `id` 时，旧插件显示 `[附件：名称]` 文本；读取失败只提示用户，不写进历史。

### 执行后端 handler 参数

后端调用通过 `backend.invoke` 分发，`args.backendId` 为后端完整 ID。后端 `fs` handler 与插件调用的 `host.fs.*` 是两套不同接口，不要混用操作名或参数。

**文件**

所有 `fs` 操作都带 `backendId`、`op`、`path`。可用 `op`：

- 读取：`readFile`、`readBytes`、`readStream`
- 写入：`writeFile`、`writeBytes`、`writeStream`
- 查询：`listFiles`、`listFilesRecursive`、`stat`、`fingerprint`、`permissions`、`resolvePath`
- 修改：`delete`、`deleteRecursively`、`rename`、`copy`、`move`、`mkdirs`

其余参数与返回约定：

| 操作 | 额外参数与返回约定 |
| --- | --- |
| `readFile` | 读取文本：可返回二进制 payload、`{content}` 或 `{base64}` |
| `writeFile` | `overwrite: boolean`、`encoding: string`；内容通过二进制 payload 传输 |
| `readBytes` | 可选 `maxBytes: number`；写入二进制 payload 或 `{base64}` 返回字节 |
| `writeBytes` | `overwrite: boolean`；字节通过二进制 payload 传输 |
| `readStream` | 返回异步生成器逐块 yield `Uint8Array`（或 `binaryResult`），走二进制 IPC |
| `writeStream` | `overwrite: boolean`；上传流通过 handler 第二参数 `context.payloadStream` 读取；可返回 `{bytesWritten}` |
| `listFiles` | 返回 `{entries: [{name, isDirectory\|isDir, size, lastModified?\|mtime?, permissions?}]}` |
| `listFilesRecursive` | `maxDepth: number`；返回 `{paths}`（也接受 `{files}`） |
| `stat` | 返回 `{exists, isDirectory\|isDir, isFile?, size?, lastModified\|mtime?, permissions?}` |
| `fingerprint` | 返回 `{fingerprint}`；返回 `{unsupported: true}` 时宿主回退为读取文件计算哈希 |
| `permissions` | 返回 `{permissions}` |
| `resolvePath` | `followFinalLink: boolean`；返回 `{path}` |
| `delete` / `deleteRecursively` / `mkdirs` | 无额外参数 |
| `rename` | `newPath: string` |
| `copy` / `move` | `newPath: string`、`overwrite: boolean` |

**结果格式**

- JSON：直接返回对象（SDK 放进 `meta.result`）。
- 二进制：用 `binaryResult(payload, meta)` 返回；宿主优先取二进制 payload，其次取 `meta.base64`、`meta.payloadBase64` 或 `meta.content`。
- 文件监听与插件后端端口转发未开放；`fileWatch` / `portForward` 只能省略或 `false`。

**命令**

- `exec` / `execStream` 入参：`{backendId, command, projectPath?, timeoutMs?, unbounded?}`；`projectPath` 是工作目录，超时单位为毫秒。
- `exec` 返回 `{output, exitCode, truncated?}`；`execStream` 返回文本块，退出帧为 `{type: 'exit', exitCode}`。
- `unbounded: true` 只扩大同步输出限制，不代表无限超时。
- `execHealth` 入参 `{backendId}`（超时 15 秒），返回 `{ready}`（也接受 `healthy` / `ok`，缺省 `true`）、`provisioned?`、`shell?`、`message?` / `reason?`。

**终端**

操作：`start`、`status`、`send`、`write`、`writeBytes`、`read`、`stream`、`list`、`close`。`start` 返回 `{tabId}`；除 `start` / `list` 外均使用 `tabId`。

- `start`：`command`，可选 `title` / `notify` / `sourceSessionId` / `ownerPluginId`。
- `send`：`input`、`appendNewline`；`write`：`text`；`writeBytes`：字节走二进制 payload。
- `status` 返回 `{exists?, running, exitCode?}`；`exists: false` 表示标签已不存在。
- `read` 返回 `{exists?, output}` 或二进制文本；`stream` 返回二进制块（`payload` 或 `meta.text`）。
- `list` 返回 `{tabs: [{id, title?, isBackground?, running?, command?, ownerPluginId?}]}`。
- `send` / `write` / `writeBytes` / `close` 返回 `{ok?}`，缺省 `true`。
- 未开放 `open` / `resize` 等操作。

**工作区**

工作区 handler 同样经 `backend.invoke` 调用：

| handler | 入参 | 返回 |
| --- | --- | --- |
| `workspaceList` | `{backendId}` | `{workspaces: [...]}` 或 `{items: [...]}`；条目字段同 `host.workspaces` 的 `WorkspaceItem` |
| `workspaceCreate` | `{backendId, name, parentId?}` | `{workspace: {...}}` 或直接返回工作区对象 |
| `workspaceDelete` | `{backendId, workspaceId}` | `{ok?}`，缺省 `true` |
| `workspaceSelect` | `{backendId, workspaceId, name, path}` | `{ok?}`，缺省 `true` |

### 工作流 handler 参数

工作流通过 `workflow.invoke` 调用。`startTurn` handler 可返回异步生成器，逐条 `yield` 带 `type` 的事件对象（SDK 自动发送；二进制 IPC 下为流，未建连时回退为事件推送）。`startTurn` 的 `args`：

| 字段 | 说明 |
| --- | --- |
| `sessionId` | 会话 ID |
| `turnId` | 本轮 ID；同时用于工作流事件与 `host.workflows.readAttachment` |
| `userRequest` | 本轮用户输入 |
| `mode` | `build` / `plan` / `auto` |
| `workspacePath` | 当前工作区路径 |
| `providerId?` / `model?` | 当前会话绑定的供应商与模型 |
| `reasoningEffort?` | 当前思考强度 |
| `workflowState?` | 上一轮宿主保存的状态（字符串或 JSON，按原值回传） |
| `attachments?` | 仅 `capabilities.attachments: true` 时出现：`[{id, name, mimeType, size, isImage}]` |
| `recentMessages` | 最近 20 条历史消息，字段见下方 |

`recentMessages` 每项：

- **普通消息**：`{id, role, content, reasoning?, toolCalls?}`
- **工具消息**：`{id, role: "tool", toolName, toolCallId, content}`
- **长度限制**：正文每条最多 4000 字符；工具参数超过 4000 字符时转为截断字符串并带 `argumentsTruncated: true`

`startTurn` 可 `yield` 的事件（`type` 必填）：

| `type` | 字段 |
| --- | --- |
| `assistant.delta` / `reasoning.delta` | `text` 或 `delta` 增量，或 `accumulated` 累积全文；可选 `messageId` |
| `assistant.message` | 见下方说明 |
| `tool.preparing` | `toolName` |
| `tool.started` | `callId`（或 `id`）、`toolName`、可选 `argsPreview` 或 `arguments` |
| `tool.progress` | `callId`（或 `id`）、`toolName?`、`accumulated` 或 `chunk` / `text` |
| `tool.finished` | `callId`（或 `id`）、`toolName?`、`status?` / `isError?`、`result?`、`error?`、`argsPreview?` |
| `retrying` | `attempt`、`maxRetries`、`statusCode?`、`kind?` / `code?` |
| `keySwitched` | `newIndex`（或 `index`）、`total` |
| `contextUsage` | `inputTokens`、`inputBudget`（或 `contextLimit`）、`estimated?` |
| `compaction.*` | `compaction.started`：`estimatedTokens`；`finished`：可带 `workflowState`；`failed`：`message` 或 `reason` |
| `modeChanged` | `mode`、`reason?` |
| `completed` / `failed` | 结束本轮，字段见下 |

`assistant.message` 字段：

- `content`、`reasoning?`
- `toolCalls?: [{id, name, arguments}]`
- `usage?`：`{input, output, cachedInput}` 或平铺 `inputTokens` / `outputTokens` / `cachedInputTokens`
- `signature?`、`thinkingBlocksJson?`
- `messageId?`、`workflowState?`

结束事件：

- **`completed`**：可带 `workflowState`。
- **`failed`**：带 `message`（或 `error`）与 `reasonCode?`（或 `code?`）。
- 流结束仍未带结束事件时，宿主按完成处理。

其余 handler：

| handler | 入参 | 返回 |
| --- | --- | --- |
| `cancelTurn` | `{sessionId, turnId, reason: "cancelled"}`（宿主最多等 30 秒） | — |
| `compact` | `{sessionId, workspacePath, providerId?, model?, workflowState?}` | `{compacted?}`（也接受 `changed` / `ok`，缺省 `true`）、`error?`、`workflowState?` |
| `generateTitle` | `{sessionId, userRequest, workspacePath, providerId?, model?}` | 字符串或 `{title}`；去空白后最多 50 字符，空结果回退默认标题 |

### 工具目录与代执行

`host.tools.list({includeSchema?})` 返回 `{tools}`：

- 每项含 `name`、`description`、`type`（`builtin` / `mcp` / `plugin`）、`permissionPolicy`（如 `ask`、`auto_approve`）、`capabilities`。
- 最多 200 项，描述最多 500 字符。
- `includeSchema: true` 时附带 `inputSchema`；单个 schema 超 64 KiB 或累计超 256 KiB 时省略该项，不报错。

`host.tools.execute({name, arguments, sessionId?, context?, timeoutMs?})` 把一次工具调用交给宿主：

| 项 | 行为 |
| --- | --- |
| 工具范围 | 只允许内置与 MCP 工具；`plugin__` 前缀返回 `TOOL_NOT_ALLOWED`，未知工具返回 `TOOL_NOT_FOUND` |
| 会话型工具 | `askUserQuestion`、`planMode`、`goalStatus`、`todo`、`task`、`messageParent` 依赖聊天会话，经此执行返回 `TOOL_NOT_ALLOWED` |
| Shizuku | 执行 `Shizuku` 工具与 `host.shizuku.exec` 走同一道插件级授权：清单未声明 `contributes.shizuku` 返回 `SHIZUKU_NOT_DECLARED`，用户未在插件详情中授权返回 `SHIZUKU_NOT_AUTHORIZED`；不会进入策略评估，也不会挂起审批 |
| 会话命名空间 | `sessionId` 缺省 `plugin:<插件ID>`，只能使用该会话或它的 `:` 子会话，其它值返回 `SESSION_FORBIDDEN` |
| 上下文 | `context` 支持 `path`、`selection`、`language`；`projectRoot` 始终是当前工作区 |
| 超时 | `timeoutMs` 默认 120000，范围 1000–600000，同时约束等待授权与执行本身 |
| 结果 | `{status, data?, message?, code?, images?, imagesTruncated?, dataTruncated?}`；`status` 为 `success` / `error` / `partial` |

- **结果数据**：`data` 超过 256 KiB 时转为截断字符串并带 `dataTruncated: true`。
- **结果图片**：`{mimeType, base64, path?}`；单图超过 1.5 MiB 或合计超过 2 MiB 时整张省略并带 `imagesTruncated: true`。
- **参数上限**：`arguments` 超过 2 MiB 时返回 `PARAM_INVALID`。

权限策略为 ASK 时，`execute` 挂起等待确认，不进入聊天页弹窗，也不点亮侧边栏等待指示。插件轮询 `host.tools.pending({sessionId})`，用 `approval` 自行展示审批：

| 字段 | 说明 |
| --- | --- |
| `id` | 请求 ID，传给 `resolve` |
| `toolName` | 工具名 |
| `title` / `summary` | 标题与摘要 |
| `details` / `argsPreview` | 详细信息与参数预览，各最多 4000 字符 |
| `sessionId` | 发起请求的插件会话 |
| `rememberablePatterns` | 可记住的授权范围；为空时不展示「始终允许」 |
| `rememberDisabledReason?` | 不能记住时的原因 |

- 点击后调用 `host.tools.resolve({requestId, choice})`；`choice` 为 `once` / `always` / `reject`，`always` 仅在 `rememberablePatterns` 非空时有效。
- `pending` 只返回指定会话的请求；`resolve` 只接受当前插件会话命名空间内的请求。
- 工具调用绑定发起时的工作区与执行环境；评估或等待审批期间切换工作区、本地/SSH 模式或服务器会使旧请求失效，应让用户在新环境重新发起，不要自动重试写操作。
- 失效请求不会执行，也不会把「始终允许」写入新项目。

| 情形 | 错误码 |
| --- | --- |
| 等待授权超时 | `TOOL_APPROVAL_TIMEOUT` |
| 执行超时 | `TOOL_TIMEOUT` |
| 策略拒绝 | `TOOL_DENIED` |
| 用户拒绝 | `TOOL_USER_REJECTED` |
| 请求过期、已处理或不属于当前插件 | `APPROVAL_NOT_FOUND` |
| 等待 `Shizuku` 审批期间授权被收回 | `SHIZUKU_NOT_AUTHORIZED` |

页面侧使用 `aicode.tools.list` / `execute` / `pending` / `resolve`，调用形式见[页面工具接口](/advanced/plugin/ui-pages#工具与-mcp)。页面审批流程与模型工具循环见[模型句柄与流式调用](/advanced/plugin/model-handles#审批流程)。

## handler 约定

`hostCall` 从插件 SDK 导入，注册方式见[运行时与 SDK](/advanced/plugin/source-build#运行时与-sdk)。

handler 可返回字符串、数字、布尔、数组或对象；抛出的异常会作为工具错误返回给 AI。

```ts
import { definePlugin, hostCall } from '@jieapi/plugin-sdk';

definePlugin({
  handlers: {
    'tools.notify': async (args) => {
      await hostCall('host.notify', {
        title: String(args.title ?? ''),
        body: String(args.body ?? ''),
        key: args.key === undefined ? undefined : String(args.key)
      });
      return {ok: true, logs: ['notification sent']};
    }
  }
});
```

- **`logs`**：最多 50 行、单行 500 字符，写入应用日志，不会作为工具结果展示给 AI。
- **页面调用**：同一 handler 的页面调用方式见[进程调用](/advanced/plugin/ui-pages#进程调用)。SDK 已处理 `ui.invoke`；自行实现协议时缺少该方法会返回 `METHOD_UNKNOWN`。

### 自定义面板 handler

`contributes.dashboards` 与 `chat.input.toolbar` 入口的 handler 共用参数：

| 字段 | 说明 |
| --- | --- |
| `args.kind` | `render`：渲染卡片；`action`：处理卡片内 `submit` 回调 |
| `args.action` | `kind: "action"` 时为 `{id}` |
| `args.formValues` | `kind: "action"` 时为同卡片内 `Input.*` 的值 |
| `args.context` | 与供应商面板脚本环境变量同构，见下 |

`args.context` 包含：

- **基础**：`model`、`sessionId`、`agentState`、`refreshReason` 与各项 token
- **调用聚合**：`callCount`、`modelDurationMillis`、`avgTtfbMillis`、`outputTokensPerSecond`、`totalCachedTokens`
- **上下文**：`contextUsedTokens`、`contextLimitTokens`

`chat.input.toolbar` 点击时与每次自动刷新都会带当时的 `context`。弹层打开期间，宿主在会话就绪、每次模型请求返回、一轮任务结束时静默重调同一 handler（不带 `action`），用新卡片替换内容，已填的表单值保留。

返回值规则：

- 可返回 Adaptive Card 对象（或其 JSON 文本）；`ui.invoke` 可把卡片放在 `card` 字段。
- `contributes.dashboards` 返回 `null`：本次不展示、不占位，之后按 `refreshOn` 再次询问时可以重新出现。
- SDK 导出 `DashboardArgs` / `DashboardCard` 类型：

```ts
import { definePlugin, type DashboardArgs, type DashboardCard } from '@jieapi/plugin-sdk';

let note = '';

definePlugin({
  handlers: {
    'dashboard.render': (raw) => {
      const args = raw as DashboardArgs;
      if (args.kind === 'action' && args.action.id === 'save') note = String(args.formValues.note ?? '');
      const card: DashboardCard = {type: 'AdaptiveCard', body: [
        {type: 'InputText', id: 'note', label: '备注', defaultValue: note},
        {type: 'ActionButton', title: '保存', action: 'submit', id: 'save'}
      ]};
      return card;
    }
  }
});
```

- **超时**：渲染超时 15 秒、回调超时 30 秒。
- **限额**：卡片超过 1 MiB、表单值超过 256 KiB 会被拒绝。

TypeScript 插件也可以用 SDK 的 `Card` 构建器代替手写 JSON，用法见[用 SDK 的 Card 构建器拼卡片](/advanced/dashboard-cards#用-sdk-的-card-构建器拼卡片)。

## 依赖准备

插件依赖第三方库时，请勿提交 `node_modules` 或虚拟环境。应声明依赖输入：

```json
{
  "runtime": {
    "type": "javascript",
    "entry": "dist/main.js",
    "dependencies": {"tool": "npm", "file": "package.json"}
  }
}
```

或：

```json
{
  "runtime": {
    "type": "python",
    "entry": "main.py",
    "dependencies": {"tool": "pip", "file": "requirements.txt"}
  }
}
```

点击「准备依赖」后，宿主按依赖输入文件与 lockfile 的指纹创建独立缓存，并在插件安装目录建立引用。代码替换不会删除可复用的 `node_modules` 或 `.venv`。

- **npm**：只安装 `dependencies`。宿主把 `package.json` 裁剪成仅含 `dependencies` 的临时清单，执行 `npm install --no-save --package-lock=false --no-audit --no-fund`；不执行 `npm ci`，也不按 lockfile 锁定版本。
- **需要固定版本时**：把版本写进 `package.json` 的 `dependencies` 或 `requirements.txt`。
- **lockfile 指纹**：`package-lock.json` / `npm-shrinkwrap.json` / `requirements.lock` 只参与依赖缓存指纹，不参与本次安装。
- **依赖分类**：构建期依赖（SDK、TypeScript、bundler）放 `devDependencies`；运行时需要的库放 `dependencies`，并在构建时设为 external。
- **Python**：优先使用缓存虚拟环境中的解释器。
- **执行方式**：准备命令在插件自己的终端标签执行（默认隐藏），离开页面后继续运行；结果会保存，刷新或重启后仍可识别；插件被替换或卸载后，旧任务结果不会覆盖新安装状态。
- **缺少运行时**：容器缺少 node/npm 或 python3 时，只提示前往终端执行「环境安装」，不会自动安装系统包。

> 「开发中」的插件不走这套流程：它直接读取开发目录，依赖也使用开发目录里已有的 `node_modules` 或 `.venv`，详情页没有「准备依赖」按钮。详见[开发者侧载](/advanced/plugin/quick-start#_3-开启开发者侧载)。

## 常驻与自启动

需要长期运行的服务（例如本地提供商、文件监听）应设置 `resident: true`，并声明 `app.started` hook：

```json
{
  "runtime": {"type": "javascript", "entry": "dist/main.js", "resident": true},
  "contributes": {
    "hooks": [{"id": "boot", "event": "app.started", "handler": "hooks.boot"}]
  }
}
```

- **派发时机**：`app.started` 仅在 App 主进程启动完成时派发一次；安装后需要立即启动时应另提供手动入口。
- **初始化**：handler 完成初始化后应尽快返回，服务在进程内继续运行；payload 与超时规则见 [Hooks 文档](/advanced/plugin/hooks#执行顺序与超时)。
- **环境缺失**：容器未初始化或缺少 node/python 时，Hook 会失败并记录日志，后续调用工具或 Hook 仍会按需启动进程。

## 安全边界

- **权限级别**：插件进程与 Bash 同级，拥有容器内的文件、网络和命令能力；
- **非沙箱**：页面与宿主接口的限制不构成对插件进程的沙箱；
- **命令拼接**：命令与参数会原样执行，请勿在 `command` 中拼接未经校验的用户输入；
- **安装来源**：仅安装可信来源的插件。

## 相关

- 工具调用前后的拦截与改写：[生命周期 Hooks](/advanced/plugin/hooks)
- 插件进程向页面推送事件：[页面样式、组件与事件](/advanced/plugin/ui-components)
- 将由进程启动的本地服务注册为提供商：[Shizuku 与插件提供商](/advanced/plugin/shizuku-providers)
