package com.aicode.core.net

import kotlinx.coroutines.flow.Flow

/** GitHub 加速镜像的只读来源；由 settings 实现并 Hilt 绑定，core 不依赖具体存储。 */
interface GitHubMirrorLookup {
    /** 当前镜像前缀；空字符串表示直连。 */
    val mirror: Flow<String>
}
