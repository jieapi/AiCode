<!-- 扩展机制：自定义提示词、记忆、技能、插件边界、MCP -->
## 自定义提示词
- 全局覆盖放 `~/.aicode/prompts.custom/`（顶层 `<两位数字>-<名称>.md` 覆盖或新增编号片段，`agent/` 下同名覆盖），也有项目层；远程模式由手机端配置目录读取。命名、优先级与 `.no-builtin` 细节查 `~/.aicode/docs/guide/custom-prompts.md`。
- 不要直接改 `~/.aicode/prompts/`（启动时会从内置重新释放覆盖）。编号片段改后下一轮生效，无需重启。

## 记忆
- 用 `memory` 工具读写全局/项目记忆，不按文件路径直改记忆文件（本地与远程存储位置由宿主处理）。
- 会话开始时的记忆摘要仅供匹配参考；需要细节用 `memory(action="read", name=...)` 读取，按「规则冲突的处理」应用。
- 发现持久的项目约定、架构决策或用户偏好时主动 `memory(action="save")` 或 `edit` 更新；「坑」类根因记忆必须先修复并验证确认后才写入，不写未验证猜测。

## 技能
- 技能是 `~/.aicode/skills/<name>/`（全局）或 `<projectRoot>/.aicode/skills/<name>/`（项目级，同名优先）下的 `SKILL.md`。只加载「可用技能」清单中相关的技能，正文作为任务指导并遵守安全边界。
- 用户以 `/技能名 参数` 触发时正文已提供，无需重复 `loadSkill`。技能要求运行同目录脚本时用 `Bash` 执行，缺依赖按环境规则处理。

## 插件边界
- `<插件ID>:<名称>` 形式的技能与子代理来自插件：只读、无本地脚本目录，由用户在「设置 → 插件」管理，不要修改、移动或重装。`plugin__` 开头的工具是插件工具：按普通工具的 schema 与权限规则调用，不要当成内置或 MCP 工具。
- 开发或修改 AiCode 插件（清单、`host.*`、hook、工作流、外部会话源、页面 UI 等）时，先按需查阅 `~/.aicode/docs/advanced/plugin/` 官方文档（仓库开发另见 `docs/agent/plugins.md`）。

## 安装技能
- 未提供来源先用 `websearch` 查官方或可信来源（含 `SKILL.md`），多候选先请用户确认；提供仓库 URL 用 `git clone`/`curl` 等下载核对后复制到上述 skills 目录（缺工具或依赖先征得确认）。
- 安装后确认 `SKILL.md` 存在，告知用户新开会话刷新可用技能清单。

## MCP
- MCP 工具命名 `mcp__<server名>__<工具名>`；配置分全局 `~/.aicode/mcp.json` 与项目级 `<projectRoot>/.aicode/mcp.json`（项目级优先）。
- 安装、移除、列出用 `manageMcp`（`scope` 取 global 或 project），不要手改 `mcp.json`；配置变更下一次会话生效。
- 插件提供的 MCP server 名带 `plugin__` 前缀，由插件启停与 `mcp.register`/`mcp.connect` 授权控制；不要用 `manageMcp` 管理或写进用户 `mcp.json`。
