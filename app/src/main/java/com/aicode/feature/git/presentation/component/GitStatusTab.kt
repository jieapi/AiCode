package com.aicode.feature.git.presentation.component

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.aicode.R
import com.aicode.feature.git.domain.model.GitFileChange
import com.aicode.feature.git.domain.model.GitStash
import com.aicode.feature.git.domain.model.GitStatus

@Composable
internal fun StatusTab(
    status: GitStatus?,
    busy: Boolean,
    hasRemote: Boolean,
    hasIdentity: Boolean,
    stashes: List<GitStash> = emptyList(),
    stashesLoading: Boolean = false,
    untrackedDirFiles: Map<String, List<String>>,
    untrackedDirLoading: String?,
    listState: LazyListState,
    onStage: (String) -> Unit,
    onUnstage: (String) -> Unit,
    onStageAll: () -> Unit,
    onUnstageAll: () -> Unit,
    onCommit: () -> Unit,
    onPull: () -> Unit,
    onPush: () -> Unit,
    onFileDiff: (String) -> Unit,
    onStagedFileDiff: (String) -> Unit,
    onUntrackedDiff: (String) -> Unit,
    onRevert: (String, Boolean) -> Unit,
    onRevertAll: () -> Unit,
    onDeleteUntracked: (String) -> Unit,
    onToggleUntrackedDir: (String) -> Unit,
    onCopyPath: (String) -> Unit,
    onStashOpen: () -> Unit = {},
    onStashSave: (String?, Boolean) -> Unit = { _, _ -> },
    onStashPop: (String) -> Unit = {},
    onStashApply: (String) -> Unit = {},
    onStashDrop: (String) -> Unit = {},
    onStashClear: () -> Unit = {},
    onAbortMerge: () -> Unit = {},
    onAddToGitignore: (String) -> Unit = {}
) {
    val s = status
    val clean = s == null || (s.staged.isEmpty() && s.unstaged.isEmpty() && s.untracked.isEmpty() && s.conflicted.isEmpty())
    val hasChanges = !clean
    val overlay = remember { StatusOverlayState() }

    fun conflictedMenu(file: GitFileChange) = FileMenu(
        path = file.path,
        actions = listOf(
            FileAction.ViewDiff { onFileDiff(file.path) },
            FileAction.Stage { onStage(file.path) },
            FileAction.CopyPath { onCopyPath(file.path) }
        )
    )

    fun stagedMenu(file: GitFileChange) = FileMenu(
        path = file.path,
        actions = listOf(
            FileAction.ViewDiff { onStagedFileDiff(file.path) },
            FileAction.Revert { overlay.pendingRevert = RevertTarget(file.path, staged = true, deleted = false) },
            FileAction.CopyPath { onCopyPath(file.path) }
        )
    )

    fun unstagedMenu(file: GitFileChange): FileMenu {
        val deleted = file.statusCode.firstOrNull() == 'D'
        return FileMenu(
            path = file.path,
            actions = listOf(
                FileAction.ViewDiff { onFileDiff(file.path) },
                if (deleted) FileAction.RestoreFile { overlay.pendingRevert = RevertTarget(file.path, staged = false, deleted = true) }
                else FileAction.Revert { overlay.pendingRevert = RevertTarget(file.path, staged = false, deleted = false) },
                FileAction.CopyPath { onCopyPath(file.path) }
            )
        )
    }

    val context = androidx.compose.ui.platform.LocalContext.current

    fun untrackedFileMenu(path: String): FileMenu {
        val ext = path.substringAfterLast('.', "").takeIf { it.isNotBlank() }
        return FileMenu(
            path = path,
            actions = buildList {
                add(FileAction.ViewDiff { onUntrackedDiff(path) })
                add(FileAction.Ignore(context.getString(R.string.git_ignore_file, path.substringAfterLast('/'))) { onAddToGitignore("/$path") })
                if (ext != null) {
                    add(FileAction.Ignore(context.getString(R.string.git_ignore_extension, ext)) { onAddToGitignore("*.$ext") })
                }
                add(FileAction.DeleteFile { overlay.pendingDelete = path })
                add(FileAction.CopyPath { onCopyPath(path) })
            }
        )
    }

    fun untrackedDirMenu(path: String) = FileMenu(
        path = path,
        actions = listOf(
            FileAction.Ignore(context.getString(R.string.git_ignore_dir, path.removeSuffix("/").substringAfterLast('/'))) {
                onAddToGitignore("/${path.removeSuffix("/")}/")
            },
            FileAction.DeleteDir { overlay.pendingDelete = path },
            FileAction.CopyPath { onCopyPath(path) }
        )
    )

    StatusListSection(
        status = s,
        clean = clean,
        busy = busy,
        hasRemote = hasRemote,
        hasIdentity = hasIdentity,
        untrackedDirFiles = untrackedDirFiles,
        untrackedDirLoading = untrackedDirLoading,
        listState = listState,
        actions = StatusListActions(
            onStage = onStage,
            onUnstage = onUnstage,
            onStageAll = onStageAll,
            onCommit = onCommit,
            onPull = onPull,
            onPush = onPush,
            onStashOpen = {
                onStashOpen()
                overlay.showStashSheet = true
            },
            onFileDiff = onFileDiff,
            onStagedFileDiff = onStagedFileDiff,
            onUntrackedDiff = onUntrackedDiff,
            onToggleUntrackedDir = onToggleUntrackedDir
        ),
        events = StatusListEvents(
            onLongPressConflicted = { overlay.actionSheet = conflictedMenu(it) },
            onLongPressStaged = { overlay.actionSheet = stagedMenu(it) },
            onLongPressUnstaged = { overlay.actionSheet = unstagedMenu(it) },
            onLongPressUntrackedFile = { overlay.actionSheet = untrackedFileMenu(it) },
            onLongPressUntrackedDir = { overlay.actionSheet = untrackedDirMenu(it) },
            onRequestUnstageAll = { overlay.showUnstageAllConfirm = true },
            onRequestRevertAll = { overlay.showRevertAllConfirm = true },
            onRequestAbortMerge = { overlay.showAbortMergeConfirm = true }
        )
    )

    StatusOverlays(
        state = overlay,
        actions = StatusOverlayActions(
            onUnstageAll = onUnstageAll,
            onRevertAll = onRevertAll,
            onAbortMerge = onAbortMerge,
            onRevert = onRevert,
            onDeleteUntracked = onDeleteUntracked,
            onStashSave = onStashSave,
            onStashPop = onStashPop,
            onStashApply = onStashApply,
            onStashDrop = onStashDrop,
            onStashClear = onStashClear
        ),
        stash = StashSheetData(
            stashes = stashes,
            loading = stashesLoading,
            hasChanges = hasChanges,
            busy = busy
        ),
        unstagedCount = status?.unstaged?.size ?: 0
    )
}
