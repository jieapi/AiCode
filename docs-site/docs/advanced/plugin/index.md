# 插件开发

插件通过 `.zip` 包扩展 AiCode，支持技能、子代理、AI 工具、MCP、Hooks、编辑器语法与补全、本地语言服务器、页面面板、主题外观、系统浮层，以及远端执行后端与外部 Agent 接入。普通插件可自由组合多项能力，主题包仅包含静态外观资源。用户可在「设置 → 插件」中统一启停和卸载。

::: warning 预览功能
插件系统仍在快速演进，接口版本与清单限制见 [plugin.json 清单参考](/advanced/plugin/manifest)。启用插件等同于信任其声明的全部能力，安装前请确认来源。
:::

## 快速上手

推荐按照以下顺序完成第一个插件：

| 阶段 | 说明 | 文档 |
| --- | --- | --- |
| 1. 跑通项目 | 创建模板项目、构建并侧载验证 | [快速开始](/advanced/plugin/quick-start) |
| 2. 编写功能 | 了解源码结构、SDK、页面构建与类型提示 | [TypeScript + Vue 开发与构建](/advanced/plugin/source-build) |
| 3. 调试验证 | 用本地调试桥调用 handler / Hook、查看日志与测试页面 | [本地调试桥](/advanced/plugin/dev-debug) |
| 4. 交付发布 | 查看发布文件、安装限制、日志与检查清单 | [打包、导入与排错](/advanced/plugin/packaging) |

如果只是先看现成例子，可直接参考仓库 `plugins/samples/` 目录下的 Demo 插件。

### 推荐技术栈

| 部分 | 推荐方式 | 构建产物 |
| --- | --- | --- |
| 项目起点 | `npm create aicode-plugin@latest` 脚手架 | 含清单、运行时与页面的完整模板 |
| 插件逻辑 | TypeScript + 插件 SDK | esbuild 打包的 JavaScript 运行时入口 |
| 页面界面 | Vue 3 单文件组件 + TypeScript（优先使用宿主 `aicode-*` 组件） | Vite 打包的 HTML、JavaScript 与 CSS |

> 宿主直接运行构建后的 JS/HTML。如果仅提供技能、子代理或 MCP 配置，直接编写 Markdown / JSON 即可，无需引入运行时和页面构建。

## 能力索引

所有能力声明位于 `plugin.json` 的 `contributes` 下，`runtime` 单独放在清单顶层。带 `handler` 的工具、Hook、动作入口，以及执行后端、工作流与外部会话源均需声明 `runtime`；纯页面可直接调用宿主桥。

### AI 与开发增强

| 目标 | 声明或接口 | 参考文档 |
| --- | --- | --- |
| 添加操作规范、审查角色或外部工具服务 | `skills`、`agents`、`mcp` | [技能、子代理与 MCP](/advanced/plugin/skills-agents-mcp) |
| 让 AI 调用插件逻辑 | `tools` + `runtime` | [AI 工具与插件运行时](/advanced/plugin/tools-runtime) |
| 为编辑器补充代码提示词 | `completions` | [补全词表](/advanced/plugin/manifest#completions) |
| 为编辑器接入本地语言服务器（LSP） | `languageServers` | [本地语言服务器](/advanced/plugin/manifest#languageservers) |
| 直接调用已配置的模型并编排工具循环 | `modelAccess` + `model.*` | [模型句柄与流式调用](/advanced/plugin/model-handles) |
| 监听运行、拦截请求、代审核或扩展备份 | `hooks`、`backup` + `runtime` | [生命周期 Hooks](/advanced/plugin/hooks) |

### 界面、主题与交互

| 目标 | 声明或接口 | 参考文档 |
| --- | --- | --- |
| 添加工作区工具、设置页、菜单动作或配置页 | `workspaceTools`、`uiEntries`、`configPage` | [插件页面与宿主接口](/advanced/plugin/ui-pages) |
| 在聊天输入框上方挂自定义面板，或在工具栏加按钮与交互卡片 | `dashboards`、`uiEntries`（`chat.input.toolbar`）+ `runtime` | [自定义面板](/advanced/dashboard-cards#插件面板)、[清单](/advanced/plugin/manifest#dashboards) |
| 适配宿主样式，使用内置组件、事件与文件订阅 | `aicode-*`、`events`、`fs.watch` | [页面样式、组件与事件](/advanced/plugin/ui-components) |
| 发布应用配色、图标、终端/编辑器配色或背景 | `themes` | [主题清单](/advanced/plugin/manifest#themes)、[纯资源主题包](/advanced/plugin/packaging#纯资源主题包) |
| 创建 App 外的悬浮窗口 | `overlay` | [系统浮层](/advanced/plugin/overlay) |

### 宿主能力与系统接入

| 目标 | 声明或接口 | 参考文档 |
| --- | --- | --- |
| 读写文件、运行命令、管理会话、保存密钥或请求网络 | 页面 `aicode.*` / 进程 `host.*` | [页面接口](/advanced/plugin/ui-pages#宿主接口)、[进程接口](/advanced/plugin/tools-runtime#host-api-细节) |
| 执行 Android 系统命令 | `shizuku` | [Shizuku 与插件提供商](/advanced/plugin/shizuku-providers) |
| 在运行时接入自定义模型上游 | `providers.*` | [Shizuku 与插件提供商](/advanced/plugin/shizuku-providers) |
| 通过 UDS 二进制通道传输大文件与高频流 | `AICODE_IPC_SOCKET` | [UDS 二进制通道](/advanced/plugin/tools-runtime#uds-二进制通道) |

### 远端与外部 Agent 接入

| 目标 | 声明或接口 | 参考文档 |
| --- | --- | --- |
| 接入自定义执行后端（远程沙箱、容器与工作区） | `executionBackends` + `runtime` | [执行后端清单](/advanced/plugin/manifest#executionbackends)、[工作区接口](/advanced/plugin/tools-runtime#工作区与外部会话) |
| 接入自定义 Agent 工作流 | `workflows` + `runtime` | [Agent 工作流清单](/advanced/plugin/manifest#workflows) |
| 接入外部会话列表与历史消息 | `sessions` + `runtime` | [外部会话源清单](/advanced/plugin/manifest#sessions)、[外部会话接口](/advanced/plugin/tools-runtime#工作区与外部会话) |

## 进阶：三轴扩展模型

针对远端环境、外部 Agent 引擎与外部会话托管场景，AiCode 将以下三项职责解耦，可单独声明，也可按需组合：

| 能力轴 | 清单字段 | 插件负责 | 宿主提供 |
| --- | --- | --- | --- |
| **执行后端** | `contributes.executionBackends` | 文件读写、命令执行、可选终端 PTY 与工作区发现 | 文件树、代码编辑器、Git、内置工具与工作区切换体验 |
| **Agent 工作流** | `contributes.workflows` | 接收用户输入与上下文，驱动推理与工具循环并输出流式事件 | 运行态托管、后台保活、并发互斥、中止与权限审批 |
| **外部会话源** | `contributes.sessions` | 同步外部会话列表、分页读取历史消息，处理新建/删除/重命名/置顶 | 侧栏分组与增量刷新（不绑定特定传输或执行通道） |

常见组合方式：

- **仅接入执行后端**：把远端机器、云沙箱或容器挂到 AiCode，文件浏览、编辑器、Git 与内置推理循环仍由宿主完成。
- **仅接入 Agent 工作流**：在本地或现有远程工作区上运行外部 Agent 引擎，会话与消息继续存储在宿主本地。
- **三者完整接入**：将外部运行体的工作区、历史会话与流式执行完整迁入 AiCode。外部会话摘要填写对应工作区的 `backendId` / `workspaceId` 且匹配到已注册工作区时，会自动归入侧栏该工作区下，点开时随工作区切换；否则按插件分组。

## 权限与安全边界

- **默认能力**：插件启用后，其声明的能力会一并生效。插件进程拥有本地容器内的文件、网络与命令能力，页面也可通过宿主桥操作当前执行环境。
- **用量与审批**：向会话发消息会正常消耗 token，并经过宿主的模式与工具权限校验；模型句柄请求计入对应提供商用量。
- **单独授权**：Shizuku、系统浮层、备份与还原事件需由用户在插件详情页中额外授权。
- **高危钩子**：代审核可批准待确认调用，HTTP Hook 可读取和改写请求体，具体边界见 [Hooks 文档](/advanced/plugin/hooks)。
