package com.redline.reprobe8.agent.workspace

import com.redline.reprobe8.agent.findings.EvidenceRecord
import com.redline.reprobe8.agent.findings.Finding
import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceModelsTest {

    private fun sampleSnapshot(): WorkspaceSnapshot {
        val evidence = EvidenceRecord(
            id = "EV-1",
            summary = "net.tcp_probe @ 127.0.0.1: TCP 127.0.0.1:8080 reachable",
            toolId = "net.tcp_probe",
            target = "127.0.0.1",
            arguments = mapOf("host" to "127.0.0.1", "port" to "8080"),
        )
        return WorkspaceSnapshot(
            goals = listOf(ExplorationGoal("GOAL-1", "Check local services")),
            intents = listOf(
                ExplorationIntent(
                    id = "INT-1",
                    goalId = "GOAL-1",
                    toolId = "net.tcp_probe",
                    title = "TCP service probe",
                    target = "127.0.0.1",
                    status = IntentStatus.COMPLETED,
                    resultSummary = "reachable",
                ),
            ),
            facts = listOf(
                ExplorationFact(
                    id = "FACT-1",
                    intentId = "INT-1",
                    goalId = "GOAL-1",
                    toolId = "net.tcp_probe",
                    target = "127.0.0.1",
                    summary = "TCP 127.0.0.1:8080 reachable",
                    evidenceId = "EV-1",
                ),
            ),
            findings = listOf(
                Finding(
                    id = "F-1",
                    title = "Local service reachable",
                    severity = FindingSeverity.LOW,
                    severityRationale = "Only loopback service exposed.",
                    verificationStatus = FindingVerificationStatus.VERIFIED,
                    location = "127.0.0.1",
                    evidence = listOf(evidence),
                ),
            ),
            evidence = listOf(evidence),
        )
    }

    @Test
    fun `coverage marks targeted rows and leaves others untested`() {
        val coverage = WorkspaceMetrics.coverage(
            scopeTargets = listOf("127.0.0.1", "10.0.0.5", "127.0.0.1"),
            snapshot = sampleSnapshot(),
        )
        assertEquals(2, coverage.totalTargets)
        assertEquals(1, coverage.testedTargets)
        assertEquals(50, coverage.percent)
        val tested = coverage.targets.first { it.target == "127.0.0.1" }
        assertTrue(tested.tested)
        assertEquals(1, tested.intentCount)
        assertEquals(1, tested.factCount)
        assertEquals(1, tested.findingCount)
        val untested = coverage.targets.first { it.target == "10.0.0.5" }
        assertFalse(untested.tested)
        assertEquals(0, untested.intentCount)
    }

    @Test
    fun `markdown report includes scope, goals, intents, facts, findings and evidence`() {
        val report = WorkspaceReport.renderMarkdown(
            scopeTargets = listOf("127.0.0.1", "10.0.0.5"),
            authorizationRef = "AUTH-1",
            snapshot = sampleSnapshot(),
            generatedAtEpochMs = 0L,
        )
        assertTrue(report.contains("# RE Probe 8 Hacking Engagement Report"))
        assertTrue(report.contains("Authorization reference: AUTH-1"))
        assertTrue(report.contains("1 / 2 targets tested (50%)"))
        assertTrue(report.contains("GOAL-1: Check local services"))
        assertTrue(report.contains("INT-1 [COMPLETED] net.tcp_probe @ 127.0.0.1"))
        assertTrue(report.contains("FACT-1: TCP 127.0.0.1:8080 reachable (EV-1)"))
        assertTrue(report.contains("F-1 · Local service reachable"))
        assertTrue(report.contains("EV-1:"))
        assertTrue(report.contains("phone-local goal/intent/fact exploration"))
    }

    @Test
    fun `empty workspace report is still valid`() {
        val report = WorkspaceReport.renderMarkdown(
            scopeTargets = emptyList(),
            authorizationRef = null,
            snapshot = WorkspaceSnapshot(),
            generatedAtEpochMs = 0L,
        )
        assertTrue(report.contains("No goals recorded"))
        assertTrue(report.contains("No intents recorded"))
        assertTrue(report.contains("No findings recorded"))
        assertTrue(report.contains("No evidence recorded"))
    }
}
