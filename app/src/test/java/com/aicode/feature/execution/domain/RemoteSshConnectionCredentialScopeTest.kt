package com.aicode.feature.execution.domain
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSshConnectionCredentialScopeTest {

    private fun connection(roots: Set<String>, home: String): RemoteSshConnection {
        val connection = RemoteSshConnection(
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true)
        )
        setPrivate(connection, "gitCredentialWorkspaceRoots", roots)
        setPrivate(connection, "remoteHome", home)
        return connection
    }

    private fun setPrivate(target: Any, name: String, value: Any) {
        RemoteSshConnection::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(target, value)
        }
    }

    @Test
    fun explicitWorkspaceOnlyInheritsCredentialForMatchingInjectedRoot() {
        val connection = connection(setOf("/srv/a", "/srv/b"), "/home/user")

        val scoped = connection.gitCredentialEnvironmentPrefix("/srv/a/src")
        assertTrue(scoped.contains("GIT_CONFIG_COUNT=1"))
        assertTrue(scoped.contains("gitdir:/srv/a/.path"))
        assertTrue(scoped.contains("/home/user/.aicode/gitconfig.credential"))
        assertFalse(scoped.contains("/srv/b"))

        val root = connection.gitCredentialEnvironmentPrefix("/srv/b")
        assertTrue(root.contains("gitdir:/srv/b/.path"))
        assertTrue(root.contains("GIT_CONFIG_COUNT=1"))

        assertTrue(connection.gitCredentialEnvironmentPrefix("/srv/other").isEmpty())
    }

    @Test
    fun absentWorkspaceArgumentKeepsAllSuccessfullyInjectedRoots() {
        val connection = connection(setOf("/srv/a", "/srv/b"), "/home/user")

        val prefix = connection.gitCredentialEnvironmentPrefix()

        assertTrue(prefix.contains("GIT_CONFIG_COUNT=2"))
        assertTrue(prefix.contains("gitdir:/srv/a/.path"))
        assertTrue(prefix.contains("gitdir:/srv/b/.path"))
    }

    @Test
    fun noInjectedRootsProducesNoCredentialEnvironment() {
        val connection = connection(emptySet(), "/home/user")

        assertTrue(connection.gitCredentialEnvironmentPrefix().isEmpty())
        assertTrue(connection.gitCredentialEnvironmentPrefix("/srv/a").isEmpty())
    }
}