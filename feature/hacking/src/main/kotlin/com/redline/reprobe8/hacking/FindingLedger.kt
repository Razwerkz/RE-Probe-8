package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.findings.EvidenceRecord
import com.redline.reprobe8.agent.findings.Finding
import com.redline.reprobe8.agent.findings.FindingReportStatus
import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import com.redline.reprobe8.agent.findings.validateFinding

/**
 * Phone-local, in-memory evidence and finding ledger for a Hacking engagement.
 * Evidence is captured from tool executions; the agent records findings with
 * `finding.record` and each finding inherits the evidence collected so far.
 */
class FindingLedger {
    private val lock = Any()
    private val evidence = mutableListOf<EvidenceRecord>()
    private val findings = mutableListOf<Finding>()
    private var nextEvidenceId = 1
    private var nextFindingId = 1

    fun recordEvidence(
        toolId: String,
        args: Map<String, String>,
        result: String,
    ): EvidenceRecord = synchronized(lock) {
        val target = args["host"]?.takeIf { it.isNotBlank() }
            ?: args["address"]?.takeIf { it.isNotBlank() }
        val firstLine = result.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "ok" }
        val summary = buildString {
            append(toolId)
            if (target != null) append(" @ ").append(target)
            append(": ")
            append(firstLine.take(180))
        }
        val record = EvidenceRecord(
            id = "EV-${nextEvidenceId++}",
            summary = summary,
            artifactPath = null,
        )
        evidence += record
        record
    }

    fun recordFinding(
        title: String,
        severityInput: String,
        severityRationale: String,
        cwe: String? = null,
        location: String? = null,
    ): Result<Finding> = synchronized(lock) {
        val severity = FindingSeverity.entries.firstOrNull {
            it.name.equals(severityInput.trim(), ignoreCase = true)
        } ?: return@synchronized Result.failure(
            IllegalArgumentException(
                "Invalid severity '$severityInput'; use INFORMATIONAL, LOW, MEDIUM, HIGH or CRITICAL.",
            ),
        )
        val collectedEvidence = evidence.toList()
        val finding = Finding(
            id = "F-$nextFindingId",
            title = title.trim(),
            severity = severity,
            severityRationale = severityRationale.trim(),
            verificationStatus = if (collectedEvidence.isNotEmpty()) {
                FindingVerificationStatus.VERIFIED
            } else {
                FindingVerificationStatus.UNVERIFIED
            },
            reportStatus = FindingReportStatus.DRAFT,
            cwe = cwe?.trim()?.takeIf { it.isNotBlank() },
            location = location?.trim()?.takeIf { it.isNotBlank() },
            evidence = collectedEvidence,
            discoveredAtEpochMs = System.currentTimeMillis(),
        )
        val errors = validateFinding(finding)
        if (errors.isNotEmpty()) {
            return@synchronized Result.failure(IllegalArgumentException(errors.joinToString("; ")))
        }
        nextFindingId++
        findings += finding
        Result.success(finding)
    }

    fun snapshot(): List<Finding> = synchronized(lock) { findings.toList() }

    fun evidenceSnapshot(): List<EvidenceRecord> = synchronized(lock) { evidence.toList() }

    fun clear() = synchronized(lock) {
        evidence.clear()
        findings.clear()
        nextEvidenceId = 1
        nextFindingId = 1
    }
}
