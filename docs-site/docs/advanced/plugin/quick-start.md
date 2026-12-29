# 快速开始

本篇使用官方脚手架创建一个 **TypeScript + Vue** 插件，完成构建、侧载和首次验证。源码结构与构建细节见 [TypeScript + Vue 开发与构建](/advanced/plugin/source-build)。

## 1. 创建项目

确保开发环境已安装 **Node.js 18+** 和 npm。

如果你直接在 **AiCode 自带终端**中开发，建议先进入默认侧载目录，生成的项目会自动出现在「开发中」列表：

```bash
cd ~/.aicode/plugin-dev
npm create aicode-plugin@latest my-plugin
cd my-plugin
npm install
```

按提示填写插件 ID（两段、以点分隔，例如 `community.demo-kit`）、显示名称和中文名称。如果不需要生成页面示例（配置页与设置页入口），在询问时输入 `n`，或直接通过参数跳过交互：

```bash
npm create aicode-plugin@latest my-plugin -- --id community.demo-kit --name "Demo Kit" --no-pages
```

> 标识核对：脚手架会自动填充 `plugin.json` 中的 `id`、`publisher`、`name` 以及 `package.json` 中的 `name`（默认取目录名）。发布前请自行补充或核对 `plugin.json` 的 `repository`（HTTPS 仓库地址）、`description` 和 `version`（确保 `publisher` 与 `id` 第一段一致），完整字段规则见 [清单参考](/advanced/plugin/manifest)。

## 2. 构建

在项目根目录执行类型检查与构建：

```bash
npm run typecheck
npm run build
```

构建完成后，目录结构如下：

```text
my-plugin/
├── plugin.json
├── schemas/
└── dist/
    ├── main.js
    └── pages/
        ├── index.html
        └── assets/
```

默认清单已将 `runtime.entry` 指向 `dist/main.js`，将 `contributes.configPage` 指向 `dist/pages/index.html`。若调整了构建输出路径，需同步修改 `plugin.json`。

## 3. 开启开发者侧载

侧载用于开发期实时调试（要求项目根目录包含 `plugin.json`；纯资源主题包不支持侧载，请通过 [ZIP 导入](/advanced/plugin/packaging#纯资源主题包)验证）。

### 操作步骤

1. 打开 AiCode 的「设置 → 插件」，点击右上角设置图标，开启**开发者侧载**。
2. 确认项目已位于 `~/.aicode/plugin-dev/my-plugin/`，且包含最新的 `dist/` 构建产物。
3. 回到插件列表，切到**开发中**标签，打开项目右侧开关即可注册并启用插件（关闭即停用；下拉列表可重新扫描目录）。

### 侧载与开发机制

- **目录位置**：本地模式下，侧载目录位于手机容器内；远程 SSH 模式下，位于远端服务器的用户 Home 目录。若在外部目录开发，需将 `plugin.json`、`dist/` 及清单引用的文件同步至该目录。
- **环境隔离**：开发版在应用内自动使用 `dev-` 前缀 ID（如 `dev-community.demo-kit`），拥有独立的数据目录，不会覆盖或影响同 ID 的已安装正式版，两者工具可同时启用。点击开发版可进入管理页（顶部多一个**重载**按钮），卸载后下次打开开关会自动重新注册。
- **依赖管理**：侧载项目不参与在线更新，运行期依赖需在项目目录自行安装（Node 项目执行 `npm install`，Python 项目创建 `.venv`）。若未安装依赖就开启插件，系统会弹窗提示所需执行的命令。正式版依赖逻辑见[依赖准备](/advanced/plugin/tools-runtime#依赖准备)。

## 4. 验证与修改

- **界面验证**：打开插件详情中的配置页，确认页面正常加载、配置可保存、运行时调用能返回结果。
- **工具验证**：在 AI 对话中触发插件工具，按弹窗提示完成工具授权。

后续按模块修改对应源码（宿主读取构建产物，请编辑 `src/` 而非直接改动 `dist/`）：

| 修改目标 | 对应路径 |
| --- | --- |
| 运行时入口与 handler | `src/index.ts`、`src/handlers/*.ts` |
| Vue 页面 | `src/pages/*.vue` 及同目录的 `.ts`、`.html` |
| 工具参数 Schema | `schemas/*.json` |
| 能力与入口声明 | `plugin.json` |

### 自动构建与热重载规则

- **保存即构建**：保持「开发者侧载」开启时，无需手动运行 `npm run watch`。修改并保存源码后，应用会自动执行项目的 build 脚本并重载（忽略 `node_modules`、`.git`、`dist` 等目录），也可在插件管理页手动点击**重载**。
- **页面热更新**：本地模式下，修改 `src/pages` 保存后，应用内已打开的页面会直接生效，无需等待构建；远程 SSH 模式下页面仍读取构建产物，需等待自动构建完成并重载。
- **进程重启与并发**：多个开发项目同时开启时，构建与重载互不阻塞。重载会重启插件运行时进程（单独保存页面源码不会重启）；若重启瞬间 AI 正在调用该插件的工具或 Hook，当次调用会失败，重试即可。

页面与宿主桥接口需在 AiCode 真机环境中验证，若运行报错，可按[日志与调试](/advanced/plugin/packaging#日志与调试)排查。开发模式下还可使用[本地调试桥](/advanced/plugin/dev-debug)，在容器终端直接调用 handler / Hook、读取插件日志并测试页面。

## 5. 打包交付

功能验证通过后，参考[打包、导入与排错](/advanced/plugin/packaging)生成 `.zip` 包并导入验证。如需为插件扩展更多能力，可前往[能力索引](/advanced/plugin/#能力索引)查找对应文档。
