# PR 合并与 Issue 审查

执行 `git push` 和删除远端分支前先问用户。

## 合并 PR

不用 `gh pr merge` 在网页端合并，全部拉到本地验证完再推。

1. 跑 `git fetch origin`，用 `gh pr view <N>` 和 `gh pr checks <N>` 看状态。fork 来的 PR 因为 Vercel 权限问题会显示 `UNSTABLE`，只要 `Build & Test` 通过就行。
2. 用 `git fetch origin pull/<N>/head:pr-<N>` 拉分支。不要用 `gh pr checkout`，它会改掉当前分支的跟踪关系。
3. 通读 `gh pr diff <N>`，不要只看 PR 描述或 CodeRabbit 结论。逐项检查：
   - [ ] 新加的依赖在 `app/build.gradle.kts` 里本来就有
   - [ ] 新用的 `R.string.xxx` 在中英两份 `strings.xml` 里都有
   - [ ] 改过的组件签名已经用 `rg` 查过所有调用点并同步改好
   - [ ] 资产同步和插件 SDK 同步都做了；有数据库迁移的话 `python3 scripts/check_migrations.py` 通过
   - [ ] 没有可疑网络请求、凭据外发或命令拼接
   - [ ] 超出 PR 标题范围的改动已记下来准备问用户
4. 跑 `git merge-tree --write-tree --name-only main pr-<N>` 预演冲突。只输出一行 hash 表示能干净合并，列出文件名就是有冲突。
5. 建临时分支合并：
   `git switch -c merge/pr-<N> main`
   `git merge --no-ff pr-<N> -m "Merge pull request #<N> from <owner>/<head-branch>" -m "<PR 标题>"`
6. 跑 `./gradlew :app:assembleUniversalDebug` 冒烟编译。如果改了 UI 或交互，打个 APK 发给用户真机验证，用户说通过再继续。
7. 跑 `./gradlew :app:testUniversalDebugUnitTest` 和 `python3 scripts/check_all.py`。通过后征得用户同意推送：
   `git switch main && git merge --ff-only merge/pr-<N> && git push origin main`
   用 `gh pr view <N> --json state` 确认状态变成 `MERGED`。
8. 跑 `git branch -d merge/pr-<N> pr-<N>` 删掉临时分支。不要动 stash 和未跟踪文件。

遇到以下情况直接停下来问用户，不要自己往下推：
- 本地 `main` 有还没推送的提交
- 预演有冲突
- PR 改了数据库迁移、构建脚本、CI 或签名
- 审查发现超范围改动或质量问题
- 编译或单测没过

## 评估 Issue

报告直接在对话里发，用户要求了再写成文件。

1. 读懂 issue 想要什么、验收标准是什么、属于哪个模块，顺便查关联的 PR 和 commit。作者给的实现方案只是建议，不要照单全收。
2. 去读真实代码核实问题是否存在、影响多大。issue 里的描述不能当证据。拿不准做法时上网查官方文档或同类实现。
3. 判断该不该做：是否符合现有分层、有没有重复造轮子、有没有违反根 `CLAUDE.md` 的硬约束、会不会碰启动或容器这类发版要先发 RC 的敏感面。
4. 至少再给一个自己的实现方案，和 issue 的方案对比成本、风险和维护性，给出推荐。需要用户拍板的地方列成选择题。
5. 输出报告，包含：结论（采纳、拒绝或待定）、理由、带行号的代码位置、方案对比、下一步建议（是否进 PLAN、开什么分支）。
