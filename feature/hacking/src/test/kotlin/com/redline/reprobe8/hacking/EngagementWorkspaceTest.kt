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
    fun `findings without evidence ids scope evidence to current goal or location`() {
        val workspace = EngagementWorkspace()
        val goal1 = workspace.beginRun("First target")
        val intent1 = workspace.startIntent(
            goal1.id,
            "net.tcp_probe",
            "TCP probe",
            "127.0.0.1",
            mapOf("host" to "127.0.0.1"),
        )
        val evidence1 = workspace.recordToolResult(
            intent1.id,
            "net.tcp_probe",
            mapOf("host" to "127.0.0.1"),
            "TCP reachable",
        )!!.evidence
        val goal2 = workspace.beginRun("Second target")
        val intent2 = workspace.startIntent(
            goal2.id,
            "net.http_probe",
            "HTTP probe",
            "10.0.0.5",
            mapOf("host" to "10.0.0.5"),
        )
        val evidence2 = workspace.recordToolResult(
            intent2.id,
            "net.http_probe",
            mapOf("host" to "10.0.0.5"),
            "HTTP 200",
        )!!.evidence

        val goalFinding = workspace.recordFinding(
            title = "Second target finding",
            severityInput = "LOW",
            severityRationale = "Current goal evidence only.",
        ).getOrThrow()
        assertEquals(listOf(evidence2), goalFinding.evidence)

        val locationFinding = workspace.recordFinding(
            title = "Location finding",
            severityInput = "LOW",
            severityRationale = "Location match across goals.",
            location = "127.0.0.1",
        ).getOrThrow()
        assertEquals(listOf(evidence1), locationFinding.evidence)

        val fallbackWorkspace = EngagementWorkspace()
        fallbackWorkspace.recordEvidence(
            "net.tcp_probe",
            mapOf("host" to "192.168.1.10"),
            "first result",
        )
        val latest = fallbackWorkspace.recordEvidence(
            "net.http_probe",
            mapOf("host" to "192.168.1.20"),
            "latest result",
        )
        val fallbackFinding = fallbackWorkspace.recordFinding(
            title = "Fallback finding",
            severityInput = "LOW",
            severityRationale = "No matching evidence.",
            location = "192.168.1.99",
        ).getOrThrow()
        assertEquals(listOf(latest), fallbackFinding.evidence)
    }

    @Test
    fun `findings for one target do not attach another target evidence in the same goal`() {
        val workspace = EngagementWorkspace()
        val goal = workspace.beginRun("Scan two targets")
        val intentA = workspace.startIntent(
            goal.id,
            "net.tcp_probe",
            "TCP probe A",
            "10.0.0.1",
            mapOf("host" to "10.0.0.1"),
        )
        workspace.recordToolResult(
            intentA.id,
            "net.tcp_probe",
            mapOf("host" to "10.0.0.1"),
            "TCP 10.0.0.1 reachable",
        )
        val intentB = workspace.startIntent(
            goal.id,
            "net.http_probe",
            "HTTP probe B",
            "10.0.0.2",
            mapOf("host" to "10.0.0.2"),
        )
        val evidenceB = workspace.recordToolResult(
            intentB.id,
            "net.http_probe",
            mapOf("host" to "10.0.0.2"),
            "HTTP 200",
        )!!.evidence

        val finding = workspace.recordFinding(
            title = "Target B finding",
            severityInput = "HIGH",
            severityRationale = "Evidence from target B only.",
            location = "http://10.0.0.2:8080/",
        ).getOrThrow()

        assertEquals(listOf(evidenceB), finding.evidence)
        val coverage = workspace.coverage(listOf("10.0.0.1", "10.0.0.2"))
        assertEquals(0, coverage.targets.first { it.target == "10.0.0.1" }.findingCount)
        assertEquals(1, coverage.targets.first { it.target == "10.0.0.2" }.findingCount)
    }

    @Test
    fun `normalizes evidence location from host port and URLs`() {
        assertEquals("10.0.0.2", normalizeLocationTarget("10.0.0.2"))
        assertEquals("10.0.0.2", normalizeLocationTarget("10.0.0.2:8080"))
        assertEquals("10.0.0.2", normalizeLocationTarget("http://10.0.0.2:8080/path"))
        assertEquals("10.0.0.2", normalizeLocationTarget("HTTPS://10.0.0.2/"))
        assertEquals("::1", normalizeLocationTarget("[::1]:8080"))
        assertEquals("::1", normalizeLocationTarget("::1"))
        assertEquals(null, normalizeLocationTarget("   "))
    }

    @Test
    fun `findings with explicit evidence ids select only requested evidence`() {
        val workspace = EngagementWorkspace()
        val goal1 = workspace.beginRun("First")
        val intent1 = workspace.startIntent(goal1.id, "net.tcp_probe", "TCP", "127.0.0.1", mapOf("host" to "127.0.0.1"))
        val evidence1 = workspace.recordToolResult(
            intent1.id,
            "net.tcp_probe",
            mapOf("host" to "127.0.0.1"),
            "reachable",
        )!!.evidence
        val goal2 = workspace.beginRun("Second")
        val intent2 = workspace.startIntent(goal2.id, "net.http_probe", "HTTP", "10.0.0.5", mapOf("host" to "10.0.0.5"))
        workspace.recordToolResult(
            intent2.id,
            "net.http_probe",
            mapOf("host" to "10.0.0.5"),
            "HTTP 200",
        )

        val finding = workspace.recordFinding(
            title = "Explicit evidence",
            severityInput = "LOW",
            severityRationale = "Requested evidence id.",
            evidenceIds = listOf(evidence1.id),
        ).getOrThrow()
        assertEquals(listOf(evidence1), finding.evidence)
        assertTrue(
            workspace.recordFinding(
                title = "Unknown evidence",
                severityInput = "LOW",
                severityRationale = "Missing id.",
                evidenceIds = listOf("EV-999"),
            ).isFailure,
        )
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
