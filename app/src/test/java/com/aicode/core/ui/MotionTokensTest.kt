package com.aicode.core.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Recomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.aicode.core.theme.Motion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class MotionTokensTest {
    private lateinit var resolver: ContentResolver

    @Before
    fun setUp() {
        resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @After
    fun tearDown() {
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @Test
    fun durations_match_the_values_already_used_across_the_app() {
        assertEquals(150, Motion.DURATION_SHORT_MS)
        assertEquals(200, Motion.DURATION_MEDIUM_MS)
        assertEquals(220, Motion.DURATION_LONG_MS)
        assertEquals(140, Motion.DURATION_EXIT_MS)
        assertEquals(180, Motion.DURATION_COLLAPSE_MS)
        assertEquals(Motion.DURATION_EMPHASIS_MS, PAGE_MOTION_MS)
    }

    @Test
    fun spatial_spring_bounces_slightly_and_effects_spring_does_not_overshoot() {
        val spatial = Motion.spatial<Float>()
        val effects = Motion.effects<Float>()
        assertTrue(spatial.dampingRatio < 1f)
        assertEquals(380f, spatial.stiffness, 0f)
        assertEquals(1f, effects.dampingRatio, 0f)
    }

    @Test
    fun panels_animate_when_motion_is_allowed() = runTest {
        withMotion(resumed = true) { probe ->
            assertTrue(probe.enabled)
            assertTrue(probe.enter != EnterTransition.None)
            assertTrue(probe.exit != ExitTransition.None)
        }
    }

    @Test
    fun panels_jump_to_end_state_when_system_animations_are_off() = runTest {
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        withMotion(resumed = true) { probe ->
            assertFalse(probe.enabled)
            assertEquals(EnterTransition.None, probe.enter)
            assertEquals(ExitTransition.None, probe.exit)
        }
    }

    @Test
    fun motion_is_disabled_below_resumed() = runTest {
        withMotion(resumed = false) { probe ->
            assertFalse(probe.enabled)
            assertEquals(EnterTransition.None, probe.enter)
        }
    }

    @Test
    fun motion_is_disabled_when_host_declares_it_invisible() = runTest {
        withMotion(resumed = true, hostVisible = false) { probe ->
            assertFalse(probe.enabled)
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }

    private class MotionProbe(
        private val scope: TestScope,
        resumed: Boolean,
        hostVisible: Boolean,
        private val context: Context
    ) : AutoCloseable {
        val owner = TestLifecycleOwner()
        private val frameClock = BroadcastFrameClock()
        private var frameNanos = 0L
        var enabled = true
            private set
        lateinit var enter: EnterTransition
            private set
        lateinit var exit: ExitTransition
            private set
        private val recomposer = Recomposer(scope.backgroundScope.coroutineContext + frameClock)
        private val composition = Composition(object : AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index: Int, instance: Unit) = Unit
            override fun insertBottomUp(index: Int, instance: Unit) = Unit
            override fun remove(index: Int, count: Int) = Unit
            override fun move(from: Int, to: Int, count: Int) = Unit
            override fun onClear() = Unit
        }, recomposer)

        init {
            owner.lifecycle.currentState = if (resumed) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
            scope.backgroundScope.launch(frameClock) {
                recomposer.runRecomposeAndApplyChanges()
            }
            composition.setContent {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalLifecycleOwner provides owner,
                    LocalAnimationsEnabled provides hostVisible
                ) {
                    enabled = motionEnabledWithSystem()
                    enter = panelEnter()
                    exit = panelExit()
                }
            }
        }

        fun settle() {
            repeat(3) {
                frameNanos += 16_000_000L
                frameClock.sendFrame(frameNanos)
                scope.runCurrent()
            }
        }

        override fun close() {
            composition.dispose()
            recomposer.cancel()
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.withMotion(
        resumed: Boolean,
        hostVisible: Boolean = true,
        block: (MotionProbe) -> Unit
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val probe = MotionProbe(this, resumed, hostVisible, context)
        try {
            probe.settle()
            block(probe)
        } finally {
            probe.close()
        }
    }
}
