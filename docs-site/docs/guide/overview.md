# 功能总览

第一次使用 AiCode？可以先跟着 [快速上手](/guide/quick-start)完成第一条对话，或观看 [视频教程](/guide/video-tutorials)。如果已经装好，按下面的任务场景查找对应文档。

找不到某个入口时，请先到 [关于与更新](/guide/about) 确认 App 版本；文中标注「`1.x.0 起`」表示该功能自对应版本开始提供。

::: details 按版本查看常用更新
- **1.11.0**：[文件树与编辑器](/guide/files)、[Git 页面](/guide/git)、[大屏布局](/guide/tablet)、[终端字体设置](/guide/terminal#外观设置)、[多 Key](/guide/providers#多-key-模式-1-11-0-起)、[子代理](/guide/subagent)、[网络代理](/guide/proxy)
- **1.12.0**：[新手引导](/guide/quick-start)、[内置浏览器](/guide/browser)、[Git 克隆与储藏](/guide/git)、[Shizuku 工具](/guide/shizuku)、[存储管理](/guide/storage)、[新增提示词片段](/guide/custom-prompts)、[调整 AI 发文件大小上限](/guide/general)
- **1.13.0**：[会话目标](/guide/goal)、[GitHub 快速登录](/guide/git#凭据与署名)、[聊天中的任务折叠](/guide/chat#查看执行过程与改动)
- **1.14.0**：[插件](/guide/plugins)（预览）、[聊天右侧消息导航条](/guide/chat#右侧消息导航条)
:::

## 在项目里使用 AI

- [对话、工作区与改动查看](/guide/chat)：发出任务、切换工作区并读懂工具执行结果。
- [运行模式](/guide/modes)：选择先沟通方案，还是允许 AI 直接动手。
- [会话目标](/guide/goal)（1.13.0 起）：适合有明确验收条件的长任务。
- [文件树与编辑器](/guide/files)（1.11.0 起）：浏览和编辑项目文件。
- [Git 操作](/guide/git)（1.11.0 起）：暂存、提交和切换分支。
- [检查点与撤销](/guide/checkpoint)：想回退重来一轮对话时使用。
- [终端](/guide/terminal)：在项目内直接运行命令。
- [内置浏览器](/guide/browser)（1.12.0 起）：在应用内预览网页。
- [大屏布局](/guide/tablet)（1.11.0 起）：在平板上并排查看聊天与工具面板。

## 接入模型与查看用量

- [供应商与模型](/guide/providers)：添加供应商和模型，或为同一供应商配置多把 Key（1.11.0 起）。
- [免费供应商](/guide/free-providers)：还没有 API Key 时，可从这里选一个试用。
- [默认与专用模型](/guide/default-models)：分别为聊天、识图、生图和总结指定模型。
- [Token 用量与费用](/guide/token-stats)：查看消耗统计与成本。
- [模型思考强度](/advanced/reasoning-modes)：查询各模型支持的思考档位。

## 选择运行环境

- [容器与镜像](/guide/container)：在手机本地环境运行代码。
- [远程 SSH](/guide/remote-ssh)：连接自己的服务器运行项目。
- [工作区同步](/guide/sync)：在本地与远端之间传输项目文件。
- [网络代理](/guide/proxy)（1.11.0 起）：为请求配置代理。

## 扩展 AI 能力

- [插件](/guide/plugins)（1.14.0 起，预览）：安装扩展包，为 AiCode 增加能力。
- [MCP 服务器](/guide/mcp)：接入外部工具服务。
- [技能](/guide/skills)：复用常用的工作流程。
- [子代理](/guide/subagent)（1.11.0 起）：并行处理拆分的任务。
- [记忆与项目规则](/guide/memory)：保存长期偏好与项目约定。
- [自定义提示词](/guide/custom-prompts)：调整 AI 的系统指令（1.12.0 起支持新增片段）。
- [Shizuku 工具](/guide/shizuku)（1.12.0 起）：在 Android 宿主上执行调试命令。

## 设置与权限

- [对话偏好](/guide/general)：调整常规选项，包含 AI 发送文件大小上限（1.12.0 起）。
- [外观与语言](/guide/appearance)：切换主题和界面语言。
- [终端外观](/guide/terminal#外观设置)：调整终端字体与显示样式。
- [AI 工具权限](/guide/permissions)：管理工具开关与调用授权。
- [Android 系统权限](/guide/app-permissions)：管理应用所需的系统权限。
- [后台运行与通知](/guide/background-run)：离开聊天界面后继续执行长任务。

## 数据管理与排查问题

- [会话管理](/guide/session-management)：整理与归档聊天会话。
- [存储空间](/guide/storage)（1.12.0 起）：清理本地缓存与占用空间。
- [备份与还原](/guide/backup)：导出或恢复应用数据。
- [常见错误提示](/guide/error-codes)：遇到报错时优先对照排查。
- [日志与崩溃报告](/guide/logs)：反馈问题时复制所需诊断信息。

## 进阶教程

- **编译应用**：[Android](/advanced/build-android-app)、[Flutter 调试包](/advanced/build-flutter-app)、[Flutter 发布包](/advanced/build-flutter-release)
- **调试与自动化**：[adb 无线调试](/advanced/adb-wireless-debug)、[Playwright 浏览器自动化](/advanced/playwright-mcp)
- **扩展开发**：[自定义面板](/advanced/dashboard-cards)、[插件开发](/advanced/plugin/)

## 更多信息

- [关于与更新](/guide/about)、[赞助项目](/guide/sponsor)、[用户协议](/terms)、[隐私政策](/privacy)
