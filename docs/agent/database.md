# 数据库迁移

Room 代码在 `app/src/main/java/com/aicode/feature/agent/data/local/database/`。

## 怎么选迁移方式

一个版本只能用一种方式：

- 文件式（默认）：在 `app/src/main/assets/migrations/` 新建 `{VERSION}_description.sql`，同时把 `AgentDatabase.kt` 的 `SCHEMA_VERSION` 加 1。SQL 字符串里可以直接写分号 `;`，不用转成 `char(59)`。编号必须连续。
- `@AutoMigration`：只用于加列、建表、加索引这类纯 schema 改动，保证 `from` 接上一个版本、`to` 等于新的 `SCHEMA_VERSION`。涉及删数据、改列名、改约束时必须用文件式。

## 分支并行时的硬规则

1. 打了 `v*` tag 的迁移文件不能再改，发现问题只能写新迁移修。
2. hotfix 带的迁移号一旦随 tag 发布就占用了。合回 `main` 时，把 `main` 上所有编号小于等于这个已发布上限的未发布迁移一起改名后移，SQL 内容不动，并同步改大 `SCHEMA_VERSION`。
3. 推送前跑 `python3 scripts/check_migrations.py`（`check_all.py` 里已包含），CI 也会拦编号冲突。
