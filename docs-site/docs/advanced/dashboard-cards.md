# 自定义面板 (DIY Dashboard) 与 Adaptive Cards 设计规范指南

自定义面板（DIY Dashboard）位于聊天输入框上方，用来常驻显示余额、配额、Token 用量等状态。本篇定义的是它支持的 **Adaptive Cards 声明式微模板规范**：AI 助手与开发者可以依据此规范编写面板脚本（Python / Node / Shell），向标准输出打印结构化卡片 JSON，从而完全自定义面板在收起态（Compact）与展开态（Expanded）下的排版、配色、进度条、指标卡片及明细信息。

## 快速上手

1. **放脚本**：把脚本放进统一脚本目录 `~/.aicode/scripts/`（本地与远程的实际位置见 [1.1 默认存放路径](#_1-1-默认存放路径)）；其他位置可按 [1.3 路径解析规则](#_1-3-路径解析规则) 填写。
2. **写输出**：脚本向**标准输出 (stdout)** 打印根结构为 `AdaptiveCard` 的 JSON；`compact` 管收起态，`body` 管展开态（根结构见 [4. 根结构定义 (Root Card Schema)](#_4-根结构定义-root-card-schema)，可用组件见 [5. 组件与容器全集规范 (Elements Reference)](#_5-组件与容器全集规范-elements-reference)）。
3. **配路径**：在供应商设置项「面板脚本」中填写脚本路径。
4. **看效果**：回到聊天页，点击输入框上方的面板可展开或收起；面板会在模型请求返回、进入会话等时机自动刷新（刷新时机见 [2. 脚本运行环境与注入的环境变量](#_2-脚本运行环境与注入的环境变量) 与 [3. 设计理念与架构原则](#_3-设计理念与架构原则)）。

::: tip 面板如何显示
面板没有固定标题：收起态显示卡片 `compact`（缺省时宿主会自动生成，见 [根字段属性说明](#根字段属性说明)），展开后这一行仍然保留、充当标题行，`body` 在它下方展开，全部由卡片自己排版。

展开正文最多占聊天区域可用高度的约 40%；内容较长时，在正文内上下滑动即可查看全部内容，输入框仍保留在面板下方。短面板按实际内容高度显示，无需在脚本中截断明细列表。
:::

---

## 1. 脚本存放路径与管理方式

### 1.1 默认存放路径

**统一脚本目录**：`~/.aicode/scripts/`。放在这里的脚本，在「面板脚本」里可直接填纯文件名。

::: details 本地模式与远程模式的实际位置
- **本地模式**：容器内 `/root/.aicode/scripts/`，映射至宿主 App 数据目录，容器升级重装时保留。
- **远程模式**：服务器用户 home 下的 `~/.aicode/scripts/`，以远端为准，读写都在远端。
:::

### 1.2 脚本编写与语言支持

脚本只需将标准 JSON 结果输出到**标准输出 (stdout)**。宿主按后缀选择执行方式：

| 脚本类型 | 后缀 | 执行方式 |
| :--- | :--- | :--- |
| Python 脚本 | `.py` | 底层自动调用 `python3 <script_path>` 执行 |
| Node.js 脚本 | `.js` | 底层自动调用 `node <script_path>` 执行 |
| Shell 脚本 | `.sh` / `.bash` | 底层自动调用 `bash <script_path>` 执行 |
| 二进制 / 可执行脚本 | - | 如果具备可执行权限（`chmod +x`），底层直接执行 |

### 1.3 路径解析规则

在供应商设置项「面板脚本」中，支持以下几种路径填写方式：

| 填写方式 | 示例 | 解析规则 |
| :--- | :--- | :--- |
| **纯文件名**（推荐） | `demo_balance.py` | 自动在 `~/.aicode/scripts/` 目录下查找 |
| **相对路径** | `scripts/my_panel.py` 或 `.aicode/scripts/my_panel.py` | 自动从 `~/.aicode/` 展开 |
| **波浪号路径** | `~/.aicode/scripts/my_panel.py` 或 `~/my_script.py` | 自动展开为当前执行环境的 home（本地容器为 `/root`，远程为服务器用户 home） |
| **容器内绝对路径** | `/root/workspace/scripts/quota.py` | - |

---

## 2. 脚本运行环境与注入的环境变量

执行面板脚本时，AiCode 会自动注入以下环境变量，供脚本自由消费并构建动态面板：

### Token 类变量

::: tip 先分清两个口径
- **输入 Token 含缓存**：`LAST_INPUT_TOKENS` 和 `TOTAL_INPUT_TOKENS` 均为 API 返回的**总输入 Token**（即 `input_tokens` / `prompt_tokens` / `promptTokenCount`），**已包含缓存命中部分**。`LAST_CACHED_TOKENS` 是其中命中服务端缓存的部分（子集）。因此，纯新增输入 = `LAST_INPUT_TOKENS` - `LAST_CACHED_TOKENS`。
- **模型变量跟当前渠道取**：下表 `AICODE_MODEL_*` 系列都跟着**当前渠道**取——你在供应商 → 模型里给该模型填的自定义窗口、单价与能力开关会直接生效，没填的才回退自动识别结果。
:::

| 环境变量名 | 示例值 | 说明 |
| :--- | :--- | :--- |
| `AICODE_MODEL` | `claude-3-7-sonnet` | 当前选中的生效模型名称 |
| `AICODE_SESSION_ID` | `sess_98a7bc21` | 当前会话 ID |
| `AICODE_LAST_INPUT_TOKENS` | `1420` | 最近一次单次 LLM 请求的输入 Token（API 返回的总输入，**含缓存命中**） |
| `AICODE_LAST_OUTPUT_TOKENS` | `365` | 最近一次单次 LLM 请求生成的输出 Token |
| `AICODE_LAST_CACHED_TOKENS` | `1024` | 最近一次请求中命中服务端缓存的部分（如 OpenAI `cached_tokens` / Anthropic `cache_read_input_tokens`）。是 `LAST_INPUT_TOKENS` 的子集，取不到时为 0 |
| `AICODE_TOTAL_INPUT_TOKENS` | `28540` | 当前会话累计的输入 Token（API 返回的总输入，**含缓存命中**） |
| `AICODE_TOTAL_OUTPUT_TOKENS` | `5420` | 当前会话累计生成的输出 Token |
| `AICODE_TOTAL_CACHED_TOKENS` | `102400` | 当前会话全部模型调用的缓存读取总量（来自调用记录，未归属会话的调用不计） |
| `AICODE_CALL_COUNT` | `45` | 当前会话的模型调用次数 |
| `AICODE_MODEL_DURATION_MS` | `335600` | 当前会话成功调用的耗时之和（毫秒） |
| `AICODE_AVG_TTFB_MS` | `16000` | 首 token 平均耗时（毫秒），取不到时为 0 |
| `AICODE_OUTPUT_TPS` | `1279` | 输出速度（生成 token / 秒），按成功调用估算 |
| `AICODE_CONTEXT_USED_TOKENS` | `754342` | 当前上下文已用 Token（实测或估算），取不到时为 0 |
| `AICODE_CONTEXT_LIMIT_TOKENS` | `922000` | 当前上下文上限 Token，取不到时为 0 |
| `AICODE_USER_TURN_COUNT` | `3` | 当前会话的用户消息数（轮数） |
| `AICODE_MODEL_CONTEXT_TOKENS` | `200000` | 当前模型的上下文窗口大小（Token）。若模型元数据未获取到则为 0 |
| `AICODE_MODEL_MAX_INPUT_TOKENS` | `200000` | 模型最大输入 Token 限制。未获取到则为 0 |
| `AICODE_MODEL_MAX_OUTPUT_TOKENS` | `8192` | 模型最大输出 Token 限制。未获取到则为 0 |
| `AICODE_MODEL_INPUT_COST_USD_PER_M` | `3.0` | 模型输入单价（美元 / 百万 Token）。未获取到则为 0 |
| `AICODE_MODEL_OUTPUT_COST_USD_PER_M` | `15.0` | 模型输出单价（美元 / 百万 Token）。未获取到则为 0 |
| `AICODE_MODEL_CACHE_READ_COST_USD_PER_M` | `0.3` | 模型缓存读取单价（美元 / 百万 Token）。未获取到则为 0 |
| `AICODE_MODEL_SUPPORTS_TOOLS` | `true` | 模型是否支持工具调用（`true` / `false`） |
| `AICODE_MODEL_SUPPORTS_VISION` | `false` | 模型是否支持图片输入（`true` / `false`） |
| `AICODE_MODEL_SUPPORTS_REASONING` | `true` | 模型是否支持思考/推理模式（`true` / `false`） |
| `AICODE_MESSAGE_COUNT` | `12` | 当前会话的消息总数（含用户和助手消息） |

### 会话状态变量

| 环境变量名 | 示例值 | 说明 |
| :--- | :--- | :--- |
| `AICODE_AGENT_STATE` | `streaming` | 当前 Agent 工作状态：`idle`（空闲）/ `loading`（加载中）/ `streaming`（流式输出中）/ `result`（完成）/ `error`（出错） |
| `AICODE_SESSION_MODE` | `build` | 当前会话模式：`build`（构建）/ `plan`（计划）/ `auto`（自动） |
| `AICODE_REASONING_EFFORT` | `high` | 当前思考强度档位：`none` / `minimal` / `low` / `medium` / `high` / `xhigh` / `max` |
| `AICODE_REFRESH_REASON` | `llm` | 本次面板刷新的触发原因：`session`（进入/切换会话，数据就绪后触发）、`llm`（LLM 请求返回后自动刷新）、`done`（AI 一轮任务完成后自动刷新，此时 `AICODE_AGENT_STATE` 为最终状态）、`manual`（手动点击刷新/错误重试）、`button`（卡片内刷新按钮触发） |

### 工作区变量

| 环境变量名 | 示例值 | 说明 |
| :--- | :--- | :--- |
| `AICODE_WORKSPACE` | `/root/workspace` | 当前工作区在容器内的根路径，恒为 `~/workspace`（展开为 `/root/workspace`）；宿主真实路径不会传给脚本 |
| `AICODE_WORKSPACE_NAME` | `my-app` | 工作区目录名 |

### 供应商变量

| 环境变量名 | 示例值 | 说明 |
| :--- | :--- | :--- |
| `AICODE_PROVIDER_NAME` | `OpenAI API` | 供应商名称 |
| `AICODE_PROVIDER_TYPE` | `OPENAI` | 上游格式（OPENAI / ANTHROPIC / GEMINI） |
| `AICODE_PROVIDER_API_KEY` | `sk-...` | 供应商 API Key |
| `AICODE_PROVIDER_BASE_URL` | `https://api.openai.com/` | 当前 Key 使用的 Base URL（该 Key 配了自定义地址时用它，否则用供应商 Base URL） |

#### 自定义脚本参数（面板 / DIY 脚本）

在「供应商编辑 → 面板 (DIY)」中可配置任意数量的自定义脚本参数（Key-Value）。执行面板脚本时，每个参数会以 `AICODE_KEY_<KEY>` 的形式注入脚本环境变量：

- **KEY 规整**：KEY 会规整为**大写**，仅保留字母、数字与下划线，例如 `ACCOUNT_ID` → `AICODE_KEY_ACCOUNT_ID`；
- **同名冲突**：同名键不区分大小写，冲突时以后添加的为准；
- **值占位符**：参数值支持引用当前供应商的配置占位符，避免敏感信息（如 API Key）重复填写。

参数值可用的占位符：

::: v-pre
| 占位符 | 说明 |
| :--- | :--- |
| {{PROVIDER_API_KEY}} | 当前生效的 API Key |
| {{PROVIDER_ID}} | 供应商记录 ID |
| {{PROVIDER_NAME}} | 供应商名称 |
| {{PROVIDER_TYPE}} | 上游格式（OPENAI / ANTHROPIC / GEMINI） |
| {{BASE_URL}} | 当前 Key 使用的 Base URL（含该 Key 的自定义地址覆盖） |
| {{DEFAULT_MODEL}} | 默认模型 |
| {{SELECTED_MODEL}} | 当前选中的模型 |
| {{MODEL}} | 实际生效的模型（优先选中，其次默认） |
:::

示例：配置参数 KEY=ACCOUNT_ID、VALUE=<span v-pre>{{PROVIDER_API_KEY}}</span>，脚本中将注入
AICODE_KEY_ACCOUNT_ID=<当前 API Key>。

---

## 3. 设计理念与架构原则

以下为面板的渲染与刷新机制，编写脚本时按需查阅。

::: details 设计原则与刷新机制
- **声明式描述 (Declarative UI)**：脚本仅负责通过标准输出吐出 JSON 描述树，不侵入 Android 原生绘制代码。
- **纯原生 Compose 渲染**：由原生 Jetpack Compose 组件树进行解析与绘制，保持流畅的展开/折叠动效。
- **自动主题适配**：所有语义化颜色（如 `Good`, `Warning`, `Attention`, `Accent`, `Subtle`）会自动跟随 App 的明亮/暗黑主题智能变色，无需硬编码多套主题。
- **双态支持 (Dual-State Architecture)**：
  - **收起态 (Compact View)**：位于输入框上方的紧凑单行条目（高度约 28dp~34dp），用于常驻展示核心余量或状态。
  - **展开态 (Expanded View)**：点击展开后的丰富卡片面板（自适应高度），支持多列网格、明细账单、大字指标块及操作按钮。
- **事件驱动的实时刷新机制**：
  - **每次 LLM 请求返回时即时刷新**：在 Agent 工作流中，每一次单次 API 请求完成（获得最新 input/output Tokens 时），App 会自动带上最新上下文重新执行脚本并刷新面板；
  - **进入页面与手动刷新**：首次进入会话、在设置中修改脚本、或点击面板刷新按钮均会即时触发刷新。
:::

---

## 4. 根结构定义 (Root Card Schema)

面板脚本的标准输出应输出如下根结构：

```json
{
  "type": "AdaptiveCard",
  "version": "1.5",
  "compact": {
    "type": "Row",
    "items": [ ... ]
  },
  "body": [ ... ]
}
```

### 根字段属性说明

| 字段 | 类型 | 必填 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- | :--- |
| `type` | String | 是 | - | 固定为 `"AdaptiveCard"` |
| `version` | String | 否 | `"1.5"` | 规范版本号，推荐 `"1.5"` |
| `compact` | Container | 否 | `null` | **收起态**内容定义（单行紧凑容器）。若缺省，系统将自动从 `body` 提取前 2~3 个主要指标智能生成 |
| `gap` | Number | 否 | `8` | 展开态 `body` 顶层元素之间的纵向间距（dp） |
| `body` | Array | 是 | `[]` | **展开态**卡片主体容器与组件树列表。按钮等交互元素也需放在 `body` 中（见下方 `ActionButton`） |

---

## 5. 组件与容器全集规范 (Elements Reference)

### 5.1 容器与排版类组件

::: tip 通用属性：隐藏任意元素
所有组件均可传 `"visible": false`（或标准写法 `"isVisible": false`）隐藏该元素，解析时直接跳过不渲染。适合根据环境变量动态控制显隐。
:::

#### `ColumnSet`（多列网格容器）
将子元素按横向多列并排排布，是构建多周期指标、左右对比卡片的核心容器。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"ColumnSet"` | - |
  | `columns` | Array<Column\> | `[]` | 包含的列对象列表 |
  | `spacing` | String / Number | `"Medium"` | 列间距枚举或数字（如 `8`、`"10dp"`） |
  | `gap` | Number / String | `null` | 列与列之间的精确间距（如 `8`、`"12dp"`，优先级高于 `spacing`） |
  | `padding` | Number / Array / Object | `null` | 容器内边距（如 `8`、`[4, 8]` 或 `{ "top": 4, "right": 8 }`） |
  | `margin` | Number / Array / Object | `null` | 容器外边距 |
  | `minHeight` | Number / String | `null` | 最小高度约束（如 `48`、`"48dp"`） |
  | `horizontalAlignment` | String | `"Left"` | 水平对齐：`"Left"`, `"Center"`, `"Right"` |
  | `verticalContentAlignment` | String | `"Top"` | 各列的纵向对齐：`"Top"`, `"Center"`, `"Bottom"` |

#### `Column`（单个列）
`ColumnSet` 的子元素，内部垂直堆叠各个内容组件。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Column"` | - |
  | `width` | String / Number | `"stretch"` | 宽度模式：<br>• `"auto"`：根据内容自适应最小宽度<br>• `"stretch"`：均分剩余可用空间<br>• `"1"`, `"2"`, `"3"` 等数字：弹性权重比例<br>• `"50px"`, `"50dp"`：固定宽度 |
  | `separator` | Boolean | `false` | 为 `true` 时与前一列之间显示垂直细分割线 |
  | `spacing` | String | `"None"` | 列内子元素纵向间距枚举：`"None"`, `"Small"`, `"Medium"`, `"Large"` |
  | `gap` | Number / String | `null` | 列内子元素精确纵向间距（如 `4`、`"6dp"`，优先级高于 `spacing`） |
  | `padding` | Number / Array / Object | `null` | 列内边距（如 `4`、`[2, 4]` 等） |
  | `minHeight` / `maxHeight` | Number / String | `null` | 最小/最大高度约束 |
  | `minWidth` / `maxWidth` | Number / String | `null` | 最小/最大宽度约束 |
  | `verticalContentAlignment` | String | `"Top"` | 列内纵向对齐：`"Top"`, `"Center"`, `"Bottom"` |
  | `items` | Array<Element\> | `[]` | 列内垂直排列的组件列表 |

#### `Container`（通用块级容器）
用于将若干元素打包成一个独立的卡片、高亮区块或分组背景。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Container"` | - |
  | `style` | String | `"Default"` | 容器风格：`"Default"`, `"Subtle"`, `"Emphasis"`, `"Good"`, `"Warning"`, `"Attention"`, `"Accent"` |
  | `bleed` | Boolean | `false` | 是否扩展至父容器边缘 |
  | `spacing` | String / Number | `"None"` | 容器与上方元素的间距 |
  | `gap` | Number / String | `null` | 容器内子元素的纵向间隔（如 `6`、`"8dp"`） |
  | `padding` | Number / Array / Object | `null` | 容器内边距 |
  | `margin` | Number / Array / Object | `null` | 容器外边距 |
  | `cornerRadius` | Number / String | `null` | 自定义背景和边框圆角半径（如 `8`、`"8dp"`） |
  | `border` | Boolean / String | `true` | 边框：`false` 不描边；颜色字符串（语义色或 Hex）覆盖样式默认的边框色；缺省按样式绘制 |
  | `minHeight` / `maxHeight` | Number / String | `null` | 容器高度约束 |
  | `minWidth` / `maxWidth` | Number / String | `null` | 容器宽度约束 |
  | `items` | Array<Element\> | `[]` | 容器内的子组件树 |

#### `Row`（单行水平排列）
用于将多个小元素（如标签 + 状态点 + 文字）在同一行紧凑横向排布，常用于 `compact` 收起态。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Row"` | - |
  | `spacing` | String / Number | `"Small"` | 行内子元素间距枚举或数值 |
  | `gap` | Number / String | `null` | 子元素间精确间距（如 `4`、`"6dp"`） |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |
  | `verticalAlignment` | String | `"Center"` | 纵向对齐方式：`"Top"`, `"Center"`, `"Bottom"` |
  | `items` | Array<Element\> | `[]` | 水平排列的子元素列表 |

::: tip Row 子元素宽度
- **默认宽度**：未声明 `weight` / `flex` 的子元素一律按内容宽度排布（文本可在剩余宽度内换行，容器不撑满），`Column` / `ColumnSet` 缺省占一份剩余宽度。
- **按比例分享**：要按比例分享剩余宽度，给子元素传数值 `"weight": 2` 或 `"flex": 2`；`TextBlock` 的 `weight` 是字重字符串，所以需要加粗又要弹性时用 `flex`。
- **对齐与推到行末**：设了 `horizontalAlignment` 为 `Right` / `Center` 的 TextBlock 会参与剩余宽度分配（与 weight 子元素平分）；要把文字推到行末，给它前面的元素设 `flex: 1`（或用 `Spacer` 占位），不要只依赖 `horizontalAlignment` 为 `Right`。
:::

#### `Spacer`（空白占位）
显式插入空白间距，用于在 Row / Column / Container 中精确控制元素间距。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Spacer"` | - |
  | `height` | Number / String | `null` | 固定高度（dp），在 Column / Container 中生效 |
  | `width` | Number / String | `null` | 固定宽度（dp），在 Row 中生效 |

> 两者均缺省时默认占 `Small` 高度。如需在 Row 中弹性占位，请使用 Row 子元素的 `flex` 属性，或 `{ "type": "Spacer", "flex": 1 }`。

#### `FlowRow`（自动换行流式布局）
子元素横向排列并自动换行，适合 Badge 群、标签列表等数量不固定的场景。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"FlowRow"` | - |
  | `items` | Array<Element\> | `[]` | 子元素列表 |
  | `gap` | Number / String | `null` | 水平间距（dp） |
  | `verticalGap` | Number / String | `null` | 换行后的垂直间距（dp） |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |
  | `minHeight` / `maxHeight` | Number / String | `null` | 高度约束 |

#### `ScrollRow`（横向滚动容器）
子元素横向排列且可滑动滚动，适合内容超出屏宽时使用。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"ScrollRow"` | - |
  | `items` | Array<Element\> | `[]` | 子元素列表 |
  | `gap` | Number / String | `null` | 子元素间距（dp） |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |
  | `minHeight` / `maxHeight` | Number / String | `null` | 高度约束 |

#### `TabSet`（标签页容器）
在有限空间内通过 Tab 切换展示多组内容，适合将余量、Token、费用等信息分页展示。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"TabSet"` | - |
  | `tabs` | Array<Tab\> | `[]` | 标签页数组 |
  | `tabPosition` | String | `"top"` | 标签栏位置：`"top"`（上方）/ `"bottom"`（下方） |
  | `tabStyle` | String | `"primary"` | 标签栏样式：`"primary"`（Material 指示条）/ `"pills"`（胶囊按钮） |
  | `indicatorColor` | String | `null` | 选中态强调色（语义色或 Hex），影响指示条/胶囊/选中文字 |
  | `tabBackgroundColor` | String | `null` | 标签栏背景色（语义色或 Hex） |
  | `tabContentColor` | String | `null` | 未选中标签的文字颜色（语义色或 Hex） |
  | `cornerRadius` | Number / String | `null` | `pills` 样式下胶囊的圆角半径（dp） |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |

- **Tab 子元素属性**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Tab"` | - |
  | `label` | String | `""` | 标签页标题文本 |
  | `icon` | String | `null` | 标签页图标名称（如 `"external-link"`、`"copy"`、`"help"`） |
  | `badge` | String | `null` | 标签右上角小徽章文本（如 `"3"`、`"!"`） |
  | `color` | String | `null` | 该标签选中时的强调色（语义色或 Hex，优先于 TabSet 的 `indicatorColor`） |
  | `items` | Array<Element\> | `[]` | 该标签页下的子组件列表 |

> **收起态行为**：compact 态下 TabSet 不渲染 Tab 栏，只展示第一个 Tab 的内容。

---

### 5.2 核心展示组件

#### `TextBlock`（文本块）
最基础也是最常用的文本排版组件。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"TextBlock"` | - |
  | `text` | String | `""` | 文本内容（支持加粗 `**text**` 与行内代码 \`code\` 等轻量语法） |
  | `size` | String / Number | `"Default"` | 字号：<br>• 语义档位：`"Micro"`(10sp), `"Small"`(12sp), `"Default"`(14sp), `"Medium"`(16sp), `"Large"`(18sp), `"ExtraLarge"`(22sp)<br>• 任意数值：支持直接传入 `15`、`24` 或 `"24sp"` |
  | `lineHeight` | Number / String | `null` | 行高：支持 `20`、`"20sp"`，方便多行排版或与图标垂直居中 |
  | `weight` | String | `"Default"` | 字重：`"Lighter"` (细), `"Default"` (常规), `"Bolder"` (加粗) |
  | `color` | String | `"Default"` | 文字颜色：语义色或 `#10B981` 等 Hex 颜色 |
  | `isSubtle` | Boolean | `false` | 为 `true` 时自动降低透明度，呈现次要文字灰度效果 |
  | `maxLines` | Int | `null` | 最大行数限制，超出自动显示省略号（`...`） |
  | `strike` | Boolean | `false` | 删除线 |
  | `horizontalAlignment` | String | `"Left"` | 对齐：`"Left"`, `"Center"`, `"Right"`, `"Justify"` |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |

#### `ProgressBar`（进度条）
直观展示配额使用率、时间倒计时或 Token 消耗进度。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"ProgressBar"` | - |
  | `value` | Float / Int | `0` | 当前百分比数值（`0` ~ `100`）。支持浮点数如 `82.5` |
  | `color` | String | `"Accent"` | 进度条高亮条填充色（语义色或 Hex 自定义颜色） |
  | `trackColor` | String | `null` | 进度条底部背景轨道颜色。默认自动使用半透明灰色 |
  | `height` | Int / String | `6` | 进度条粗细（dp），收起态建议 `3`~`4`，展开态建议 `6`~`8` |
  | `animated` | Boolean | `true` | 是否在数值变动时播放平滑过渡动画 |
  | `cornerRadius` | Int / String | `null` | 轨道圆角半径（dp），缺省为全圆胶囊（`CircleShape`） |
  | `showPercent` | Boolean | `false` | 是否在进度条轨道内居中显示百分比数值 |
  | `text` | String | `null` | 在进度条轨道内居中显示的自定义文本（如 `"已用 80%"`） |
  | `textColor` | String | `null` | 轨道内嵌文本颜色（默认自适应底色） |

#### `Metric`（指标数值卡片 / StatBlock）
专为面板设计的大字数据组件，内置规范的「标题 + 大字主数值 + 变化/单位 + 副文本」组合。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Metric"` | - |
  | `label` | String | `""` | 上方小标签标题（如 `"5h 余量"`, `"当前余额"`） |
  | `value` | String | `""` | 中间核心大字（如 `"$12.45"`, `"80%"`） |
  | `unit` | String | `""` | 紧随数值的小单位/后缀（如 `"CNY"`, `"Tokens"`, `"/ 5h"`） |
  | `subText` | String | `""` | 底部副文本（如 `"≈ ¥89.32"`, `"今日消耗 $0.83"`） |
  | `percent` | Float | `null` | 若传入百分比，会在数值下方自动附带圆角进度条 |
  | `color` | String | `"Default"` | 主题色（影响数值与进度条高亮） |
  | `trend` | String | `null` | 趋势标记：`"Up"` (▲ 绿色), `"Down"` (▼ 红色), `"Neutral"` |

#### `Badge` / `Tag`（胶囊徽章）
用于展示状态标签（如 `"按量计费"`, `"企业版"`, `"额度充足"`, `"即将重置"`）。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Badge"` | - |
  | `text` | String | `""` | 徽章内的短文本 |
  | `style` | String | `"Default"` | 风格：`"Good"` (浅绿底绿字), `"Warning"` (浅黄底黄字), `"Attention"` (浅红底红字), `"Accent"` (浅蓝底蓝字), `"Subtle"` (灰底黑字) |
  | `icon` | String | `null` | 徽章前置小图标名称 |
  | `size` | Number | `11` | 文字与图标字号（sp） |
  | `border` | Boolean | `true` | `false` 不描边，只有底色 |

#### `StatusDot`（状态呼吸小圆点）
极简的状态指示圆点，常用于收起态中快速指示连通性与余额健康度。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"StatusDot"` | - |
  | `color` | String | `"Good"` | 圆点颜色（`"Good"`, `"Warning"`, `"Attention"`, 或 Hex） |
  | `size` | Int | `6` | 圆点直径（dp，默认 6dp） |

#### `FactSet`（键值对明细列表）
用于整齐展示多项细则数据（如重置时间、RPM/TPM 限额、账单明细）。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"FactSet"` | - |
  | `facts` | Array<Fact\> | `[]` | 键值对数组，每项为 `{ "title": "标题", "value": "内容" }` |
  | `size` | Number | `12` | 标题与数值的字号（sp），如 `13`、`14` |
  | `gap` | Number | `4` | 行与行之间的间距（dp） |

#### `Image`（图标元素）
渲染矢量图标，两种来源任选其一：

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Image"` | - |
  | `icon` | String | `null` | 内置图标名，取 App 自带的 Feather 图标全集（286 个，如 `external-link`、`copy`、`help-circle`、`clock`、`database`、`bar-chart-2`、`activity`、`trash`、`store`、`terminal`）。不区分大小写、下划线与连字符，`BarChart2`、`barChart` 与 `bar-chart-2` 等价 |
  | `path` | String | `null` | 自定义图标：SVG path 的 `d` 字符串，按 `viewBox` 等比缩放后用 `color` 填充，适合插件自带 logo |
  | `viewBox` | Number / String | `24` | `path` 的视口，正方形传边长，非正方形传 `"0 0 48 32"` |
  | `size` | Int | `16` | 图标边长（dp）；非正方形 `viewBox` 以较长边为准等比缩放 |
  | `color` | String | `"Default"` | 图标颜色（语义色或 Hex） |
  | `padding` / `margin` | Number / Array / Object | `null` | 内/外边距 |

自定义图标示例（Feather 的 heart）：

```json
{ "type": "Image", "path": "M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78l1.06 1.06L12 21.23l7.78-7.78 1.06-1.06a5.5 5.5 0 0 0 0-7.78z", "size": 18, "color": "Attention" }
```

#### `Divider`（分割线）
横向分隔线，用于划分卡片的不同内容区块。

- **属性说明**：
  | 属性 | 类型 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 固定 `"Divider"` | - |
  | `spacing` | String | `"Medium"` | 分割线上下外边距：`"None"`, `"Small"`, `"Medium"`, `"Large"` |

---

### 5.3 交互动作类 (Actions)

### 5.3 交互按钮类 (ActionButton)

按钮可作为普通元素放在 `body` 任意位置（Row / Column / Container / FlowRow 等），替代旧的根级 `actions` 字段。

#### `ActionButton`（可点击按钮）
点击打开外部链接或复制文本到剪贴板。

- **属性说明**：
  | 属性 | 类型 | 必填 | 默认值 | 说明 |
  | :--- | :--- | :--- | :--- |
  | `type` | String | 是 | - | 固定 `"ActionButton"`（别名 `"button"`、`"action"`） |
  | `title` | String | 是 | - | 按钮文本（如 `"前往充值"`, `"复制卡密"`） |
  | `action` | String | 否 | `"openUrl"` | 行为类型：`"openUrl"`（打开链接）/ `"copy"`（复制文本）/ `"refresh"`（刷新面板）/ `\"submit\"`（把表单值交给插件 handler，仅插件面板与弹层可用，见[插件面板](#插件面板)） |
  | `id` | String | 否 | `title` | `action=submit` 时的回调键，handler 以 `action.id` 收到 |
  | `url` | String | 条件 | - | `action=openUrl` 时必填，完整的 HTTP/HTTPS 链接 |
  | `value` | String | 条件 | - | `action=copy` 时必填，要复制的文本内容 |
  | `icon` | String | 否 | `null` | 按钮前置图标名称（如 `"external-link"`、`"copy"`） |
  | `style` | String | 否 | `"Default"` | 按钮背景风格：`"Default"`（纯色淡底）、`"Subtle"`、`"Good"`、`"Warning"`、`"Attention"`、`"Accent"` |
  | `color` | String | 否 | `"Accent"` | 按钮文字/图标颜色（语义色或 Hex） |
  | `padding` / `margin` | Number / Array / Object | 否 | `null` | 内/外边距 |

示例：

```json
{
  "type": "Row",
  "items": [
    { "type": "TextBlock", "text": "余额不足？", "weight": 1 },
    {
      "type": "ActionButton",
      "title": "前往充值",
      "action": "openUrl",
      "url": "https://api.openai.com",
      "icon": "external-link",
      "style": "Accent",
      "color": "Accent"
    }
  ]
}
```

---

## 6. 色彩规范与主题映射表

Adaptive Cards 使用语义色彩系统，确保在亮色模式（Light Mode）与深色模式（Dark Mode）下均具备优秀的对比度与视觉美感：

| 语义颜色 (Color Key) | 浅色主题视觉呈现 | 深色主题视觉呈现 | 适用业务场景 |
| :--- | :--- | :--- | :--- |
| **`Good`** | 翠绿 `#10B981` | 清新亮绿 `#34D399` | 余额充足、配额充裕、服务正常 |
| **`Warning`** | 琥珀橙 `#F59E0B` | 明亮橙黄 `#FBBF24` | 额度低于 20%、即将触发限频 |
| **`Attention`** | 玫红/警报红 `#EF4444` | 浅警报红 `#F87171` | 配额耗尽、欠费停机、脚本查询异常 |
| **`Accent`** | 品牌蓝/科技紫 `#3B82F6` | 浅科技蓝 `#60A5FA` | 主指标高亮、次要周期、普通进度 |
| **`Default`** | 深灰黑 `#1F2937` | 纯白灰 `#F3F4F6` | 主标题、核心大字金额 |
| **`Subtle`** | 弱化灰 `#6B7280` | 次要浅灰 `#9CA3AF` | 辅助单位、副说明、折算汇率 |

---

## 7. 经典实战模板全景示例

以下场景可直接复用，展开查看完整 JSON。

### 场景 A：订阅制多周期面板（5h 快速周期 + 7d 周期 + 1m 月度包）

::: details 查看完整 JSON
```json
{
  "type": "AdaptiveCard",
  "version": "1.5",
  "compact": {
    "type": "ColumnSet",
    "spacing": "Medium",
    "columns": [
      {
        "type": "Column",
        "width": "stretch",
        "items": [
          { "type": "TextBlock", "text": "5h 80%", "size": "Small", "weight": "Bolder", "color": "Good" },
          { "type": "ProgressBar", "value": 80, "color": "Good", "height": 3 }
        ]
      },
      {
        "type": "Column",
        "width": "stretch",
        "items": [
          { "type": "TextBlock", "text": "7d 65%", "size": "Small", "weight": "Bolder", "color": "Accent" },
          { "type": "ProgressBar", "value": 65, "color": "Accent", "height": 3 }
        ]
      },
      {
        "type": "Column",
        "width": "stretch",
        "items": [
          { "type": "TextBlock", "text": "1m 92%", "size": "Small", "weight": "Bolder", "color": "Subtle" },
          { "type": "ProgressBar", "value": 92, "color": "Subtle", "height": 3 }
        ]
      }
    ]
  },
  "body": [
    {
      "type": "ColumnSet",
      "columns": [
        {
          "type": "Column",
          "width": "stretch",
          "items": [
            { "type": "TextBlock", "text": "5h 周期", "size": "Small", "isSubtle": true },
            { "type": "TextBlock", "text": "80%", "size": "Medium", "weight": "Bolder", "color": "Good" },
            { "type": "ProgressBar", "value": 80, "color": "Good" },
            { "type": "TextBlock", "text": "4.0 / 5.0 小时", "size": "Small", "isSubtle": true }
          ]
        },
        {
          "type": "Column",
          "width": "stretch",
          "separator": true,
          "items": [
            { "type": "TextBlock", "text": "7d 周期", "size": "Small", "isSubtle": true },
            { "type": "TextBlock", "text": "65%", "size": "Medium", "weight": "Bolder", "color": "Accent" },
            { "type": "ProgressBar", "value": 65, "color": "Accent" },
            { "type": "TextBlock", "text": "4.5 / 7.0 天", "size": "Small", "isSubtle": true }
          ]
        },
        {
          "type": "Column",
          "width": "stretch",
          "separator": true,
          "items": [
            { "type": "TextBlock", "text": "1m 周期", "size": "Small", "isSubtle": true },
            { "type": "TextBlock", "text": "92%", "size": "Medium", "weight": "Bolder", "color": "#8B5CF6" },
            { "type": "ProgressBar", "value": 92, "color": "#8B5CF6" },
            { "type": "TextBlock", "text": "27.6 / 30 天", "size": "Small", "isSubtle": true }
          ]
        }
      ]
    }
  ]
}
```
:::

---

### 场景 B：消费账单 + 模型/Token 动态看板

::: details 查看完整 JSON
```json
{
  "type": "AdaptiveCard",
  "version": "1.5",
  "compact": {
    "type": "Row",
    "items": [
      { "type": "StatusDot", "color": "Good" },
      { "type": "TextBlock", "text": "可用余额 $18.42", "weight": "Bolder" },
      { "type": "TextBlock", "text": "(今日 $0.45)", "size": "Small", "isSubtle": true }
    ]
  },
  "body": [
    {
      "type": "ColumnSet",
      "columns": [
        {
          "type": "Column",
          "width": "stretch",
          "items": [
            { "type": "TextBlock", "text": "当前可用余额", "size": "Small", "isSubtle": true },
            { "type": "TextBlock", "text": "$18.42", "size": "ExtraLarge", "weight": "Bolder", "color": "Good" },
            { "type": "TextBlock", "text": "≈ ¥132.60 CNY", "size": "Small", "isSubtle": true }
          ]
        },
        {
          "type": "Column",
          "width": "stretch",
          "separator": true,
          "items": [
            { "type": "TextBlock", "text": "本月累计消费", "size": "Small", "isSubtle": true },
            { "type": "TextBlock", "text": "$6.58", "size": "ExtraLarge", "weight": "Bolder", "color": "Accent" },
            { "type": "TextBlock", "text": "今日消耗 $0.45", "size": "Small", "isSubtle": true }
          ]
        }
      ]
    },
    { "type": "Divider" },
    {
      "type": "FactSet",
      "facts": [
        { "title": "当前模型", "value": "claude-3-7-sonnet" },
        { "title": "本次请求 Token", "value": "↑ 1,420 / ↓ 365" },
        { "title": "会话累计 Token", "value": "28,540" }
      ]
    },
    {
      "type": "Row",
      "items": [
        { "type": "TextBlock", "text": "", "weight": 1 },
        {
          "type": "ActionButton",
          "title": "管理控制台",
          "action": "openUrl",
          "url": "https://api.openai.com",
          "icon": "external-link"
        }
      ]
    }
  ]
}
```
:::

---

## 8. AI 助手编写面板脚本的设计建议

1. **利用传入的环境变量**：通过 `os.environ.get("AICODE_LAST_INPUT_TOKENS", "0")` 等读取每次单次请求的真实 Token 数据，无缝拼装出当次请求的 Token 消耗、缓存命中率或费用估算。
2. **信息分层**：`compact` 保持单行精炼（如 `[🟢 正常] 5h: 80% | $18.42`）；`body` 提供多列展开、账单细则与操作按钮。
3. **异常兜底**：当网络超时或 API 错误时，输出带 `StatusDot(color="Attention")` 的卡片，友好提示异常。

---

### 场景 C：多排标签流式布局 + 横向滚动指标

::: details 查看完整 JSON
```json
{
  "type": "AdaptiveCard",
  "version": "1.5",
  "compact": {
    "type": "Row",
    "items": [
      { "type": "StatusDot", "color": "Good" },
      { "type": "TextBlock", "text": "正常", "weight": "Bolder" },
      { "type": "TextBlock", "text": "", "weight": 1 },
      { "type": "Badge", "text": "Pro", "style": "Accent", "icon": "external-link" }
    ]
  },
  "body": [
    {
      "type": "Container",
      "style": "Subtle",
      "cornerRadius": 8,
      "items": [
        { "type": "TextBlock", "text": "可用模型", "weight": "Bolder", "size": "Medium" },
        { "type": "Spacer", "height": 4 },
        {
          "type": "FlowRow",
          "gap": 6,
          "verticalGap": 4,
          "items": [
            { "type": "Badge", "text": "GPT-4o", "style": "Accent" },
            { "type": "Badge", "text": "Claude 3.7", "style": "Good" },
            { "type": "Badge", "text": "Gemini 2.0", "style": "Warning" },
            { "type": "Badge", "text": "DeepSeek", "style": "Subtle" }
          ]
        }
      ]
    },
    { "type": "Spacer", "height": 8 },
    {
      "type": "ScrollRow",
      "gap": 12,
      "items": [
        { "type": "Metric", "label": "余额", "value": "$18.42", "color": "Good" },
        { "type": "Metric", "label": "今日", "value": "$0.45", "color": "Accent" },
        { "type": "Metric", "label": "本月", "value": "$6.58", "color": "Warning" },
        { "type": "Metric", "label": "配额", "value": "82%", "color": "Attention" }
      ]
    }
  ]
}
```
:::

---

## 插件面板

面板不只能由供应商的脚本生成，插件也可以通过两种入口注册：

1. **`contributes.dashboards`**：在输入框上方挂自定义面板，与供应商面板同款卡片，按 `refreshOn` 订阅刷新时机；面板默认不占位，handler 首次返回卡片后才显示，返回 `null` 时本次让出位置，之后刷新时再问，所以插件可以自己决定什么时候出现。
2. **`uiEntries` 的 `chat.input.toolbar` 槽位**：在输入框工具栏「+」左侧加一个图标按钮，点击后执行插件代码，返回卡片时以底部弹层展示。

两者的卡片都由插件 runtime 的 handler 返回（而不是脚本输出），所以能把用户的操作回调给同一 handler，在进程内保持状态；清单字段见[插件清单 · dashboards](/advanced/plugin/manifest#dashboards)，handler 参数见[进程协议 · 自定义面板 handler](/advanced/plugin/tools-runtime#自定义面板-handler)。

**容器差异**

- **标题与顶栏**：面板沿用前文的顶行标题与收起 / 展开规则，点击顶行切换；弹层没有固定标题，只有拖拽手柄，内容从第一行起就是卡片。想在顶部放「图标 + 标题 + 徽章」，写进 `compact` 即可。
- **数据同步**：面板与弹层拿到的 `context` 相同；弹层打开期间会跟随面板的自动刷新时机（会话就绪、每次模型请求返回、一轮结束）静默重拉，所以两边数据保持同步。
- **弹层动作**：弹层里 `ActionButton` 的 `openUrl` / `copy` / `submit` 都会生效，`refresh` 没有刷新语义、不会触发。

### 卡片内表单与提交

插件面板与弹层的卡片可以使用表单节点收集输入，再用 `submit` 把值交回 handler；脚本面板没有回调通路，这些节点在脚本面板里只显示不生效。

| 节点 | 字段 | 说明 |
| :--- | :--- | :--- |
| `Input.text` | `id`、`label`、`placeholder`、`defaultValue`、`multiline` | 单行或多行文本 |
| `Input.select` | `id`、`label`、`choices: [{title, value}]`、`defaultValue` | 下拉单选 |
| `Input.toggle` | `id`、`label`、`hint`、`defaultValue` | 开关 |
| `Input.list` | `id`、`label`、`placeholder`、`defaultValues: []` | 可增删的条目列表 |
| `ActionButton`（`action: "submit"`） | `title`、`id` | 把同卡片内所有 `Input.*` 的值以 `formValues` 发给 handler，`id` 即回调键 |
| `ActionSubmit` | `id`、`title` | 整宽主按钮，语义同 `submit` |

提交期间面板的展开箭头左侧（弹层为右上角）显示转圈并忽略重复点击；handler 返回的新卡片替换当前内容，已填的表单值在同一面板内保留。

### 其他展示节点

| 节点 | 说明 |
| :--- | :--- |
| `CodeBlock` | `code`、`language`：带语法高亮的代码块 |
| `MarkdownBlock` | `content`：Markdown 富文本 |
| `Card` | `title`、`collapsible`、`expandedDefault`、`items`：可折叠的分组卡片 |
| `Grid` | `columns`、`minColumnWidth`、`gap`、`items`：二维网格，列数固定或按最小项宽自动降列 |

完整示例见 `plugins/samples/dashboard-demo/`：待办按会话归档并持久化在插件数据目录 `data://todos.json`（经 `host.fs.read` / `host.fs.write`），重启 App 后恢复。

### 用 SDK 的 `Card` 构建器拼卡片

手写 JSON 容易漏字段，TypeScript 插件可以直接用 SDK 导出的 `Card`：每个方法返回一个元素节点，`Card.build` 组装成 handler 的返回值，选项名与上表的属性一一对应（`flex` 输出为布局权重 `flex`，不占用字重字段 `weight`）。

```ts
import { Card, type DashboardCard } from '@jieapi/plugin-sdk';

const card: DashboardCard = Card.build([
  Card.row([
    Card.container([Card.icon('database', { size: 18, color: 'Accent' })], { style: 'Accent', radius: 14, padding: 5, border: false }),
    Card.column([Card.text('Token 用量', { size: 18, fontWeight: 'Bolder' }), Card.text('本会话累计', { size: 12, subtle: true })], { flex: 1, gap: 2 }),
    Card.text('242,343,174', { size: 28, fontWeight: 'Bolder' })
  ], { gap: 10 }),
  Card.container([
    Card.row([Card.icon('clock', { size: 14, color: 'Subtle' }), Card.text('上下文用量', { flex: 1, subtle: true }), Card.text('82%', { fontWeight: 'Bolder' })], { gap: 6 }),
    Card.divider('None'),
    Card.progress(82, { color: 'Good' })
  ], { style: 'Emphasis', radius: 12, padding: 12, gap: 8, border: false }),
  Card.facts([['调用次数', '45'], ['模型用时', '335.6s']], { size: 13 })
], {
  gap: 10,
  compact: Card.row([Card.dot(), Card.text('上下文 82%', { size: 12, fontWeight: 'Bolder' })])
});
```

| 方法 | 对应节点 |
| :--- | :--- |
| `Card.text(text, { size, fontWeight, color, subtle, align, maxLines, lineHeight, strike, flex })` | `TextBlock` |
| `Card.row(items, { gap, valign })` / `Card.column(items, { width, widthDp, separator, align, valign })` / `Card.columns(items, { gap, align })` | `Row` / `Column` / `ColumnSet` |
| `Card.container(items, { style, radius, border, bleed, gap })` | `Container` |
| `Card.icon(name, { size, color })` / `Card.svg(path, { viewBox, size, color })` | `Image` |
| `Card.progress(value, { color, height, radius, showPercent, text })` | `ProgressBar` |
| `Card.facts([[title, value]], { size, gap })` | `FactSet` |
| `Card.badge(text, style, { icon, size, border })` / `Card.dot(color, size)` / `Card.divider(spacing)` | `Badge` / `StatusDot` / `Divider` |
| `Card.spacer(height)` / `Card.fill()` | `Spacer`（后者弹性占满剩余宽度） |
| `Card.button(title, { action, id, url, value, icon, style })` | `ActionButton` |
| `Card.input(id, { label, placeholder, defaultValue, multiline })` | `Input.text`（值随 `submit` 以 `formValues[id]` 回到 handler） |
| `Card.metric({ label, value, unit, subText, percent, color, trend })` | `Metric` |

所有元素共用的 `padding` / `margin` 可传数字、`[纵向, 横向]` 或 `{ top, right, bottom, left }`；`visible: false` 隐藏元素。Python / Shell 插件仍按上表手写 JSON。
