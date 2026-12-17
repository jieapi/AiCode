package com.aicode.feature.workspace.domain.remote.ftp

import org.apache.commons.net.ftp.FTPClient
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket

class FtpServerUserManagerTest {
    private val username = "aicode"
    private val password = "Km7Xyz24Ab"
    private val sharedPath: File = createTempDir(prefix = "ftp-users")

    private val server: FtpServer
    private val port: Int

    init {
        port = ServerSocket(0).use { it.localPort }
        val factory = FtpServerFactory()
        val listener = ListenerFactory()
        listener.port = port
        factory.addListener("default", listener.createListener())
        factory.userManager = FtpServerUserManager(username, password, anonymousAllowed = true, sharedPath = sharedPath.absolutePath)
        server = factory.createServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        sharedPath.deleteRecursively()
    }

    @Test
    fun login_withCorrectPasswordSucceeds() {
        withClient { client ->
            assertTrue(client.login(username, password))
            assertEquals(230, client.replyCode)
            assertTrue(client.listNames().contains("shared.txt"))
            assertTrue(client.logout())
        }
    }

    @Test
    fun login_withWrongPasswordFails() {
        withClient { client ->
            assertFalse(client.login(username, "wrong-password"))
            assertEquals(530, client.replyCode)
        }
    }

    @Test
    fun login_anonymousSucceedsWhenAllowed() {
        withClient { client ->
            assertTrue(client.login("anonymous", "guest@example.com"))
            assertEquals(230, client.replyCode)
            assertTrue(client.listNames().contains("shared.txt"))
        }
    }

    @Test
    fun login_anonymousFailsWhenDisabled() {
        val port = ServerSocket(0).use { it.localPort }
        val factory = FtpServerFactory()
        val listener = ListenerFactory()
        listener.port = port
        factory.addListener("default", listener.createListener())
        factory.userManager = FtpServerUserManager(username, password, anonymousAllowed = false, sharedPath = sharedPath.absolutePath)
        val server = factory.createServer()
        server.start()
        try {
            withClient(port) { client ->
                assertFalse(client.login("anonymous", "guest@example.com"))
                assertEquals(530, client.replyCode)
            }
        } finally {
            server.stop()
        }
    }

    private fun withClient(targetPort: Int = port, block: (FTPClient) -> Unit) {
        val client = FTPClient()
        client.connect("127.0.0.1", targetPort)
        try {
            block(client)
        } finally {
            client.disconnect()
        }
    }

    private companion object {
        fun createTempDir(prefix: String): File {
            val dir = File(System.getProperty("java.io.tmpdir"), "$prefix-${System.nanoTime()}").apply { mkdirs() }
            File(dir, "shared.txt").writeText("shared")
            return dir
        }
    }
}
