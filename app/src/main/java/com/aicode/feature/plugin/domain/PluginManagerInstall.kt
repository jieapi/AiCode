package com.aicode.feature.plugin.domain

import com.aicode.core.theme.PreparedThemePack
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.ExtractedPackage
import com.aicode.feature.plugin.data.PackageReadResult
import com.aicode.feature.plugin.data.PluginInstallTransaction
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import com.aicode.feature.plugin.data.SOURCE_PACKAGE
import com.aicode.feature.plugin.runtime.PluginDependencyResult
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class StagedPackage(
    val pkg: ExtractedPackage,
    val manifest: PluginManifest,
    val content: PluginContent
)

internal suspend fun PluginManager.preparePluginDependencies(id: String): PluginDependencyResult = withContext(Dispatchers.IO) {
    ensureLoaded()
    val plugin = mutex.withLock { _plugins.value.firstOrNull { it.id == id } }
        ?: return@withContext PluginDependencyResult.Failed("插件不存在")
    val runtime = plugin.content.runtime
        ?: return@withContext PluginDependencyResult.Failed("插件没有运行时，无需依赖")
    val preparer = dependencyPreparer
        ?: return@withContext PluginDependencyResult.Failed("依赖准备不可用")
    val fingerprint = dependencyStore.fingerprint(runtime)
    val result = preparer.prepare(runtime)
    val cacheSaved = if (result is PluginDependencyResult.Ready) {
        runCatching {
            val output = dependencyStore.dependencyOutput(runtime.installDir)
            if (!dependencyStore.isReady(id, fingerprint) && output.exists()) {
                dependencyStore.capture(runtime, fingerprint)
            }
            if (dependencyStore.isReady(id, fingerprint)) {
                dependencyStore.link(runtime.installDir, fingerprint, id)
            }
            dependencyStore.isReady(id, fingerprint)
        }.getOrDefault(false)
    } else false
    val prepared = result
    val saved = mutateRecords { current ->
        val installed = current.firstOrNull { it.id == id } ?: return@mutateRecords null
        if (!sameInstallation(installed.record, plugin.record)) return@mutateRecords null
        current.map { installed ->
            if (installed.id != id) installed else {
                val record = when (prepared) {
                    is PluginDependencyResult.Ready -> installed.record.copy(
                        dependenciesReady = true,
                        dependenciesHash = prepared.hash,
                        dependencyFingerprint = fingerprint.takeIf { cacheSaved }
                    )
                    else -> installed.record.copy(
                        dependenciesReady = false,
                        dependenciesHash = null,
                        dependencyFingerprint = null
                    )
                }
                installed.copy(record = record)
            }
        }.also { next -> store.save(next.map { it.record }) }
    }
    if (saved) prepared else PluginDependencyResult.Failed(
        "Plugin changed or dependency state could not be saved",
        code = "STATE_NOT_SAVED"
    )
}

private fun PluginManager.preserveExistingDependencies(
    existing: InstalledPlugin?,
    pending: StagedPackage
): String? {
    val oldRuntime = existing?.content?.runtime ?: return null
    val newRuntime = pending.content.runtime ?: return null
    val newFingerprint = runCatching { dependencyStore.fingerprint(newRuntime) }.getOrNull() ?: return null
    val recorded = existing.record.dependencyFingerprint
    if (recorded == newFingerprint && dependencyStore.isReady(existing.id, recorded)) return recorded
    val oldOutput = dependencyStore.dependencyOutput(oldRuntime.installDir)
    if (!oldOutput.exists() || java.nio.file.Files.isSymbolicLink(oldOutput.toPath())) return null
    val oldFingerprint = runCatching { dependencyStore.fingerprint(oldRuntime) }.getOrNull() ?: return null
    if (oldFingerprint != newFingerprint) return null
    return runCatching {
        if (!dependencyStore.isReady(existing.id, oldFingerprint)) {
            dependencyStore.capture(oldRuntime, oldFingerprint)
        }
        oldFingerprint.takeIf { dependencyStore.isReady(existing.id, it) }
    }.getOrNull()
}

private fun PluginManager.sameInstallation(current: PluginRecord, prepared: PluginRecord): Boolean =
    if (prepared.installRevision != null) current.installRevision == prepared.installRevision
    else current.installRevision == null && current.installedAt == prepared.installedAt &&
        current.archiveSha256 == prepared.archiveSha256 && current.manifestSha256 == prepared.manifestSha256

/** 读取并校验 [input] 中的插件包，通过后暂存等待 [install]。同一时刻只保留一个待确认的暂存包。 */
internal suspend fun PluginManager.stagePreview(input: InputStream): PluginPreviewResult = withContext(Dispatchers.IO) {
    try {
        mutex.withLock {
            ensureLoaded()
            discardAll()
        }
    } catch (e: IOException) {
        FileLogger.w(PluginManager.TAG, "清理插件暂存包失败", e)
        return@withContext PluginPreviewResult.Failed(listOf(PluginError(PluginErrorCode.STORAGE_FAILED)))
    }
    val token = UUID.randomUUID().toString()
    val dir = File(stagingDir, token)
    when (val read = reader.read(input, dir)) {
        is PackageReadResult.Failed -> PluginPreviewResult.Failed(listOf(read.error))
        is PackageReadResult.Ok -> previewExtracted(token, read.pkg)
    }
}

private fun PluginManager.previewExtracted(token: String, pkg: ExtractedPackage): PluginPreviewResult {
    val manifest = when (val parsed = PluginManifestParser.parse(pkg.manifestText, hostApi)) {
        is ManifestParseResult.Failure -> return rejected(pkg, parsed.errors)
        is ManifestParseResult.Success -> parsed.manifest
    }
    val content = when (val loadedContent = PluginContentLoader.load(pkg.dir, manifest)) {
        is ContentLoadResult.Failed -> return rejected(pkg, loadedContent.errors)
        is ContentLoadResult.Ok -> loadedContent.content
    }
    staged[token] = StagedPackage(pkg, manifest, content)
    val existing = _plugins.value.firstOrNull { it.id == manifest.id }?.record
    return PluginPreviewResult.Ready(
        PluginPreview(
            token = token,
            manifest = manifest,
            content = content,
            installedVersion = existing?.version,
            installedSourceId = existing?.sourceId,
            installedRepository = existing?.repository,
            installedOfficial = existing?.official
        )
    )
}

private fun PluginManager.rejected(pkg: ExtractedPackage, errors: List<PluginError>): PluginPreviewResult {
    val cleaned = cleanup { deleteTree(pkg.dir) }
    return PluginPreviewResult.Failed(
        if (cleaned) errors else errors + PluginError(PluginErrorCode.STORAGE_FAILED)
    )
}

/** 放弃一个待确认的暂存包。 */
internal suspend fun PluginManager.discardStaged(token: String): Boolean = withContext(Dispatchers.IO) {
    mutex.withLock {
        val pending = staged[token] ?: return@withLock false
        if (!cleanup { deleteTree(pending.pkg.dir) }) return@withLock false
        staged.remove(token)
        true
    }
}

private fun PluginManager.discardAll() {
    staged.entries.forEach { (token, pending) ->
        deleteTree(pending.pkg.dir)
        staged.remove(token)
    }
}

/**
 * 安装暂存包。插件清单里的贡献随启用生效，安装不再逐项授权。
 * 新装插件默认停用；同 ID、同类型的更新保留启用状态。来源记录为本次安装的来源。
 */
internal suspend fun PluginManager.commitStagedInstall(
    token: String,
    origin: PluginInstallOrigin
): PluginInstallResult =
    withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoaded()
            val pending = staged[token]
                ?: return@withLock PluginInstallResult.Failed(PluginError(PluginErrorCode.PREVIEW_EXPIRED))
            val manifest = pending.manifest
            try {
                commitInstall(token, pending, origin)
                PluginInstallResult.Installed(manifest.id)
            } catch (e: IOException) {
                FileLogger.e(PluginManager.TAG, "安装插件失败: ${manifest.id}", e)
                PluginInstallResult.Failed(PluginError(PluginErrorCode.STORAGE_FAILED, e.javaClass.simpleName))
            }
        }
    }

private suspend fun PluginManager.commitInstall(token: String, pending: StagedPackage, origin: PluginInstallOrigin) {
    val manifest = pending.manifest
    if (!recoverInterruptedInstall(_plugins.value.map { it.record })) {
        throw IOException("上次安装事务尚未恢复")
    }
    installedDir.mkdirs()
    val target = File(installedDir, manifest.id)
    val backup = File(installedDir, "${manifest.id}${PluginManager.REPLACED_SUFFIX}")
    deleteTree(backup)

    val existing = _plugins.value.firstOrNull { it.id == manifest.id }
    if (existing == null) deleteTree(dataDirFor(manifest.id))
    val installRevision = UUID.randomUUID().toString()
    val preservedDependency = preserveExistingDependencies(existing, pending)
    val hasThemes = manifest.themes.isNotEmpty()
    val record = PluginRecord(
        id = manifest.id,
        version = manifest.version.toString(),
        // 启用静态资源不代表同意让后续版本运行脚本。
        enabled = existing?.record?.takeIf { it.hasThemes == hasThemes }?.enabled == true,
        installedAt = clock(),
        origin = origin.kind,
        archiveSha256 = pending.pkg.archiveSha256,
        manifestSha256 = pending.pkg.manifestSha256,
        sourceId = origin.sourceId,
        sourceName = origin.sourceName,
        indexUrl = origin.indexUrl,
        repository = origin.repository,
        official = origin.official,
        dependenciesReady = preservedDependency != null,
        dependenciesHash = preservedDependency,
        dependencyFingerprint = preservedDependency,
        sourceKind = SOURCE_PACKAGE,
        devDirName = null,
        installRevision = installRevision,
        hasThemes = hasThemes
    )
    val themePluginId = manifest.id.takeIf { record.hasThemes || existing?.record?.hasThemes == true }
    val prepared = if (record.hasThemes) {
        val repository = themePackRepository ?: throw IOException("主题包存储不可用")
        checkCleanupParents(pending.pkg.dir)
        if (!Files.isDirectory(pending.pkg.dir.toPath(), NOFOLLOW_LINKS)) {
            throw IOException("主题包暂存目录无效")
        }
        repository.prepare(manifest.id, installRevision, pending.pkg.dir, pending.content.themes.associate { it.localId to it.spec })
    } else emptyMap()

    var transactionSaved = false
    var movedOld = false
    var movedNew = false
    val others = _plugins.value.filter { it.id != manifest.id }
    val installed: InstalledPlugin
    try {
        val transaction = PluginInstallTransaction(manifest.id, installRevision, entryExists(target))
        store.saveInstallTransaction(transaction)
        transactionSaved = true
        if (transaction.hadPrevious) {
            moveDirectory(target, backup)
            movedOld = true
        }
        moveDirectory(pending.pkg.dir, target)
        movedNew = true
        if (preservedDependency != null) {
            dependencyStore.link(target, preservedDependency, manifest.id)
        }
        installed = loadInstalled(record, prepared)
        if (themePluginId != null && installed.status != PluginStatus.OK) {
            throw IOException("无法读取将要安装的插件: ${manifest.id}")
        }
        saveRecords(others.map { it.record } + record, themePluginId, if (record.enabled) prepared else emptyMap())
    } catch (e: IOException) {
        // 只在 registry 提交前回滚；恢复失败时保留私有事务与备份供下次重试。
        try {
            if (movedNew) moveDirectory(target, pending.pkg.dir)
            if (movedOld) moveDirectory(backup, target)
            if (transactionSaved) store.clearInstallTransaction()
        } catch (rollback: IOException) {
            e.addSuppressed(rollback)
        }
        if (record.hasThemes) themePackRepository?.prunePrepared(manifest.id, existing?.record?.installRevision)
        throw e
    }
    staged.remove(token)
    publish(others + installed)
    cleanup {
        deleteTree(backup)
        store.clearInstallTransaction()
    }
    if (themePluginId != null) {
        themePackRepository?.prunePrepared(themePluginId, installRevision.takeIf { record.hasThemes })
    }
}

internal suspend fun PluginManager.removeInstalled(id: String): Boolean = withContext(Dispatchers.IO) {
    mutex.withLock {
        ensureLoaded()
        val current = _plugins.value
        val target = current.firstOrNull { it.id == id } ?: return@withLock false
        val next = current.filter { it.id != id }
        if (!cleanup { saveRecords(next.map { it.record }, id.takeIf { target.record.hasThemes }) }) return@withLock false
        publish(next)
        if (target.record.hasThemes) themePackRepository?.prunePrepared(id, null)
        val installedDeleted = cleanup { deleteTree(File(installedDir, id)) }
        val dataDeleted = cleanup { deleteTree(dataDirFor(id)) }
        val dependenciesDeleted = cleanup { dependencyStore.deleteForPlugin(id) }
        installedDeleted && dataDeleted && dependenciesDeleted
    }
}

/**
 * 从开发目录登记开发插件：不拷贝到安装目录，也不替换同清单 ID 的正式插件。
 * 同目录重复登记时保留启用状态；读取失败时返回具体错误，不改变现状。
 */
internal suspend fun PluginManager.registerDevDirectory(dirName: String): DevRegistrationResult = withContext(Dispatchers.IO) {
    mutex.withLock {
        ensureLoaded()
        val dir = developmentDir(dirName)
        val parsed = readDevelopmentManifestResult(dir)
            ?: return@withLock DevRegistrationResult.Failed(listOf(PluginError(PluginErrorCode.MANIFEST_MISSING, PluginPackageReader.MANIFEST_FILE)))
        val manifest = (parsed as? ManifestParseResult.Success)?.manifest
            ?: return@withLock DevRegistrationResult.Failed((parsed as ManifestParseResult.Failure).errors)
        if (manifest.themes.isNotEmpty()) {
            return@withLock DevRegistrationResult.Failed(listOf(PluginError(PluginErrorCode.THEME_DEV_UNSUPPORTED)))
        }
        val id = PluginManifestParser.developmentPluginId(manifest.id)
        val record = PluginRecord(
            id = id,
            version = manifest.version.toString(),
            enabled = _plugins.value.firstOrNull { it.id == id }?.record?.enabled == true,
            installedAt = clock(),
            origin = PluginInstallOrigin().kind,
            archiveSha256 = directoryFingerprint(dir),
            manifestSha256 = PluginPackageReader.sha256Hex(File(dir, PluginPackageReader.MANIFEST_FILE).readBytes()),
            sourceKind = SOURCE_DEVELOPMENT,
            devDirName = dirName,
            installRevision = UUID.randomUUID().toString()
        )
        val loaded = loadDevelopment(record, dir)
        if (loaded.status != PluginStatus.OK) {
            return@withLock DevRegistrationResult.Failed(
                loaded.errors.ifEmpty { listOf(PluginError(PluginErrorCode.CONTENT_INVALID, loaded.status.name)) }
            )
        }
        store.save(_plugins.value.filter { it.id != id }.map { it.record } + loaded.record)
        publish(_plugins.value.filter { it.id != id } + loaded)
        DevRegistrationResult.Registered(loaded)
    }
}

/** 开发目录保存后直接重读清单与贡献，不重新打包或触碰正式安装目录。 */
internal suspend fun PluginManager.reloadDevDirectory(dirName: String): Boolean = withContext(Dispatchers.IO) {
    mutex.withLock {
        ensureLoaded()
        val dir = developmentDir(dirName)
        val manifest = readDevelopmentManifest(dir) ?: return@withLock false
        val current = _plugins.value.firstOrNull {
            it.record.sourceKind == SOURCE_DEVELOPMENT && it.record.devDirName == dirName
        } ?: return@withLock false
        if (manifest.themes.isNotEmpty() || PluginManifestParser.developmentPluginId(manifest.id) != current.record.id) return@withLock false
        val updated = current.record.copy(
            version = manifest.version.toString(),
            manifestSha256 = PluginPackageReader.sha256Hex(File(dir, PluginPackageReader.MANIFEST_FILE).readBytes()),
            archiveSha256 = directoryFingerprint(dir),
            dependenciesReady = current.record.dependenciesReady,
            dependenciesHash = current.record.dependenciesHash,
            dependencyFingerprint = current.record.dependencyFingerprint,
            installRevision = UUID.randomUUID().toString()
        )
        val loaded = loadDevelopment(updated, dir)
        if (loaded.status != PluginStatus.OK) return@withLock false
        val effectiveRecord = loaded.record
        store.save(_plugins.value.filter { it.id != current.id }.map { it.record } + effectiveRecord)
        publish(_plugins.value.filter { it.id != current.id } + loaded)
        true
    }
}

private fun PluginManager.loadDevelopment(record: PluginRecord, dir: File): InstalledPlugin {
    val manifest = readDevelopmentManifest(dir)
        ?: return InstalledPlugin(record, PluginStatus.MISSING, null, PluginContent())
    if (manifest.themes.isNotEmpty()) {
        return InstalledPlugin(record, PluginStatus.INVALID, manifest, PluginContent(), listOf(PluginError(PluginErrorCode.THEME_DEV_UNSUPPORTED)))
    }
    return when (val content = PluginContentLoader.load(dir, manifest, record.installRevision, pluginId = record.id)) {
        is ContentLoadResult.Failed -> InstalledPlugin(record, PluginStatus.CORRUPTED, manifest, PluginContent(), content.errors)
        is ContentLoadResult.Ok -> InstalledPlugin(
            refreshDependencyState(record, content.content),
            PluginStatus.OK,
            manifest,
            content.content
        )
    }
}

private fun PluginManager.developmentDir(dirName: String): File {
    val root = devDir.canonicalFile
    val dir = File(root, dirName).canonicalFile
    if (!dir.toPath().startsWith(root.toPath())) throw IOException("开发目录越界")
    return dir
}

private fun PluginManager.readDevelopmentManifestResult(dir: File): ManifestParseResult? {
    val file = File(dir, PluginPackageReader.MANIFEST_FILE)
    if (!file.isFile || file.length() > PluginManifestParser.MAX_MANIFEST_BYTES) return null
    return PluginManifestParser.parse(file.readText(), hostApi)
}

private fun PluginManager.readDevelopmentManifest(dir: File): PluginManifest? =
    (readDevelopmentManifestResult(dir) as? ManifestParseResult.Success)?.manifest

private fun PluginManager.directoryFingerprint(dir: File): String = PluginDevSourceFiles.fingerprint(dir)

internal fun PluginManager.loadInstalled(
    record: PluginRecord,
    prepared: Map<String, PreparedThemePack>? = null
): InstalledPlugin {
    fun broken(status: PluginStatus, errors: List<PluginError> = emptyList()) =
        InstalledPlugin(record, status, manifest = null, content = PluginContent(), errors = errors)

    val dir = if (record.sourceKind == SOURCE_DEVELOPMENT && record.devDirName != null) {
        runCatching { developmentDir(record.devDirName) }.getOrNull() ?: File(devDir, "__invalid__")
    } else File(installedDir, record.id)
    val manifestFile = File(dir, PluginPackageReader.MANIFEST_FILE)
    if (!manifestFile.isFile) return broken(PluginStatus.MISSING)
    if (manifestFile.length() > PluginManifestParser.MAX_MANIFEST_BYTES) return broken(PluginStatus.CORRUPTED)

    val bytes = manifestFile.readBytes()
    if (PluginPackageReader.sha256Hex(bytes) != record.manifestSha256) return broken(PluginStatus.CORRUPTED)

    val manifest = when (val parsed = PluginManifestParser.parse(String(bytes, Charsets.UTF_8), hostApi)) {
        is ManifestParseResult.Failure -> return broken(PluginStatus.INVALID, parsed.errors)
        is ManifestParseResult.Success -> parsed.manifest
    }
    val contentId = if (record.sourceKind == SOURCE_DEVELOPMENT) PluginManifestParser.developmentPluginId(manifest.id) else manifest.id
    if (contentId != record.id || manifest.version.toString() != record.version) {
        return broken(PluginStatus.CORRUPTED)
    }
    if (manifest.themes.isNotEmpty() && record.sourceKind != SOURCE_PACKAGE) {
        return broken(PluginStatus.INVALID, listOf(PluginError(PluginErrorCode.THEME_DEV_UNSUPPORTED)))
    }
    val content = PluginContentLoader.load(dir, manifest, record.installRevision, pluginId = record.id) { ref ->
        if (prepared != null) prepared[ref.id]?.spec else record.installRevision?.let { revision ->
            themePackRepository?.loadPrepared(record.id, revision, ref.id)?.spec
        }
    }
    return when (content) {
        is ContentLoadResult.Failed -> InstalledPlugin(record, PluginStatus.CORRUPTED, manifest, PluginContent(), content.errors)
        is ContentLoadResult.Ok -> InstalledPlugin(
            refreshDependencyState(record, content.content),
            PluginStatus.OK,
            manifest,
            content.content
        )
    }
}

/** 修正依赖就绪视图；开发来源的插件直接使用开发目录里的依赖，其余只认独立缓存。不写盘。 */
internal fun PluginManager.refreshDependencyState(record: PluginRecord, content: PluginContent): PluginRecord {
    val runtime = content.runtime ?: return record.copy(dependenciesReady = true)
    val dependency = runtime.dependencies ?: return record.copy(dependenciesReady = true)
    if (record.sourceKind == SOURCE_DEVELOPMENT) {
        val dir = runtime.installDir
        val present = if (dependency.tool == "pip") File(dir, ".venv/bin/python").isFile
        else File(dir, "node_modules").isDirectory
        return record.copy(dependenciesReady = present, dependencyFingerprint = null)
    }
    val hash = runCatching {
        PluginPackageReader.sha256Hex(dependency.file.readBytes())
    }.getOrNull() ?: return record.copy(dependenciesReady = false)
    val fingerprint = runCatching { dependencyStore.fingerprint(runtime) }.getOrNull()
    val ready = fingerprint != null && dependencyStore.isReady(record.id, fingerprint)
    val legacyReady = record.dependenciesReady && record.dependencyFingerprint == null && record.dependenciesHash == hash
    return if (ready || legacyReady) {
        record.copy(dependenciesReady = true, dependencyFingerprint = fingerprint.takeIf { ready })
    } else {
        record.copy(dependenciesReady = false)
    }
}
