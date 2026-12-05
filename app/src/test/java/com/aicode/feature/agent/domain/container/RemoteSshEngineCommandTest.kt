package com.aicode.feature.agent.domain.container

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import net.schmizz.sshj.connection.channel.direct.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSshEngineCommandTest {

    private fun session(output: String = "ok\n"): Session.Command = mockk(relaxed = true) {
        every { inputStream } returns ByteArrayInputStream(output.toByteArray())
        every { errorStream } returns ByteArrayInputStream(ByteArray(0))
        every { exitStatus } returns 0
        every { isOpen } returns true
    }

    @Test
    fun commandsCdIntoRealWorkspaceAndStopWhenCdFails() = runBlocking {
        val connection = mockk<RemoteSshConnection>(relaxed = true)
        val command = slot<String>()
        every { connection.isConnected() } returns true
        every { connection.gitCredentialEnvironmentPrefix(any<String>()) } returns ""
        every { connection.startExecSession(capture(command)) } returns session()

        val engine = RemoteSshEngine(connection)
        val result = engine.runCommandSyncWithExit("pwd", "/data/my project", 5_000)

        assertEquals(0, result.exitCode)
        assertEquals("cd '/data/my project' || exit 1; pwd", command.captured)
        assertTrue(!command.captured.contains("~/workspace"))
        verify(exactly = 1) { connection.gitCredentialEnvironmentPrefix("/data/my project") }
    }

    @Test
    fun credentialPrefixIsScopedToTheCommandWorkspace() = runBlocking {
        val connection = mockk<RemoteSshConnection>(relaxed = true)
        val command = slot<String>()
        every { connection.isConnected() } returns true
        every { connection.gitCredentialEnvironmentPrefix("/srv/a") } returns "export GIT_CONFIG_COUNT=1; "
        every { connection.startExecSession(capture(command)) } returns session()

        RemoteSshEngine(connection).runCommandSync("git fetch", "/srv/a", 5_000)

        assertEquals("export GIT_CONFIG_COUNT=1; cd '/srv/a' || exit 1; git fetch", command.captured)
    }

    @Test
    fun nullProjectPathKeepsLegacyNoCdSemantics() = runBlocking {
        val connection = mockk<RemoteSshConnection>(relaxed = true)
        val command = slot<String>()
        every { connection.isConnected() } returns true
        every { connection.gitCredentialEnvironmentPrefix(null) } returns ""
        every { connection.startExecSession(capture(command)) } returns session()

        RemoteSshEngine(connection).runCommandSync("pwd", null, 5_000)

        assertEquals("pwd", command.captured)
    }
}