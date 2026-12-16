package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FindingLedgerTest {

    @Test
    fun `findings attach collected evidence and validate input`() {
        val ledger = FindingLedger()
        val evidence = ledger.recordEvidence(
            toolId = "net.tcp_probe",
            args = mapOf("host" to "127.0.0.1", "port" to "8080"),
            result = "TCP 127.0.0.1:8080 reachable\nConnect: OK",
        )
        assertEquals("EV-1", evidence.id)
        assertTrue(evidence.summary.contains("net.tcp_probe"))
        assertTrue(evidence.summary.contains("127.0.0.1"))

        val first = ledger.recordFinding(
            title = "Local service reachable",
            severityInput = "low",
            severityRationale = "Loopback-only service is reachable from the phone.",
            location = "127.0.0.1:8080",
        ).getOrThrow()
        assertEquals("F-1", first.id)
        assertEquals(FindingSeverity.LOW, first.severity)
        assertEquals(FindingVerificationStatus.VERIFIED, first.verificationStatus)
        assertEquals(listOf(evidence), first.evidence)
        assertEquals(1, ledger.snapshot().size)

        val second = ledger.recordFinding(
            title = "Port check failed",
            severityInput = "HIGH",
            severityRationale = "Probe reported a reachable service.",
        ).getOrThrow()
        assertEquals("F-2", second.id)
        assertEquals(FindingVerificationStatus.VERIFIED, second.verificationStatus)
        assertEquals(1, second.evidence.size)
    }

    @Test
    fun `findings without evidence are unverified and invalid inputs are rejected`() {
        val ledger = FindingLedger()
        val finding = ledger.recordFinding(
            title = "No evidence yet",
            severityInput = "informational",
            severityRationale = "No tool evidence has been collected.",
        ).getOrThrow()
        assertEquals(FindingVerificationStatus.UNVERIFIED, finding.verificationStatus)
        assertTrue(finding.evidence.isEmpty())

        assertTrue(ledger.recordFinding("", "LOW", "why").isFailure)
        assertTrue(ledger.recordFinding("title", "BOGUS", "why").isFailure)
        assertTrue(ledger.recordFinding("title", "LOW", "").isFailure)
        assertEquals(1, ledger.snapshot().size)
    }

    @Test
    fun `clear resets evidence findings and ids`() {
        val ledger = FindingLedger()
        ledger.recordEvidence("selfdiag.snapshot", emptyMap(), "ok")
        ledger.recordFinding("Finding", "MEDIUM", "rationale")
        assertFalse(ledger.snapshot().isEmpty())
        ledger.clear()
        assertTrue(ledger.snapshot().isEmpty())
        assertTrue(ledger.evidenceSnapshot().isEmpty())
        assertEquals("EV-1", ledger.recordEvidence("usb.descriptors", emptyMap(), "ok").id)
        assertEquals("F-1", ledger.recordFinding("Again", "LOW", "rationale").getOrThrow().id)
    }
}
