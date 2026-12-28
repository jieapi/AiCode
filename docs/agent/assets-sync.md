# 文档与数据文件

`app/src/main/assets/prompts/` 写给 AI 看，`docs-site/docs/` 写给用户看。改代码时按根 `CLAUDE.md` 的触发条件核对这两处，但不要互相搬运内容。

## 写提示词

`prompts/` 每次请求都进模型上下文，只放 AI 执行任务必需的行为规则与跨工具策略：

- 工具参数、枚举、`STALE_FILE` 处理等已在工具 schema 描述的，不抄进提示词。
- 同一规则只放一处：通用行为进顶层编号片段，模式专属约束进对应 `agent/*-mode.md`，不在 `40`、`60`、`99` 与模式提醒间重复。
- Hook 事件表、`host.*` API、工作流或页面桥协议等接口细节放 `docs-site/docs/advanced/plugin/`；提示词只写日常调用边界和文档入口（如 `~/.aicode/docs/advanced/plugin/`），CI 也不检查提示词覆盖接口清单。
- 类名、安全拦截判定细节、内部错误码等实现细节放 `docs/agent/` 或运行时错误消息，不写进常驻提示词。

## 写用户文档

`docs-site/docs/` 构建时会被复制进 App，用户和 App 内的 AI 都会读到。写法上注意：

- 只写怎么做、会看到什么、出错怎么办。类名、内部路径、内部错误码不要写进用户文档（需要给 AI 的排障指引放官方文档或报错消息）。
- `guide/` 放功能使用说明，`advanced/` 放环境搭建和进阶教程，插件开发文档在 `advanced/plugin/`，英文在 `en/`。
- 新加页面要同时改两处索引：`docs-site/.vitepress/config.ts` 的侧栏和 `docs-site/docs/guide/overview.md`。
- 用户可见文字写到 `app/src/main/res/values/strings.xml` 和 `values-en/strings.xml`，key 用英文小写下划线，多个页面共用的加 `common_` 前缀。

仓库根目录的 `docs/`（包括本目录）只给开发者看，不会打包进 App。

## 数据文件

`providers.json` 和 `container-images.json` 的策略相反，别搞混：

| 文件 | 维护方式 |
| --- | --- |
| `data/providers.json` | 手改这里。App 启动时从仓库拉它。`app/src/main/assets/providers.json` 是发版时的快照，平时不要动 |
| `container-images.json` | 由 `scripts/sync-container-images.py` 生成，不要手改 JSON。要改发行版列表或下载源，改脚本里的配置 |

关于镜像目录再补充三点：
1. CI 每天跑一次同步脚本，把结果推到远端的 `data` 分支。所以 `main` 分支的 `data/` 目录下看不到 `container-images.json` 是正常的。
2. 发版前手动刷新内置兜底快照（里面有离线用的版本号和校验和）：
   `python3 scripts/sync-container-images.py --out app/src/main/assets/container-images.json`
3. 改了同步脚本后跑 `python3 scripts/sync-container-images.py --self-test` 自测。
