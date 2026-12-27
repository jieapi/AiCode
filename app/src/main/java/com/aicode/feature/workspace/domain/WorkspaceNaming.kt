package com.aicode.feature.workspace.domain

/** 工作区根下存放 git 工作树的目录名（相对工作区根）。 */
const val WORKTREES_DIR = ".worktrees"

/** 生成不与现有工作区重名的目录名，冲突时追加 " (n)" 后缀。 */
internal fun uniqueName(base: String, existing: Set<String>): String {
    if (base !in existing) return base
    var i = 2
    while ("$base ($i)" in existing) i++
    return "$base ($i)"
}
