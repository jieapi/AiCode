package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatScrollFollowStateTest {
    private fun createState(
        followBottom: Boolean = true,
        userScrollGesture: Boolean = false,
    ): ChatScrollFollowState = ChatScrollFollowState(
        listState = LazyListState(),
        scope = CoroutineScope(Job()),
        followBottomState = mutableStateOf(followBottom),
        positionedSessionState = mutableStateOf("s1"),
        reservePx = mutableStateOf(0),
        isBusy = mutableStateOf(true),
        messagesReady = mutableStateOf(true),
        messageCount = mutableStateOf(1),
        renderedItemCount = mutableStateOf(1),
    ).apply { this.userScrollGesture = userScrollGesture }

    @Test
    fun itemToggle_pausesFollowWithoutArmingGestureSettleTimer() {
        val state = createState(followBottom = true, userScrollGesture = false)
        state.onToolItemToggled()
        assertFalse(state.followBottom)
        assertFalse("展开/收起不得启动 150ms 手势收尾恢复计时", state.userScrollGesture)
    }

    @Test
    fun userInputPreScroll_pausesFollowAndMarksGesture() {
        val state = createState(followBottom = true)
        val consumed = state.userScrollConnection.onPreScroll(
            Offset(0f, -24f),
            NestedScrollSource.UserInput,
        )
        assertEquals(Offset.Zero, consumed)
        assertFalse(state.followBottom)
        assertTrue(state.userScrollGesture)
    }

    @Test
    fun layoutSideEffectScroll_doesNotMarkUserGestureOrChangeFollow() {
        val state = createState(followBottom = true)
        state.userScrollConnection.onPreScroll(Offset(0f, 32f), NestedScrollSource.SideEffect)
        assertTrue(state.followBottom)
        assertFalse(state.userScrollGesture)
    }
}
