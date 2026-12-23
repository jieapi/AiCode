package com.aicode.feature.agent.presentation.component

import android.app.Application
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * 流式期间重组范围的回归测试：模型逐字输出与打字机进度都不得重组持有它们的调用方，
 * 只有读取渲染进度的那一个叶子重组。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class StreamingRecompositionScopeTest {
    @Test
    fun typewriter_progress_recomposes_only_the_reader_leaf() = runTest {
        val fixture = TypewriterComposition(this)
        try {
            fixture.settle()
            fixture.upstream.value = "第一段"
            fixture.pumpFrames()
            assertTrue(fixture.renderedText().isNotEmpty())
            // 首帧恢复与上游首次有字各重组调用方一次，此后进度推进不应再波及它。
            val ownerPassesBefore = fixture.ownerPasses

            fixture.upstream.value = "第一段，继续输出第二段内容"
            val leafPassesBefore = fixture.leafPasses
            repeat(12) { fixture.frame(24) }
            // 进度推进期间：持有状态的调用方一次都不重组，只有读取进度的叶子在重组。
            assertEquals(ownerPassesBefore, fixture.ownerPasses)
            assertTrue(fixture.leafPasses > leafPassesBefore)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun settled_turns_true_once_the_text_is_fully_rendered() = runTest {
        val fixture = TypewriterComposition(this)
        try {
            fixture.settle()
            fixture.upstream.value = "完整的回复"
            fixture.pumpFrames()
            // 上游结束后把 active 置为 false，剩余文字按恒定速率打完。
            fixture.active.value = false
            repeat(24) { fixture.frame(32) }
            assertEquals("完整的回复", fixture.renderedText())
            assertTrue(fixture.settled())
        } finally {
            fixture.close()
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    private class TypewriterComposition(private val scope: TestScope) : AutoCloseable {
        val owner = TestLifecycleOwner()
        val upstream = mutableStateOf("")
        val active = mutableStateOf(true)
        private val frameClock = BroadcastFrameClock()
        private var frameNanos = 0L
        var ownerPasses = 0
            private set
        var leafPasses = 0
            private set
        private lateinit var typewriter: TypewriterText
        private val recomposer = Recomposer(scope.backgroundScope.coroutineContext + frameClock)
        private val composition = Composition(object : AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index: Int, instance: Unit) = Unit
            override fun insertBottomUp(index: Int, instance: Unit) = Unit
            override fun remove(index: Int, count: Int) = Unit
            override fun move(from: Int, to: Int, count: Int) = Unit
            override fun onClear() = Unit
        }, recomposer)

        init {
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            scope.backgroundScope.launch(frameClock) {
                recomposer.runRecomposeAndApplyChanges()
            }
            composition.setContent {
                typewriter = rememberTypewriterStreamingText(text = upstream, active = active.value)
                // 调用方作用域：组合体内没有读取打字进度，所以不应随进度重组。
                SideEffect { ownerPasses++ }
                ReaderLeaf(typewriter.text)
            }
        }

        @Composable
        private fun ReaderLeaf(text: State<String>) {
            val rendered = text.value
            SideEffect {
                checkNotNull(rendered)
                leafPasses++
            }
        }

        fun settle() {
            repeat(4) { frame(16) }
        }

        fun pumpFrames() {
            repeat(6) { frame(24) }
        }

        fun frame(millis: Long) {
            Snapshot.sendApplyNotifications()
            scope.runCurrent()
            frameNanos += millis * 1_000_000L
            frameClock.sendFrame(frameNanos)
            scope.runCurrent()
            Snapshot.sendApplyNotifications()
            scope.runCurrent()
        }

        fun renderedText(): String = typewriter.text.value

        fun settled(): Boolean = typewriter.settled.value

        override fun close() {
            composition.dispose()
            recomposer.cancel()
            scope.runCurrent()
        }
    }
}
