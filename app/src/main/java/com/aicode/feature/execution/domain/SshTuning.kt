package com.aicode.feature.execution.domain

import kotlinx.coroutines.flow.Flow

/** 偏好设置首次下发前的 SFTP 并发通道上限兜底值，与设置项默认值一致。 */
const val DEFAULT_SFTP_CHANNEL_LIMIT = 3

/** SSH 运行时调优参数的来源；由设置模块实现。 */
interface SshTuning {

    /** 远程模式下并发的 SFTP 通道数上限，随偏好变化。 */
    val sftpChannelLimit: Flow<Int>
}
