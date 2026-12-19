package com.aicode.feature.workspace.domain.model

import kotlinx.serialization.Serializable
import com.aicode.core.workspace.model.WorkspaceRef

/**
 * 某个执行后端实例内的侧栏展示偏好。
 *
 * [order]、[collapsed] 与 [names] 的键都是该实例的 [WorkspaceRef.workspaceId]；
 * 即使不同实例恰好使用相同的 workspaceId，也互不影响。
 */
@Serializable
data class WorkspaceSidebarPreferences(
    val backendInstanceId: String = "",
    val order: List<String> = emptyList(),
    val collapsed: Set<String> = emptySet(),
    val names: Map<String, String> = emptyMap()
) {
    /** 本机展示名；只对 [WorkspaceRef.backendInstanceId] 与当前实例一致的 ref 生效。 */
    fun alias(ref: WorkspaceRef): String? =
        if (ref.backendInstanceId == backendInstanceId) names[ref.workspaceId] else null

    /** 是否折叠；只对 [WorkspaceRef.backendInstanceId] 与当前实例一致的 ref 生效。 */
    fun isCollapsed(ref: WorkspaceRef): Boolean =
        ref.backendInstanceId == backendInstanceId && ref.workspaceId in collapsed

    /**
     * 按手动顺序排列本实例的工作区：已记录的 ID 按 [order] 排列，未记录的保持传入顺序
     * 附在后面；其他实例的 ref 原样保留在输入中的位置。
     */
    fun orderedRefs(refs: List<WorkspaceRef>): List<WorkspaceRef> {
        if (refs.size < 2) return refs
        val indices = order.withIndex().associate { (index, workspaceId) -> workspaceId to index }
        val sortedMine = refs
            .filter { it.backendInstanceId == backendInstanceId }
            .sortedBy { indices[it.workspaceId] ?: Int.MAX_VALUE }
        if (sortedMine.size == refs.size) return sortedMine
        val iterator = sortedMine.iterator()
        return refs.map { ref ->
            if (ref.backendInstanceId == backendInstanceId) iterator.next() else ref
        }
    }
}
