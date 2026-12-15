package com.aicode.feature.git.domain

import android.content.Context
import androidx.annotation.StringRes
import com.aicode.R

/**
 * 把 git 命令的原始失败输出匹配成用户友好的本地化提示（文案在 strings.xml，中英各一份）。
 *
 * git 的 stderr 是面向命令行的英文技术文案，直接 toast 不友好。这里对常见失败场景做模式匹配，
 * 命中则返回友好提示，未命中则退回原始输出（保留排查信息）。匹配基于 git 稳定输出前缀，
 * 不依赖完整字符串相等，兼容路径、分支名等动态片段。
 *
 * 顺序敏感：越具体、越容易与其它场景文案混淆的规则放前面（例如「未跟踪文件会被覆盖」要先于
 * 「本地改动会被覆盖」，文件写入失败要先于鉴权失败，后者会误吃掉前者的 `Permission denied`）。
 */
object GitErrorMessage {

    /**
     * @param raw git 原始 stdout+stderr 文本（即 [GitCommandFailureException.output]）。
     * @return 友好提示的资源 id；无匹配时返回 null，调用方回退到 [raw] 原文。
     */
    @StringRes
    fun friendlyRes(raw: String): Int? {
        if (raw.isBlank()) return null

        // ---- 仓库与工作区状态 ----
        // 当前目录不是仓库
        if (raw.contains("not a git repository"))
            return R.string.git_error_not_a_repository
        // 仓库目录所有者异常（外部存储/多用户环境常见）
        if (raw.contains("detected dubious ownership"))
            return R.string.git_error_dubious_ownership
        // 索引/引用被锁（并发 git 操作未结束或残留锁文件）
        if (raw.contains("Another git process seems to be running") ||
            raw.contains("cannot lock ref") ||
            raw.contains("Unable to create") && raw.contains(".lock"))
            return R.string.git_error_locked
        // 索引损坏
        if (raw.contains("index file corrupt") || raw.contains("index file smaller than expected"))
            return R.string.git_error_index_corrupted
        // 磁盘写入失败（先于鉴权判断，否则 "Permission denied" 会被误判为鉴权失败）
        if (raw.contains("unable to create file") || raw.contains("unable to write") ||
            raw.contains("No space left on device"))
            return R.string.git_error_write_failed

        // ---- 删除/创建分支 ----
        // 删除当前所在分支
        if (raw.contains("Cannot delete branch") && raw.contains("checked out"))
            return R.string.git_error_delete_checked_out_branch
        // 删除未合并的分支
        if (raw.contains("is not fully merged"))
            return R.string.git_error_branch_not_merged
        // 新建分支重名
        if (raw.contains("branch named") && raw.contains("already exists"))
            return R.string.git_error_branch_exists
        // 分支名不合法
        if (raw.contains("not a valid branch name"))
            return R.string.git_error_invalid_branch_name

        // ---- 标签 ----
        if (raw.contains("tag") && raw.contains("already exists"))
            return R.string.git_error_tag_exists
        if (raw.contains("tag") && raw.contains("not found"))
            return R.string.git_error_tag_not_found

        // ---- 检出/切换 ----
        // 切换到不存在的分支/引用
        if (raw.contains("invalid reference"))
            return R.string.git_error_invalid_reference
        // 路径不存在
        if (raw.contains("pathspec") && raw.contains("did not match"))
            return R.string.git_error_pathspec_not_found
        // 未跟踪文件会被覆盖（checkout/merge/pull 通用文案，须先于「本地改动会被覆盖」）
        if (raw.contains("untracked working tree files would be overwritten") ||
            raw.contains("Please move or remove them before"))
            return R.string.git_error_untracked_would_be_overwritten
        // 本地改动会被覆盖（切换分支）
        if (raw.contains("would be overwritten by checkout") ||
            raw.contains("Please commit your changes or stash them before you switch branches"))
            return R.string.git_error_local_changes_overwritten_by_checkout
        // 当前处于分离头指针
        if (raw.contains("You are not currently on a branch"))
            return R.string.git_error_detached_head

        // ---- 合并 ----
        // 合并冲突
        if (raw.contains("CONFLICT") || raw.contains("Automatic merge failed"))
            return R.string.git_error_merge_conflict
        // 有未完成的合并
        if (raw.contains("You have not concluded your merge") || raw.contains("unmerged files"))
            return R.string.git_error_unresolved_conflicts
        // 无共同历史
        if (raw.contains("refusing to merge unrelated histories"))
            return R.string.git_error_unrelated_histories
        // 目标不是可合并的引用
        if (raw.contains("not something we can merge"))
            return R.string.git_error_not_mergeable
        // 无法快进
        if (raw.contains("Not possible to fast-forward"))
            return R.string.git_error_cannot_fast_forward
        // 合并时本地有未提交改动
        if (raw.contains("Your local changes to the following files would be overwritten by merge"))
            return R.string.git_error_local_changes_overwritten_by_merge

        // ---- 提交 ----
        // 未配置署名
        if (raw.contains("Please tell me who you are") || raw.contains("Author identity unknown"))
            return R.string.git_error_identity_unknown
        // 无改动可提交
        if (raw.contains("nothing to commit") || raw.contains("no changes added to commit"))
            return R.string.git_error_nothing_to_commit
        // 提交信息为空
        if (raw.contains("Aborting commit due to empty commit message"))
            return R.string.git_error_empty_commit_message
        // 合并未结束就部分提交
        if (raw.contains("cannot do a partial commit during a merge"))
            return R.string.git_error_partial_commit_during_merge

        // ---- 拉取/推送 ----
        // 无上游跟踪信息
        if (raw.contains("no tracking information"))
            return R.string.git_error_no_tracking_information
        // 当前分支无上游
        if (raw.contains("has no upstream branch"))
            return R.string.git_error_no_upstream
        // 未指定拉取来源
        if (raw.contains("You asked to pull from the remote") || raw.contains("but did not specify a branch"))
            return R.string.git_error_pull_no_branch
        // 未配置远程
        if (raw.contains("No configured push destination"))
            return R.string.git_error_no_push_destination
        // 本地无可推送的提交
        if (raw.contains("src refspec") && raw.contains("does not match any"))
            return R.string.git_error_nothing_to_push
        // 本地与远程分叉
        if (raw.contains("You have divergent branches"))
            return R.string.git_error_divergent_branches
        // 推送被拒（非快进 / 远程有更新）
        if (raw.contains("non-fast-forward") || raw.contains("rejected") && raw.contains("fetch first") ||
            raw.contains("Updates were rejected because the remote contains"))
            return R.string.git_error_push_rejected_fetch_first
        // 远程钩子/分支保护拒绝
        if (raw.contains("remote rejected") || raw.contains("hook declined"))
            return R.string.git_error_push_rejected_remote
        // 远程分支不存在
        if (raw.contains("remote ref does not exist") || raw.contains("couldn't find remote ref"))
            return R.string.git_error_remote_ref_not_found

        // ---- 远程仓库与鉴权 ----
        // 远程仓库不可用 / 无权限
        if (raw.contains("does not appear to be a git repository") ||
            raw.contains("Could not read from remote repository"))
            return R.string.git_error_remote_unavailable
        // 未提供凭据（交互式询问被禁用）
        if (raw.contains("could not read Username") || raw.contains("could not read Password") ||
            raw.contains("terminal prompts disabled") ||
            raw.contains("Password authentication is not supported"))
            return R.string.git_error_auth_no_credentials
        // 鉴权失败（用户名/密码/token 错误或未配置）
        if (raw.contains("Authentication failed") ||
            raw.contains("Invalid username or token") ||
            raw.contains("Permission denied") ||
            raw.contains("Access denied") ||
            raw.contains("HTTP Basic"))
            return R.string.git_error_auth_failed
        // 访问被服务端拒绝
        if (raw.contains("The requested URL returned error"))
            return R.string.git_error_access_denied
        // 仓库不存在或无权限访问
        if (raw.contains("Repository not found") || raw.contains("repository") && raw.contains("not found"))
            return R.string.git_error_repository_not_found

        // ---- 网络 ----
        if (raw.contains("Could not resolve host"))
            return R.string.git_error_could_not_resolve_host
        if (raw.contains("Failed to connect") || raw.contains("Connection timed out") ||
            raw.contains("Connection refused") || raw.contains("Operation timed out") ||
            raw.contains("Connection reset") || raw.contains("RPC failed"))
            return R.string.git_error_connection_failed
        if (raw.contains("The remote end hung up unexpectedly") || raw.contains("early EOF"))
            return R.string.git_error_connection_interrupted
        if (raw.contains("unable to access"))
            return R.string.git_error_unable_to_access
        // TLS / 证书
        if (raw.contains("server certificate verification failed") || raw.contains("gnutls_handshake") ||
            raw.contains("SSL certificate problem"))
            return R.string.git_error_tls_failed

        // ---- 初始化 / 克隆 ----
        // 克隆目录非空
        if (raw.contains("already exists and is not an empty directory"))
            return R.string.git_error_clone_dir_not_empty

        // ---- 储藏 ----
        if (raw.contains("No local changes to save"))
            return R.string.git_error_nothing_to_stash

        return null
    }

    /** [friendlyRes] 的便捷封装：命中则按当前语言取文案，未命中回退到 [raw] 原文。 */
    fun friendly(context: Context, raw: String): String =
        friendlyRes(raw)?.let { context.getString(it) } ?: raw
}
