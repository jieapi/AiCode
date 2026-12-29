# Shizuku 与插件提供商

Shizuku 用于执行 Android 系统命令，需要插件级独立授权；插件提供商用于接入 OpenAI 兼容服务，在插件启用后注册到模型设置中。两项能力可按需分别使用。

## Shizuku

### 声明与授权

在 `contributes.shizuku` 中填写用途 `purpose`，字段限制见[清单参考](/advanced/plugin/manifest#shizuku)。声明不会自动获得权限，实际执行需满足：

- Shizuku 服务正在运行。
- App 已获得 Shizuku 的系统授权。
- 用户在插件详情中开启了该插件的 Shizuku 权限。

授权后，该插件可直接执行 Shizuku 命令，无需逐次确认。用途说明不限制具体命令，仅应为可信插件授权。

> 授权是唯一入口：除 `host.shizuku.exec` 外，插件经 `host.tools.execute` 执行内置的 `Shizuku` 工具同样要过声明与授权校验；未声明返回 `SHIZUKU_NOT_DECLARED`，未授权返回 `SHIZUKU_NOT_AUTHORIZED`。

### 执行命令

页面调用：

```ts
const result = await aicode.shizuku.exec('settings get global airplane_mode_on', {timeout: 30});
```

进程调用：

```ts
import { hostCall } from '@jieapi/plugin-sdk';

const result = await hostCall('host.shizuku.exec', {
  command: 'settings get global airplane_mode_on',
  timeout: 30
});
```

- **超时**：`timeout` 以秒计，默认为 120。
- **执行**：命令在 Android 系统上执行，输出与退出码按宿主返回值处理；权限缺失或服务未运行时会失败并记录日志。
- **浮层页面**：调用限制见[系统浮层](/advanced/plugin/overlay#浮层页面)。

### 与工作区互传文件

Shizuku 命令跑在手机宿主上，看不到容器或远程服务器里的工作区文件。需要让命令处理工作区文件时，传可选的 `push` / `pull` 做临时中转：

```ts
const result = await aicode.shizuku.exec(
  'sh /data/local/tmp/aicode-shizuku/check.sh > /data/local/tmp/aicode-shizuku/out.txt',
  {
    timeout: 30,
    push: [{ path: '~/workspace/scripts/check.sh', name: 'check.sh' }],
    pull: [{ path: '~/workspace/out/result.txt', name: 'out.txt' }]
  }
);
```

- **每一项**：`{ path, name? }`；`path` 支持工作区路径、`~`、相对工作区路径与 `data://`；`name` 省略时取文件名，不能含路径分隔符。
- **命令引用**：临时文件位于 `/data/local/tmp/aicode-shizuku/<name>`，命令中统一写这个路径。
- **限制**：单次最多 16 个文件，单文件上限 64MB；推送文件不存在或超限返回 `PARAM_INVALID`。
- **清理**：成功调用后临时文件自动清理；拉回失败时宿主临时文件保留供重试。

进程侧 `host.shizuku.exec` 的参数为 `{ command, timeout?, push?, pull? }`，字段语义相同。

## 插件提供商

提供商由插件在运行时动态注册，不需要写进 `plugin.json`。插件启动本机服务或拿到上游地址后，调用 `host.providers.register`（页面用 `aicode.providers.register`）登记格式、地址与新端点选项；宿主据此创建「设置 → 提供商」中的普通条目，并复用现有上游适配器。

```ts
await hostCall('host.providers.register', {
  providerId: 'gateway',          // 本插件内的局部 ID
  name: 'Local Gateway',
  format: 'openai',
  baseUrl: 'http://127.0.0.1:18080/v1'
});
```

`baseUrl` 必须是 `http` / `https` 绝对地址，不能包含账号、查询参数或片段，最长 2048 字符。

| `format` | 默认上游 | 可选新版端点 |
| --- | --- | --- |
| `openai` | Chat Completions | `options.useResponseApi` 走 Responses API；同时开 `options.useResponseWebSocket` 走持久 WebSocket 续传 |
| `anthropic` | Messages API | 无 |
| `gemini` | `generateContent` | `options.useResponseApi` 走 Interactions API（`v1beta/interactions`） |

`options` 仅接受 `useResponseApi` 与 `useResponseWebSocket` 两个布尔值；WebSocket 依赖 Responses API，且只对 `openai` 生效。

### 生效方式

注册后宿主在「设置 → 提供商」中创建带「插件」标记的普通条目：

- **条目操作**：用户可改名、修改地址和凭据、启用或停用。
- **模型拉取**：可从兼容服务的 `/v1/models` 拉取并选择模型。
- **失败行为**：服务未就绪时请求直接失败，不会回退到其他渠道。
- **卸载清理**：插件停用或卸载时，其注册的条目一并删除。

凭据与注册规则：

- **凭据**：清单中不要内嵌上游密钥。凭据可由用户在提供商条目中填写，或由插件通过加密存储维护。
- **会话路由**：插件 provider 的请求会自动携带 `X-AiCode-Session-Id` 请求头，值为当前 App 会话 ID，插件网关可用它把请求路由到对应会话。
- **重复注册**：同一局部 ID 再次注册只刷新路由字段（格式、地址、新端点开关），保留用户改过的名称、模型、Key 与代理配置；本机服务端口变化时也可调用 `setBaseUrl` 单独更新地址。

### 由插件维护模型与凭据

页面与进程只能维护本插件注册的提供商，无需声明 `contributes.modelAccess`。

| 页面调用 | 进程调用 | 作用 |
| --- | --- | --- |
| `aicode.providers.register(providerId, options)` | `host.providers.register({providerId, name, format, baseUrl, options?})` | 注册或更新提供商；返回 `{providerId, format, baseUrl, useResponseApi, useResponseWebSocket, created}` |
| `aicode.providers.unregister(providerId)` | `host.providers.unregister({providerId})` | 注销提供商；不存在时 `removed: false` |
| `aicode.providers.setBaseUrl(providerId, baseUrl)` | `host.providers.setBaseUrl({providerId, baseUrl})` | 单独更新服务地址 |
| `aicode.providers.listModels(providerId)` | `host.providers.listModels({providerId})` | 读取配置，返回 `{providerId, models, selectedModel}`，不访问上游 |
| `aicode.providers.addModel(providerId, model, options?)` | `host.providers.addModel({providerId, model, ...options})` | 追加模型；重复添加视为成功，尚无选中模型时自动选中它 |
| `aicode.providers.deleteModel(providerId, model)` | `host.providers.deleteModel({providerId, model})` | 返回 `{providerId, model, models, selectedModel, removed}`；不存在时 `removed: false`，删除选中模型时回退到剩余模型 |
| `aicode.providers.setModelContext(providerId, model, contextTokens)` | `host.providers.setModelContext({providerId, model, contextTokens})` | 写入模型上下文窗口 |
| `aicode.providers.setApiKey(providerId, apiKey)` | `host.providers.setApiKey({providerId, apiKey})` | 设置单 Key；空串清除，值不回显 |

服务启动后可在页面同步配置：

```ts
await aicode.providers.register('gateway', {
  name: 'Local Gateway',
  format: 'openai',
  baseUrl: 'http://127.0.0.1:18080/v1'
});
await aicode.providers.addModel('gateway', 'local-model', {
  contextTokens: 32768,
  supportsTools: true,
  supportsVision: true,
  inputCostUsdPerM: 0,
  outputCostUsdPerM: 0
});
const token = (await aicode.secrets.get('gateway-token')).value;
await aicode.providers.setApiKey('gateway', token);
const {models, selectedModel} = await aicode.providers.listModels('gateway');
```

进程中通过 SDK 调用对应的 `host.providers.*`，参数统一放入对象：

```ts
await hostCall('host.providers.addModel', {
  providerId: 'gateway',
  model: 'local-model',
  contextTokens: 32768,
  supportsReasoning: true,
  reasoningLevels: ['low', 'high']
});
```

`addModel` 可同时写入以下元数据（未提供的字段保留自动解析值）：

- 上下文与限制：`contextTokens`、`inputTokens`、`outputTokens`
- 展示与能力：`displayName`、`supportsTools`、`supportsVision`、`supportsReasoning`、`supportsCustomTemperature`、`supportsImageOutput`、`modelType`（`chat` / `embedding`）
- 思考等级：`reasoningLevels`、`reasoningCanDisable`、`reasoningBudgetMin`、`reasoningBudgetMax`、`reasoningDefaultLevel`
- 单价（美元 / 百万 token）：`inputCostUsdPerM`、`outputCostUsdPerM`、`cacheReadCostUsdPerM`、`cacheWriteCostUsdPerM`

限制与行为：

- **providerId**：可用局部 ID 或 `model.listProviders()` 返回的完整 ID；其他插件或用户自建条目返回 `PROVIDER_NOT_FOUND`。
- **取值范围**：`contextTokens` 为 1–10000000 的正整数；其余 token 字段上限 100000000，单价为非负数。
- **数量与长度**：每个插件最多 64 个提供商，每个提供商最多 500 个模型，模型名最长 200 字符。
- **setApiKey**：由宿主加密落盘；若用户启用了多 Key 模式，多 Key 列表仍优先于单 Key，应由用户选择关闭多 Key 或自行维护列表。

### 启动服务

本地兼容服务由插件自行启动，宿主不代为拉起。

- **随 App 启动**：使用 `runtime.resident: true` 配合 `app.started` Hook，服务启动后即可注册提供商并同步模型。声明方式见[常驻与自启动](/advanced/plugin/tools-runtime#常驻与自启动)。
- **Hook 返回**：Hook 在初始化完成后应尽快返回，服务在进程内继续运行。
- **手动启动**：安装后需要立即使用时，也可提供手动启动动作；服务地址须与注册的 `baseUrl` 一致，并可从 App 访问。
