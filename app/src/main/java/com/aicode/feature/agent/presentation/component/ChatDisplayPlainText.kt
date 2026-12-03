package com.aicode.feature.agent.presentation.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp

/**
 * 插件聊天显示转化的独立渲染点：只接受纯文本。
 *
 * 刻意不经过 [MarkdownContent]：插件输出不解析 Markdown 图片、链接、HTML 或远程资源，
 * 也不进入 Markdown 解析缓存。外层的选区由调用方负责；字号与正文 Markdown 保持一致，
 * 使转化前后行高不跳变。复制、更多、分享等操作仍应读取原始 AgentUIMessage.content。
 */
@Composable
internal fun ChatDisplayPlainText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp)
    )
}