package com.aicode.feature.plugin.data

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把开发者目录打成插件包，复用现有 zip 校验与安装管线。
 *
 * 只接受普通文件，跳过符号链接与常见构建/依赖目录。限额**直接复用
 * [PluginPackageReader.Limits] 的默认值**，不再自维护一份：此前这里写的是 2000 文件 / 64 MiB，
 * 而安装器只收 512 文件 / 32 MiB，侧载会出现「打包成功、安装被拒」且报错点远离真实原因。
 */
object PluginDevPackageBuilder {

    private val LIMITS = PluginPackageReader.Limits()
    private val SKIPPED_DIRS = setOf(".git", "node_modules", ".venv", "__pycache__", ".idea")

    fun zip(sourceDir: File, target: File) {
        require(sourceDir.isDirectory) { "not a directory: ${sourceDir.path}" }
        target.parentFile?.mkdirs()
        val root = sourceDir.canonicalFile.toPath()
        var files = 0
        var bytes = 0L
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            sourceDir.walkTopDown()
                .filter { file ->
                    file.isFile && file.relativeTo(sourceDir).invariantSeparatorsPath
                        .split('/').none { it in SKIPPED_DIRS }
                }
                .sortedBy { it.relativeTo(sourceDir).invariantSeparatorsPath }
                .forEach { file ->
                    if (!file.canonicalFile.toPath().startsWith(root)) return@forEach
                    files++
                    if (files > LIMITS.maxEntries) {
                        throw IllegalArgumentException("too many files: ${LIMITS.maxEntries}")
                    }
                    val size = file.length()
                    if (size > LIMITS.maxEntryBytes) {
                        throw IllegalArgumentException(
                            "file too large: ${file.relativeTo(sourceDir).invariantSeparatorsPath}"
                        )
                    }
                    bytes += size
                    if (bytes > LIMITS.maxTotalBytes) {
                        throw IllegalArgumentException("package too large: ${LIMITS.maxTotalBytes} bytes")
                    }
                    val name = file.relativeTo(sourceDir).invariantSeparatorsPath
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
        }
        // 逐文件累计的是未压缩体积，压缩包本身另有一道上限；这里在落盘后复核，与安装器判定一致。
        if (target.length() > LIMITS.maxArchiveBytes) {
            target.delete()
            throw IllegalArgumentException("archive too large: ${LIMITS.maxArchiveBytes} bytes")
        }
    }
}
