package com.redline.reprobe8.agent.engagement

import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngagementTest {

    private val scope = EngagementScope(
        targets = listOf("192.168.1.10", "ble:AA:BB:CC:DD:EE:FF"),
        authorizationRef = "AUTH-2026-001",
    )

    private fun tool(
        id: String = "usb.list",
        risk: ToolRisk = ToolRisk.READ_ONLY,
        availability: ToolAvailability = ToolAvailability.AVAILABLE,
    ) = ProbeToolSpec(
        id = id,
        title = id,
        description = "test tool",
        risk = risk,
        availability = availability,
        requiredPermissions = emptyList(),
        inputHint = "",
    )

    @Test
    fun `scope requires targets and authorization and matches case insensitively`() {
        assertNotNull(EngagementSession.create(scope))
        assertNull(EngagementSession.create(scope.copy(targets = emptyList())))
        assertNull(EngagementSession.create(scope.copy(authorizationRef = "  ")))
        assertTrue(scope.isInScope("192.168.1.10"))
        assertTrue(scope.isInScope("BLE:aa:bb:cc:dd:ee:ff"))
        assertFalse(scope.isInScope("192.168.1.11"))
    }

    @Test
    fun `read only tools require an approved engagement and in scope target`() {
        val session = EngagementSession.create(scope)!!

        assertTrue(session.authorizeTool(tool(), null) is ToolAuthorization.Denied)
        assertTrue(session.submitForApproval())
        assertTrue(session.approve())

        assertEquals(ToolAuthorization.Allowed, session.authorizeTool(tool(), null))
        assertEquals(ToolAuthorization.Allowed, session.authorizeTool(tool(), "192.168.1.10"))
        assertTrue(session.authorizeTool(tool(), "10.0.0.1") is ToolAuthorization.Denied)
    }

    @Test
    fun `active tools need explicit per tool approval for the exact target`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        session.approve()
        val active = tool(id = "net.scan", risk = ToolRisk.ACTIVE)

        val pending = session.authorizeTool(active, "192.168.1.10")
        assertTrue(pending is ToolAuthorization.NeedsApproval)
        pending as ToolAuthorization.NeedsApproval
        assertEquals("net.scan", pending.toolId)
        assertEquals("192.168.1.10", pending.target)

        assertFalse(session.approveToolCall("net.scan", "10.0.0.1"))
        assertTrue(session.approveToolCall("net.scan", "192.168.1.10"))
        assertEquals(ToolAuthorization.Allowed, session.authorizeTool(active, "192.168.1.10"))
        assertTrue(session.authorizeTool(active, "ble:AA:BB:CC:DD:EE:FF") is ToolAuthorization.NeedsApproval)
    }

    @Test
    fun `tool approval cannot happen before the engagement is approved`() {
        val session = EngagementSession.create(scope)!!

        assertFalse(session.approveToolCall("net.scan", "192.168.1.10"))
        assertEquals(EngagementStatus.DRAFT, session.status)
        session.submitForApproval()
        assertFalse(session.approveToolCall("net.scan", "192.168.1.10"))
        session.approve()
        assertTrue(session.approveToolCall("net.scan", "192.168.1.10"))
    }

    @Test
    fun `active and destructive tools require an explicit target`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        session.approve()

        assertTrue(
            session.authorizeTool(tool(id = "net.scan", risk = ToolRisk.ACTIVE), null)
                is ToolAuthorization.Denied,
        )
        assertTrue(
            session.authorizeTool(tool(id = "usb.raw", risk = ToolRisk.DESTRUCTIVE), null)
                is ToolAuthorization.Denied,
        )
        assertFalse(session.approveToolCall("net.scan", null))
    }

    @Test
    fun `approved active tool calls are single use`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        session.approve()
        val active = tool(id = "net.scan", risk = ToolRisk.ACTIVE)
        val target = "192.168.1.10"

        assertTrue(session.approveToolCall(active.id, target))
        assertEquals(ToolAuthorization.Allowed, session.authorizeTool(active, target))
        assertTrue(session.authorizeTool(active, target) is ToolAuthorization.NeedsApproval)
        assertFalse(session.approveToolCall(active.id, null))
    }

    @Test
    fun `pause revokes outstanding active tool approvals`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        session.approve()
        val active = tool(id = "net.scan", risk = ToolRisk.ACTIVE)
        val target = "192.168.1.10"

        assertTrue(session.approveToolCall(active.id, target))
        assertTrue(session.pause())
        assertTrue(session.resume())
        assertTrue(session.authorizeTool(active, target) is ToolAuthorization.NeedsApproval)
    }

    @Test
    fun `planned tools remain visible but cannot execute`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        session.approve()

        val denied = session.authorizeTool(
            tool(id = "net.scan", availability = ToolAvailability.PLANNED),
            "192.168.1.10",
        )
        assertTrue(denied is ToolAuthorization.Denied)
        assertTrue((denied as ToolAuthorization.Denied).reason.contains("planned", ignoreCase = true))
    }

    @Test
    fun `state transitions are explicit and terminal states stop further changes`() {
        val session = EngagementSession.create(scope)!!
        assertEquals(EngagementStatus.DRAFT, session.status)
        assertTrue(session.submitForApproval())
        assertEquals(EngagementStatus.AWAITING_APPROVAL, session.status)
        assertTrue(session.approve())
        assertEquals(EngagementStatus.APPROVED, session.status)
        assertTrue(session.pause())
        assertEquals(EngagementStatus.PAUSED, session.status)
        assertTrue(session.resume())
        assertEquals(EngagementStatus.APPROVED, session.status)
        assertTrue(session.complete())
        assertEquals(EngagementStatus.COMPLETED, session.status)
        assertFalse(session.abort())
        assertFalse(session.submitForApproval())
    }

    @Test
    fun `abort is terminal`() {
        val session = EngagementSession.create(scope)!!
        session.submitForApproval()
        assertTrue(session.abort())
        assertEquals(EngagementStatus.ABORTED, session.status)
        assertFalse(session.approve())
    }

    @Test
    fun `concurrent status transitions and active approvals are serialized`() {
        val threads = 16
        repeat(30) {
            val session = EngagementSession.create(scope)!!
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val ready = CountDownLatch(threads)
                val start = CountDownLatch(1)
                val submitted = AtomicInteger()
                repeat(threads) {
                    pool.execute {
                        ready.countDown()
                        start.await()
                        if (session.submitForApproval()) submitted.incrementAndGet()
                    }
                }
                ready.await()
                start.countDown()
                pool.shutdown()
                assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
                assertEquals(1, submitted.get())
            } finally {
                pool.shutdownNow()
            }

            assertTrue(session.approve())
            assertTrue(session.approveToolCall("net.scan", "192.168.1.10"))
            val active = tool(id = "net.scan", risk = ToolRisk.ACTIVE)
            val approvalPool = Executors.newFixedThreadPool(threads)
            try {
                val ready = CountDownLatch(threads)
                val start = CountDownLatch(1)
                val allowed = AtomicInteger()
                repeat(threads) {
                    approvalPool.execute {
                        ready.countDown()
                        start.await()
                        if (session.authorizeTool(active, "192.168.1.10") == ToolAuthorization.Allowed) {
                            allowed.incrementAndGet()
                        }
                    }
                }
                ready.await()
                start.countDown()
                approvalPool.shutdown()
                assertTrue(approvalPool.awaitTermination(5, TimeUnit.SECONDS))
                assertEquals(1, allowed.get())
            } finally {
                approvalPool.shutdownNow()
            }
        }
    }
}
