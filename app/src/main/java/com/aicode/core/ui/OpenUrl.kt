package com.aicode.core.ui

import android.content.Intent
import android.net.Uri

/** 用隐式 Intent 打开浏览器，捕获异常避免崩溃。 */
internal fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
