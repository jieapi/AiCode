package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 插件 `workspaceList` / `workspaceCreate` / `workspaceDelete` / `workspaceSelect` handlers 的工作区策略。 */
internal class PluginBackendWorkspace(
    private val support: PluginBackendSupport
) {

    /** 若插件声明了 `workspaceList` handler，向插件拉取其工作区列表。 */
    suspend fun listWorkspaces(): List<Workspace> {
        val handler = support.definition.handlers.workspaceList ?: return emptyList()
        val obj = support.callJson(
            handler = handler,
            args = buildJsonObject { put("backendId", support.id) }
        )
        val arr = (obj["workspaces"] ?: obj["items"]) as? JsonArray ?: return emptyList()
        val defaultType = if (support.capabilities.isRemoteEnvironment) WorkspaceType.REMOTE else WorkspaceType.INTERNAL
        return arr.mapNotNull { el -> parseWorkspace(el as? JsonObject ?: return@mapNotNull null, defaultType) }
    }

    /** 若插件声明了 `workspaceCreate` handler，请求插件新建工作区。 */
    suspend fun createWorkspace(name: String, parentId: String? = null): Workspace? {
        val handler = support.definition.handlers.workspaceCreate ?: return null
        val obj = support.callJson(
            handler = handler,
            args = buildJsonObject {
                put("backendId", support.id)
                put("name", name)
                if (parentId != null) put("parentId", parentId)
            }
        )
        val wsObj = obj["workspace"] as? JsonObject ?: obj
        val defaultType = if (support.capabilities.isRemoteEnvironment) WorkspaceType.REMOTE else WorkspaceType.INTERNAL
        return parseWorkspace(wsObj, defaultType)
    }

    /** 若插件声明了 `workspaceDelete` handler，请求插件删除工作区。 */
    suspend fun deleteWorkspace(workspaceId: String): Boolean {
        val handler = support.definition.handlers.workspaceDelete ?: return false
        val obj = support.callJson(
            handler = handler,
            args = buildJsonObject {
                put("backendId", support.id)
                put("workspaceId", workspaceId)
            }
        )
        return obj["ok"]?.booleanVal() ?: true
    }

    /** 若插件声明了 `workspaceSelect` handler，通知插件当前激活的工作区切换。 */
    suspend fun selectWorkspace(workspace: Workspace): Boolean {
        val handler = support.definition.handlers.workspaceSelect ?: return true
        val obj = support.callJson(
            handler = handler,
            args = buildJsonObject {
                put("backendId", support.id)
                put("workspaceId", workspace.id)
                put("name", workspace.name)
                put("path", workspace.path)
            }
        )
        return obj["ok"]?.booleanVal() ?: true
    }

    private fun parseWorkspace(obj: JsonObject, defaultType: WorkspaceType): Workspace? {
        val name = obj["name"]?.stringVal()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val path = obj["path"]?.stringVal()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val wsId = obj["id"]?.stringVal()?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw PluginHostException("WORKSPACE_INVALID", "workspace.id is required")
        val available = obj["available"]?.booleanVal() ?: true
        val group = obj["group"]?.stringVal()?.trim().orEmpty()
        val caps = when (val raw = obj["capabilities"]) {
            null -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> throw PluginHostException("PARAM_INVALID", "workspace capabilities must be an object")
        }
        fun capability(key: String): Boolean {
            val raw = caps[key] ?: return true
            return raw.booleanVal()
                ?: throw PluginHostException("PARAM_INVALID", "workspace capabilities.$key must be a boolean")
        }
        val canCreateChild = capability("createChild")
        val canDelete = capability("delete")
        capability("git")
        return Workspace(
            name = name,
            path = path,
            type = defaultType,
            available = available,
            id = wsId,
            backendId = support.id,
            group = group,
            canCreateChild = canCreateChild,
            canDelete = canDelete
        )
    }
}
