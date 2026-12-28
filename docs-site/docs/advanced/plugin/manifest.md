# plugin.json 清单参考

`plugin.json` 是插件的唯一入口声明。宿主只加载清单中列出的内容：已知字段严格校验，未知字段与未知贡献类型会被忽略（前向兼容）。需要限制可安装的宿主版本时，使用 `engines.pluginApi`。

清单配套 JSON Schema（`plugins/schema/plugin.schema.json`）：

- 在 `plugin.json` 中添加 `"$schema"` 可获得编辑器补全、枚举提示与拼写警告。
- Schema 标红不代表宿主会拒绝；`$schema` 字段本身由宿主忽略。
- 独立项目可使用脚手架写入的 raw 地址（`https://raw.githubusercontent.com/jieapi/AiCode/main/plugins/schema/plugin.schema.json`），编辑器联网即可获得补全与校验；或把 schema 复制到自己的仓库后改成相对路径。

## 顶层字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `$schema` | 否 | JSON Schema 地址，仅编辑器使用；宿主忽略 |
| `manifestVersion` | 是 | 固定为整数 `1` |
| `id` | 是 | 稳定插件标识，格式 `发布者.插件名` |
| `name` | 是 | 展示名称，字符串或按语言的对象，最多 80 字符，不能换行 |
| `version` | 是 | 语义化版本，如 `1.0.0`、`1.1.0-beta.1` |
| `publisher` | 是 | 发布者标识，必须等于 `id` 的第一段 |
| `repository` | 是 | 源码仓库，必须是 `https://` 地址，不能包含账号、查询参数或片段 |
| `description` | 是 | 用途说明，字符串或按语言的对象，最多 600 字符，允许换行 |
| `license` | 是 | 许可证名称，最多 100 字符 |
| `icon` | 否 | 插件列表与详情图标：内置图标名，或包内 `.png` / `.webp` 相对路径 |
| `engines` | 是 | 目前仅接受 `{"pluginApi": "版本范围"}` |
| `runtime` | 有工具、Hook、动作型入口、面板或执行后端/工作流/外部会话时必填 | 业务进程的入口与启动方式 |
| `contributes` | 是 | 提供的内容，至少一项 |
| `configPage` | 否 | 插件配置页，包内 HTML 相对路径；也可声明在 `contributes.configPage` 中 |

### 插件图标

`icon` 只接受两种值：

- 内置图标名：小写字母开头，仅含小写字母、数字和连字符，最多 32 个字符，如 `terminal`、`book`、`settings`、`cloud`、`tool`、`monitor`、`package`；未知名称回退 `package`。
- 包内图片：以 `.png` 或 `.webp` 结尾的相对路径，如 `icons/logo.png`。图片必须位于包内，单文件不超过 256 KiB；宿主按最大边 160px 采样解码，无需提供多套尺寸。

补充说明：

- 格式限制：不支持 SVG、JPEG 等其它格式，写这些后缀会直接拒绝安装。
- 回退图标：图片解码失败或未声明 `icon` 时显示宿主默认的 `package` 图标。
- 页面内图片：插件 HTML 页面仍可使用包内 SVG，与清单图标无关。

### id 与 publisher

- `id` 形如 `community.demo-kit`：两段均以小写字母开头，仅含小写字母、数字和连字符，每段最多 32 个字符；
- `publisher` 必须等于 `id` 的第一段；
- 插件 ID 同时用作安装目录名，安装后不应依赖重命名区分版本；
- 局部 ID（技能、工具、页面等）由字母开头，仅含字母、数字、下划线、连字符，最多 64 个字符，同一类型内不可重复。

### 多语言文字

`name`、`description` 以及各贡献的 `title`、`description` 均可声明为字符串或语言对象：

```json
{
  "name": {"default": "Demo Kit", "zh-CN": "演示套件"},
  "description": {"default": "Demo plugin.", "zh-CN": "演示插件。"}
}
```

取值顺序为：完整语言标签（`zh-CN`）→ 语言（`zh`）→ `default` → `en` → 第一项。标签大小写和 `-`/`_` 不敏感，最多 16 种语言。

### 版本范围

`engines.pluginApi` 使用 SemVer 范围，宿主插件 API 为 `1.1.0`，范围必须包含该版本。

| 写法 | 示例 |
| --- | --- |
| 支持 | `^1.1.0`、`~1.1.0`、`>=1.1.0 <2.0.0`、精确版本 `1.1.0` |
| 不支持 | `1.x`、`*`、逻辑或运算符、连字符区间等简写 |

- 旧范围 `^1.0.0` 仍然有效；使用 `contributes.languages`、`completions`、`languageServers` 或 `uiEntries[].when` 时应要求 `^1.1.0`。
- 开发期 API 版本尚未提升：旧版 App 即使范围包含 `1.1.0`，也可能把 `contributes.languageServers` 等新贡献当作未知类型拒绝，不能仅凭版本号认定兼容。

## runtime

```json
{
  "runtime": {
    "type": "javascript",
    "entry": "dist/main.js",
    "resident": true,
    "dependencies": {"tool": "npm", "file": "package.json"}
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `type` | 是 | `javascript`（用 `node` 启动）或 `python`（用 `python3` 启动） |
| `entry` | 是 | 包内入口文件；JavaScript 用 `.js`/`.mjs`/`.cjs`，Python 用 `.py`，最大 2 MiB |
| `command` | 否 | 覆盖默认启动命令的字符串数组，直接交给 `execve`，不经 shell；最多 16 段，每段最多 200 字符，不得为绝对路径或包含 `..` |
| `dependencies` | 否 | 依赖输入：`tool` 为 `npm` 或 `pip`，`file` 分别为 `.json`（如 `package.json`）或 `.txt`（如 `requirements.txt`） |
| `resident` | 否 | 为 `true` 时进程不参与 10 分钟空闲回收，首次启动后常驻；停用、卸载、版本替换或 App 进程结束仍会关闭 |

存在以下任一贡献时必须提供 `runtime`：

- `tools`、`hooks`、`dashboards`
- `executionBackends`、`workflows`、`sessions`
- 使用 `handler` 的 `uiEntries`

TypeScript 源码构建见[运行时与 SDK](/advanced/plugin/source-build#运行时与-sdk)。

## contributes

`contributes` 必须是对象，且至少包含一项贡献；只包含未知贡献键时仍可安装，但宿主不加载任何能力。数量限制：

| 类型 | 上限 |
| --- | --- |
| `languages`、`completions`、`languageServers` | 16 |
| `executionBackends`、`workflows`、`sessions` | 32 |
| `themes` | 1–8 |
| `dashboards` | 2 |
| 其他数组类型 | 64 |

可用键：

| 键 | 类型 | 作用 |
| --- | --- | --- |
| `skills` | 数组 | 技能 Markdown |
| `agents` | 数组 | 子代理定义 |
| `languages` | 数组 | 编辑器 TextMate 语法 |
| `completions` | 数组 | 编辑器补全词表，不需要 runtime |
| `languageServers` | 数组 | 本地 LSP server，不需要 runtime |
| `tools` | 数组 | AI 可调用工具 |
| `hooks` | 数组 | 生命周期 hook |
| `modelAccess` | 对象 | 声明调用用户已配置的 AI 供应商 |
| `mcp` | 数组 | MCP 服务器配置 |
| `executionBackends` | 数组 | 自定义执行后端（文件、命令、终端与工作区） |
| `workflows` | 数组 | 自定义 Agent 工作流 |
| `sessions` | 数组 | 外部会话源（增量同步与历史分页） |
| `workspaceTools` | 数组 | 右侧项目工具抽屉中的页面 |
| `uiEntries` | 数组 | 挂载到宿主槽位的页面入口 |
| `dashboards` | 数组 | 聊天输入框上方的自定义面板，需要 `runtime` |
| `shizuku` | 对象 | 声明使用 Shizuku |
| `overlay` | 对象 | 声明系统浮层 |
| `backup` | 对象 | 声明接收备份与还原事件 |
| `configPage` | 字符串 | 插件详情中的配置页 |
| `themes` | 数组 | 独立的静态主题包，不可与其他贡献组合 |

**未知字段与版本兼容**

- 未知字段与未知 `contributes` 键：忽略并继续安装，便于插件提前适配新版本。
- 已知字段：仍严格校验类型与必填项；JSON Schema 的 `additionalProperties: false` 只用于编辑器发现拼写错误。
- 依赖新版本 API 时，用 `engines.pluginApi` 声明范围，让不满足的旧版宿主直接拒绝安装。
- 删除旧版宿主依赖的必填字段会导致旧版安装失败，过渡期应保留废弃字段。

### completions

纯数据词表，不需要 `runtime`。每项按扩展名或文件名匹配编辑器文件，两者至少提供一个；同一插件内 `id` 不能重复，最多 16 项。

```json
{
  "contributes": {
    "completions": [
      {"id": "kotlin-extra", "file": "completions/kotlin.json", "extensions": ["kt", "kts"]}
    ]
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件内唯一 |
| `file` | 是 | 包内 UTF-8 JSON 词表，最大 256 KiB |
| `extensions` | 否 | 不带点的小写扩展名，最多 16 个 |
| `filenames` | 否 | 精确匹配的文件名，最多 16 个 |

词表结构如下：

```json
{"words": ["coroutineScope", "launch", "withContext"]}
```

`words` 中每项最长 64 字符，不能含空白或控制字符。宿主会去重，并限制：

- 单份词表最多 2000 项
- 同一插件多份词表合计最多 3000 项

候选会与当前文件里的标识符、内置语言关键字合并，点击候选或按回车插入。词表读取失败只影响这一份补全，不影响文件打开。

### themes

主题包仅提供外观资源。`contributes` 只能包含 `themes`，其他贡献键即使是空数组也不允许；顶层不能声明 `runtime` 或 `configPage`。每项为 `{id, file}`，`id` 同包内唯一，`file` 是 ZIP 根目录下的 `.json` 相对路径。

```json
{
  "contributes": {
    "themes": [{"id": "paper", "file": "themes/paper.json"}]
  }
}
```

下面是只提供图标颜色的 `themes/paper.json`：

```json
{
  "schemaVersion": 1,
  "name": "纸庭",
  "iconColors": {
    "light": {"normal": "#44352D", "selected": "#9A5038"},
    "dark": {"normal": "#F0E0D2", "selected": "#FFB59B"}
  }
}
```

主题 JSON 上限 128 KiB。`schemaVersion` 必须为整数 `1`；`name` 为非空单行名称，最多 80 字符。以下外观项至少提供一项：

| 字段 | 要求 |
| --- | --- |
| `app` | 同时提供 `light` 和 `dark`；`background` 要与模式匹配（浅色相对亮度 ≥ 0.5，深色 < 0.5） |
| `icons` | 最多 256 项；键为点分隔的小写 ASCII 标识（如 `chat.menu`），每段以小写字母开头、后接 ASCII 字母或数字，完整键最多 80 字符；每项至少含 `file`、`lightColor`、`darkColor` 之一；未知键不显示 |
| `glyphs` | 最多 256 项；键为 Feather 图形名（如 `search`、`trash-2`，大小写、下划线、连字符不敏感）或 `*` 兜底；每项至少含 `file`、`lightColor`、`darkColor` 之一 |
| `providerIcons` | 数组，最多 64 项；每项 `{keywords, file}`，`keywords` 为 1–16 个不区分大小写的关键词（每个 1–64 字符），`file` 指向包内图标；按数组顺序匹配，先命中先用 |
| `fileIcons` | 数组，最多 64 项；每项 `{file, extensions?, names?, directory?}`，三者选一：`directory: true` 目录、`names` 精确文件名（优先于扩展名）、`extensions` 扩展名（可不带前导点），`names` / `extensions` 各最多 64 个，不区分大小写 |
| `iconColors` | `light` / `dark` 下分别填写 `normal`、`muted`、`selected`；至少填一个色值 |
| `terminal` | `background`、`foreground`、`cursor`、`ansi`；`ansi` 为 16 个颜色（前 8 标准色，后 8 亮色） |
| `editor` | `light` / `dark` 至少一个；`light` 背景亮度 ≥ 0.5，`dark` < 0.5；缺少的一侧回落内置预设 |
| `background` | `file` 指向包内背景图；`opacity` 默认 `0.15`，范围 `0`–`0.2` |

颜色与字段细节：

- 所有颜色使用不透明 `#RRGGBB`，不接受简写、透明通道或颜色名称。
- `icons` / `glyphs` 中只填 `file` 的图标按图片原色显示；同时填 `lightColor` / `darkColor` 时用对应颜色着色，适合单色蒙版图标。
- 图标按以下顺序取值：`icons` 位置键（细粒度，只覆盖该位置）→ `glyphs` 图形名（粗粒度，全 App 同一内置图形的所有使用点共享）→ `glyphs["*"]`（未列出的图形兜底）→ 位置键的 `iconColors` 角色色 → 内置图标。`glyphs` 能让 App 新增的图标位置自动沿用已有图形配置，`*` 兜底覆盖 App 以后新增的图形。`iconColors` 只对命中位置键的图标生效，不会给主题自带的位图着色。
- `providerIcons` 用于给供应商和模型换品牌图标：按数组顺序用每个关键词匹配供应商名称、ID、接口地址、默认模型与模型名（不区分大小写的子串），命中即使用该图标，优先级高于内置品牌 logo；同一供应商被多个条目命中时排在前面的生效。

```json
"providerIcons": [
  {"keywords": ["deepseek", "深度求索"], "file": "images/provider-deepseek.png"},
  {"keywords": ["kimi", "moonshot"], "file": "images/provider-kimi.png"}
]
```

- `fileIcons` 注册文件树行图标：目录匹配 `directory` 项；文件先按 `names` 精确文件名、再按 `extensions` 扩展名匹配（类内按数组顺序，不区分大小写），命中后优先于内置文件类型图标与 `glyphs`；`.gitignore` 等弱化条目会用半透明显示。

```json
"fileIcons": [
  {"directory": true, "file": "images/folder.png"},
  {"extensions": ["kt", "kts"], "file": "images/file-kotlin.png"},
  {"names": ["Dockerfile", "Containerfile"], "file": "images/file-docker.png"}
]
```
- `app` 每套配色需提供 10 个字段：`primary`、`secondary`、`tertiary`、`background`、`surface`、`surfaceVariant`、`onSurface`、`onSurfaceVariant`、`outline`、`outlineVariant`。
- `editor` 每套配色需提供 `background`、`foreground`、`comment`、`string`、`keyword`、`number`、`function`、`type`、`variable`、`constant`、`operator`，可选 `selection`。

可用的图标键如下。位置键写进 `icons`（未列出的键不生效），图形键写进 `glyphs`（键名即 Feather 图标名，其他 Feather 图标名同样可用）：

<!-- theme-icons:start -->
位置键（写进 `icons`；未列出的键不生效）：

| 分类 | 键 |
| --- | --- |
| 聊天 | `chat.add`、`chat.collapseInput`、`chat.expandInput`、`chat.idleSend`、`chat.menu`、`chat.new`、`chat.overflow`、`chat.touchLock` |
| 抽屉与文件 | `drawer.addFolder`、`drawer.clearSearch`、`drawer.refreshFiles`、`drawer.search` |
| 工作台 | `navigation.browser`、`navigation.git`、`navigation.settings`、`navigation.terminal` |
| 编辑器 | `editor.tab.close` |
| 设置 | `settings.about`、`settings.appearance`、`settings.appPermissions`、`settings.background`、`settings.backgroundRun`、`settings.backup`、`settings.container`、`settings.defaultModels`、`settings.general`、`settings.language`、`settings.log`、`settings.mcp`、`settings.onboarding`、`settings.permissions`、`settings.plugins`、`settings.prompts`、`settings.providers`、`settings.proxy`、`settings.remoteServers`、`settings.sessionManagement`、`settings.skills`、`settings.sponsor`、`settings.storage`、`settings.subAgents`、`settings.terminal`、`settings.tokenStats`、`settings.userGuide` |

::: details 当前 App 界面用到的图形键（110 个；其他 Feather 图标名同样可用，写错的键导入时会校验失败）

| 图形键 |  |  |  |
| --- | --- | --- | --- |
| `activity` | `alert-circle` | `archive` | `arrow-down` |
| `arrow-left` | `arrow-right` | `arrow-up` | `bar-chart-2` |
| `bell` | `book` | `book-open` | `box` |
| `camera` | `check` | `check-circle` | `check-square` |
| `chevron-down` | `chevron-left` | `chevron-right` | `chevron-up` |
| `chevrons-down` | `chevrons-up` | `clipboard` | `clock` |
| `cloud` | `cloud-off` | `code` | `copy` |
| `corner-down-right` | `corner-up-left` | `cpu` | `database` |
| `download` | `download-cloud` | `edit-2` | `edit-3` |
| `external-link` | `eye` | `eye-off` | `file` |
| `file-plus` | `file-text` | `folder` | `folder-plus` |
| `git-branch` | `git-commit` | `git-merge` | `github` |
| `globe` | `hard-drive` | `heart` | `help-circle` |
| `image` | `info` | `key` | `layers` |
| `link` | `lock` | `maximize` | `menu` |
| `message-square` | `minimize` | `minimize-2` | `minus` |
| `minus-square` | `monitor` | `moon` | `more-horizontal` |
| `more-vertical` | `music` | `package` | `pause` |
| `pie-chart` | `play` | `play-circle` | `plus` |
| `power` | `refresh-cw` | `rotate-ccw` | `rotate-cw` |
| `save` | `scissors` | `search` | `server` |
| `settings` | `share-2` | `shield` | `shield-off` |
| `shopping-bag` | `sliders` | `smartphone` | `square` |
| `star` | `sun` | `tablet` | `tag` |
| `target` | `terminal` | `tool` | `trash-2` |
| `type` | `upload` | `upload-cloud` | `user` |
| `users` | `video` | `wifi-off` | `x` |
| `x-circle` | `zap` |  |  |

:::
<!-- theme-icons:end -->

图片与资源限制：

- 图片路径相对于 ZIP 根目录，不是主题 JSON 所在目录。
- 图标、图形、供应商图标与文件树图标（`icons` / `glyphs` / `providerIcons` / `fileIcons`）：静态 PNG / WebP（支持透明），最大 256 KiB，尺寸不超过 256×256。
- 背景：静态 PNG / JPEG / WebP，最大 4 MiB，每边不超过 8192 像素，总像素不超过 2400 万。
- 宿主自动生成缩略图；主题不访问外部 URL，也不执行脚本或页面。

主题包不需要运行时 SDK，不支持开发者侧载。TypeScript 项目可导入 `ThemePluginManifest` 与 `ThemePackSpec` 做类型检查；参考 `plugins/samples/theme-demo/`，按[纯资源主题包](/advanced/plugin/packaging#纯资源主题包)打包导入。

启用后，可在外观设置中选择整套主题，或在各外观项的下拉菜单选择单项来源。

### skills / agents

```json
{
  "skills": [{"id": "project-notes", "file": "skills/project-notes/SKILL.md"}],
  "agents": [{"id": "reviewer", "file": "agents/reviewer.md"}]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一类型内唯一 |
| `file` | 是 | 包内 `.md` 相对路径，最大 512 KiB |

技能和子代理的格式见[技能、子代理与 MCP](/advanced/plugin/skills-agents-mcp)。

### tools

```json
{
  "tools": [
    {
      "id": "echo",
      "title": {"default": "Echo", "zh-CN": "回显"},
      "description": {"default": "Echo the text.", "zh-CN": "回显文本。"},
      "inputSchema": "schemas/echo.input.json",
      "handler": "tools.echo"
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，决定 AI 工具名的一部分 |
| `title` | 是 | 展示名称，最多 80 字符 |
| `description` | 否 | 供 AI 参考的用途说明，最多 600 字符；省略时为空字符串 |
| `inputSchema` | 是 | 包内 `.json` JSON Schema 文件，最大 256 KiB，根必须是 `{"type": "object"}` |
| `handler` | 是 | 入口脚本 handler 表中的键，如 `tools.echo` |

工具需要 `runtime`。声明不会执行 handler，首次调用时才会启动进程。

### hooks

```json
{
  "hooks": [
    {"id": "run-log", "event": "agent.run.finished", "handler": "hooks.runFinished"},
    {"id": "guard-bash", "event": "agent.tool.before", "handler": "hooks.guardBash", "mode": "transform"},
    {"id": "review", "event": "agent.permission.review", "handler": "hooks.review", "mode": "review"}
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID |
| `event` | 是 | 必须是宿主支持的事件，参见[生命周期 Hooks](/advanced/plugin/hooks) |
| `handler` | 是 | 入口脚本 handler 表中的键 |
| `mode` | 否 | `observe`（默认）、`transform`、`review`；可写事件必须显式声明对应模式，声明错误将导致拒绝安装 |

> 备份相关事件：`backup.export.before` 与 `backup.import.finished` 会带出完整备份包或写入暂存区，必须同时声明 `contributes.backup` 并由用户授权；声明了这两个事件却没有 `contributes.backup` 时，安装会被拒绝。

### modelAccess

```json
{
  "modelAccess": {
    "purpose": "在团队群聊中轮流调用多个模型"
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `purpose` | 是 | 用途说明，最多 200 字符；显示在安装预览与插件详情 |

声明后可调用 `host.model.*` / `aicode.model.*`；请求计入对应供应商用量，插件拿不到 Key，未声明时返回 `MODEL_ACCESS_NOT_DECLARED`。调用方式见[模型句柄与流式调用](/advanced/plugin/model-handles)。

### mcp

```json
{
  "mcp": [{"id": "project-context", "file": "mcp/project-context.json"}]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID |
| `file` | 是 | 包内 `.json` 文件，最大 256 KiB，内容为现有 MCP 配置格式 |

### executionBackends

`executionBackends` 由插件提供全局执行后端，启用后用户可在工作区/执行环境中切换，文件树、代码编辑器、Git、终端与内置工具都通过该插件读写目标环境。必须提供 `runtime`，数量上限见前文。

```json
{
  "executionBackends": [
    {
      "id": "cloud-box",
      "title": {"default": "Cloud Sandbox", "zh-CN": "云沙盒"},
      "description": "在远端沙盒中执行命令与读写文件",
      "capabilities": {
        "filesystem": true,
        "command": true,
        "terminal": true,
        "fileWatch": false,
        "portForward": false,
        "isRemoteEnvironment": true,
        "workspaceDiscovery": "hybrid",
        "projectConfigLocation": "appPrivateDir"
      },
      "handlers": {
        "fs": "backend.fs",
        "exec": "backend.exec",
        "execStream": "backend.execStream",
        "execHealth": "backend.health",
        "terminal": "backend.terminal",
        "workspaceList": "backend.wsList",
        "workspaceCreate": "backend.wsCreate",
        "workspaceDelete": "backend.wsDelete",
        "workspaceSelect": "backend.wsSelect"
      }
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件内唯一 |
| `title` | 是 | 本地化展示名称，最多 80 字符 |
| `description` | 否 | 本地化说明，最多 600 字符 |
| `capabilities` | 否 | 后端能力声明与工作区行为；省略对象或子字段时采用下表默认值 |
| `handlers` | 是 | runtime handler 映射，必须满足启用能力的要求；默认需要 `fs` 和 `exec` |

`capabilities` 字段：

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `filesystem` | `true` | 是否支持文件访问；为 `true` 时必填 `handlers.fs` |
| `command` | `true` | 是否支持命令执行；为 `true` 时必填 `handlers.exec` |
| `terminal` | `false` | 是否支持终端 PTY；为 `true` 时必填 `handlers.terminal` |
| `fileWatch` | `false` | 插件后端文件变更监听当前未开放，只能省略或为 `false` |
| `portForward` | `false` | 插件后端端口转发当前未开放，只能省略或为 `false` |
| `isRemoteEnvironment` | `true` | 是否属于远程环境（用于区分默认工作区类型与界面展示） |
| `workspaceDiscovery` | `"scan"` | 工作区发现模式：`scan`（宿主拉取）、`register`（插件主动推送）或 `hybrid`（两者结合） |
| `projectConfigLocation` | `"appPrivateDir"` | 项目级 `.aicode` 存储位置：`workspaceDir`（工作区目录）或 `appPrivateDir`（App 私有目录），只接受 camelCase；当前 `workspaceDir` 仅允许显式声明 `isRemoteEnvironment: false` 的后端使用 |

`handlers` 字段：

- 文件/命令：`fs`、`exec`、`execStream`、`execHealth`
- 终端：`terminal`
- 工作区：`workspaceList`、`workspaceCreate`、`workspaceDelete`、`workspaceSelect`

详细协议见[执行后端 handler 参数](/advanced/plugin/tools-runtime#执行后端-handler-参数)。

当 `workspaceDiscovery` 为 `register` 或 `hybrid` 时，插件可通过以下宿主方法增量维护该后端下的工作区列表：

- `host.workspaces.upsert({ backendId, workspaces })`：按必填的 `id` 增量插入或更新工作区；
- `host.workspaces.remove({ backendId, workspaceIds })`：按工作区 ID 移除条目；
- `host.workspaces.set({ backendId, workspaces })`：全量替换该后端的工作区列表。

工作区条目结构、参数限制与 [UDS 二进制通道](/advanced/plugin/tools-runtime#uds-二进制通道) 见[工作区与外部会话](/advanced/plugin/tools-runtime#工作区与外部会话)。

### workflows

`workflows` 声明由插件接管的 Agent 推理与工具循环工作流。用户新建或切换会话工作流后，每轮执行由宿主运行器统一调度，并将插件推送的流式事件映射为标准聊天消息与工具进度卡片。必须提供 `runtime`。

```json
{
  "workflows": [
    {
      "id": "codex-loop",
      "title": {"default": "Codex Loop", "zh-CN": "Codex 工作流"},
      "description": "将单轮 Agent 推理托管给外部工作流引擎",
      "capabilities": {
        "streaming": true,
        "tools": true,
        "compaction": true,
        "titleGeneration": false,
        "attachments": true
      },
      "handlers": {
        "startTurn": "wf.startTurn",
        "cancelTurn": "wf.cancelTurn",
        "compact": "wf.compact",
        "generateTitle": "wf.title"
      }
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，注册后的完整工作流 ID 为 `<插件ID>:<id>` |
| `title` | 是 | 本地化名称，最多 80 字符 |
| `description` | 否 | 本地化说明，最多 600 字符 |
| `capabilities` | 否 | 能力标记，默认值见下表 |
| `handlers.startTurn` | 是 | 启动单轮执行的 handler |
| `handlers.cancelTurn` | 是 | 中断指定 `turnId` 的 handler |
| `handlers.compact` | 否 | 响应 `/compress` 上下文压缩的 handler |
| `handlers.generateTitle` | 否 | 生成会话标题的 handler；未提供或返回空时回退宿主默认逻辑 |

`capabilities` 字段：

| 能力 | 默认 | 作用 |
| --- | --- | --- |
| `streaming` | `true` | 流式输出 |
| `tools` | `true` | 工具调用 |
| `compaction` | `false` | 响应 `/compress` 上下文压缩 |
| `titleGeneration` | `false` | 生成会话标题 |
| `attachments` | `false` | 接收附件描述，经 `host.workflows.readAttachment` 分块读取 |

`startTurn` 可通过 [UDS 二进制通道](/advanced/plugin/tools-runtime#uds-二进制通道) 流式返回事件（未建连时回退 NDJSON），支持：

- 文本：`assistant.delta`、`reasoning.delta`、`assistant.message`
- 工具：`tool.preparing`、`tool.started`、`tool.progress`、`tool.finished`
- 控制：`retrying`、`keySwitched`、`contextUsage`、`compaction.started`、`compaction.finished`、`compaction.failed`、`modeChanged`
- 结束：`completed`、`failed`

事件字段见[工作流 handler 参数](/advanced/plugin/tools-runtime#工作流-handler-参数)。响应或结束事件可带 `workflowState`，由宿主持久化并在下一轮回传。

声明 `capabilities.attachments: true` 后：

- `startTurn` 入参多出 `attachments: [{id, name, mimeType, size, isImage}]`。
- `id` 是仅本轮有效的句柄，不含真实路径；用 `host.workflows.readAttachment` 分块读取，轮次结束、取消或插件停用后失效。
- 未声明此能力的工作流收到附件会明确失败，不会静默丢弃。
- 该能力向后兼容，旧插件无需升级；新插件需搭配支持该字段的宿主版本。详见[工作流附件与历史附件](/advanced/plugin/tools-runtime#工作流附件与历史附件)。

### sessions

`sessions` 声明外部会话源：在侧栏展示由插件或远端系统托管的会话分组，分页读取历史消息，并响应刷新与新建、删除、重命名、置顶操作。必须提供 `runtime`。

```json
{
  "sessions": [
    {
      "id": "harness",
      "title": {"default": "Harness", "zh-CN": "外部会话"},
      "description": "同步远端外部会话列表与历史消息",
      "handlers": {
        "refresh": "sessions.refresh",
        "readMessages": "sessions.readMessages",
        "createSession": "sessions.create",
        "deleteSession": "sessions.delete",
        "renameSession": "sessions.rename",
        "pinSession": "sessions.pin",
        "watchMessages": "sessions.watchMessages",
        "readAttachment": "sessions.readAttachment"
      }
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件内唯一 |
| `title` | 是 | 本地化分组标题，最多 80 字符 |
| `description` | 否 | 本地化说明，最多 600 字符 |
| `handlers.readMessages` | 是 | 分页读取指定外部会话历史消息的 handler |
| `handlers.refresh` | 否 | 宿主触发列表刷新时调用的 handler |
| `handlers.createSession` | 否 | 新建外部会话的 handler；用户在插件注册的工作区点「新建会话」时宿主先调用它，返回会话即接管，返回 `{handled: false}` 或空对象则宿主改为本地新建，协议见 [tools-runtime.md](./tools-runtime.md) 的「新建会话」一节 |
| `handlers.deleteSession` | 否 | 删除外部会话的 handler |
| `handlers.renameSession` | 否 | 重命名外部会话的 handler |
| `handlers.pinSession` | 否 | 置顶或取消置顶外部会话的 handler |
| `handlers.watchMessages` | 否 | 打开会话后以稳定消息 ID upsert 订阅远端增量；仅二进制 IPC 可用，缺省时保持历史分页 |
| `handlers.readAttachment` | 否 | 按历史消息附件身份分块读取只读字节；声明后历史附件显示为可点击卡片，未声明时保持 `[附件：名称]` 文本 |

发送消息时，若会话绑定 `workflowId`（或使用默认工作流），宿主运行器会调度对应工作流执行并在内存中投影更新。`handlers.watchMessages` 是可选项，需搭配支持它的 App；未声明时仍按 `readMessages` 分页读取。

插件可通过以下宿主方法维护外部会话分组：

- `host.sessions.upsert`：按 `sessionId` 合并新增或更新摘要；
- `host.sessions.remove`：移除指定 `sessionIds`；
- `host.sessions.replaceAll`：全量对齐会话列表；
- `host.sessions.setLoading` / `setError` / `setThinking`：控制加载态、错误横幅与等待气泡。

侧栏展示规则：会话摘要的 `backendId` / `workspaceId` 对应到本插件已注册工作区时，归入对应工作区组；否则按会话源插件分组。详细参数见[工作区与外部会话](/advanced/plugin/tools-runtime#工作区与外部会话)。

### 主动授权请求

插件需要用户授权时，可以使用原生授权卡片：

```ts
const result = await hostCall('host.permissions.request', {
  sessionId: appSessionId,
  requestId: remoteRequestId,
  title: '执行远端命令',
  description: '运行项目测试',
  operation: {kind: 'command', command: 'npm test', workingDirectory: '/project'},
});
if (result.decision === 'allow') {
  // 将本次决定回传给实际执行方。
}
```

请求规则：

- `sessionId` 必须是当前工作区会话 ID。
- 返回 `allow` / `deny` / `cancel`，仅本次有效，不产生永久授权，也不覆盖宿主工具权限判断。
- 默认等待 2 分钟；`timeoutMs` 范围 1 秒至 10 分钟。
- 超时、切换工作区、移除会话或停用插件时取消。
- 可用 `host.permissions.cancel({requestId})` 撤回；页面对应 `aicode.permissions.request(options)` / `cancel(requestId)`。
- 授权卡片固定标注插件来源。

### workspaceTools

```json
{
  "workspaceTools": [
    {
      "id": "build-apk",
      "title": {"default": "Build APK", "zh-CN": "构建 APK"},
      "description": {"default": "Build the current project.", "zh-CN": "构建当前项目。"},
      "icon": "hammer",
      "category": "构建",
      "pageFile": "pages/build-apk.html"
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID |
| `title` | 是 | 本地化名称，最多 80 字符 |
| `description` | 否 | 本地化说明，最多 600 字符 |
| `icon` | 否 | 图标名，默认 `play` |
| `category` | 否 | 分类名，默认 `通用` |
| `pageFile` | 是 | 包内 `.html`/`.htm` 页面，最大 2 MiB |

### languages

```json
{
  "languages": [
    {
      "id": "zig",
      "name": "Zig",
      "scopeName": "source.zig",
      "grammar": "syntaxes/zig.tmLanguage.json",
      "extensions": ["zig", "zon"],
      "filenames": ["build.zig.zon"]
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件的语言不可重名 |
| `name` | 是 | 本地化名称，最多 80 字符 |
| `scopeName` | 是 | TextMate scope，以 `source.` 或 `text.` 开头，最多 120 字符 |
| `grammar` | 是 | 包内 TextMate grammar JSON，最大 2 MiB |
| `extensions` | 至少一个 | 不带点的小写扩展名，最多 16 个 |
| `filenames` | 至少一个 | 精确匹配的文件名，最多 16 个，如 `Dockerfile` |

插件启用后，宿主在打开文件时注册 grammar，并用扩展名/文件名映射启用对应语法。纯声明式语言包不需要 `runtime`。

- 内置语法优先，插件不能覆盖内置 scope。
- 多个插件声明同一 scope 时，按插件 ID 稳定排序，先注册者生效。
- 停用或卸载后映射立即移除；已打开编辑器保留当前实例，重新打开文件降级为纯文本，grammar 重启 App 后才从内存释放。
- grammar 文件缺失或超过 2 MiB 会导致插件加载失败；JSON 解析失败只影响该语言，不影响其他能力。

### languageServers

注册容器内的本地 LSP server。声明是纯数据，不需要 `runtime`；安装或启用插件不会自动安装、联网或启动 server。

```json
{
  "languageServers": [
    {
      "id": "gopls",
      "name": {"default": "Gopls", "zh-CN": "Gopls"},
      "languageId": "go",
      "extensions": ["go"],
      "filenames": ["go.work"],
      "command": ["gopls", "serve"],
      "install": ["go", "install", "golang.org/x/tools/gopls@latest"],
      "initializationOptions": {"usePlaceholders": true},
      "settings": {"gopls": {"staticcheck": false}}
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件内不可重名 |
| `name` | 是 | 本地化名称，最多 80 字符；只用于展示，不参与执行身份判断 |
| `languageId` | 是 | LSP languageId，如 `go`、`typescriptreact`，最多 64 字符 |
| `extensions` | 至少一个 | 不带点的小写扩展名，最多 16 个 |
| `filenames` | 至少一个 | 精确匹配的文件名，最多 16 个 |
| `command` | 是 | 非空 argv，直接交给 execve，不经 shell |
| `install` | 否 | 用户点按安装按钮时在本地容器执行的 argv；首项限包管理器 |
| `initializationOptions` | 否 | 透传给 LSP `initialize` 的 JSON 对象，序列化后不超过 32 KiB |
| `settings` | 否 | 透传给 `workspace/configuration` 的 JSON 对象，序列化后不超过 32 KiB |

上面的 `initializationOptions` 与 `settings` 只是示例，实际键值按所用 server 的文档填写；`staticcheck: false` 表示不额外开启高开销检查。

**`command`**

- 1–16 项 argv，直接交给 `execve`，不经 shell。
- 首项须为容器 `PATH` 中的简单命令名（如 `gopls`、`clangd`）：字母或数字开头，仅含字母、数字、`_`、`.`、`+`、`-`，最多 64 字符。
- 后续参数每项最多 200 字符，不能含 `/`、`\`、`..` 或控制字符。
- 不接受绝对路径、相对路径或包内路径；插件包不能携带可执行文件，启用前需由用户先把 server 安装到容器 `PATH`。
- server 通过标准输入输出进行 LSP 通信，不需要宿主桥或页面接口。

**`install`**

- 1–16 项；首项须为受支持的包管理器：`npm`、`pnpm`、`yarn`、`bun`、`pip`、`pip3`、`pipx`、`uv`、`go`、`cargo`、`rustup`、`gem`、`composer`、`dotnet`、`opam`、`apk`、`apt`、`apt-get`、`dnf`、`yum`、`pacman`、`zypper`。
- 参数每项最多 200 字符，不能含控制字符或 `..`；宿主逐项加单引号执行，不接受 shell 脚本、解释器或下载器。
- 声明不会自动安装。仅在插件详情或编辑器缺少启动命令时点击「安装」，才会在本地 PRoot 容器执行；可能联网并写入 `PATH`，失败时展示截断输出。
- 插件详情的安装作为插件自己的终端任务运行，终端标签默认隐藏，可离开页面等待。
- 安装只支持本机 PRoot 容器。

`install` 是开发期新增字段，`pluginApi` 仍为 `1.1.0`；尚未支持前向兼容的旧宿主会把此字段当作未知字段拒绝，发布时按实际兼容范围调整 `engines.pluginApi`。

**加载与停用**

- 声明只登记候选，不自动选择或启动 server。
- 用户在编辑器中确认后，宿主才按工作区启动进程，并将当前文件全文（含未保存内容）发送给 server。
- 插件停用、卸载或版本替换后，旧进程失效。示例见 `plugins/samples/lsp-gopls/`。

### uiEntries

```json
{
  "uiEntries": [
    {
      "id": "memory",
      "title": {"zh-CN": "记忆管理", "en": "Memory"},
      "slot": "settings.ai",
      "page": "pages/memory.html",
      "icon": "book"
    },
    {
      "id": "sync",
      "title": {"zh-CN": "同步笔记", "en": "Sync notes"},
      "slot": "drawer.footer",
      "icon": "refresh",
      "handler": "actions.sync",
      "confirm": true
    }
  ]
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件的入口不可重名 |
| `title` | 是 | 本地化名称，最多 80 字符 |
| `slot` | 是 | 宿主槽位，仅可取下表的值 |
| `page` | 二选一 | 包内 `.html`/`.htm` 页面，最大 2 MiB |
| `handler` | 二选一 | runtime 的 handler 名；需要声明 `runtime` |
| `confirm` | 否 | 仅动作入口：执行前弹确认框 |
| `icon` | 否 | 图标名，默认 `book`，最长 32 字符 |
| `when` | 否 | 仅 `editor.selection.menu`：按 `extensions` / `filenames` 决定是否显示入口 |

组合规则：

- `settings.*`：只接受 `page`。
- `files.tree.menu`、`editor.selection.menu`、`chat.input.toolbar`：只接受 `handler`。
- `backup.data`：只接受数据选项，不能写 `page` / `handler` / `confirm`。
- 其他槽位：`page` 与 `handler` 必须且只能出现一个。

补充说明：

- `chat.input.toolbar` 以图标按钮显示，`icon` 建议明确指定；handler 返回 Adaptive Card 时用底部弹层渲染，卡片按钮可回调同一 handler，见[自定义面板](/advanced/dashboard-cards#插件面板)。
- `editor.selection.menu` 可用 `when` 限定适用文件：`extensions`（不带点小写扩展名）与 `filenames`（精确文件名）至少写一个，各最多 16 个；不写时始终显示。
- 动作上下文与返回行为见[槽位入口](/advanced/plugin/ui-pages#槽位入口)。

例如 JSON 格式化动作只在 `.json` / `.jsonc` 文件中出现：

```json
{
  "id": "format-json",
  "title": "格式化 JSON",
  "slot": "editor.selection.menu",
  "handler": "editor.formatJson",
  "when": { "extensions": ["json", "jsonc"] }
}
```

| `slot` | 位置 |
| --- | --- |
| `settings.general` | 设置页「通用」分组末尾 |
| `settings.ai` | 设置页「AI 配置」分组末尾 |
| `settings.environment` | 设置页「运行环境」分组末尾 |
| `settings.permissions` | 设置页「权限与后台」分组末尾 |
| `settings.data` | 设置页「数据与诊断」分组末尾 |
| `settings.help` | 设置页「帮助与关于」分组末尾 |
| `drawer.footer` | 侧栏底部，浏览器与设置之上 |
| `chat.header.menu` | 聊天顶栏「更多」菜单底部 |
| `chat.input.toolbar` | 聊天输入框工具栏，「+」附件按钮左侧的图标按钮 |
| `chat.welcome` | 聊天空态建议区，最多展示 3 条 |
| `chat.session.menu` | 会话长按菜单，删除项之前 |
| `files.tree.menu` | 文件树文件/目录长按菜单，插件项在删除之前 |
| `editor.selection.menu` | 代码编辑器选中文本后的浮动菜单 |
| `backup.data` | 备份页「选择导出数据」组末尾，只接受数据选项 |

同一插件在每个槽位最多声明 2 个入口（`backup.data` 最多 1 个），超出会在安装时拒绝。入口顺序由宿主决定：宿主自己的项始终在前，插件项按插件显示名与声明顺序排列，插件不能指定排序或插入位置。

### dashboards

在聊天输入框上方（供应商面板之后）挂自定义面板，内容由 runtime handler 返回 Adaptive Card：

- 默认不占位：首次返回卡片后显示，返回 `null` 收起，之后按 `refreshOn` 再询问时返回卡片会重新显示。
- 没有固定标题：收起态显示 `compact`，展开态显示 `body`。
- 卡片内 `submit` 按钮回调同一个 handler，可在进程内保持状态。
- 需要 `runtime`；每个插件最多 2 个面板，宿主同时最多展示 4 个。

```json
{
  "contributes": {
    "dashboards": [
      {
        "id": "quota",
        "handler": "dashboard.render",
        "refreshOn": ["session", "done", "manual", "button"]
      }
    ]
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件的面板不可重名 |
| `handler` | 是 | runtime 的 handler 名，经 `dashboard.invoke` 调用 |
| `refreshOn` | 否 | 刷新时机数组，取值见下表；缺省为 `session`、`done`、`manual`、`button` |

| 刷新时机 | 触发条件 |
| --- | --- |
| `session` | 会话就绪 |
| `llm` | 每次模型请求返回 |
| `done` | 一轮任务结束 |
| `manual` | 手动刷新 |
| `button` | 卡片内刷新按钮 |

handler 参数与返回值见[进程协议](/advanced/plugin/tools-runtime#进程协议)，卡片写法与 `submit` 回调见[自定义面板](/advanced/dashboard-cards#插件面板)。完整示例见 `plugins/samples/dashboard-demo/`。

### configPage

```json
{
  "contributes": {
    "configPage": "pages/config.html"
  }
}
```

也可写在顶层：

```json
{
  "configPage": "pages/config.html",
  "contributes": {"skills": [{"id": "hello", "file": "skills/hello/SKILL.md"}]}
}
```

配置页仅出现在「设置 → 插件」的插件详情中，与启停、卸载等原生项通过分段控件切换，不会混入设置主菜单。必须是包内 `.html`/`.htm` 文件，最大 2 MiB。

### shizuku

```json
{
  "contributes": {
    "shizuku": {"purpose": "切换免打扰与查询系统设置"}
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `purpose` | 是 | 用途说明，最多 200 字符，展示在授权界面 |

声明不会自动获得授权。用户需在插件详情中单独开启 Shizuku 权限，且系统中的 Shizuku 服务须正在运行。

### overlay

```json
{
  "contributes": {
    "overlay": {
      "purpose": "悬浮小组件与状态 HUD",
      "surfaces": [
        {"id": "pet", "page": "pages/pet.html", "width": 240, "height": 320, "draggable": true, "snap": "x"}
      ]
    }
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `purpose` | 是 | 用途说明，最多 200 字符 |
| `surfaces` | 是 | 至少 1 个、最多 3 个浮层页面 |

每个 surface：

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `id` | 是 | 局部 ID，同一插件内唯一 |
| `page` | 是 | 包内 `.html`/`.htm` 页面，最大 2 MiB |
| `width` | 否 | 默认宽度，单位 dp，默认 240，范围 48–720 |
| `height` | 否 | 默认高度，单位 dp，默认 320，范围 48–1200 |
| `draggable` | 否 | 是否允许拖动，默认 `true` |
| `snap` | 否 | 松手吸附轴：`none`、`x`、`y`、`both`，默认 `none` |

浮层需要用户单独授权，且 App 需获得「显示在其他应用上层」的系统权限。

### backup

```json
{
  "contributes": {
    "backup": {"purpose": "把额外数据随备份一起导出"},
    "hooks": [
      {"id": "before-export", "event": "backup.export.before", "handler": "hooks.onExportBefore"},
      {"id": "after-import", "event": "backup.import.finished", "handler": "hooks.onImport"}
    ],
    "uiEntries": [
      {"id": "extra-data", "title": "记忆 / 技能", "slot": "backup.data", "icon": "package"}
    ]
  }
}
```

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `purpose` | 是 | 用途说明，最多 200 字符，展示在授权界面 |

声明不会自动获得授权。用户需在插件详情中单独开启「备份与还原事件」授权；停用期间不派发，重新启用后恢复，卸载插件会撤销授权。

用户在备份页勾选 `backup.data` 数据选项后，插件参与导出。暂存目录、备份区段与事件 payload 见[备份与还原事件](/advanced/plugin/hooks#备份与还原事件)。

## 会被拒绝的声明方式

| 声明方式 | 结果 |
| --- | --- |
| `manifestVersion` 不是 `1` | 拒绝安装 |
| `id` 不是两段、包含大写或下划线 | `FIELD_INVALID` |
| `publisher` 与 `id` 第一段不一致 | `FIELD_INVALID` |
| `repository` 不是 https、包含账号或查询参数 | `FIELD_INVALID` |
| 技能/子代理的 `file` 不是 `.md` | `FIELD_INVALID` |
| 工具 `inputSchema` 不是 `.json` 或根不是 object | `FIELD_INVALID` / `CONTENT_INVALID` |
| 存在 `tools`、`hooks`、`dashboards`、`executionBackends`、`workflows` 或 `sessions` 但未声明 `runtime` | `FIELD_MISSING` |
| `executionBackends` 声明了能力但缺少对应 `handlers.fs` / `exec` / `terminal` | `FIELD_MISSING` |
| `executionBackends` 的 `fileWatch` 或 `portForward` 为 `true`，或远端后端使用 `workspaceDir` | `FIELD_INVALID` |
| `workflows` 缺少 `handlers.startTurn` / `cancelTurn` 或 `sessions` 缺少 `handlers.readMessages` | `FIELD_MISSING` |
| hook 的 `event` 不在支持列表，或 `mode` 与事件不匹配 | `FIELD_INVALID` |
| `languageServers` 的命令首项是路径，或参数包含 `/`、`\`、`..`、控制字符 | `FIELD_INVALID` |
| `languageServers` 的 `extensions` / `filenames` 都为空，或 JSON 参数超过 32 KiB | `FIELD_INVALID` |
| 同一类型内 `id` 重复 | `DUPLICATE_ID` |
| `contributes` 没有任何已知贡献（且未包含未知贡献键） | `FIELD_INVALID` |

更完整的导入报错排查参见[打包、导入与排错](/advanced/plugin/packaging)。
