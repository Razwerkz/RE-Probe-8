package com.redline.reprobe8.agent.findings

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FindingTest {

    @Test
    fun `valid finding has no validation errors`() {
        assertTrue(validateFinding(validFinding()).isEmpty())
    }

    @Test
    fun `verified findings require evidence`() {
        val errors = validateFinding(
            validFinding().copy(
                verificationStatus = FindingVerificationStatus.VERIFIED,
                evidence = emptyList(),
            ),
        )
        assertTrue(errors.any { it.contains("evidence", ignoreCase = true) })
    }

    @Test
    fun `duplicate evidence ids are rejected`() {
        val duplicate = validFinding().copy(
            evidence = listOf(
                EvidenceRecord("EV-1", "first"),
                EvidenceRecord("EV-1", "second"),
            ),
        )
        assertTrue(validateFinding(duplicate).any { it.contains("unique", ignoreCase = true) })
    }

    @Test
    fun `finding json round trips`() {
        val finding = validFinding()
        val json = Json.encodeToString(finding)
        val restored = Json.decodeFromString<Finding>(json)
        assertEquals(finding, restored)
        assertTrue(json.contains("\"verificationStatus\":\"VERIFIED\""))
    }

    private fun validFinding(): Finding = Finding(
        id = "FIND-001",
        title = "Hardcoded diagnostic key",
        severity = FindingSeverity.HIGH,
        severityRationale = "The key grants access to a diagnostic endpoint.",
        verificationStatus = FindingVerificationStatus.VERIFIED,
        reportStatus = FindingReportStatus.COMPLETE,
        cwe = "CWE-798",
        location = "mobile:com.example.app",
        evidence = listOf(EvidenceRecord("EV-1", "strings output", "evidence/ev-1.txt")),
        discoveredAtEpochMs = 1_700_000_000_000L,
    )
}
