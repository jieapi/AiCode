package com.aicode.feature.agent.domain.subagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 活跃子代理集合与按会话并发槽位的维护语义：只要有一条路径忘了交回槽位，
 * 用户就会在没有任何子代理运行时被告知「已达上限」，直到进程重启。
 */
class SubAgentEventBusTest {

    private fun spawn(bus: SubAgentEventBus, id: String, parent: String = "parent") = bus.emit(
        SubAgentEvent(subSessionId = id, parentSessionId = parent, type = SubAgentEventType.SPAWNED)
    )

    @Test
    fun spawn_marksActive() {
        val bus = SubAgentEventBus()
        spawn(bus, "sub-1")

        assertEquals(setOf("sub-1"), bus.activeSubSessionIds.value)
        assertEquals(1, bus.activeCount("parent"))
        assertEquals("其他会话不占名额", 0, bus.activeCount("other-parent"))
    }

    @Test
    fun terminalEvents_freeSlot() {
        listOf(
            SubAgentEventType.COMPLETED,
            SubAgentEventType.FAILED,
            SubAgentEventType.STOPPED
        ).forEach { type ->
            val bus = SubAgentEventBus()
            spawn(bus, "sub-1")
            bus.emit(SubAgentEvent(subSessionId = "sub-1", parentSessionId = "parent", type = type))

            assertEquals("$type 应交回槽位", emptySet<String>(), bus.activeSubSessionIds.value)
            assertEquals("$type 应归还父会话名额", 0, bus.activeCount("parent"))
        }
    }

    /** 并发名额按会话隔离：一个会话占满不影响另一个会话派发。 */
    @Test
    fun sessionsHaveIndependentLimits() {
        val bus = SubAgentEventBus()
        assertTrue(bus.tryReserveSlots("parent-a", 1, 1))
        assertFalse("parent-a 已占满", bus.tryReserveSlots("parent-a", 1, 1))
        assertTrue("parent-b 不共享 parent-a 的名额", bus.tryReserveSlots("parent-b", 1, 1))
    }

    @Test
    fun limitIsRespected() {
        val bus = SubAgentEventBus()
        repeat(20) { spawn(bus, "sub-$it") }

        assertEquals(20, bus.activeCount("parent"))
        assertFalse("已到上限，不能再派发", bus.tryReserveSlots("parent", 1, 20))

        bus.emit(SubAgentEvent(subSessionId = "sub-0", parentSessionId = "parent", type = SubAgentEventType.COMPLETED))
        assertTrue("腾出一个后应能再派发", bus.tryReserveSlots("parent", 1, 20))
    }

    /** 用户手动停止走 release：必须真的交回槽位，否则上限被永久占用。 */
    @Test
    fun release_freesSlotAndReportsWhetherItWasActive() {
        val bus = SubAgentEventBus()
        spawn(bus, "sub-1")

        assertTrue(bus.release("sub-1"))
        assertEquals(emptySet<String>(), bus.activeSubSessionIds.value)
        assertEquals(0, bus.activeCount("parent"))
    }

    /**
     * 幂等且如实回报：TaskTool 的 stop 已经 emit 过 STOPPED 时，ViewModel 随后的 release
     * 必须返回 false，否则会给父代理重复投递一条「已被终止」通知。
     */
    @Test
    fun release_isIdempotentForUnknownId() {
        val bus = SubAgentEventBus()
        spawn(bus, "sub-1")
        bus.release("sub-1")

        assertFalse(bus.release("sub-1"))
        assertFalse(bus.release("never-existed"))
    }

    @Test
    fun release_doesNotTouchOtherSubAgents() {
        val bus = SubAgentEventBus()
        spawn(bus, "sub-1")
        spawn(bus, "sub-2")

        bus.release("sub-1")

        assertEquals(setOf("sub-2"), bus.activeSubSessionIds.value)
        assertEquals(1, bus.activeCount("parent"))
    }

    // ── 预留槽位：task(create) 的「检查+占位」必须原子，否则同一批并行工具会超额创建 ──

    @Test
    fun reserve_countsAgainstLimitUntilSpawned() {
        val bus = SubAgentEventBus()
        assertTrue(bus.tryReserveSlots("parent", 3, 5))

        // 预留未落地时 active 集合还是空，但计数必须把预留算进去，否则并行的创建会双双通过检查
        assertEquals(0, bus.activeSubSessionIds.value.size)
        assertEquals(3, bus.activeCount("parent"))
        assertFalse("3 预留 + 3 再要 > 5，应拒绝", bus.tryReserveSlots("parent", 3, 5))
        assertTrue("3 预留 + 2 再要 = 5，应允许", bus.tryReserveSlots("parent", 2, 5))
    }

    @Test
    fun spawned_consumesOneReservation() {
        val bus = SubAgentEventBus()
        bus.tryReserveSlots("parent", 2, 20)

        spawn(bus, "sub-1")

        // 1 个已落地 + 1 个尚未落地的预留，都算在占用里
        assertEquals(2, bus.activeCount("parent"))
        spawn(bus, "sub-2")
        assertEquals(2, bus.activeCount("parent"))
        // 无预留时 SPAWNED 不应把计数减到负数
        spawn(bus, "sub-3")
        assertEquals(3, bus.activeCount("parent"))
    }

    @Test
    fun releaseSlots_returnsUnusedReservations() {
        val bus = SubAgentEventBus()
        bus.tryReserveSlots("parent", 3, 20)
        spawn(bus, "sub-1")

        bus.releaseSlots("parent", 2)

        assertEquals(1, bus.activeCount("parent"))
        // 归还多余的不应减到负
        bus.releaseSlots("parent", 10)
        assertEquals(1, bus.activeCount("parent"))
        assertEquals("其他会话的预留不受影响", 0, bus.activeCount("other-parent"))
    }

    @Test
    fun reserve_beyondLimitIsRejected() {
        val bus = SubAgentEventBus()
        assertFalse(bus.tryReserveSlots("parent", 21, 20))
        assertTrue(bus.tryReserveSlots("parent", 20, 20))
    }

    /** 并发 reserve 总占位不会超过上限：串行循环里每次读到的都是最新计数。 */
    @Test
    fun reserve_concurrentRequestsDoNotOversubscribe() {
        val bus = SubAgentEventBus()
        val limit = 20
        val acquired = java.util.concurrent.atomic.AtomicInteger()
        val threads = (1..40).map {
            Thread {
                // 每个线程反复抢 1 个名额再立即归还，与其它线程交错执行
                repeat(50) {
                    if (bus.tryReserveSlots("parent", 1, limit)) bus.releaseSlots("parent", 1)
                }
                // 最后真实占住：全部线程占完后总数不得超过上限
                if (bus.tryReserveSlots("parent", 1, limit)) acquired.incrementAndGet()
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals("并发下恰好只有 $limit 个线程能占住名额", limit, acquired.get())
        assertEquals(limit, bus.activeCount("parent"))
    }
}