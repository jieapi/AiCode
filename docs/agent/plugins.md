# 插件开发规则

字段和 API 以 `PluginManifest.kt`、`plugins/schema/plugin.schema.json` 和 `docs-site/docs/advanced/plugin/` 为准。

## 改插件接口时必须同步

只要动了清单字段、`host.*`、hook 事件、页面桥（`PluginWebBridge` / `PluginOverlayBridge`）或页面组件，就按下面几处一起改：

| 位置 | 要改什么 |
| --- | --- |
| `plugins/sdk` | 运行时 `src/index.ts`、类型 `types/host.d.ts`（新 hook 补 `PluginObservationPayloads`）和 `types/aicode-vue.d.ts` |
| 页面 SDK 源码 `plugins/page-sdk/src` | 改完跑 `npm --prefix plugins run build:page-sdk` 重新生成产物 |
| 文档和样例 | `docs-site/docs/advanced/plugin/` 和 `plugins/samples/` |

注意：
- 插件接口文档以 `docs-site/docs/advanced/plugin/`（App 内同步到 `~/.aicode/docs/advanced/plugin/`）为准，不要往 `app/src/main/assets/prompts/` 里追加 hook 事件名或 `host.*` 细节；`prompts/` 只保留给 AI 的调用边界和文档入口。
- `build:page-sdk` 生成的文件要提交，但不要手改。包括 `app/src/main/assets/plugin-ui/` 下的 js/css、`plugins/sdk/dist/ui/` 和 `plugins/sdk/types/aicode.d.ts`。要发 npm 包时再跑 `npm --prefix plugins run build:sdk`。
- 删 `host.*` 不要直接从 `HostMethodMap` 删掉。先挪到 `host.d.ts` 的 `DeprecatedHostMethodMap`（填 `replacedBy` 和 `removedIn`），宿主保留一个版本再删。删除线用 `hostCall` 的 `@deprecated` 重载实现。
- 开发期间不要升 `PluginApi.VERSION` 和 `check-manifests.cjs` 的 `HOST_API_VERSION`。发版时才一起升，并同步更新各处的 `engines.pluginApi`。

## 其他约定

- Hook 事件看 `feature/plugin/domain/HookEventSpec.kt`。改了之后跑 `npm --prefix plugins run sync:hook-events` 生成 schema 和文档。
- 商店分类看 `PluginTags`（`plugin/data/index/PluginIndexModels.kt`），固定 9 类、每个插件最多 4 个。改分类要同步 `PluginIndexParser`、`plugin-index/schema/index.schema.json` 和索引仓库 `README.md`。
- 插件页面只引宿主的 `theme.css` 和 `aicode.js`，组件引 `@jieapi/plugin-sdk/ui`。宿主自带的 `vue.global.prod.js` 只给老插件用，新代码别引。
- `plugin-index/`、`plugin-official/`、`plugin-packages/` 已被 gitignore，不要提交。`plugin-packages/*.zip` 用 `python3 scripts/package-plugins.py` 生成。
- 插件脚手架模板只改 `plugins/create-aicode-plugin/template/` 这一份。
- 插件进程只在手机本地容器里跑，SSH 模式也一样。

## 常用命令

推送前跑 `python3 scripts/check_all.py` 就能检查 CI 的所有对账项（`host.*`、页面桥、主题变量、清单、hook、图标键、迁移）。下面是改代码时用来生成或单独验证的命令：

| 场景 | 命令 |
| --- | --- |
| TS 类型检查 | `npm --prefix plugins run typecheck:plugins` |
| 新增或改名 hook 后生成文档和 schema | `npm --prefix plugins run sync:hook-events` |
| 改主题图标键后生成文档 | `npm --prefix plugins run sync:theme-icons` |
| 改页面 SDK 后生成产物并验证 | `npm --prefix plugins run build:page-sdk && npm --prefix plugins run typecheck:page-sdk && node scripts/test-plugin-sdk.cjs` |
| 构建样例插件验证（产物 `dist/`、`pages/` 不提交） | `npm --prefix plugins run build:plugins` |
| 单独检查某一项对账 | `npm --prefix plugins run check:host-methods`（或 `check:page-bridge`、`check:manifests`、`check:theme-tokens`） |
| 测脚手架模板 | `npm --prefix plugins run test:create` |
| 测调试 CLI（假调试桥，无需真机） | `npm --prefix plugins run test:dev-cli` |
