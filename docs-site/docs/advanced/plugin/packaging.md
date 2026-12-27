# 打包、导入与排错

运行时和页面插件先用[开发者侧载](/advanced/plugin/quick-start#_3-开启开发者侧载)验证，交付时将清单和运行文件打成 `.zip`。源码构建约定见 [TypeScript + Vue 开发与构建](/advanced/plugin/source-build)；纯资源主题包直接使用 ZIP 导入验证。

交付流程：

```text
构建 typecheck / build
    ↓
按清单打包 ZIP
    ↓
检查包结构与大小限制
    ↓
导入真机或发布 Release
```

## 打包

### 独立项目

在插件项目根目录依次检查类型、构建并打包运行文件（以下命令对应独立模板的默认结构）：

```bash
npm run typecheck
npm run build
zip -r ../my-plugin-1.0.0.zip plugin.json dist schemas
```

按清单补齐需要发布的目录与文件：

| 内容 | 是否放入包中 |
| --- | --- |
| `plugin.json`、运行时入口、页面 HTML 与 assets | 必须包含清单引用的文件与其依赖资源 |
| `skills/`、`agents/`、`mcp/`、`schemas/` 等 | 声明了对应能力时包含 |
| `package.json` / 锁文件、`requirements.txt` | 使用 `runtime.dependencies` 时保留 |
| `src/`、开发类型、构建脚本 | 运行时不使用，可留在源码仓库 |
| `node_modules`、虚拟环境、`.git`、缓存、测试数据、密钥 | 排除 |

- **包根结构**：压缩包根部必须直接包含 `plugin.json`，不能是 `my-plugin/plugin.json`。
- **页面资源**：页面 assets 要随包发布，不能只放 HTML。

### 纯资源主题包

按[主题清单](/advanced/plugin/manifest#themes)编写 `plugin.json` 和主题 JSON，把引用的图片一并放进 ZIP。例如主题放在 `themes/`、图片放在 `images/`：

```bash
zip -r ../paper-theme-1.0.0.zip plugin.json themes images
```

如仅提供配色，省略 `images`。

> 主题包不需要构建，不支持开发者侧载，可用 ZIP 导入或按普通插件在商店发布。

安装后的外观行为：

- **启用与选择**：确认安装后先启用，再到「设置 → 外观主题 → 主题包」选择整套主题，或分别指定每一项的来源；启用不会自动改变当前外观。
- **更新**：已选中的主题在更新时按同一局部 ID 继续使用，只有新版仍提供的外观部分会保留。
- **停用与卸载**：撤销来自该包的选择，不改动其他来源的外观设置。

补全词表与本地 LSP 声明同样是纯资源包：

- **补全词表**：清单声明 `contributes.completions`，把 JSON 词表放进 ZIP 即可，不需要 `runtime`，也不需要构建。参考 `plugins/samples/editor-completions/`。
- **本地 LSP server**：声明 `contributes.languageServers` 同样不需要 `runtime` 或构建；不要把 server 二进制打进 ZIP，请在使用侧装到容器 `PATH`。插件可以用 `install` 声明安装命令，让用户在插件详情或编辑器状态条里一键安装。参考 `plugins/samples/lsp-gopls/`。

### 主仓库项目

> 主仓库内部工具链：`plugins/samples/` 下的项目可在仓库根目录执行下方命令，`<目录名>` 替换为实际目录名。脚本先构建，再生成 `plugin-packages/<插件ID>-<版本>.zip`；省略目录名会打包全部项目，自动跳过 `node_modules`、`.git` 等目录并检查压缩包大小与文件数量。独立插件按上方「独立项目」打包即可。

```bash
python3 scripts/package-plugins.py <目录名>
```

### 打包后核对

生成 ZIP 后先确认包结构与完整性：

- 包根目录直接包含 `plugin.json`，没有多包一层项目目录。
- 清单引用的文件都在包内，页面 HTML 对应的 `assets/` 完整。
- 未混入 `src/`、`node_modules/`、虚拟环境、`.git/` 与密钥。
- 文件数量、单文件与解压总大小符合下方安装限制。

可用 `unzip -t ../my-plugin-1.0.0.zip` 验证压缩包能完整解压，再用 `unzip -l` 查看包内目录（文件名按实际包名替换）。

## 安装限制

任意一项超出限制都将拒绝整个包，侧载也受这些限制约束：

| 项 | 限制 |
| --- | --- |
| 压缩包大小 | 64 MiB |
| 文件数量 | 2000 个 |
| 单个文件 | 32 MiB |
| 解压后总大小 | 128 MiB |
| 路径 | 不能是绝对路径，不能含 `..`、`.`、空段或反斜杠，长度不超过 200，层级不超过 8 |
| 重复文件 | 不允许，包括仅大小写不同的情况 |

> 体积提示：这些上限允许随包携带编译好的二进制与前端构建产物。压缩包上限按**压缩后**体积计算，而静态链接的可执行文件本身已是打包格式、压缩比很低，规划体积时应以解压后大小为准。

声明文件另有单文件上限：

| 内容 | 上限 |
| --- | --- |
| `plugin.json` | 256 KiB |
| 运行时入口 | 2 MiB |
| 技能 / 子代理 Markdown | 512 KiB |
| 页面 HTML | 2 MiB |
| 工具 JSON Schema | 256 KiB |
| MCP 配置 | 256 KiB |
| 主题 JSON | 128 KiB |
| 主题图标图片 | 256 KiB |

## 导入与更新

导入步骤：

1. 将 `.zip` 传输到手机。
2. 打开「设置 → 插件」，点击右上角导入并选择文件；安装确认页会列出插件提供的能力，确认后完成安装。
3. 插件默认处于停用状态，需在列表或详情页手动启用。

安装与更新规则：

- **替换与覆盖**：同一 `id` 的包会替换原安装目录，版本号相同时也可覆盖；每次导入都要重新确认。
- **停用与卸载**：停用仅关闭能力；卸载会清理插件目录和 `data://` 数据。
- **宿主保存**：插件数据、授权与运行状态由宿主另存，不写回安装包。
- **侧载与更新**：侧载项目不参与在线更新，普通 `.zip` 导入仍可使用。
- **从仓库安装**：用户也可以在「设置 → 插件」右上角「＋ → 从仓库安装」里直接输入仓库地址安装。

## 导入失败排查

| 提示 | 检查内容 |
| --- | --- |
| 压缩包根目录里没有 plugin.json | 打包时是否多嵌套了一层目录 |
| plugin.json 缺少 / 无效字段 | 按错误中的字段路径对照[清单参考](/advanced/plugin/manifest) |
| 声明的新版本能力或字段当前宿主不支持 | 检查 `engines.pluginApi` 与宿主版本；未知字段与未知贡献键会被前向兼容忽略，但依赖新 API 时需声明兼容范围 |
| 声明了 handler 但未声明运行时 | 带 handler 的工具、Hook 和动作均需要 `runtime` |
| uiEntries 声明无效 | 按[槽位规则](/advanced/plugin/manifest#uientries)检查 `slot` 与 `page` / `handler` 的组合，`backup.data` 为数据选项 |
| 声明了备份事件但未声明 contributes.backup | 补充[备份声明](/advanced/plugin/manifest#backup) |
| 内容无效 | Markdown 正文是否为空、子代理是否指定了 `provider` / `model`、schema 根是否为 object、MCP 配置是否有效 |
| 清单引用的文件不存在 | 路径、构建产物和大小写是否一致 |
| 同一类型内 id 重复 | 技能、工具、页面等在各自类型内是否重名 |
| 路径不安全 / 文件太大 / 重复文件 | 对照[安装限制](#安装限制)检查包内容 |

例如 `contributes.tools[0].inputSchema` 指向第一个工具的参数文件声明，可直接定位修改。

## 日志与调试

宿主默认记录每个插件与 App 的交互，插件不需要主动上报就能看到：

- 进程启动与退出、stderr 输出；
- 工具 / Hook / 槽位动作的调用与耗时；
- 页面与浮层对宿主能力的每次调用及错误码；
- 页面脚本的 `console.error` / `console.warn` 和主框架加载失败。

**查看方式**：

- **按插件查看**：「设置 → 插件」打开插件详情，点右上角日志按钮直接进入日志页并只显示该插件的记录，顶部胶囊可一键清除筛选。
- **手动查找**：「设置 → 日志」的搜索框输入插件 ID；插件相关日志的 tag 都是 `plugin:<id>`，点任意一行的 tag 可只看这个 tag。
- **页面按钮点了没反应**：先看该插件日志里有没有 `console error`（脚本报错）、`页面 xxx 失败: METHOD_UNKNOWN` / `PARAM_INVALID`（宿主能力调用被拒绝）或 `页面主框架加载失败`，再看清单里是否缺少对应 `handler`。
- **自己写日志**：运行时可用 SDK 的 `log(message)`，页面可用 `aicode.log.write`，handler 也可返回 `logs`（规则见 [handler 约定](/advanced/plugin/tools-runtime#handler-约定)）；它们与宿主记录共用 `plugin:<id>` tag。

**常见排查**：

- 运行时启动失败时，检查本地容器是否已准备 Node.js / Python 环境，以及运行期依赖是否已安装。
- 页面空白时，检查构建是否完成、清单页面路径与 assets 是否齐全，并在 AiCode 真机上验证宿主桥调用。
- 侧载未更新时，确认「开发者侧载」仍开启，构建结果已同步到侧载目录；必要时在项目详情手动重载。
- Shizuku、浮层或备份事件失败时，先检查插件详情中的独立授权；提供商调用失败时，检查兼容服务是否已就绪。

## 发布前检查

### 清单与资源

- [ ] 清单中的标识、版本、仓库地址正确，引用文件全部存在且大小写一致。
- [ ] `engines.pluginApi` 包含宿主当前支持的 API 版本。
- [ ] Markdown 正文、工具 schema、MCP 配置符合对应规则，文件大小未超限。

### 安装包

- [ ] 运行时和页面已经重新构建，`dist/` 为最新产物。
- [ ] 包中包含页面 assets 与必要的依赖文件，排除了密钥和开发缓存。
- [ ] ZIP 根目录直接包含 `plugin.json`，`unzip -t` 检查通过。

### 真机验证

- [ ] 真机安装成功并能够正常启用。
- [ ] AI 工具调用正常，页面交互正常。
- [ ] 插件停用和卸载正常。

### 发布与商店

- [ ] 发布到 GitHub Release 时，资产名使用 `{id}_{version}.zip`；多个插件可以共用一个源码仓库，但每个插件必须有独立资产。
- [ ] Release 已正式发布（非 Draft），安装包可以正常下载。
- [ ] 上架或更新插件索引时，`repository`、`version` 与清单一致。

## 相关文档

- 从零创建项目：[快速开始](/advanced/plugin/quick-start)
- 源码结构与构建：[TypeScript + Vue 开发与构建](/advanced/plugin/source-build)
- 清单字段与限制：[plugin.json 清单参考](/advanced/plugin/manifest)
- 运行时日志与 handler：[AI 工具与插件运行时](/advanced/plugin/tools-runtime#handler-约定)
- 能力入口查找：[插件开发 · 能力索引](/advanced/plugin/#能力索引)
