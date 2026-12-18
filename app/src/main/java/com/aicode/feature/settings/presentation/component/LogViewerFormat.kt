package com.aicode.feature.settings.presentation.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.aicode.core.theme.LogLevelColors
import com.aicode.core.util.LogLevel

/** 等级主题色：统一使用 LogLevelColors 调色板。 */
internal fun logLevelColor(level: LogLevel): Color = when (level) {
    LogLevel.VERBOSE -> LogLevelColors.Verbose
    LogLevel.DEBUG -> LogLevelColors.Debug
    LogLevel.INFO -> LogLevelColors.Info
    LogLevel.WARN -> LogLevelColors.Warn
    LogLevel.ERROR -> LogLevelColors.Error
    LogLevel.NONE -> LogLevelColors.None
}

/** 把关键字所有忽略大小写匹配的高亮样式叠加到已有 [AnnotatedString] 上。 */
internal fun highlightQueryText(
    source: AnnotatedString,
    query: String,
    highlightColor: Color
): AnnotatedString {
    if (query.isBlank()) return source
    val text = source.text
    var idx = text.indexOf(query, ignoreCase = true)
    if (idx < 0) return source
    return buildAnnotatedString {
        append(source)
        while (idx >= 0) {
            addStyle(
                style = SpanStyle(
                    background = highlightColor,
                    fontWeight = FontWeight.SemiBold
                ),
                start = idx,
                end = idx + query.length
            )
            idx = text.indexOf(query, startIndex = idx + query.length, ignoreCase = true)
        }
    }
}

internal fun formatLogSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
    else -> String.format(java.util.Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
