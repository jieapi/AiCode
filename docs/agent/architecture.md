# 模块职责与分层

跨模块调用、新增端口或 DI 绑定前读这里。具体类名用 `rg` 查代码，不在文档里维护清单。

## 模块边界

入口 `AIEditorApp` 负责初始化日志、保活、MCP 和插件。`AgentRunManager` 是进程级常驻的，Activity 销毁后任务继续跑。依赖注入统一用 Hilt，DI 模块放在各 feature 的 `di/` 下。

`feature/` 位于 `app/src/main/java/com/aicode/feature/`：

| 模块 | 管什么 | 边界 |
| --- | --- | --- |
| `core/` | db、网络代理、datastore、加密、主题、`ui/` 组件、文件访问抽象、插件 UI 契约、工具函数 | 不能 import `feature/` |
| `execution` | 本地 PRoot 和远程 SSH 执行、容器和镜像、端口转发、终端会话接口 | 不依赖其他 feature；外部能力经它的 `domain` 端口注入 |
| `agent` | 提示词、工具和权限、MCP、模型适配、会话和检查点、技能、子代理、运行管理 | 不依赖 `plugin`；Room 只经 `domain/repository/` 访问；运行配置读 `domain/preferences/` 端口 |
| `terminal` | 终端会话（本地 Termux、远程 sshj）和保活前台服务 | 保活开关读 `KeepalivePreferences` |
| `workspace` | 工作区、DocumentsProvider、SFTP / FTP 同步、文件监听 | 其他模块只用 `domain/repository/WorkspaceRepository` |
| `settings` | 模型、代理、日志、存储等设置页和配置仓储 | 给其他模块提供只读配置端口；不依赖 plugin 或 agent 的 `presentation` |
| `plugin` | 插件安装、贡献聚合、子进程运行时、宿主桥、浮层 | 跨模块共用的接口尽量定义在 `core/plugin` 或 `agent/domain` |
| 其他 | `editor`、`git`、`backup`、`credentials`、`browser`、`onboarding`、`agreement`、`starprompt` | AI 浏览器工具在 `agent/domain/tool/browser/` |

远程 SSH 相关类都在 `feature/execution/domain/`：
- `RemoteSshConnection` 管连接，`RemoteSshEngine` 跑命令，`PortForwardManager` 映射端口到手机 `127.0.0.1`。
- 远程文件和终端分别由 workspace、terminal 实现，绑定到 execution 的 `BackendFileAccesses` / `BackendTerminalSessions` 端口。

跨层端口怎么写：使用方定义接口，提供方实现并绑定 Hilt。参考这两组：
- `agent/domain/session/ChatObservationEvents` → `plugin/di/PluginObservationModule`
- `starprompt/domain/AgentBusySource` → `agent/di/StarPromptPortsModule`

## 分层检查

`app/src/test/java/com/aicode/ArchitectureRulesTest.kt` 随单测运行，忽略 Hilt 模块和注释：

| 规则 | 基线 |
| --- | --- |
| `core` 不依赖 `feature`；`agent` 不依赖 `plugin`；`execution` 不依赖其他 feature；`domain` / `data` / `runtime` 不引用 `presentation` | 0，不能新增 |
| `presentation` 和 `domain` 不碰 `data.local` / `data.remote` 实现，也不绕过端口直接用其他 feature 的 `data`（自己的 `data.repository` 可以） | 按模块记存量基线，只能减不能增 |
| 各 feature 之间不互相 import `presentation` | 按模块记存量基线，只能减不能增 |

清理了存量违规后，把测试文件里对应的 `*_BASELINE` 数字调小。

## 独立前端项目

这两个目录有自己的 npm 构建，不走 Android Gradle：

- `docs-site/`（VitePress 用户文档）：`npm --prefix docs-site run build`
- `website/`（Vue 官网）：`npm --prefix website run build`，改完跑 `npm --prefix website test`
