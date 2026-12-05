package com.aicode.feature.terminal.presentation.component

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalChromeLayoutTest {

    @Test
    fun landscapePhoneWithTallIme_collapsesChrome() {
        // 手机横屏 + 键盘：屏幕 393dp，键盘 192dp，只剩 201dp 给终端与固定栏。
        assertTrue(shouldCollapseTerminalChrome(screenHeightDp = 393, imeHeightDp = 192f))
    }

    @Test
    fun tabletWithIme_keepsChrome() {
        assertFalse(shouldCollapseTerminalChrome(screenHeightDp = 800, imeHeightDp = 320f))
    }

    @Test
    fun imeHidden_keepsChrome() {
        assertFalse(shouldCollapseTerminalChrome(screenHeightDp = 360, imeHeightDp = 0f))
    }

    @Test
    fun threshold_isExclusive() {
        // 600 - 280 = 320，恰好等于阈值不收起；再高 1dp 就收起。
        assertFalse(shouldCollapseTerminalChrome(screenHeightDp = 600, imeHeightDp = 280f))
        assertTrue(shouldCollapseTerminalChrome(screenHeightDp = 600, imeHeightDp = 281f))
    }
}