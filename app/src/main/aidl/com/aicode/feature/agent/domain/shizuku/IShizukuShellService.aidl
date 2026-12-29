// Shizuku UserService 接口：运行在 shell（uid 2000）进程，代 App 执行 shell 命令。
// 返回 Bundle：outputFd(ParcelFileDescriptor) 完整输出、exitCode(int) 退出码（超时/异常为负值）；
// 异常时退化为 output(String) 错误信息。输出走 FD 以绕开 Binder 事务的 1MB 上限。
package com.aicode.feature.agent.domain.shizuku;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface IShizukuShellService {
    // Shizuku 保留的销毁入口：事务号固定（aidl 写 16777114，服务端实际按 16777115 调用），
    // unbindUserService(remove=true) 时触发，实现里应结束进程。不可改动。
    void destroy() = 16777114;

    Bundle exec(String command, int timeoutMs) = 1;

    // 以下文件接口只在宿主临时目录内操作，name 为单级文件名（不含路径分隔符）。
    // putFile 成功返回空 Bundle，失败含 output(String) 错误；source 为 App 侧只读 FD。
    Bundle putFile(String name, in ParcelFileDescriptor source) = 2;

    // fetchFile 成功返回 outputFd(ParcelFileDescriptor)，失败含 output(String) 错误。
    Bundle fetchFile(String name) = 3;

    // 删除指定文件或目录（递归），成功返回 true。
    boolean remove(String name) = 4;
}