package com.aicode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import com.aicode.feature.plugin.presentation.PluginEntryContext

/** 大屏右栏默认占宽比，以及拖拽分栏的上下限——两边都至少留 30% 宽度。 */
internal const val DEFAULT_PANE_SPLIT = 0.5f
internal const val MIN_PANE_SPLIT = 0.3f
internal const val MAX_PANE_SPLIT = 0.7f

/**
 * 右栏 / 手机内容区共用的面板可见性状态。
 *
 * 宽屏渲染完整工作台，窄屏只渲染 EDITOR，其余 kind 仍走各自全屏路由；
 * 宽度只改布局，不另存一份编辑器可见性，旋屏不会互相抢状态。
 */
@Stable
internal class EditorSurfaceState(
    private val paneKindState: MutableState<WorkbenchPaneKind>,
    private val paneSplitState: MutableState<Float>,
    private val panePluginKeyState: MutableState<String>,
    private val panePluginContextState: MutableState<PluginEntryContext>,
    private val latestExpanded: State<Boolean>,
    private val hasEditorTabs: () -> Boolean
) {
    var paneKind: WorkbenchPaneKind
        get() = paneKindState.value
        set(value) {
            paneKindState.value = value
        }

    var paneSplit: Float
        get() = paneSplitState.value
        set(value) {
            paneSplitState.value = value
        }

    var panePluginKey: String
        get() = panePluginKeyState.value
        set(value) {
            panePluginKeyState.value = value
        }

    var panePluginContext: PluginEntryContext
        get() = panePluginContextState.value
        set(value) {
            panePluginContextState.value = value
        }

    fun closeEditorSurface() {
        if (paneKind == WorkbenchPaneKind.EDITOR) paneKind = WorkbenchPaneKind.NONE
    }

    fun openEditorSurface() {
        if (!hasEditorTabs()) return
        paneKind = WorkbenchPaneKind.EDITOR
    }

    // 手机手动回到某个会话/搜索结果时只隐藏编辑器，标签与文档继续保留。
    fun revealChatOnPhone() {
        if (!latestExpanded.value && paneKind == WorkbenchPaneKind.EDITOR) {
            paneKind = WorkbenchPaneKind.NONE
        }
    }
}

@Composable
internal fun rememberEditorSurfaceState(
    latestExpanded: State<Boolean>,
    hasEditorTabs: () -> Boolean
): EditorSurfaceState {
    val paneKind = rememberSaveable { mutableStateOf(WorkbenchPaneKind.NONE) }
    val panePluginKey = rememberSaveable { mutableStateOf("") }
    val panePluginContext = remember { mutableStateOf(PluginEntryContext()) }
    val paneSplit = rememberSaveable { mutableFloatStateOf(DEFAULT_PANE_SPLIT) }
    return remember {
        EditorSurfaceState(
            paneKindState = paneKind,
            paneSplitState = paneSplit,
            panePluginKeyState = panePluginKey,
            panePluginContextState = panePluginContext,
            latestExpanded = latestExpanded,
            hasEditorTabs = hasEditorTabs
        )
    }
}
