# TypeScript + Vue 开发与构建

推荐用 **TypeScript 编写插件逻辑，Vue 3 单文件组件编写页面**：运行时由 esbuild 打包为单文件 CommonJS，页面由 Vite 编译为静态资源，宿主直接加载构建后的 JavaScript 与 HTML。首次创建和侧载项目见[快速开始](/advanced/plugin/quick-start)，本篇说明源码组织与构建约定。

## 项目结构

脚手架生成的独立项目结构如下：

```text
my-plugin/
├── plugin.json
├── package.json
├── build.mjs
├── build-pages.mjs
├── tsconfig.json
├── types/
│   └── env.d.ts
├── schemas/
│   └── echo.input.json
├── src/
│   ├── index.ts
│   ├── handlers/
│   │   └── tools.ts
│   └── pages/
│       ├── index.html
│       ├── index.ts
│       ├── index.vue
│       ├── config.ts
│       └── views/
│           ├── HelloView.vue
│           ├── ConfigView.vue
│           └── QuickView.vue
└── dist/
    ├── main.js
    └── pages/
        ├── index.html
        └── assets/
```

- `src/`、`types/` 与构建脚本用于开发；`dist/` 为构建产物，请修改源码后重新构建。
- `plugin.json` 中 `runtime.entry` 默认指向 `dist/main.js`，页面入口默认指向 `dist/pages/index.html`。
- Markdown、JSON Schema 和 MCP 配置直接编辑，按清单引用随包交付。

## 运行时与 SDK

独立项目通过 npm 包 `@jieapi/plugin-sdk` 开发。SDK 版本与宿主插件 API 版本相互独立：

- 当前 SDK 契约版本：`0.3.0`（依赖范围建议使用 `^0.3.0`，npm 包与宿主发版同步）
- 对应清单字段：`engines.pluginApi: "^1.0.0"`

> 若本地 SDK 类型中找不到文档提及的新方法，请升级 `@jieapi/plugin-sdk` 到对应版本。

## 注册与实现 handler

在 `src/index.ts` 中注册 handler：

```ts
import { definePlugin } from '@jieapi/plugin-sdk';
import { tools } from './handlers/tools';

definePlugin({ handlers: tools });
```

在 `src/handlers/tools.ts` 中实现具体逻辑：

```ts
import { hostCall, type PluginHandler } from '@jieapi/plugin-sdk';

export const tools: Record<string, PluginHandler> = {
  'tools.echo': async (args) => {
    const text = String(args.text ?? '');
    await hostCall('host.fs.write', {
      path: 'data://echo.txt',
      content: text
    });
    return { text };
  }
};
```

- handler 的键名必须与 `plugin.json` 中的 `handler` 声明一致。
- 工具参数由 `inputSchema` 描述；页面也可通过 `aicode.invoke('tools.echo', { text: 'hello' })` 调用同一 handler。
- handler 支持第二个参数 `context`（含 `signal`、`payload`、`payloadStream`，二进制 IPC 请求时提供），用于取消与流式读写。

## 常用导出速查

| SDK 导出 | 用途 |
| --- | --- |
| `definePlugin({ handlers })` | 注册 handler 并启动 JSON-RPC 消息循环，每个进程调用一次 |
| `hostCall<T>(method, params?)` | 调用宿主 `host.*` 方法并返回 `result`；出错时 Promise 会 reject |
| `emit(name, payload?)` / `emitWorkflowEvent(turnId, event)` | 向同插件已加载页面推送事件 / 发送工作流流式事件 |
| `log(message)` | 写入 stderr，由宿主转入应用日志 |
| `toolDelegate(fn)` | 注册 `agent.tool.before` 委托执行的 handler（异步生成器写法见 [Hooks](/advanced/plugin/hooks#委托工具执行)） |
| `permissions` / `workspaces` / `providers` / `sessions` / `workflows` | 对应 `host.permissions.*`、`host.workspaces.*`、`host.providers.*`、`host.sessions.*`、`host.workflows.*` 的便捷封装 |
| `Card` | Adaptive Card 构建器，用法见 [自定义面板](/advanced/dashboard-cards#用-sdk-的-card-构建器拼卡片) |
| `binaryResult(payload, meta?)` / `createEventCoalescer(options?)` | 返回二进制载荷 / 高频事件微批合并 |
| `githubUrl(url)` / `githubMirror()` | 按宿主设置套用 GitHub 加速镜像 |
| `PluginHandler` / `PluginArgs` / `PluginObservationPayload` | handler、入参与只读观察事件 payload 类型 |
| `HostMethodMap` / `DashboardArgs` / `DashboardCard` / `UiActionResult` / `ThemePluginManifest` / `ThemePackSpec` | 宿主方法表、面板、编辑器动作与主题清单类型 |

运行时产物目标为 Node 12（单文件 CommonJS），SDK 和可打包的纯 JavaScript 依赖会一并打入产物。宿主方法与运行时约定见 [AI 工具与插件运行时](/advanced/plugin/tools-runtime)。

## 页面构建

Vite 会扫描 `src/pages/*.html`，将每个 HTML 作为独立页面入口，要求同目录下存在同名的 `.vue` 作为根组件。多个页面共用一个 HTML 时，可通过路由切换视图。

| 文件 | 职责 |
| --- | --- |
| `index.html` | HTML 壳，引入宿主资源与 `.ts` 入口 |
| `index.ts` | 创建 Vue 应用，注册组件库与路由 |
| `index.vue` | 根组件，放置页面骨架与 `<router-view>` |
| `views/*.vue` | 业务视图，使用 `<template>`、`<script setup lang="ts">` 和 `<style>` 编写 |

### HTML 壳

`src/pages/index.html`：

```html
<!doctype html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <link rel="stylesheet" href="/__aicode/theme.css">
</head>
<body>
  <div id="app"></div>
  <script src="/__aicode/aicode.js"></script>
  <script type="module" src="./index.ts"></script>
</body>
</html>
```

`/__aicode/*` 由宿主在运行时提供，不参与打包：`theme.css` 提供随 App 主题变化的 CSS 变量，`aicode.js` 注入页面桥。Vue、vue-router、组件库及业务代码均随插件打包发布。

### Vue 入口

`src/pages/index.ts`：

```ts
import { createApp } from 'vue';
import { createRouter, createWebHashHistory } from 'vue-router';
import { AicodeUI } from '@jieapi/plugin-sdk/ui';
import '@jieapi/plugin-sdk/ui.css';
import App from './index.vue';
import HelloView from './views/HelloView.vue';

// 必须使用 hash 路由：createWebHistory 的路径会被 WebView 主框架导航拦截。
const router = createRouter({
  history: createWebHashHistory(),
  routes: [{ path: '/', component: HelloView }]
});

createApp(App).use(AicodeUI).use(router).mount('#app');
```

配置页、设置页分组、顶栏菜单等多个入口可指向同一个 HTML，在根组件内通过 `aicode.context().pageId` 切换初始路由。

### 单文件组件

在视图文件（如 `src/pages/views/ConfigView.vue`）中可直接调用带类型提示的页面桥：

```vue
<template>
  <aicode-group title="问候语">
    <aicode-field label="问候语">
      <aicode-input v-model="greeting" placeholder="输入一句问候" />
    </aicode-field>
  </aicode-group>
  <aicode-button variant="primary" @click="save">保存</aicode-button>
</template>

<script setup lang="ts">
import { ref } from 'vue';

const greeting = ref('');
const status = ref('');

async function save(): Promise<void> {
  try {
    await aicode.fs.write('data://config.json', JSON.stringify({ greeting: greeting.value }));
    status.value = '已保存';
  } catch (error) {
    status.value = '保存失败：' + (error as Error).message;
  }
}
</script>
```

输出 HTML 通过相对路径引用 `assets/*.js` 和 `assets/*.css`，页面可由多个文件组成。

> 输出目录差异：独立模板输出到 `dist/pages/`；主仓库内置工具链输出到插件根目录的 `pages/`。

页面挂载位置、桥接口与返回键处理见[插件页面与宿主接口](/advanced/plugin/ui-pages)，主题变量与组件用法见[页面样式、组件与事件](/advanced/plugin/ui-components)。

## 页面类型提示

模板的 `types/env.d.ts` 已默认引入：

```ts
import '@jieapi/plugin-sdk/page';
import '@jieapi/plugin-sdk/page/vue';
```

`@jieapi/plugin-sdk/ui` 无需额外引入类型，`import` 时自动获得。

| 类型入口 | 提供内容 |
| --- | --- |
| `@jieapi/plugin-sdk/page` | `window.aicode`、全局 `aicode`，以及桥方法、返回值和事件 payload |
| `@jieapi/plugin-sdk/page/vue` | Vue `GlobalComponents` 中的 `aicode-*` 组件、props 与事件类型（含 `v-model` 更新事件） |
| `@jieapi/plugin-sdk/ui` | 组件库运行时导出：`AicodeUI`、各组件、`icons` 与 `renderMarkdown` |

类型声明仅在开发时生效，不会进入最终产物。`npm run typecheck` 使用 `tsc` 检查 `.ts` 文件；Vue SFC 仍需结合编辑器类型提示、页面构建与真机运行验证。

## 构建命令

在项目根目录执行：

| 命令 | 用途 |
| --- | --- |
| `npm run build` | 构建运行时与页面（默认压缩产物） |
| `npm run watch` | 监听源码变动并重新构建 |
| `npm run typecheck` | 执行 TypeScript 类型检查 |
| `npm run build -- --no-minify` | 生成未压缩的页面脚本，便于调试 |

> 侧载开发提示：开启「开发者侧载」后，应用会自动执行项目的 build 脚本，通常无需手动运行 `npm run watch`。本地模式下修改 `src/pages` 保存后，已打开的页面会直接生效；远程 SSH 模式下页面仍使用构建产物，修改后需等待自动构建完成并重载。

构建完成后按[开发者侧载](/advanced/plugin/quick-start#_3-开启开发者侧载)验证；开发目录与侧载目录分开时，请同步最新产物。发布文件清单与大小限制见[打包文档](/advanced/plugin/packaging)。

## 第三方依赖

- 纯 JavaScript 依赖：通过 `npm install <包名>` 安装并直接 `import`，构建时由 esbuild 打包进运行时产物。
- 原生二进制、动态 `require` 或带运行期资源的包：需保留为运行期依赖：
  - 在 `runtime.dependencies` 中声明依赖文件，写法见[依赖准备](/advanced/plugin/tools-runtime#依赖准备)。
  - 将这些包设为 esbuild 的 `external`（独立模板在 `build.mjs` 中配置；主仓库工具链会自动将已声明 `runtime.dependencies` 插件的 `package.json` `dependencies` 设为 external）。
  - 发布时保留依赖文件，用户在插件详情点击「准备依赖」后再运行。
