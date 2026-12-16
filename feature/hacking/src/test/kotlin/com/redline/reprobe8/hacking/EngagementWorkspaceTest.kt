package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import com.redline.reprobe8.agent.workspace.IntentStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngagementWorkspaceTest {

    @Test
    fun `intent results produce evidence facts and evidence-backed findings`() {
        val workspace = EngagementWorkspace()
        val goal = workspace.beginRun("Check local services")
        assertEquals("GOAL-1", goal.id)
        val intent = workspace.startIntent(
            goalId = goal.id,
            toolId = "net.tcp_probe",
            title = "TCP service probe",
            target = "127.0.0.1",
            arguments = mapOf("host" to "127.0.0.1", "port" to "8080"),
        )
        assertEquals("INT-1", intent.id)
        val result = workspace.recordToolResult(
            intentId = intent.id,
            toolId = "net.tcp_probe",
            arguments = mapOf("host" to "127.0.0.1", "port" to "8080"),
            result = "TCP 127.0.0.1:8080 reachable\nConnect: OK",
        )!!
        assertEquals(IntentStatus.COMPLETED, result.intent.status)
        assertEquals("EV-1", result.evidence.id)
        assertEquals("127.0.0.1", result.evidence.target)
        assertEquals("8080", result.evidence.arguments["port"])
        assertEquals("FACT-1", result.fact.id)
        assertTrue(result.fact.summary.contains("reachable"))

        val finding = workspace.recordFinding(
            title = "Local service reachable",
            severityInput = "low",
            severityRationale = "Loopback-only service is reachable from the phone.",
            location = "127.0.0.1",
        ).getOrThrow()
        assertEquals("F-1", finding.id)
        assertEquals(FindingSeverity.LOW, finding.severity)
        assertEquals(FindingVerificationStatus.VERIFIED, finding.verificationStatus)
        assertEquals(listOf(result.evidence), finding.evidence)

        val snapshot = workspace.snapshot()
        assertEquals(1, snapshot.goals.size)
        assertEquals(1, snapshot.intents.size)
        assertEquals(1, snapshot.facts.size)
        assertEquals(1, snapshot.findings.size)
        assertEquals(1, snapshot.evidence.size)
    }

    @Test
    fun `denied and rejected intents are tracked without facts`() {
        val workspace = EngagementWorkspace()
        val goal = workspace.beginRun("Probe service")
        val denied = workspace.startIntent(goal.id, "net.tcp_probe", "TCP probe", "10.0.0.9", mapOf("host" to "10.0.0.9"))
        workspace.finishIntent(denied.id, IntentStatus.DENIED, "Target outside scope")
        val rejected = workspace.startIntent(goal.id, "ble.gatt", "GATT explorer", "AA:BB:CC:DD:EE:FF", emptyMap())
        workspace.finishIntent(rejected.id, IntentStatus.REJECTED, "Operator rejected tool call")

        val snapshot = workspace.snapshot()
        assertEquals(listOf(IntentStatus.DENIED, IntentStatus.REJECTED), snapshot.intents.map { it.status })
        assertTrue(snapshot.facts.isEmpty())
        assertTrue(snapshot.evidence.isEmpty())
    }

    @Test
    fun `findings without evidence are unverified and invalid inputs are rejected`() {
        val workspace = EngagementWorkspace()
        val finding = workspace.recordFinding(
            title = "No evidence yet",
            severityInput = "informational",
            severityRationale = "No tool evidence has been collected.",
        ).getOrThrow()
        assertEquals(FindingVerificationStatus.UNVERIFIED, finding.verificationStatus)
        assertTrue(finding.evidence.isEmpty())

        assertTrue(workspace.recordFinding("", "LOW", "why").isFailure)
        assertTrue(workspace.recordFinding("title", "BOGUS", "why").isFailure)
        assertTrue(workspace.recordFinding("title", "LOW", "").isFailure)
        assertEquals(1, workspace.snapshot().findings.size)
    }

    @Test
    fun `retest appends evidence and a fact to the finding`() {
        val workspace = EngagementWorkspace()
        val goal = workspace.beginRun("Check local service")
        val intent = workspace.startIntent(goal.id, "net.tcp_probe", "TCP probe", "127.0.0.1", mapOf("host" to "127.0.0.1", "port" to "8080"))
        workspace.recordToolResult(intent.id, "net.tcp_probe", mapOf("host" to "127.0.0.1", "port" to "8080"), "TCP 127.0.0.1:8080 reachable")
        val finding = workspace.recordFinding("Reachable", "LOW", "Loopback service", location = "127.0.0.1").getOrThrow()

        val retest = workspace.recordRetest(
            findingId = finding.id,
            toolId = "net.tcp_probe",
            arguments = mapOf("host" to "127.0.0.1", "port" to "8080"),
            result = "TCP 127.0.0.1:8080 unreachable",
        )!!
        assertEquals("EV-2", retest.id)
        assertTrue(retest.summary.startsWith("retest"))
        val updated = workspace.snapshot().findings.single()
        assertEquals(2, updated.evidence.size)
        assertTrue(workspace.snapshot().facts.any { it.summary.contains("Retest F-1") })
    }

    @Test
    fun `coverage reflects scope targets and clear resets all state`() {
        val workspace = EngagementWorkspace()
        val goal = workspace.beginRun("Scope check")
        val intent = workspace.startIntent(goal.id, "net.http_probe", "HTTP probe", "127.0.0.1", mapOf("host" to "127.0.0.1"))
        workspace.recordToolResult(intent.id, "net.http_probe", mapOf("host" to "127.0.0.1"), "Status: HTTP 200 OK")

        val coverage = workspace.coverage(listOf("127.0.0.1", "10.0.0.5"))
        assertEquals(2, coverage.totalTargets)
        assertEquals(1, coverage.testedTargets)
        assertTrue(coverage.targets.first { it.target == "127.0.0.1" }.tested)
        assertFalse(coverage.targets.first { it.target == "10.0.0.5" }.tested)

        workspace.clear()
        assertTrue(workspace.snapshot().goals.isEmpty())
        assertTrue(workspace.snapshot().intents.isEmpty())
        assertTrue(workspace.snapshot().findings.isEmpty())
        assertTrue(workspace.evidenceSnapshot().isEmpty())
        assertEquals("GOAL-1", workspace.beginRun("Again").id)
    }
}
