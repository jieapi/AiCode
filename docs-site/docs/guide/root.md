# Root 工具

设备已 root 时，AiCode 会多出一个名为 `Root` 的工具，让 AI 以 **uid=0** 直接在手机系统上执行命令。它比 [Shizuku](./shizuku) 更彻底：Shizuku 是 adb shell（uid=2000）身份，读写 `/data/data/<其它应用>`、改系统设置项、调用需要 root 的 `system/bin` 命令都会失败，`Root` 不会。

## 前提：设备已 root

支持任意在常见路径放了 `su` 的 root 方案（Magisk、KernelSU、APatch、SuperSU 等）。AiCode 会依次检查：

```
/system/bin/su  /system/xbin/su  /sbin/su  /su/bin/su  /debug_ramdisk/su
/vendor/bin/su  /system/sbin/su  /data/adb/ksu/bin/su  /data/adb/ap/bin/su
```

首次调用 `Root` 会在手机弹出授权请求（Magisk / KernelSU 的授权弹窗），点「允许」后 AiCode 才会拿到 uid=0。若不慎点了拒绝，到 root 管理应用里重新放行即可。

「设置 → 软件权限 → Root 权限」这一行显示当前状态（未 root / 待授权 / 未授权 / 已就绪）：点击会重新探测并申请授权，已就绪时点击则打开 root 管理应用。进入设置页不会自动探测——否则每次进设置都会弹一次授权框。

## 怎么用

- **只探测状态**：不传 `command`，返回是否已 root、`su` 路径、Android 版本、设备型号与 ABI。
- **执行命令**：传 `command`，例如

  ```text
  command: id
  command: getprop ro.build.type
  command: ls -la /data/data | head -30
  command: settings put secure enabled_accessibility_services ...
  ```

  命令由设备上的 root shell 解析，管道、重定向、`&&` 都可用；默认超时 120 秒，可用 `timeout` 调整（上限 1800 秒）。

## 与其它执行环境的区别

| 工具 | 身份 | 作用范围 |
| --- | --- | --- |
| `Bash` | 普通用户 | 本地容器（Alpine/Ubuntu PRoot）或远程 SSH，与手机系统隔离 |
| `Shizuku` | adb shell（uid=2000） | 宿主 Android，可跑 `pm`/`am`/`cmd`，但受 shell 权限限制 |
| `Root` | root（uid=0） | 宿主 Android，无额外权限限制 |

做 `pm disable-user`、改 `/system` 属性、读其它应用私有数据这类操作时用 `Root`；只是查状态、开设置页，用 `Shizuku` 就够，不必给 root。

## 安全边界

`Root` 按**高危工具**处理：

- **每次调用都会弹授权确认**，包括 `ls` 这类只读命令，不走内置安全白名单，也不因已有规则自动放行。
- **不支持「始终允许」**：弹窗里的按钮不可用，只能单次放行，不生成记忆规则。
- **AUTO（自动）模式下同样弹窗**：AUTO 的全放行对它不生效；只有开启「设置 → 工具授权 → 禁用安全拦截」后，AUTO 下才自动放行。
- **PLAN（计划）模式**下被拦截。
- 项目权限规则里的**禁止规则**依然生效。

## 常见问题

**提示「未找到 su，设备未 root」**

确认设备确实已 root（装 Magisk 后用其它 root 检查应用验证），且 `su` 位于上表路径之一。部分方案把 `su` 藏在别的路径，可在终端用 `Bash` 执行 `which su` 对照（容器内看到的是容器自己的 `su`，不代表宿主）。

**提示「su 拒绝授权」**

到 root 管理应用（Magisk / KernelSU / APatch）的超级用户列表里，把 AiCode 的状态改为「允许」，再重试。

**命令一直卡住直到超时**

授权弹窗还开着（没点允许也没点拒绝）时会一直等。先确认手机屏幕上的弹窗，再调小 `timeout` 重试。