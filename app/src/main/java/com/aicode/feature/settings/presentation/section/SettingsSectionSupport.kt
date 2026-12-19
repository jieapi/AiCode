package com.aicode.feature.settings.presentation.section

import kotlinx.coroutines.CoroutineScope

/**
 * 设置分区状态持有者的基类。Hilt 构造 holder 时 ViewModel 尚不存在、拿不到 viewModelScope，
 * 所以由 SettingsViewModel 在构造完成后按分区顺序调用 [attach]，holder 在 [onAttached] 里启动收集与订阅。
 */
abstract class SectionStateHolder {
    protected lateinit var viewModelScope: CoroutineScope
        private set

    fun attach(viewModelScope: CoroutineScope) {
        this.viewModelScope = viewModelScope
        onAttached()
    }

    protected open fun onAttached() = Unit
}

/** SHA-256 十六进制摘要，用于公告内容比对：内容更新则哈希变，自动重新弹出。 */
internal fun sha256(text: String): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
