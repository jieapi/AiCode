package com.aicode.feature.plugin.presentation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 插件文件选择器的根界面宿主：观察待处理请求并拉起系统文件选择器。 */
@Composable
internal fun PluginFilePickerHost(viewModel: PluginFilePickerViewModel) {
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val singleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        viewModel.deliver(listOfNotNull(uri))
    }
    val multipleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.deliver(uris)
    }
    LaunchedEffect(pending?.id) {
        val id = pending?.id ?: return@LaunchedEffect
        val request = viewModel.takeForLaunch(id) ?: return@LaunchedEffect
        try {
            val types = request.mimeTypes.toTypedArray()
            if (request.multiple) multipleLauncher.launch(types) else singleLauncher.launch(types)
        } catch (e: Exception) {
            viewModel.fail("NO_ACTIVITY", e.message ?: "cannot launch file picker")
        }
    }
}
