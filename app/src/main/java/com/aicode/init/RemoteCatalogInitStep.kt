package com.aicode.init

import com.aicode.AIEditorApp
import com.aicode.feature.settings.data.local.ProviderPresetLibrary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 启动即异步刷新模型元数据、providers 预设与可下载镜像目录。 */
class RemoteCatalogInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 启动即异步刷新本仓库模型元数据（12h 缓存；失败静默，resolve 兜底内置 assets 数据）。
        appScope.launch {
            app.modelMetadataService.refreshFromNetworkIfStale()
        }
        // 启动即异步刷新仓库 providers.json 预设（12h 缓存；失败静默，兜底本地磁盘与内置 assets）。
        appScope.launch {
            ProviderPresetLibrary.refreshFromNetworkIfStale(app) {
                app.githubMirrorSettingsRepository.mirror.first()
            }
        }
        // 启动即异步刷新可下载镜像目录（12h 缓存；失败静默，兜底本地磁盘与内置 assets）。
        // 目的是让「上游发了安全补丁」不必等 App 发版就能在下载列表里看到。
        appScope.launch {
            app.containerImageCatalog.refreshFromNetworkIfStale()
        }
    }
}
