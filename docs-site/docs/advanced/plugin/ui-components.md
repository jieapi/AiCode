# 页面样式、组件与事件

插件页面可使用宿主主题、Vue 组件库和文件订阅，使界面与 App 保持一致，并在数据变化时刷新。

## 主题

主题变量由宿主的 `/__aicode/theme.css` 提供，组件库样式随 `@jieapi/plugin-sdk/ui.css` 在页面入口引入：

```html
<link rel="stylesheet" href="/__aicode/theme.css">
```

```ts
import '@jieapi/plugin-sdk/ui.css';
```

可用 CSS 变量：

| 变量 | 用途 |
| --- | --- |
| `--aicode-bg` | 页面背景 |
| `--aicode-surface` | 卡片、输入框表面 |
| `--aicode-on-surface` | 正文文字 |
| `--aicode-primary` | 主色 |
| `--aicode-error` | 错误色 |
| `--aicode-success` | 成功色 |
| `--aicode-warning` | 警告色 |
| `--aicode-radius-*` | 圆角 |
| `--aicode-space-*` | 间距 |
| `--aicode-font-scale` | 字号缩放 |
| `--aicode-safe-area-bottom` | 底部系统导航栏/手势条安全区（CSS 像素；页面未铺到屏幕底部时为 `0px`） |

主题行为约定：

- **深浅色切换**：宿主直接更新变量，页面不会重新加载；请依赖 CSS 变量，不要在脚本中缓存具体颜色值。
- **临时覆盖**：`aicode.applyTheme(variables)` 可临时覆盖变量，并派发 `aicode:theme` 事件。
- **底部安全区**：全屏插件页的 WebView 铺到屏幕最底部，系统导航栏覆盖的高度由 `--aicode-safe-area-bottom` 给出（Android WebView 的 `env(safe-area-inset-bottom)` 为 `0`）。贴底元素和底部弹层用 `padding-bottom: calc(9px + var(--aicode-safe-area-bottom, env(safe-area-inset-bottom)))` 一类写法自留安全区。

### 布局

内容区需要居中并限制最大宽度时，应同时设置 `box-sizing: border-box; width: 100%; max-width: 860px; margin: 0 auto;`，使其从首次显示起即占满可用宽度。

> 若仅设置最大宽度和自动外边距，在纵向 Flex 布局中会按内容收窄，待异步数据返回后才撑开。

```css
.page {
  box-sizing: border-box;
  width: 100%;
  max-width: 860px;
  margin: 0 auto;
  padding: 16px;
}
```

## Vue 组件库

组件库随 npm 包发布，在页面入口导入并注册后，即可在单文件组件中使用 `aicode-*`：

```ts
import { createApp } from 'vue';
import { AicodeUI } from '@jieapi/plugin-sdk/ui';
import '@jieapi/plugin-sdk/ui.css';
import App from './config.vue';

createApp(App).use(AicodeUI).mount('#app');
```

组件代码与样式会随页面一起构建进产物，不依赖宿主内置的组件库。单个组件也可以在脚本中直接使用：

```ts
import { AicodeButton, renderMarkdown } from '@jieapi/plugin-sdk/ui';

const html = renderMarkdown('**加粗**');
```

`AicodeUI` 另提供 `icons`（内置 SVG 图标表）。

```vue
<template>
  <aicode-field label="描述">
    <aicode-textarea v-model="description" placeholder="输入描述" />
  </aicode-field>
</template>

<script setup lang="ts">
import { ref } from 'vue';

const description = ref('');
</script>
```

组件名与 props 的类型提示见[页面类型提示](/advanced/plugin/source-build#页面类型提示)。

### 组件索引

模板中直接写 `aicode-*` 标签（PascalCase `Aicode*` 也可）；也可以用 `import { AicodeButton } from '@jieapi/plugin-sdk/ui'` 按需导入。props 未列默认值时按组件内部默认；`v-model` 对应的就是 `modelValue` / `update:modelValue`。

| 组件（模板标签） | 主要 props | 事件 / 用途 |
| --- | --- | --- |
| `aicode-badge` | `text`、`kind` | 胶囊徽章 |
| `aicode-card` | 无；默认插槽 | 卡片容器 |
| `aicode-group` | `title`、`collapsible`、`expanded`（`v-model:expanded`） | `update:expanded`；分组卡片 |
| `aicode-row` | `title`、`subtitle`、`badge`、`badgeKind`、`icon`、`chevron`、`selectable`、`selected` | `click`；设置式列表行 |
| `aicode-field` | `label`；默认插槽 | 表单项容器 |
| `aicode-segmented` | `modelValue`、`options`（`{label, value}[]`）、`disabled` | `update:modelValue`；分段选择 |
| `aicode-button` | `variant`、`compact`、`disabled` | `click`；按钮 |
| `aicode-empty` | `text` | 空状态提示 |
| `aicode-markdown` | `text` | 渲染 Markdown |
| `aicode-icon-button` | `label`（无障碍标签与 title） | `click`；图标按钮 |
| `aicode-swipe-row` | `disabled`、`actionText` | `delete`；左滑删除行 |
| `aicode-switch` | `modelValue`、`disabled` | `update:modelValue`；开关 |
| `aicode-input` | `modelValue`、`placeholder`、`disabled`、`type` | `update:modelValue`；单行输入 |
| `aicode-textarea` | `modelValue`、`placeholder`、`disabled` | `update:modelValue`；多行输入 |
| `aicode-select` | `modelValue`、`options`（`{label, value}[]`）、`disabled` | `update:modelValue`；下拉选择 |
| `aicode-divider` | `flat` | 分割线 |
| `aicode-info-row` | `label`、`value` | 键值信息行 |
| `aicode-bottom-sheet` | `modelValue`、`title` | `update:modelValue`；底部弹层 |
| `aicode-dialog` | `modelValue`、`title`、`message`、`confirmText`、`cancelText`、`confirmDisabled` | `update:modelValue`、`confirm`、`cancel`；居中对话框 |

图标名取自 `AicodeUI.icons`（`ICONS`）；`renderMarkdown(text)` 可直接在脚本里把 Markdown 渲染为 HTML。

### 输入框

`aicode-input`、`aicode-textarea` 的外观与 App 输入框一致，包括圆角、描边、文字间距、深浅色、聚焦和禁用状态。

- 每个 `aicode-field` 放置一个输入组件；
- 空值且未聚焦时，标签显示在框内；聚焦或有内容时标签浮到边框处，提示文字在标签浮起后显示；
- 点击标签也可聚焦输入框；
- `disabled` 时底色保持不变，文字与边框变淡；
- `type="password"` 时默认隐藏内容，右侧自动显示明文/隐藏切换按钮；切换仅改变显示方式，保留原内容和光标位置；禁用时切换按钮同样禁用。

### 对话框

`aicode-dialog` 对齐 App 的居中对话框：标题、内容和底部文字按钮分区排列，取消在左、确认在右。

文字确认：

```html
<aicode-dialog v-model="confirmOpen" title="确认操作"
  message="确定继续执行吗？" @confirm="runAction"></aicode-dialog>
```

输入表单：

```html
<aicode-dialog v-model="editOpen" title="修改名称" confirm-text="保存"
  :confirm-disabled="!name.trim()" @confirm="saveName">
  <aicode-field label="名称">
    <aicode-input v-model="name" placeholder="输入名称"></aicode-input>
  </aicode-field>
</aicode-dialog>
```

- 文字确认通过 `message` 显示说明；
- 输入弹窗将输入组件放入默认插槽，输入框底色透出弹窗颜色；
- 内容过长时仅滚动内容区，底部按钮保持可见；
- `confirm-disabled` 为 `true` 时不可确认；
- 确认将触发 `confirm` 并关闭；取消按钮、遮罩、返回键或 Escape 将触发 `cancel` 并关闭；
- 输入值由页面的 `v-model` 管理，取消时是否恢复原值由页面决定。

`aicode-bottom-sheet` 用于底部弹窗内容，窄屏从底部展开，宽屏居中。简单输入和文字确认应直接使用 `aicode-dialog`。

### 自定义全屏弹层

页面自行绘制的全屏弹层，应在打开和关闭时成对调用 `aicode.ui.setOverlay`，由宿主在全局背景图上按矩形挖孔：

```js
const rect = element.getBoundingClientRect();
await aicode.ui.setOverlay(true, {
  left: rect.left,
  top: rect.top,
  width: rect.width,
  height: rect.height,
  topRadius: 16,
  bottomRadius: 16,
  coversBottom: false
});

// 关闭时
await aicode.ui.setOverlay(false);
```

> `AicodeBottomSheet`、`AicodeDialog` 打开时会自动上报弹层矩形并调用 `setOverlay(true, rect)`，关闭后恢复。页面自行绘制的弹层不应依赖这两个组件的行为。

## 插件事件

插件进程用 SDK 主动推送事件：

```ts
import { emit } from '@jieapi/plugin-sdk';

emit('records.changed', {count: 4});
```

页面侧：

```js
const off = aicode.events.on((event) => {
  if (event.name === 'records.changed') {
    console.log(event.payload);
    refreshRecords();
  }
});
```

- 事件仅发送给同一插件、当前已加载的页面；
- 无页面时丢弃，不排队；
- 不跨插件转发，也不会注入会话或触发新的 AI 推理；
- 页面关闭或宿主销毁时应调用 `off()`。

适用于事件推送的场景：进程后台任务完成、定时器状态、浮层交互结果。

## 文件订阅

所有插件 HTML 页面均可订阅其读取的文件来源，无需增加运行时或声明 hook。订阅仅通知「数据可能发生变化」，由页面决定重读哪些内容；宿主不会重载 WebView。

```js
const stopWatching = await aicode.fs.watch('data://records', {recursive: false}, (change) => {
  if (change.error) {
    console.error(change.error.code, change.error.message);
    return;
  }
  refreshRecords();
});

const stopLifecycle = aicode.events.on((event) => {
  if (event.name === 'ui.lifecycle' && event.payload.visible) {
    refreshRecords();
  }
});

await refreshRecords();

// 页面应用卸载时应清理；暂时退出页面时由宿主自动暂停监听。
await stopWatching();
stopLifecycle();
```

订阅规则：

- **订阅与取消**：`watch(path, options?, handler)` 返回 Promise，解析为取消订阅函数；取消函数返回 Promise，可重复调用。也支持 `watch(path, handler)`。
- **路径**：路径是当前执行环境的真实绝对路径，`data://` 映射到插件自己的数据目录；本地与 SSH 模式的路径规则见[文件](/advanced/plugin/ui-pages#文件)。
- **递归**：`recursive` 默认为 `false`；未创建的路径按目录等待；如需监听尚未创建的文件，应订阅其父目录。
- **回调**：收到 `{subscriptionId, path, contextKey, changes: [{path, kind}], truncated}`，`kind` 为 `created`、`modified` 或 `deleted`；路径始终按插件传入时的形式回传，不包含宿主私有目录。
- **校准通知**：首次远端扫描成功时也会收到一次 `changes: []` 的校准通知，不应仅在明细非空时刷新。
- **截断与错误**：`truncated` 为 `true` 时应重新读取整个订阅范围；`error` 存在时表示订阅出现错误，不应据此清空已有数据。
- **本地监听**：复用文件系统通知，默认约 300ms 合并一批，另有约 2 秒的文件快照检查兜底。
- **SSH 监听**：SSH 的工作区和配置目录使用约 2 秒的按需远端快照检查；同一远端工作区内的多个订阅共享工作区根的一次轮询，再按各自子路径过滤事件，以修改时间和大小判断变化；同一时间精度内、大小也相同的连续改写可能无法区分，重新显示页面时应再次校准。
- **生命周期**：页面可见时监听，离开页面或 App 退到后台时暂停，回到页面时恢复；工作区、执行模式或 SSH 服务器变化时重建。
- **数量与范围**：每个页面最多 16 个订阅，应选择必要的小范围，避免递归监听整个工作区；文件订阅同样受范围限制：不能递归订阅整个文件系统、home 或 `~/.aicode` 根，避免一次扫描整棵树。

> 文件订阅仅覆盖指定文件来源，不会自动推断数据库、HTTP API 或其他插件数据的变化。这类数据仍由插件进程通过 `plugin.event` 主动推送，或在页面显示时自行校准。

## 页面生命周期

`ui.lifecycle` 的 payload 为 `{visible, reason, contextKey}`，`reason` 为：

| 值 | 含义 |
| --- | --- |
| `shown` | 页面首次显示 |
| `resumed` | 从后台或隐藏状态回到前台 |
| `hidden` | 页面被隐藏或 App 退到后台 |
| `contextChanged` | 工作区、执行模式或 SSH 服务器变化 |

> 首次加载仍需主动获取数据，不应仅依赖一次 Vue `mounted`；重新显示、回到前台和上下文切换用于校准缓存。

## 运行事件

页面启动 AI 轮次后，会额外收到宿主的 `chat.run.started` 与 `chat.run.finished` 事件：

```js
aicode.events.on((event) => {
  if (event.name === 'chat.run.finished') {
    console.log(event.payload.sessionId, event.payload.status, event.payload.error);
  }
});
```

`status` 为 `running` / `success` / `error` / `cancelled`；这些事件只说明轮次状态，正文仍通过 `aicode.chat.listMessages` 读取。

可见页面也能监听 `chat.messages.changed`：

- 当前工作区某会话有新消息落库时发出，payload 只有 `sessionId`；可用它触发增量读取，不需要定时轮询。
- 工作区、前后台、会话新建/选中/删除/回退、模型、模式、消息编辑/删除与审批事件同样通过 `events.on` 接收，字段见[生命周期 Hooks](/advanced/plugin/hooks#事件内容)。
- 页面首次打开或恢复时仍应主动读取当前状态。

异步刷新时需要核对上下文：

- **上下文信息**：`aicode.context()` 返回当前 `contextKey` 与 `visible`。
- **请求校验**：文件方法可在最后一个 `options` 参数传入 `{contextKey}`；上下文已变时请求返回 `STALE_CONTEXT`（详见[文件](/advanced/plugin/ui-pages#文件)）。
- **刷新结果**：异步刷新结果应在页面侧核对上下文，不要直接覆盖正在编辑的输入。

```js
let loading = false;

async function refreshRecords() {
  if (loading) return;
  loading = true;
  try {
    const ctx = await aicode.context();
    const result = await aicode.fs.read('data://records.json', {contextKey: ctx.contextKey});
    const current = await aicode.context();
    if (!current.visible || current.contextKey !== ctx.contextKey) return;
    render(JSON.parse(result.content));
  } catch (error) {
    if (error.code === 'STALE_CONTEXT') return;
    console.error(error.code, error.message);
  } finally {
    loading = false;
  }
}
```

页面桥、文件读写和安全边界统一见[插件页面与宿主接口](/advanced/plugin/ui-pages)。
