# 无障碍工具

`Accessibility` 工具让 AI **看见并操作整块手机屏幕**：读取当前界面的控件树、截图看画面、按文本或资源 id 点击、往输入框写文本、滑动、返回/回主页，还能启动任意已安装应用。它不限于 AiCode 自己，任何 App、系统设置页、权限弹窗都在作用范围内。

## 开启方式

无障碍服务必须由用户显式开启（Android 不允许应用自行开启）。四种方式任选：

1. **设置页开关（推荐）**：「设置 → 软件权限 → 无障碍控制」，直接打开右侧开关。有 root 时立即生效，没有 root 会自动跳到系统无障碍设置页。
2. **让 AI 开**：调用工具的 `action=enable`，逻辑与开关一致（有 root 直写系统设置，否则跳设置页）。
3. **手动开**：「设置 → 无障碍 → 已下载的服务 / 已安装的服务 → AiCode 界面控制」，打开开关。
4. **用 Root 工具**：

   ```text
   settings put secure enabled_accessibility_services com.aicode/com.aicode.feature.accessibility.AiAccessibilityService
   ```

   包名按实际安装包替换（debug 包是 `com.aicode.debug`，beta 包是 `com.aicode.beta`）。已有其它无障碍服务时要拼在冒号列表里，不要覆盖。

关闭：在「设置 → 软件权限 → 无障碍控制」关掉开关，或让 AI 调 `action=disable`（有 root 直接摘掉本组件并关掉 `accessibility_enabled`），也可以手动在系统设置里关。

## 动作一览

| action | 作用 | 主要参数 |
| --- | --- | --- |
| `status` | 服务是否已连接、活动应用包名、窗口尺寸 | — |
| `dump` | 导出当前界面节点树（含包名、类名、资源 id、文本、坐标） | `maxDepth`、`maxNodes` |
| `screenshot` | 截屏，图片直接进对话（无障碍被拒时自动回退 root / Shizuku） | — |
| `click` | 点击节点或坐标 | `text` / `viewId` / `x`+`y`、`exact` |
| `long_click` | 长按节点 | `text` / `viewId`、`durationMs` |
| `set_text` | 向输入框写入文本 | `text` / `viewId` + `value` |
| `swipe` | 两点间滑动 | `x`、`y`、`x2`、`y2`、`durationMs` |
| `scroll` | 滚动可滚动区域 | `direction`（`down` / `up`） |
| `global` | 全局动作 | `global`：`back`/`home`/`recents`/`notifications`/`quick_settings`/`power_dialog`/`lock_screen`/`screenshot` |
| `launch` | 启动应用 | `packageName` |
| `enable` / `disable` | 开/关无障碍服务 | — |

## 典型流程

```text
Accessibility(action=dump)                      → 看到界面结构和可点元素的 text / id
Accessibility(action=click, text="设置")         → 点进设置
Accessibility(action=set_text, viewId="com.android.settings:id/search", value="wifi")
Accessibility(action=global, global=back)        → 返回上一级
Accessibility(action=screenshot)                 → 截图确认结果
```

要点：

- **先 dump 再点**。猜文本容易点错；`dump` 能看到真实 `text`、`contentDescription` 和资源 id。
- `viewId` 比 `text` 稳。列表项文本会变，资源 id 不变。
- 节点不可点击时工具会自动退化为坐标点按（取节点中心），仍然失败会返回 `ACCESSIBILITY_CLICK_FAILED`。
- 自定义输入框可能拒绝 `ACTION_SET_TEXT`（返回 `ACCESSIBILITY_SET_TEXT_FAILED`），此时先 `click` 聚焦，再用 `Root` 执行 `input text 内容`。

## 截图缓存与保留策略

每次 `screenshot` 成功后，图片存成 `cacheDir/aicode-shot-<时间戳>.jpg`（PNG 源文件当场删除）。为避免无限堆积与隐私残留，做了两层处理：

- **自动保留上限**：只留最新 30 张、最多 7 天，超量或超龄的在下一次截图时自动删；
- **手动清空**：「设置 → 软件权限 → AI 截图缓存」显示当前张数，点击即全部删除。

截图可能包含验证码、密码框等敏感内容，共享屏幕或借出设备前建议先清一下。

## 安全边界

- 默认**每次调用都弹授权确认**，与 `Shizuku`、`Root` 同档；PLAN 模式下只有 `status` / `dump` / `screenshot` 放行，点击、输入、滑动、开关服务都被拦截。
- 无障碍服务本身是系统级能力：开启后 AI 能读取屏幕上的一切文本，包括聊天记录、验证码、密码框内容。只在需要时开启，用完可以 `disable` 关掉。
- 截屏内容会发给当前使用的模型（和其它图片输入一样处理），涉及敏感界面时注意。

## 常见问题

**`ACCESSIBILITY_NOT_ENABLED`**

服务没开。先 `action=enable`，或手动去系统设置开启。

**`ACCESSIBILITY_NODE_NOT_FOUND`**

按文本没找到。先 `dump` 看真实文本/资源 id，或用 `exact=false`（默认已是包含匹配）。

**`dump` 出来几乎空白**

某些自绘界面（部分游戏、Flutter/Unity 页面）不暴露节点树。这种情况只能用 `screenshot` 看图 + `click` 按坐标操作。

**截图报「截屏失败：无障碍截屏被系统拒绝」**

部分 ROM 不允许无障碍服务截屏（或需要 Android 11+）。工具会依次回退：

1. **无障碍截屏**（API 30+）：最快，无需额外权限；
2. **root**：`su -c screencap -p` 直接写进应用 cacheDir——设备已 root 且授权就能用；
3. **Shizuku**：以 shell 身份 `screencap -p` 到 `/data/local/tmp`，再用 `base64` 回传解码，需 Shizuku 已就绪。

三条都不可用时才报错。结果文本会标注图片来源（`无障碍服务` / `root screencap` / `Shizuku screencap`），排障时看这一行就知道走的哪条路。此时也可以用 `Root` 工具手动执行 `screencap`，或改用 `action=dump` 读界面文本。