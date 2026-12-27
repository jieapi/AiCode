# 在容器中编译 Android 应用

在 AiCode 的 Linux 容器中配置好 JDK 与 Android SDK，即可直接从源码编译 Android 应用。本文以 **Debian 12 (bookworm) aarch64** 为例，Ubuntu、Arch 等发行版同样适用。

::: tip 一键安装（推荐）
新版本可在终端初始化或 `aicode` 命令中选择「Kotlin / Android 开发」，自动装好 JDK、Android SDK 与 ARM64 原生二进制。完成后新开终端，直接跳到 [5. 编译项目](#_5-编译项目) 即可；详见 [安装开发环境](/guide/container#安装开发环境)。

如需手动配置，建议先导入自定义 Debian / Ubuntu 镜像（方法见「自定义容器镜像」）。内置的 Alpine 容器使用 musl libc，在 PRoot 下编译 Android 应用通常需要额外处理，详见文末补充。
:::

## 环境基线

| 项 | 值 |
| --- | --- |
| 系统 | Debian GNU/Linux 12 (bookworm) aarch64 |
| JDK | OpenJDK 17 |
| Gradle | 项目 wrapper 自带，无需系统安装 |
| SDK | Android 36 / build-tools 35.0.0 |
| aapt2 | ARM64 静态编译版 35.0.2（社区构建） |

## 1. 安装基础依赖

如果容器默认连不上 Debian 官方源，建议先将 apt 源改为国内镜像（如 `/etc/apt/sources.list.d/debian.sources` 中替换以下地址）：

```text
URIs: http://mirrors.ustc.edu.cn/debian
URIs: http://mirrors.ustc.edu.cn/debian-security
```

然后安装 OpenJDK 17 和常用工具：

```bash
apt update
apt install -y openjdk-17-jdk-headless curl wget unzip ripgrep
```

验证 JDK：

```bash
/usr/lib/jvm/java-17-openjdk-arm64/bin/java -version
# 应输出 openjdk version "17..."
```

## 2. 安装 Android SDK

默认使用腾讯云镜像安装（速度更快）。除了 cmdline-tools（sdkmanager 本体）需要手工下载解压外，其余组件通过 `SDK_TEST_BASE_URL` 环境变量指定镜像源即可一条命令装完（需以 `/` 结尾，镜像需提供 `repository2-3.xml`）：

```bash
# 下载并解压 sdkmanager 本体
mkdir -p ~/android/sdk && cd ~/android/sdk
curl -fL -C - -o clt.zip https://mirrors.cloud.tencent.com/AndroidSDK/commandlinetools-linux-13114758_latest.zip
unzip -q clt.zip
mkdir -p cmdline-tools/latest && mv cmdline-tools/* cmdline-tools/latest/

# 通过镜像安装组件（自动处理目录布局与许可确认）
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export ANDROID_HOME=$HOME/android/sdk
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$PATH
export SDK_TEST_BASE_URL=https://mirrors.cloud.tencent.com/AndroidSDK/

yes | sdkmanager --install "platforms;android-36" "build-tools;35.0.0" "platform-tools"
```

> 版本说明：请按目标项目的 `compileSdk` 和 `buildToolsVersion` 调整组件版本，本文以 Android 36 / build-tools 35.0.0 为例。`SDK_TEST_BASE_URL` 虽非官方文档化的常规变量，但已被镜像方案广泛使用，装出的 SDK 与官方源一致；若该方式在特定环境失效，可展开下面的备选方案。

::: details 可选：官方源安装
若容器网络可直连 `dl.google.com`，也可直接走官方流程：

```bash
mkdir -p ~/android/sdk && cd ~/android/sdk
curl -O https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
unzip -q commandlinetools-linux-*.zip
mkdir -p cmdline-tools/latest && mv cmdline-tools/* cmdline-tools/latest/

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
export ANDROID_HOME=$HOME/android/sdk
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$PATH

yes | sdkmanager --install "platforms;android-36" "build-tools;35.0.0" "platform-tools"
```
:::

::: details 备选：从镜像手工组装 SDK
若 `SDK_TEST_BASE_URL` 方式不可用，可从腾讯云镜像下载组件 zip 手工解压到 `~/android/sdk` 下的 `build-tools/`、`platforms/`、`platform-tools/` 目录：

| 组件 | 镜像地址 |
| --- | --- |
| commandlinetools | `https://mirrors.cloud.tencent.com/AndroidSDK/commandlinetools-linux-13114758_latest.zip` |
| platform-36 | `https://mirrors.cloud.tencent.com/AndroidSDK/platform-36_r01.zip` |
| build-tools 35.0.0 | `https://mirrors.cloud.tencent.com/AndroidSDK/build-tools_r35_linux.zip` |
| platform-tools | `https://mirrors.cloud.tencent.com/AndroidSDK/platform-tools_r35.0.2-linux.zip` |

```bash
mkdir -p ~/android/sdk /workspace && cd /workspace
curl -L -O https://mirrors.cloud.tencent.com/AndroidSDK/platform-36_r01.zip
curl -L -O https://mirrors.cloud.tencent.com/AndroidSDK/build-tools_r35_linux.zip
curl -L -O https://mirrors.cloud.tencent.com/AndroidSDK/platform-tools_r35.0.2-linux.zip

# 1) build-tools：zip 解压出的目录是 android-15/，移到 build-tools/35.0.0/
unzip build-tools_r35_linux.zip -d ~/android/sdk
mkdir -p ~/android/sdk/build-tools/35.0.0
mv ~/android/sdk/android-15/* ~/android/sdk/build-tools/35.0.0/

# 2) platform：解压出 android-36/
unzip platform-36_r01.zip -d ~/android/sdk
mkdir -p ~/android/sdk/platforms
mv ~/android/sdk/android-36 ~/android/sdk/platforms/android-36

# 3) platform-tools：解压即得 platform-tools/，无需移动
unzip platform-tools_r35.0.2-linux.zip -d ~/android/sdk

ls ~/android/sdk   # 应看到 build-tools/ platforms/ platform-tools/ 三个目录
```
:::

## 3. 替换 ARM64 原生二进制

Google 官方的 `aapt2`、`adb` 等工具为 x86_64 架构，在 aarch64 容器中无法直接运行，需要替换为社区维护的 ARM64 静态编译版（来自 lzhiyong/android-sdk-tools 35.0.2）。

下载缓慢或失败时，可在原 GitHub 链接前加代理前缀（2026-08 实测可用）：

| 加速服务 | 用法 |
| --- | --- |
| gh-proxy.com | `https://gh-proxy.com/https://github.com/...` |
| ghproxy.vip | `https://ghproxy.vip/https://github.com/...` |

```bash
cd /workspace
# 示例：通过 gh-proxy.com 加速下载（直连 GitHub 可去掉代理前缀）
curl -L -O https://gh-proxy.com/https://github.com/lzhiyong/android-sdk-tools/releases/download/35.0.2/android-sdk-tools-static-aarch64.zip
unzip android-sdk-tools-static-aarch64.zip -d ~/armtools35

# 覆盖 SDK 中的同名二进制
cp -p ~/armtools35/build-tools/* ~/android/sdk/build-tools/35.0.0/
cp -p ~/armtools35/platform-tools/* ~/android/sdk/platform-tools/
```

验证 `aapt2` 可正常执行：

```bash
~/android/sdk/build-tools/35.0.0/aapt2 version
# 应输出版本号且不报错
```

## 4. 配置项目与 Gradle

在项目根目录创建 `local.properties`（该文件通常已在 `.gitignore` 中，不会污染仓库）：

```bash
echo "sdk.dir=$HOME/android/sdk" > /workspace/local.properties
```

将 aapt2 覆盖配置写入全局 Gradle 配置（不要写进项目的 `gradle.properties`）：

```bash
mkdir -p ~/.gradle
echo "android.aapt2FromMavenOverride=$HOME/android/sdk/build-tools/35.0.0/aapt2" >> ~/.gradle/gradle.properties
```

::: details 可选：手动下载 Gradle 发行版
项目自带 Gradle wrapper 时无需安装系统 Gradle；若从零新建项目，可先下载发行版（官方源 `https://services.gradle.org/distributions/gradle-8.11.1-bin.zip` 慢时可改用华为云或腾讯云镜像）：

- 华为云：`https://mirrors.huaweicloud.com/gradle/gradle-8.11.1-bin.zip`
- 腾讯云：`https://mirrors.cloud.tencent.com/gradle/gradle-8.11.1-bin.zip`

```bash
curl -L -o /workspace/gradle.zip https://mirrors.huaweicloud.com/gradle/gradle-8.11.1-bin.zip
unzip gradle.zip -d /workspace/tools
/workspace/tools/gradle-8.11.1/bin/gradle --version
```
:::

## 5. 编译项目

```bash
cd /workspace
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64 \
ANDROID_HOME=$HOME/android/sdk \
./gradlew assembleDebug
```

如果依赖拉取缓慢，可在 `settings.gradle.kts` 的 `dependencyResolutionManagement.repositories` 中添加阿里云镜像（替换或置于 `google()` / `mavenCentral()` 之前）：

```kotlin
maven { url = uri("https://maven.aliyun.com/repository/google") }
maven { url = uri("https://maven.aliyun.com/repository/central") }
maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
```

- **构建耗时**：首次构建通常需要 10～15 分钟（下载依赖 + Kotlin 编译），后续增量构建约 1～2 分钟。
- **Gradle daemon**：PRoot 下通常可正常运行以加速增量构建；若 daemon 异常退出导致锁文件冲突，单次构建加 `--no-daemon` 即可。
- **APK 产物路径**：取决于项目配置，通常位于 `app/build/outputs/apk/<flavor>/debug/app-<flavor>-debug.apk`。

## 常见问题

| 现象 | 原因 | 解决 |
| --- | --- | --- |
| `JAVA_HOME is not set` | 未设置环境变量 | 命令行前置 `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64` |
| `SDK location not found` | 缺少 `local.properties` | 创建 `local.properties` 并写入 `sdk.dir=$HOME/android/sdk`（替换为实际绝对路径） |
| `aapt2 syntax error` | 使用了 x86_64 版 aapt2 | 检查 `~/.gradle/gradle.properties` 中的 `aapt2FromMavenOverride` 是否指向 ARM64 版 |
| `Failed to install build-tools` | AGP 联网验证失败 | 确认本地已安装项目要求的 build-tools 版本 |
| apt 下载 403 | 镜像源临时不可用 | 切换镜像源（如清华 ↔ 中科大） |
| Gradle 锁文件冲突 | 上次构建异常退出 | 删除 `~/.gradle/caches/*.lock`，或单次加 `--no-daemon` |

## 补充：内置 Alpine 容器的修复

在内置 Alpine 容器中编译时，可能会遇到 `Failed to delete /tmp/tempdir_*`。原因是 AGP 的 apkzlib 中 `TemporaryFile` 使用 `File.delete()` 删除临时目录，该操作在 PRoot 下可能失败（自定义 Debian 镜像不受影响）。

::: warning 版本相关
以下代码针对 Gradle 8.11.1 / AGP 8.x 中的 apkzlib（`com.android.tools.build.apkzlib.bytestorage.TemporaryFile`）。不同版本的包路径与内部实现可能不同，请以实际反编译结果为准。
:::

将 `File.delete()` 改为 `Files.delete()`（走 unlinkat 绕过底层删除失效）：

```java
package com.android.tools.build.apkzlib.bytestorage;

import com.google.common.base.Preconditions;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;

public class TemporaryFile implements Closeable {
    private boolean deleted;
    private final File file;

    public TemporaryFile(File file) {
        this.deleted = false;
        this.file = file;
    }

    public File getFile() {
        Preconditions.checkState(!this.deleted, "File already deleted");
        return this.file;
    }

    @Override
    public void close() throws IOException {
        if (this.deleted) {
            return;
        }
        this.deleted = true;
        deleteFile(this.file);
    }

    private void deleteFile(File f) throws IOException {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File kid : kids) {
                    deleteFile(kid);
                }
            }
        }
        if (f.exists()) {
            try {
                Files.delete(f.toPath());
            } catch (NoSuchFileException e) {
                // 已删除则忽略
            } catch (IOException e) {
                if (!f.delete()) {
                    throw new IOException("Failed to delete '" + f.getAbsolutePath() + "'", e);
                }
            }
        }
    }
}
```

编译该源码后，将生成的 `.class` 文件替换回 Gradle 缓存中的 `instrumented-apkzlib-*.jar` 即可。
