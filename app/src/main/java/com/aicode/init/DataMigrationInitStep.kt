package com.aicode.init

import com.aicode.AIEditorApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 执行旧凭据与敏感字段的启动时迁移。 */
class DataMigrationInitStep(private val appScope: CoroutineScope) : AppInitStep {
    override fun execute(app: AIEditorApp) {
        // 启动即把旧 Room git 凭据一次性迁移到 git-credentials 文件（真源已迁到文件，删表由迁移器完成）。
        appScope.launch {
            app.legacyCredentialMigrator.migrateIfNeeded()
        }
        // 启动即把历史明文的敏感字段（API Key、密码、私钥文件）加密回写。
        appScope.launch {
            app.secretEncryptionMigrator.migrateIfNeeded()
        }
        // 启动即把旧版明文的 git 凭据文件迁移为编码格式。
        appScope.launch {
            app.fileCredentialRepository.migrateToEncoded()
        }
        // 启动即把旧的两处 GitHub 镜像设置合并为偏好设置里的唯一配置（在仓库数据刷新之前完成）。
        appScope.launch {
            app.githubMirrorSettingsRepository.migrateLegacyIfNeeded()
        }
    }
}
