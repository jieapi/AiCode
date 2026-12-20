package com.aicode.feature.execution.domain

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 持久化 profile 列表的序列化兼容保证。
 *
 * 回归点：`RootfsSource` 是 sealed 多态，没有 `@SerialName` 时 discriminator 落的是全限定类名，
 * 包名随重构变化后旧数据解析失败；若此时把「解析失败」当空列表写回，用户全部容器会被永久覆盖。
 * 这里锁定两件事：旧包名的 discriminator 必须能迁回现行名字；解析不了必须返回 null 而不是空列表。
 */
class ContainerProfileSerializationTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ContainerProfile.serializer())

    /** 升级前落盘的样子：discriminator 是 `feature.agent.domain.container` 时期的全限定类名。 */
    private val legacyRaw = """
        [
          {"id":"builtin-alpine","name":"内置 Alpine","rootfsSource":{"type":"com.aicode.feature.agent.domain.container.RootfsSource.Asset","path":"alpine-rootfs.bin"},"shellPath":null,"extraArgs":["--link2symlink","--kill-on-exit"],"isBuiltin":true},
          {"id":"custom-1","name":"ubuntu","rootfsSource":{"type":"com.aicode.feature.agent.domain.container.RootfsSource.LocalFile","uri":"file:///data/rootfs_images/download_ubuntu.tar.gz"},"shellPath":"/bin/bash","isBuiltin":false,"createdAt":1700000000000},
          {"id":"custom-2","name":"wsl","rootfsSource":{"type":"com.aicode.feature.agent.domain.container.RootfsSource.RemoteSsh","connectionId":"conn-1","remoteWorkspacePath":"/home/u"},"shellPath":null,"isBuiltin":false,"mode":"REMOTE_SSH","createdAt":1700000000001}
        ]
    """.trimIndent()

    @Test
    fun `旧包名 discriminator 的列表能解析且三项全部保留`() {
        val profiles = decodeContainerProfiles(legacyRaw)

        assertNotNull(profiles)
        profiles!!
        assertEquals(listOf("builtin-alpine", "custom-1", "custom-2"), profiles.map { it.id })
        assertEquals(RootfsSource.Asset("alpine-rootfs.bin"), profiles[0].rootfsSource)
        assertEquals(RootfsSource.LocalFile("file:///data/rootfs_images/download_ubuntu.tar.gz"), profiles[1].rootfsSource)
        assertEquals(RootfsSource.RemoteSsh("conn-1", "/home/u"), profiles[2].rootfsSource)
        assertEquals(ExecutionMode.REMOTE_SSH, profiles[2].mode)
        assertEquals(ExecutionMode.LOCAL_PROOT, profiles[1].mode)
        assertEquals(1700000000001, profiles[2].createdAt)
    }

    @Test
    fun `新写入的 discriminator 与包名无关且往返一致`() {
        val profiles = listOf(
            ContainerProfile.BUILTIN_ALPINE,
            ContainerProfile(
                id = "custom-1", name = "ubuntu",
                rootfsSource = RootfsSource.LocalFile("file:///x.tar.gz"),
                shellPath = null, isBuiltin = false, createdAt = 42L
            ),
            ContainerProfile(
                id = "custom-2", name = "wsl",
                rootfsSource = RootfsSource.RemoteSsh("conn-1", "/home/u"),
                shellPath = "/bin/bash", isBuiltin = false,
                mode = ExecutionMode.REMOTE_SSH, createdAt = 43L
            )
        )

        val raw = json.encodeToString(serializer, profiles)

        assertFalse(raw.contains("com.aicode"))
        assertTrue(raw.contains("\"type\":\"asset\""))
        assertTrue(raw.contains("\"type\":\"local_file\""))
        assertTrue(raw.contains("\"type\":\"remote_ssh\""))
        assertEquals(profiles, decodeContainerProfiles(raw))
    }

    @Test
    fun `无法解析的内容返回 null 而不是空列表`() {
        assertNull(decodeContainerProfiles("not json"))
        assertNull(decodeContainerProfiles("""[{"id":"x"}]"""))
        assertNull(decodeContainerProfiles("""[{"id":"x","name":"x","shellPath":null,"isBuiltin":false,"rootfsSource":{"type":"com.unknown.RootfsSource.Unknown","path":"p"}}]"""))
    }

    @Test
    fun `迁移只改写 type 字段里带旧前缀的值`() {
        val raw = """{"id":"custom-1","rootfsSource":{"type":"com.aicode.feature.agent.domain.container.RootfsSource.LocalFile","uri":"file:///com.aicode.feature.agent.domain.container.RootfsSource.Asset"},"shellPath":null,"isBuiltin":false}"""

        val migrated = migrateLegacyRootfsDiscriminator(raw)

        assertTrue(migrated.contains("\"type\":\"local_file\""))
        assertTrue(migrated.contains("\"uri\":\"file:///com.aicode.feature.agent.domain.container.RootfsSource.Asset\""))
    }

    @Test
    fun `12-19 重构后的全限定名同样能迁回`() {
        val raw = """[{"id":"wsl","name":"wsl","rootfsSource":{"type":"com.aicode.feature.execution.domain.RootfsSource.RemoteSsh","connectionId":"c","remoteWorkspacePath":"/home"},"shellPath":null,"isBuiltin":false,"mode":"REMOTE_SSH"}]"""

        val profiles = decodeContainerProfiles(raw)

        assertNotNull(profiles)
        assertEquals(RootfsSource.RemoteSsh("c", "/home"), profiles!!.single().rootfsSource)
    }
}
