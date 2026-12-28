# 发版与打包

打 Tag 和 `git push` 前先征得用户同意。版本号不用手填：`app/build.gradle.kts` 用 `gitVersionName()` 从 tag 解析 `versionName`（如 `v1.7.0` → `1.7.0`），用提交数算 `versionCode`。

## 要不要先发 RC

- 有新功能或行为变化、改了构建/签名/CI、改了容器镜像或 ABI，或者修复碰了启动和容器：先发 RC（`x.Y.0-rc1`）。
- 只改文档、文案或普通小 bug：可以直接发正式版（`x.y.Z`）。

## 发版流程

1. 切到 `main` 最新提交。打正式 Tag 用 `v1.7.0`，发候选版用 `v1.7.0-rc1`。不要在 `feat/*` 等功能分支上打 Tag。
2. 打 Tag 前手动刷新两份数据快照（平时开发不要跑）：
   - 模型数据：`python3 scripts/update-models-dev-assets.py`，成功后提交 `app/src/main/assets/api.official.json`。如果脚本报错退出，直接跳过这步发版，不要重试也不要手改文件。
   - 镜像快照：`python3 scripts/sync-container-images.py --out app/src/main/assets/container-images.json` 并提交。
3. 打 Tag 并推送：`git tag v1.7.0-rc1 && git push origin v1.7.0-rc1`。CI 会自动打包并发到 GitHub Release。
4. 装 RC 包到手机上，跑通三件事：AI 对话、终端、启动容器。
5. 没问题就打正式 Tag（如 `v1.7.0`）发正式版。
6. 有问题就从出问题的那个 RC Tag 拉 `hotfix/xxx`（别从 `main` 拉，会带进未发版的功能）。修好后升 rc 序号重发，验证通过再合回 `main`。带了迁移的话，按 `docs/agent/database.md` 后移 `main` 上的迁移号。

## 签名、flavor 和产物

- Flavor 按 CPU 架构分：`universal`（arm64 + x86_64）、`armsolo`（仅 arm64）、`x86solo`（仅 x86_64）。
- 打包命令：APK 用 `./gradlew :app:assembleUniversalRelease`，AAB 用 `./gradlew bundleRelease`。
- 产物路径：
  - `app/build/outputs/apk/<flavor>/release/app-<flavor>-release.apk`
  - `app/build/outputs/bundle/<flavor>/release/app-<flavor>-release.aab`
- 签名配置在 `app/keystore.properties`。本地一般没有签名文件，CI 会用 secret 生成 `app/aicode.jks`。

## 为什么不升 targetSdk

`minSdk` 是 26，`targetSdk` 锁在 28（见 `app/build.gradle.kts` 的 `defaultConfig` 注释）。卡住升级的有两件事：
1. 外部工作区直接用 File API 读 `/storage/emulated/0`，Android 10（API 29）以上得改走 `MANAGE_EXTERNAL_STORAGE`。
2. `TerminalKeepaliveService` 用的 `dataSync` 前台服务在 Android 15（API 35）有每天 6 小时上限，得换成 `specialUse`。

锁 28 的代价是上不了 Google Play。
