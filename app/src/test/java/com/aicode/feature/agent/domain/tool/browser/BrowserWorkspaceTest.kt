package com.aicode.feature.agent.domain.tool.browser

import android.app.Application
import android.content.Context
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.aicode.core.workspace.model.BrowserWorkspaceState
import com.aicode.core.workspace.model.StaleBrowserWorkspaceException
import com.aicode.core.workspace.model.WorkspaceRef
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserWorkspaceTest {

    @Test
    fun transitionReplacesMountedTabAndRejectsDelayedUiAfterReturningToSameRef() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val workspace = BrowserWorkspaceState()
            val ref = WorkspaceRef("local", "first")
            workspace.invalidate()
            workspace.drainAndClear()
            workspace.activate(ref)
            val manager = BrowserManager(app, mockk(), mockk(), workspace)
            val host = FrameLayout(app)
            val panel = FrameLayout(app)
            manager.attachHiddenHost(host)
            manager.attachContainerView(panel)
            val oldToken = manager.state.value.workspaceToken
            val oldTab = manager.state.value.activeTabId
            val oldView = panel.getChildAt(0)
            manager.withUiOperation(oldToken) {
                manager.setUserAgent(BrowserUserAgentPreset.DESKTOP_PC, reloadCurrent = false)
                manager.toggleNightMode()
                manager.newTab()
            }
            assertEquals(2, manager.state.value.tabs.size)

            workspace.invalidate()
            workspace.drainAndClear()
            assertEquals(0, panel.childCount)
            assertEquals(0, host.childCount)
            workspace.activate(WorkspaceRef("local", "second"))
            runCurrent()
            workspace.invalidate()
            workspace.drainAndClear()
            workspace.activate(ref)
            runCurrent()

            val state = manager.state.value
            assertTrue(state.attached)
            assertEquals(1, state.tabs.size)
            assertEquals("", state.url)
            assertNotEquals(oldTab, state.activeTabId)
            assertNotSame(oldView, panel.getChildAt(0))
            assertEquals(BrowserUserAgentPreset.DESKTOP_PC, state.userAgentPreset)
            assertTrue(state.nightMode)
            var reachedNewTab = false
            val result = runCatching { manager.withUiOperation(oldToken) { reachedNewTab = true } }
            assertTrue(result.exceptionOrNull() is StaleBrowserWorkspaceException)
            assertFalse(reachedNewTab)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
