# CLAUDE.md

本仓库的 AI 协作规则（Claude Code、AiCode 等 AI 编程助手均读取本文件），优先级高于默认通用规则。

## 基本约定

- **永远使用中文回复。**
- 文件读写用已有的文件工具，不用 `cat` / `sed` / `echo >` 代替。
- Android 应用：Kotlin + Compose + Hilt + Coroutines/Flow，模块 `:app` / `:terminal-emulator` / `:terminal-view`。
- **按功能归属放代码**：页面入口负责导航、生命周期和状态接线；独立页面、弹层和渲染逻辑放在对应功能组件；业务状态和操作由对应功能持有，同一状态只保留一个所有者。修改超过 1,500 行的源码时，代码审查要确认新增逻辑确实属于该文件，否则优先放入对应功能文件。行数仅作审查提醒，不作 CI 门槛，不按行数机械拆分。
- **变体扩展走注册表，枢纽文件冻结**：新增工具、消息卡片、设置分区、Provider 字段、插件清单贡献类型、Hook 事件、App 初始化步骤、Run 关注点等「变体」时，优先新增独立文件并在对应注册表登记，不要往 `AIAgentViewModel`、`SettingsViewModel`、`AgentRunManager`、`PluginHookDispatcher` 等枢纽文件加分支或状态；确需改动枢纽时，代码审查要确认新逻辑确实属于该文件。
- **优先使用项目自定义组件（硬规则）**：
  - **输入框**：优先使用 `core/ui/AppTextField.kt`（及其配套配色 `appTextFieldColors()`、弹窗专用 `dialogTextFieldColors()`），禁止在业务页面无故裸写带有长下划线的原生 `TextField`，禁止在各模块私自重复包装 OutlinedTextField。
  - **开关**：一律使用 `core/ui/AppSwitch.kt`，禁止使用原生 M3 `Switch`。
  - **模态底栏**：一律使用 `core/ui/AdaptiveModalBottomSheet.kt`（已集成平板自适应与 fling fix），禁止直接调用原生 `ModalBottomSheet`；长表单容器外层注意追加 `.imePadding()` 避让软键盘。
  - **分组卡片与列表行**：设置与表单页面优先复用 `core/ui/SettingsGroupComponents.kt` 中的 `SettingsGroup`、`SettingsRow`、`SettingsDivider`、`SettingsGroupHeader`，保持统一卡片与层级质感。
  - **左滑删除**：一律使用 `core/ui/SwipeToDeleteRow.kt`。
  - **右侧抽屉**：一律使用 `core/ui/EndModalDrawer.kt`（跟手拖拽、打开后始终可拖拽关闭），禁止用原生 `ModalNavigationDrawer` 自拼右侧抽屉。
  - **主题与设计规范**：严格遵循 `core/theme/AIEditorTheme.kt` 的 `Spacing`、`Radius`（含 `Radius.mdLarge = 12.dp`）与 `MaterialTheme.semanticColors`，禁止随意硬编码非标魔数与色彩。

## 构建与验证

**改完编译型代码（`.kt` / `.gradle.kts` / `AndroidManifest.xml`）→ 提交前必跑冒烟编译；`git push` 前必跑单元测试，并跑 `check_migrations.py` 迁移对账。** 只改文档 / 资源文案 / 纯 `.md` 时这些都跳过；插件 TS / Vue / 宿主页面 SDK 改动按下方插件条目单独验证。

| 用途 | 命令 |
| --- | --- |
| 冒烟编译（日常默认） | `./gradlew :app:assembleUniversalDebug` |
| 推送前单测 | `./gradlew :app:testUniversalDebugUnitTest` |
| 推送前迁移对账 | `python3 scripts/check_migrations.py`（或 `./gradlew checkMigrations`） |
| 发版构建 APK / AAB | `./gradlew assembleRelease` / `./gradlew bundleRelease` |

- **分层边界由单测守护**：`app/src/test/java/com/aicode/ArchitectureRulesTest.kt` 随推送前单测运行，扫描源码逐行匹配执行七条规则：`core` 不依赖 `feature`、`agent` 不依赖 `plugin`、`execution` 不依赖其他 feature、`domain` / `data` / `runtime` 不引用任何 `presentation`（这四条零容忍；Hilt 模块与注释中的引用不计）、`presentation` 与 `domain` 不触碰 data 层实现细节（任意 feature 的 `data.local` / `data.remote`）也不绕过端口直接引用其他 feature 的 `data`、feature 之间不互相引用对方的 `presentation`（后三条是棘轮基线：新增违规直接失败并打印违规行，存量修完后把基线下调到当前值）。自家 `data.repository` 门面允许被 `presentation` / `domain` 引用。新增跨层依赖时先想端口：由使用方定义接口、提供方实现并 Hilt 绑定（参考 `agent/domain/session/ChatObservationEvents` + `plugin/runtime/PluginObservationModule`、`starprompt/domain/AgentBusySource` + `agent/di/StarPromptPortsModule`）。

- **插件 SDK / 示例 / 页面资源改动**：`npm --prefix plugins run typecheck:plugins`；改宿主 `PluginRuntimeManager` 的 `host.*` 分支时必跑 `npm --prefix plugins run check:host-methods`（对账 `plugins/sdk/types/host.d.ts` 的 `HostMethodMap`，漏改直接报错）；改 `PluginWebBridge` / `PluginOverlayBridge` 的 `dispatch` 分支或页面 SDK 源码 `plugins/page-sdk/src/aicode` 时必跑 `npm --prefix plugins run check:page-bridge`（两边方法名必须一一对应，否则运行期 `METHOD_UNKNOWN`）；改 `plugin.json` 字段或 `PluginManifestParser` 时必跑 `npm --prefix plugins run check:manifests`（按 `plugins/schema/plugin.schema.json` 校验仓库内全部清单）；新增 / 改名 hook 事件后必跑 `npm --prefix plugins run sync:hook-events`（从宿主 `HookEventSpec` 枚举生成 schema 的 `hookEvent` 枚举与 docs 事件表；`check:hook-events` 在 CI 对账 `host.d.ts` 的 `PluginObservationPayloads` 键与 prompts 是否覆盖全部事件）；改 `THEME_ICON_KEYS` 或新增 / 改名 Feather 图标用法后必跑 `npm --prefix plugins run sync:theme-icons`（从 `ThemeIcons.kt` 与 App 源码生成 docs 的主题图标键表；`check:theme-icons` 在 CI 对账）；改 `plugins/samples` 的 TS 或页面源码后跑 `npm --prefix plugins run build:plugins` 验证构建（`dist/` 与 `pages/` 是生成产物，不提交）；改插件 API 后必须同步改 `plugins/sdk`（`src/index.ts`、手写类型 `types/host.d.ts` / `types/aicode-vue.d.ts`；页面桥类型 `types/aicode.d.ts` 由页面 SDK 源码生成），需要发布时再跑 `npm --prefix plugins run build:sdk`。**页面 SDK**（`/__aicode/aicode.js`、`aicode-ui-vue.js` 与 `@jieapi/plugin-sdk/ui` 入口）源码在 `plugins/page-sdk/src`（TypeScript + Vue SFC），改源码后跑 `npm --prefix plugins run build:page-sdk` 重新生成 `app/src/main/assets/plugin-ui/` 下的产物、`plugins/sdk/dist/ui/` 下的 npm 入口与 `plugins/sdk/types/aicode.d.ts`（产物必须提交，不手改），再跑 `npm --prefix plugins run typecheck:page-sdk` 与 `node scripts/test-plugin-sdk.cjs`。改 `ui.css` 引用的 `--aicode-*` 变量或宿主 `PluginThemeTokens` 的输出时必跑 `npm --prefix plugins run check:theme-tokens`。纯文档 / Markdown 跳过。
- **别用聚合任务做日常验证**：`assembleDebug` / `assembleRelease` / `test` / `build` 都会跨三个 flavor 全跑，耗时极长。
- 产物：`app/build/outputs/apk/<flavor>/release/app-<flavor>-release.apk`、`.../bundle/<flavor>/release/app-<flavor>-release.aab`。
- flavor 按 ABI 拆分：`universal`（arm64-v8a + x86_64）、`armsolo`（仅 arm64-v8a）、`x86solo`（仅 x86_64）。
- release 签名凭据读 `app/keystore.properties`（`storeFile` / `storePassword` / `keyAlias` / `keyPassword`）；本地通常不存放签名文件，CI 从 GitHub secret 还原到 `app/aicode.jks`。
- **`targetSdk` 锁定 28**（`minSdk = 26`）：升级前必须先解决两件事——外部工作区目前用 File API 直读 `/storage/emulated/0`（29+ 需改走 `MANAGE_EXTERNAL_STORAGE`），以及 `TerminalKeepaliveService` 的 `dataSync` 前台服务在 35+ 有 6 小时/24 小时累计上限（需换 `specialUse`）。PRoot 已改由 jniLibs 装到 `nativeLibraryDir`，W^X 不再挡容器启动。代价是不能上 Google Play。

## 架构地图

feature-based 分层 + DDD。入口 `AIEditorApp` 初始化日志 / 保活、MCP、插件工具与 hooks（`PluginToolManager` / `PluginHookDispatcher`）、配置热加载监听，并常驻进程级 `AgentRunManager`（Activity 回收后任务继续）。

- **`core/`**：跨 feature 基础设施，**不得 import 任何 `feature/`**（`ArchitectureRulesTest` 守护）—— `db/`（含 `MigrationLoader.kt`）、`net/`（`AppProxy` 全局代理及其模型 `ProxyConfig` / `ProxyType` / `ProviderProxyLookup` 接口）、`datastore/`（`preferencesCorruptionHandler` 统一兜底 DataStore 损坏）、`security/`（`KeystoreCipher`：AES-256-GCM + Android Keystore）、`theme/`、`ui/`（含设置分组组件 `SettingsGroupComponents.kt`、`SettingsEmptyState.kt`、`SectionHeader.kt`、`OpenUrl.kt`、`PluginPageIcons.kt`，Markdown 渲染链 `MarkdownContent.kt` 及其预处理 / 公式图片 / 图片加载支持、`McpPill`、`formatTokenCount`）、`workspace/`（`FileAccessProvider` / `Workspace` / `WorkspaceRef` 文件访问与工作区纯抽象）、`plugin/`（插件 UI 贡献契约 `PluginUiEntry` / `PluginUiSlots` / `PluginPage` / `LocalizedText` 与槽位动作契约 `PluginEntryContext` / `PluginTextEdit` / `PluginUiActionResult`，由 plugin 产出、各 feature 消费）、`util/`（含 `FileLogger`、`shellQuote`）。
- **`feature/`**（`app/src/main/java/com/aicode/feature/`）：
  - `execution`：执行内核，**对其他 feature 零依赖** —— 执行后端（本地 PRoot `LinuxContainerEngine` / 远程 SSH `RemoteSshConnection` + `RemoteSshEngine`）、容器安装与镜像目录、端口转发、终端会话契约 `TerminalSessionProvider` 与标签模型、容器路径工具（`PathHomeResolver` / `WorkspacePathMapper` / `ProjectAicodeRoot`）；周边能力全部经端口注入：`BackendTerminalSessions` / `BackendFileAccesses` / `ActiveWorkspacePathSource`（terminal / workspace 侧 `di/` 绑定）、`HomeResolver`、`RemoteConnectionSource`、`SshTuning`、`SshCredentialSource`、`BackendSwitchListener`；执行契约（`ExecutionMode` / `ExecutionModeHolder` / `DownloadedImageRecord` / `RemoteWorkspaceRoot`，以及 `ContainerSettings` / `ExecutionModeStore` 接口）在 `domain/`，DataStore 实现在 `data/`、经 `di/ExecutionDataModule` 绑定，其他 feature 只依赖接口与 domain 类型。
  - `agent`：AI agent 核心 —— 提示词、工具注册与权限、MCP、provider 适配（`data/remote/` 下 `anthropic` / `openai` / `gemini` 的 API 与 DTO；`data/provider/` 下的三个 Adapter、Responses / WebSocket 传输、请求载荷、流式累积与 `ProviderInstanceFactory`）、provider 领域模型（`domain/provider/model/`，含 `ModelTestResult`）、UI 消息模型（`domain/model/` 的 `AgentUIMessage` / `AgentAttachment` / `MessageRole`）、`AIProvider` 接口与 `ProviderFactory` / `ModelMetadataSource` 端口、`ProviderKeyRotator`（`domain/provider/`；主对话 / 压缩轮 / 视觉工具 / 插件模型句柄都经 `ProviderFactory` 装配实例，domain 不再对具体 Adapter 做类型判断）、`AIProviderRepository`（`domain/repository/`）与模型设置仓储（`data/repository/`：默认 / 压缩 / 标题 / 视觉 / 图像生成 / 子代理档位 / 推理强度）；Room 持久化一律经 `domain/repository/` 的 `ChatSessionRepository` / `MessageRepository` / `CheckpointRepository` / `TodoRepository` / `LlmCallRecordRepository` 端口（`data/repository/Room*` 实现，`agent/di/AgentRepositoryModule` 绑定），domain 与 presentation 不持有 DAO / Entity，持久化消息以 `AgentMessageRecord` 承载，图像生成经 `ImageGenerationPort`（实现在 `data/provider/ImageGenerationClient`）；会话 / 检查点 / 技能 / 子代理。**不依赖 `plugin`**：hooks 经 `domain/hook/AgentHookDispatcher`，外部会话经 `domain/session/external/ExternalSessionPort` / `ExternalSessionWatch`，聊天显示经 `domain/session/ChatDisplayPort`，会话事件经 `domain/session/ChatObservationEvents` 发布，技能 / 子代理 / 斜杠命令 / MCP 贡献经 agent 定义的贡献接口——实现在 plugin 侧并 Hilt 绑定；运行参数（超时 / 重试 / 压缩阈值 / goal 预算 / 子代理上限）、通知与声音开关、工具安全开关经 `domain/preferences/` 的 `AgentRuntimeSettings` / `AgentNotificationPreferences` / `ToolSafetyPreferences` 端口读取——由 settings 仓储实现并绑定，agent 不直接引用 `settings.data` 的配置仓储。工作流 `StatefulAgentWorkflow` 由 `WorkflowModelResolver` / `RunCompactor` / `ToolCallPipeline` / `LlmRequestPipeline` 协作；运行态 `presentation/run/AgentRunManager` 由 `RunNotifier` / `RequestQueue` / `RunStreamState` / `RunContextResolver` 等协作，`AIAgentViewModel` 的会话 / 附件 / 输入 / 历史接线在 `presentation/{session,input,history}` 协调器，`@` 提及状态机在 `presentation/input/MentionController`；聊天面板 `component/AIChatPanel` 只保留入口与编排，状态收口在 `ChatPanelState`，弹层 / 附件选择 / 列表 / 悬浮输入层分在 `ChatOverlays` / `AttachmentPickers` / `ChatMessageList` / `ChatFloatingLayer`。
  - `terminal`：终端与会话。本地模式 Termux 组件（命令经 execution 的本地 PRoot 后端执行）；远程模式 sshj（`RemoteTerminalSessionManager`）；终端配置模型 `domain/model/TerminalSettings`；保活开关经 `domain/KeepalivePreferences` 端口读取（settings 实现），agent 的运行保活共用；前台保活 Service / Worker 在 `service/`。
  - `workspace`：工作区与 DocumentsProvider，远程走 SFTP / FTP 同步（`RemoteSftpFileAccess`、`SftpSyncClient` / `FtpSyncClient`）；文件变更监听 `watch/`（`FileChangeHub` / `RemoteFileWatchHub`）；工作区契约 `domain/repository/WorkspaceRepository`（实现 `data/repository/WorkspaceRepositoryImpl`，其他 feature 只依赖接口），插件注册工作区与凭据注入分别经 `domain/PluginWorkspaceSource` / `domain/CredentialInjectSettings` 端口由 plugin / credentials 实现，移除外部工作区时是否删会话经 `domain/WorkspaceRemovalSettings` 读取（settings 实现）；浏览器工具的工作区绑定状态 `BrowserWorkspaceState` / `BrowserWorkspaceToken` 在 `core/workspace/model`。
  - `editor`：sora-editor 编辑器。`git`：Git 操作。`settings`：provider / 模型 / 代理、日志、保活、存储、Token 统计等设置（`domain/model/` 放 `StartupSessionMode` / `AppThemeMode` 等纯类型）；配置仓储对外实现 agent / terminal / workspace 定义的只读端口（`AgentRuntimeSettings` / `ModelMetadataSource` / `AgentNotificationPreferences` / `ToolSafetyPreferences` / `KeepalivePreferences` / `WorkspaceRemovalSettings`），经 `di/SettingsPortsModule` 与 `ModelMetadataSourceModule` 绑定；设置页固定分组 `general / ai / environment / permissions / data / help`，也是经端口挂载的外部页面入口——插件设置 UI 经 `settings/plugin/PluginSettingsContribution`（实现在 plugin），会话管理 / 会话详情页经 `settings/plugin/SessionManagementContribution`（页面与实现在 `agent/presentation/sessionmgmt`），settings 不直接依赖 `plugin.presentation` 或 `agent.presentation`；Token 统计、日志、存储扫描读 agent 数据一律经 agent 的 domain 仓储接口。
  - `backup`：备份恢复与加密（插件可扩展备份数据项）。`credentials`：凭据管理与注入容器。
  - `plugin`：插件系统（预览）—— 安装 / 启停与贡献聚合（`domain/PluginManager`）、插件商店索引（`data/index/`）、容器内插件子进程与 JSON-RPC（`runtime/PluginRuntimeManager`）、WebView 页面与宿主桥（`presentation/PluginWebBridge`）、系统浮层（`overlay/`）。
  - `browser`：内置多标签 WebView 浏览器面板；AI 自动化工具在 `feature/agent/domain/tool/browser/`（`BrowserManager` / `BrowserTool`）。
  - `onboarding`：新手聚焦引导（`OnboardingCoordinator` / `OnboardingStateHolder` / `SpotlightOverlay`）。
  - `agreement`：首次启动用户协议确认（`AgreementGate` / `AgreementRepository`）。
  - `starprompt`：求 Star 弹窗（`StarPromptCoordinator`），经 `domain/AgentBusySource` 端口读取 agent 忙闲（agent 侧 `AgentRunBusySource` 实现并在 `agent/di` 绑定）。
- **工具类目**：`feature/agent/domain/tool/` 按能力分目录 —— `file` / `editor` / `explorer` / `container` / `search` / `browser` / `goal` / `memory` / `mode` / `question` / `shizuku` / `skill` / `subagent` / `todo` / `mcp`；各工具经 `ToolRegistry` 注册，执行权限由 `ToolPermissionManager` 与 `ToolPermissionPolicyEngine` 管控。
- **远程 SSH 链路**（均在 `feature/execution/domain/`）：`RemoteSshConnection`（共享 sshj client）+ `RemoteSshEngine`（执行命令）+ `PortForwardManager`（服务器端口映射到手机 `127.0.0.1`）；文件经 workspace 的 `RemoteSftpFileAccess`、终端经 terminal 的 `RemoteTerminalSessionManager`，两者由各 feature 侧 DI 绑定到 execution 的 `BackendFileAccesses` / `BackendTerminalSessions` 端口。
- **MCP**：`feature/agent/domain/mcp/`，支持本地 stdio 与远程 HTTP server，动态注册其工具。**DI**：Hilt，各 feature 自带 DI 模块。
- **站点与文档**：`docs-site/` 为 VitePress 文档站（`npm --prefix docs-site run build`，构建同时导出 AI 文档）；`website/` 为 Vue 3 + Vite 官网（`npm --prefix website run build`，中英双语预渲染；改动跑 `npm --prefix website test`）。两者与 Android 构建相互独立。

### 插件系统（预览）

- **安装与清单**：`PluginManager` 校验 `.zip` 与 `plugin.json`，包 / 数据装在容器 `~/.aicode/plugins`，安装记录在宿主 `filesDir/plugin-registry.json`；字段以 `PluginManifest.kt` 为准，`PluginApi.VERSION`（当前 1.1.0）不兼容直接拒绝。**改插件 API 必须同步改 `plugins/sdk` 与页面 SDK（源码 `plugins/page-sdk/src`，产物 `app/src/main/assets/plugin-ui/aicode.js` / `aicode-ui-vue.js` 由构建生成）。** 插件贡献包括技能、子代理、工作区工具、槽位页面（`uiEntries`）、AI 工具、hooks、MCP、OpenAI 兼容提供商、外部会话源（`sessionSources`）、Shizuku、系统浮层、备份扩展、模型句柄与配置页。
- **运行时**：`PluginRuntimeManager` 在本地容器内以子进程运行 `runtime.entry`（JavaScript / Python），工具与 hooks 通过 JSON-RPC 调宿主；`PluginToolManager` 把生效插件的工具注册进 `ToolRegistry`，`PluginHookDispatcher` 派发 `app.started`、工具前后、HTTP、审批与备份等 hooks。事件名、模式与文档文案的事实源是 `plugin/domain/HookEventSpec` 枚举；observe 事件 payload 由 `PluginObserveEvent` / `AgentObserveEvent` sealed 类经 kotlinx.serialization 生成（带 `event` 判别键，可空字段显式 `null`），可写 hook 走 `HookTransformHandlers` 的泛型链。
- **商店标签（分类）**：`PluginTags`（`data/index/PluginIndexModels.kt`）固定 9 类 —— `provider` / `tool` / `skill` / `agent` / `mcp` / `ui` / `integration` / `editor` / `other`；每个插件最多 4 个且不可重复；增删分类必须同步 `PluginIndexParser`、`plugin-index/schema/index.schema.json` 与索引 README。
- **页面与浮层**：插件页面是 WebView HTML，经 `presentation/PluginWebBridge` 与页面 SDK（源码 `plugins/page-sdk/src`，TypeScript + Vue SFC，`npm --prefix plugins run build:page-sdk` 生成 `assets/plugin-ui/aicode.js`、`aicode-ui-vue.js`、`ui.css`、npm 入口 `plugins/sdk/dist/ui/` 与 `sdk/types/aicode.d.ts`）访问宿主能力。Vue 与 vue-router 随插件产物打包，页面壳只引用宿主的 `theme.css` 与 `aicode.js`；组件库以 `@jieapi/plugin-sdk/ui` 与 `@jieapi/plugin-sdk/ui.css` 发布。宿主内置的 `vue.global.prod.js` / `aicode-ui-vue.js` / `ui.css` 仅供尚未迁移的存量插件使用，新代码不要引用。`overlay/` 管理可拖拽 / 吸附的系统浮层。SSH 模式下插件仍只在手机端运行；插件进程与 Bash 同级，宿主路径限制见 `PluginHostPaths`。
- **仓库目录**：`plugins/`（共享 SDK、示例 `samples/`、脚手架 `create-aicode-plugin/` 与 TypeScript 构建脚本，`npm --prefix plugins run build:plugins`）随主仓库提交；插件模板只维护一份，位于 `plugins/create-aicode-plugin/template/`，随 npm 包 `create-aicode-plugin` 发布，自测 `npm --prefix plugins run test:create`；`plugin-index/`、`plugin-official/`、`plugin-packages/` 被 `.gitignore` 忽略，分别是独立索引仓库、官方插件源码与 `scripts/package-plugins.py` 生成的打包产物，不要提交进主仓库。

### 数据库与迁移

Room（`feature/agent/data/local/database/AgentDatabase.kt` + 各 DAO），迁移分两套，**一个版本只能二选一**：

- **文件式（默认）**：`core/db/MigrationLoader.kt` 读 `app/src/main/assets/migrations/{VERSION}_description.sql`，由 `SqlScriptSplitter` 按语句切分（识别注释与字符串字面量，**字符串里可放心写 `;`**，不再需要 `char(59)` 绕行）；整段迁移包事务、任一条失败整体回滚，成功记入 `migration_history` 表。
- **AutoMigration**：纯 schema 变更（加列/建表/索引）可用 `@AutoMigration(from = N-1, to = N)` 编译期自动生成，改 entity 忘写迁移会直接编译失败；含数据清理/重命名/改约束的版本必须走文件式。

改 schema 三步：

1. 递增 `AgentDatabase.kt` 的 `SCHEMA_VERSION`（当前 63）。
2. 文件式：在 `app/src/main/assets/migrations/` 新建 `{VERSION}_description.sql`（如 `46_add_provider_multi_key.sql`），**编号必须连续**；AutoMigration：加注解，保证 `to == SCHEMA_VERSION` 且 `from` 衔接文件式最大版本。
3. 写入 DDL/SQL，启动时自动执行并记入 `migration_history` 表。

**跨分支冲突硬规则**（RC/hotfix 与 `main` 并行推进时）

- **发布即冻结**：已打 `v*` tag 的迁移文件内容与编号不可再改，补丁只能靠新增迁移修正。
- **合流后移**：RC/hotfix 若带数据库迁移，其迁移号一旦随 tag 发布即占用；合回 `main` 时，`main` 上所有编号 ≤ 已发布最大版本号的未发布迁移必须整体重编号到该上限之后（内容一字不改、编号连续），并同步递增 `SCHEMA_VERSION`。已发布号一律不可复用。
- **对账脚本**：`python3 scripts/check_migrations.py`（或 `./gradlew checkMigrations`）校验编号连续、SCHEMA_VERSION 一致、已发布迁移未被篡改/复用，**推送前必跑**；CI（ci.yml 与 android-release.yml）已在构建前挂载，合流后未后移会被直接拦下。

## 资产同步（硬规则）

`app/src/main/assets/prompts/`（AI 提示词）与 `docs-site/docs/`（用户文档）是 AI Agent 的知识来源，必须与代码同步：

- **AI 工作流改动 → 同步 `prompts/`**：工具增删改名、参数签名变化、agent 行为或提示词逻辑调整，都要更新 `prompts/` 下对应文件（自行查找，不存在则新建）。
- **功能或工具变化 → 检查 `docs-site/docs/`** 是否有使用文档要更新。
- **UI 变化（新增页面、改交互、调布局、改文案）→ 必须更新 `docs-site/docs/`**；新增文档页同步加进 `docs-site/.vitepress/config.ts` 侧栏与 `docs-site/docs/guide/overview.md` 索引。
- **插件 API 变更 → 必须同步改 SDK（硬规则）**：只要改动 `PluginApi.VERSION`、`plugin.json` 清单字段、宿主桥 / `host.*` 接口、hook 事件（加 `HookEventSpec` 项与对应事件类，重跑 `sync:hook-events`，并在 `host.d.ts` 补 payload 类型）或页面组件/事件，就必须同步修改 `plugins/sdk`（运行时 `src/index.ts`、进程侧类型 `types/host.d.ts`、页面组件类型 `types/aicode-vue.d.ts`（同时是 `@jieapi/plugin-sdk/ui` 的类型入口）；页面桥类型 `types/aicode.d.ts` 随页面 SDK 源码 `plugins/page-sdk/src` 重新构建生成）与页面 SDK 源码，并同步 `docs-site/docs/advanced/plugin/` 与 `plugins/samples/`；不允许只改宿主实现、不改 SDK。改 `plugin-index` 的 `tags` 枚举或 `PluginTags` 时，同时更新 `PluginIndexParser`、`index.schema.json` 与索引 `README.md`。**删宿主 `host.*` 方法时不能直接从 `HostMethodMap` 删**：先搬进 `plugins/sdk/types/host.d.ts` 的 `DeprecatedHostMethodMap`（填 `replacedBy` / `removedIn`）、宿主保留分支过渡一版，下个小版本再真删；只有 `hostCall` 的 `@deprecated` 重载能让存量调用拿到删除线，给属性加 JSDoc 无效（`keyof` 会丢符号标记）。`plugin-packages/*.zip` 由 `python3 scripts/package-plugins.py` 生成，禁止手改。
- **插件版本号只在发版时提升**：开发阶段新增清单字段、宿主桥或贡献类型时，`PluginApi.VERSION` 与 `plugins/schema/check-manifests.cjs` 的 `HOST_API_VERSION` 保持当前已发布版本，不随开发中的改动递增；发版时再统一提升，并同步 SDK、schema、文档与样例的 `engines.pluginApi` 范围。
- **用户可见中文文案 → 必须进双语 strings.xml**：写入 `values/strings.xml`（中文）与 `values-en/strings.xml`（英文），代码用 `stringResource(R.string.xxx)` 引用。**禁止在 `.kt` 中硬编码中文 UI 文案。** 命名用语义化英文小写下划线，跨页面复用的加 `common_` 前缀。
- **提供商预设只在仓库数据文件维护**：新增或调整内置 AI 供应商，**只改 `data/providers.json`**（App 启动时从仓库动态拉取的源）；**不要**同步改 `app/src/main/assets/providers.json`（内置兜底快照，随发版固化）与 `docs-site/` 文档。
- **容器镜像目录由脚本生成，禁止手改**：`data/container-images.json` 由 CI（`sync-container-images.yml`，每日）跑 `scripts/sync-container-images.py` 抓上游生成后发布到 `data` 分支；`app/src/main/assets/container-images.json` 是内置兜底快照，**发版前用同一脚本刷新**（`python3 scripts/sync-container-images.py --out app/src/main/assets/container-images.json`）——它承载离线可用的版本号与 SHA-256 校验和，与 providers 快照「不维护」的策略刻意不同。要增删发行版或改镜像源，改脚本里的配置或 `sources` 表，不要改生成结果。

**文档目录约定**：`docs-site/docs/` 是文档唯一事实源，`guide/` 放功能说明（核心工作流、模型与用量、执行环境、扩展能力、设置与维护等分类），`advanced/` 放环境搭建、设备调试、模型与推理、扩展开发（含 `advanced/plugin/` 插件开发）等进阶教程。构建时由 `syncAiDocs` task 复制到 `assets/docs/`，AI 在容器内看到的是 `~/.aicode/docs/` 下的完整目录（`guide/`、`advanced/`、根级协议页与 `en/`）。**面向用户书写**：讲清怎么做、会看到什么、出错怎么办；变量名、错误码、内部实现路径属于 `prompts/`，别写进用户文档。

## Git 提交规范

Conventional Commits（`.githooks/commit-msg` 本地校验），格式 `<type>(<scope>): <subject>`，正文空行隔开。

- **type** ∈ `feat | fix | refactor | docs | style | chore | ci | build | perf | test`
- **scope** 可选，用功能模块：`agent | plugin | settings | terminal | workspace | editor | git | browser | backup | credentials | container | mcp | db | core | ui | docs | build | deps`
- **subject** 一行简述，中英文均可，句末不加句号。例：`fix(settings): 修复 provider 保存时校验失败`
- 仅紧急情况可用 `git commit --no-verify` 跳过校验。

## 分支工作流

Tag 驱动发版，平时 `main` 上的提交不影响发布包。

- **新功能 / 复杂多文件改动 / 架构重构** → 开 `feat/xxx` 或 `refactor/xxx`，动手前先定好分支名，验证通过后合回 `main`。
- **日常 bug 修复 / 补单测 / CI 与构建配置 / 纯文档 / 资源文案** → 直接提交 `main`。
- **预览版热修复** → 从该 RC Tag 拉 `hotfix/xxx`，见〈发版〉。
- **合并后清理分支**：`git branch --merged main` 确认后 `git branch -d <branch>`；推送过的同步 `git push origin --delete <branch>`。

## PR 合并流程

**在本地验证完再推送，不用 `gh pr merge` 在远端直接合**（绕过本地编译验证，且与本地在途提交分叉）。

1. **摸状态**：`git fetch origin` → `gh pr view <N> --json state,mergeable,mergeStateStatus,headRefName,changedFiles` + `gh pr checks <N>` → `git rev-list --left-right --count origin/main...main`。fork 来的 PR 的 Vercel 必报 `Authorization required to deploy`（`mergeStateStatus` 随之 `UNSTABLE`），属正常，只看 `Build & Test` 是否 pass。
2. **拉到本地**：`git fetch origin pull/<N>/head:pr-<N>`。勿用 `gh pr checkout`，它会改当前分支的跟踪关系。
3. **审查**：`gh pr diff <N> > /tmp/pr<N>.diff` 通读。**PR 描述与 CodeRabbit 结论都不算证据**，逐项落地核实：
   - 新引入的库在 `app/build.gradle.kts` 里是否已有
   - 新用的 `R.string.xxx` 在中英两份 `strings.xml` 里是否都存在
   - 调用的既有组件签名是否匹配；被改了签名的组件用 `rg` 找出全部调用点确认都改到
   - 新交互是否复用既有实现（例：模型拖拽排序对照 `ProvidersAndLogSection.kt` 的手柄写法）
   - 安全面：可疑网络请求、凭据外发、命令拼接
   - 〈资产同步〉各项；含数据库迁移的 PR 必须跑 `python3 scripts/check_migrations.py` 对账（编号连续、与已发布 tag 无冲突）
   - 超出 PR 标题范围的改动记下来交用户定夺
4. **预演冲突**：`git merge-tree --write-tree --name-only main pr-<N>`。只输出一个 tree hash = 可干净合并；列出文件名 = 有冲突。
5. **临时分支合并**：`git switch -c merge/pr-<N> main` → `git merge --no-ff pr-<N> -m "Merge pull request #<N> from <owner>/<head-branch>" -m "<PR 标题>"`。
6. **冒烟 + 真机验证**：动了 UI 或交互的 PR 必须发 APK 给用户真机验证，**通过才继续**。
7. **单测 + 推送**：`git switch main && git merge --ff-only merge/pr-<N> && git push origin main`。head commit 成为 `main` 祖先后 GitHub 自动标记 Merged，用 `gh pr view <N> --json state,mergeCommit` 核实。
8. **清理**：`git branch -d merge/pr-<N> pr-<N>`。不动 stash 与未跟踪文件。

**必须停下来问用户**：本地 `main` 有未推提交（推 `main` 会把在途提交一并带上去）／预演有冲突／PR 含数据库迁移或构建、CI、签名改动／审查发现超范围改动或质量问题／编译或单测失败。

## Issue 审查

收到待评估的 issue（新功能 / bug 报告 / 改进建议）时，按以下顺序评估并输出审查报告：

1. **通读 issue**：提炼核心诉求、验收标准、所属模块（对照〈架构地图〉）与优先级；关联的讨论、PR、历史 commit 一并核实。**issue 里提出的实现方案只是作者的建议，不代表最优解，不得直接采纳**，优劣须在第 2~4 步结合代码与查证独立判断。
2. **阅读相关代码**：按 issue 提到的模块定位并阅读真实代码（`list` / `search` / `readFile`），确认描述是否属实、影响面多大。**陈述事实以核实过的代码为准，issue 作者的描述不算证据**。做法拿不准或需要业界对照时，用 `websearch` / `webfetch` 查官方文档、同类实现与社区实践。
3. **评估是否合适**：结合项目约束判断该改动该不该做——
   - 是否符合 feature-based 分层 + DDD 现有结构，是否重复造已有轮子；
   - 是否触碰硬约束（`targetSdk` 28、迁移编号连续、双语 strings.xml、`prompts/` / 文档同步等〈资产同步〉各项）；
   - 改动范围与风险：是否触及启动 / 容器 / 签名 / CI 等敏感面（此类改动发版需按〈发版〉先发 RC）。
4. **平替方案**：不受 issue 提案的局限，以核实过的代码与查证资料为依据，给出至少一个替代实现并对比（实现成本、风险、维护性、对既有用户的影响），给出推荐结论；需要用户取舍时用选择题征询，别替用户拍板。
5. **输出报告**：以对话回复形式输出报告，包含：结论（采纳 / 拒绝 / 待定）、理由、相关代码位置（带行号链接）、方案对比、建议的下一步（是否进入 PLAN、是否开分支按〈分支工作流〉）。报告不落盘，除非用户明确要求写文件。

## 发版

**版本号唯一事实源是 Git Tag / Commit，无需手写。** `versionName` 由 `gitVersionName()` 解析（tag `v1.7.0` → `1.7.0`，非 Tag 提交 → `1.7.0-dev.N+<hash>`）；`versionCode` 由 `gitCommitCount()` 递增。

### 是否先发 RC

靠 GitHub Release 分发且无灰度，发出去即终态，RC 是主要兜底：

- **必须先发 RC**：含新功能或行为变化（定档 `x.Y.0`）；构建链路 / 签名 / flavor / CI 改动；容器镜像 / PRoot / ABI 改动。
- **可直接发正式**：仅纯文档 / typo / 资源文案（定档 `x.y.Z`）。
- **看改动面**：仅纯 bug 修复（定档 `x.y.Z`）小改直接正式，触碰启动或容器的仍先发 RC。

### 步骤

0. **更新内置模型数据（仅打 Tag 前执行）**：`python3 scripts/update-models-dev-assets.py` 从 models.dev 刷新 `app/src/main/assets/api.official.json`（只保留内置 12 个官方 provider、不引入新 provider，现有 provider 下可扩充模型与单价）。**该脚本只在打 Tag 发版前手动执行；日常提交 / 推 main / 其它开发流程一律不跑**。**失败时脚本非零退出且不改快照——直接跳过此步发版，不要重试或手改文件**；成功则把快照改动一并提交到即将打 Tag 的分支。
1. **在 `main` 最新提交上打 Tag 并推送**：`git tag v1.7.0-rc1 && git push origin v1.7.0-rc1`。**严禁在 `feat/*` / `refactor/*` 上打 Tag 发版**，必须先合入 `main`。
2. CI 捕获 `v*` Tag 后自动推导版本、构建 APK、发布 Release。
3. **真机装 RC 包**，至少跑通 AI 对话 + 终端 + 容器启动三条主线。
4. **有问题**：从该 RC Tag 拉 `hotfix/xxx` 修复（**勿从最新 `main` 或功能分支拉**，否则会把已合入的未发版功能带进修复包）→ 升 rc 序号打 Tag 重发 → 修复合回 `main` 并推送 → 删 hotfix 分支。这是允许在非 `main` 分支打 Tag 的唯一例外。**无问题**：直接打正式 Tag（`v1.7.0`）转正。
   - 若 hotfix 带数据库迁移：迁移号随 tag 发布即冻结（发布即冻结），合回 `main` 时 `main` 上编号更小的未发布迁移必须后移（见〈数据库与迁移〉合流后移），push 前先跑 `check_migrations.py`，CI 兜底拦截。
