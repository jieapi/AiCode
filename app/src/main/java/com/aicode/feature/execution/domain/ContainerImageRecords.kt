package com.aicode.feature.execution.domain

import kotlinx.serialization.Serializable

/** 下载镜像页里已下载/已安装的镜像记录，跨重启保留。 */
@Serializable
data class DownloadedImageRecord(
    val entryId: String,
    val fileUri: String,
    /**
     * 下载当时的版本号（如 `3.21.8` / `12.15`）。
     * 目录版本会随上游刷新，而磁盘上的文件不会跟着变，靠它才能判断「已下载的是不是旧补丁」。
     * 空串表示升级前留下的旧记录，此时由 [effectiveVersion] 退回文件名解析。
     */
    val version: String = "",
    val installed: Boolean = false
)

/**
 * 磁盘上这份下载文件的版本号：记录字段优先；升级前的旧记录没有该字段，
 * 退回从下载文件名解析（文件名一直带版本号），这样旧记录也能正确提示「有新版」，不必做数据迁移。
 * 两者都拿不到时返回空串，调用方按「不知道版本」处理，不误报。
 */
fun DownloadedImageRecord.effectiveVersion(): String =
    version.takeIf { it.isNotBlank() } ?: versionFromDownloadFileName(entryId, fileUri)
