# 本地调试桥

开发模式下，AiCode 会在本机回环地址上开放一个调试桥，把 App 里正在运行的开发服务（真实插件进程、真实宿主 API、页面桥与 WebView）暴露给容器终端。AI 和测试脚本可以借此调用 handler / Hook、查看插件日志、触发重载，并在无头 WebView 中打开页面执行 JavaScript 与截图，不再需要手写 mock。

> 仅本地模式可用：远程 SSH 模式下不启动页面开发服务器，也不开放调试桥。使用前先开启「设置 → 插件 → 开发者侧载」并启用对应开发项目。

## 发现文件与鉴权

调试桥只监听 `127.0.0.1` 的随机端口，每次启动生成随机 token，并把端口与 token 写到：

```text
~/.aicode/run/plugin-dev-bridge.json
```

容器的 `~/.aicode` 与 App 的配置目录是同一个绑定挂载，AI 在容器终端里可直接读到该文件。关闭「开发者侧载」时调试桥停止并删除发现文件。所有请求需带 `X-Aicode-Dev-Token`，CLI 会自动读取该文件。

## 命令

App 启动调试桥时会把单文件 CLI 释放到容器可见的 `~/.aicode/lib/plugin-dev/dev-cli.mjs`（仓库源码为 `app/src/main/assets/plugin-dev/dev-cli.mjs`），在容器终端里用 `node ~/.aicode/lib/plugin-dev/dev-cli.mjs` 调用。在插件项目目录内运行时会读取当前目录 `plugin.json` 的 `id`；在其他目录运行可用 `--project <目录名|插件 ID>` 指定项目。

| 命令 | 说明 |
| --- | --- |
| `status` | 列出开发项目、是否启用、页面/工具/Hook、页面开发服务器端口 |
| `invoke <handler>` | 调用插件 handler：`--method tool.invoke`（默认）/ `hook.invoke` / `ui.invoke` 等，`--args '<json>'` 或 `--args-file <file>`，`--timeout <ms>` |
| `logs` | 查询插件最近日志：`--since <seq>`、`--limit <n>`，`-f` 持续输出新增 |
| `reload` | 触发开发项目重载并等待构建结果 |
| `page open [page]` | 在无头 WebView 中打开插件页面并等待加载；省略 `page` 时取配置页或第一个页面 |
| `page eval <js...>` | 在当前调试页面执行 JS 函数体（`return` 返回值会以 JSON 返回） |
| `page snapshot [--mode html\|text\|screenshot]` | 页面快照；截图写到 `~/.aicode/dev-debug/screenshots/` 并返回路径 |
| `page close` | 关闭调试页面 |
| `test <fixture.json>` | 批量执行 fixture 用例（调用、错误断言与页面 eval） |

示例：

```bash
# 在插件项目目录，CLI 路径可记成别名：alias aicode-plugin-dev='node ~/.aicode/lib/plugin-dev/dev-cli.mjs'
aicode-plugin-dev invoke tools.echo --args '{"text":"hi"}'
aicode-plugin-dev invoke hooks.runFinished --method hook --args '{"status":"completed"}'
aicode-plugin-dev logs -f
aicode-plugin-dev reload
aicode-plugin-dev page open config
aicode-plugin-dev page eval 'return document.title'
aicode-plugin-dev page snapshot --mode text
```

`invoke` 走的是 App 内真实的 `PluginRuntimeManager` 与 `PluginHostApiDispatcher`：参数校验、限额、错误码、权限判断与真实工具调用完全一致。修改源码后 App 会按现有侧载流程自动构建并重载，重载期间正在进行的调用可能失败一次，重试即可；页面调试实例在重载后需要重新 `page open`。

## 临时覆盖宿主方法（hostMocks）

有些宿主能力需要手机上的用户交互（权限弹窗、聊天页、文件选择器）或依赖 Android 环境（Shizuku、浮层）。可以在单次 `invoke` 里用 `--host-mocks <file>` 临时覆盖这些 `host.*` 方法，未被覆盖的方法仍走真实宿主：

```json
{
  "host.shizuku.exec": { "result": { "output": "ok", "exitCode": 0, "truncated": false } },
  "host.chat.sendMessage": { "error": { "code": "CHAT_UI_UNAVAILABLE", "message": "mocked" } }
}
```

- `{"result": <任意 JSON>}`：按成功结果返回。
- `{"error": {"code": "...", "message": "..."}}`：按宿主错误抛出，插件侧 `hostCall` 会 reject。
- 直接给其它 JSON 值时原样作为成功结果返回。

覆盖只在这次调用期间生效，结束后自动清除。

## fixture 测试

`test` 按顺序执行用例，全部通过时退出码为 0。支持 handler 调用用例与页面用例：

```json
{
  "plugin": "community.demo-kit",
  "hostMocks": {},
  "cases": [
    {
      "name": "echo 返回文本",
      "handler": "tools.echo",
      "args": { "text": "hi" },
      "expectResult": { "text": "hi", "length": 2 }
    },
    {
      "name": "未知 handler 报错",
      "handler": "tools.nope",
      "expectError": "HANDLER_NOT_FOUND"
    },
    {
      "name": "页面标题",
      "open": "config",
      "eval": "return document.title",
      "expectValue": "Demo Kit"
    }
  ]
}
```

- `expectResult` / `expectValue` 为子集匹配：对象只比较写出的键，数组要求等长逐项比较。
- `expectError` 可写错误码字符串，或 `{ "code": "...", "messageIncludes": "..." }`。
- `hostMocks` 可写在文件顶层（对所有用例生效）或单个 case 内（覆盖顶层同名方法）。
- 页面用例：`open` 打开页面，`eval` 在同一调试页面执行 JS 并可用 `expectValue` 断言返回值。

## 调试页面的说明

- 每个开发插件在宿主里保留一个不进正式页面缓存的 WebView，加载规则复用 [插件页面桥](/advanced/plugin/ui-pages)：页面开发服务器运行中时加载 Vite 源码地址，否则加载构建产物；页面里的 `aicode.*` 调用走真实宿主接口。
- `page eval` 的 JS 是 async 函数体，需要 `return` 才返回结果；返回值需可 JSON 序列化。页面里的 `console.error` / `console.warn` 会进入 `logs`。
- 调试页面使用简化的主题变量（不注入宿主配色），主要用于验证交互与数据逻辑；截图以软件层绘制，渲染细节可能与设备正常显示略有差异。
- 调试桥仅对开发者侧载的 `dev-` 插件生效；关闭开发者侧载即停止服务。
