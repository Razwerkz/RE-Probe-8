package com.redline.reprobe8.agent.findings

import kotlinx.serialization.Serializable

@Serializable
enum class FindingSeverity {
    INFORMATIONAL,
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL,
}

@Serializable
enum class FindingVerificationStatus {
    UNVERIFIED,
    VERIFIED,
    FALSE_POSITIVE,
}

@Serializable
enum class FindingReportStatus {
    DRAFT,
    COMPLETE,
}

@Serializable
data class EvidenceRecord(
    val id: String,
    val summary: String,
    val artifactPath: String? = null,
    val toolId: String? = null,
    val target: String? = null,
    val arguments: Map<String, String> = emptyMap(),
)

@Serializable
data class Finding(
    val id: String,
    val title: String,
    val severity: FindingSeverity,
    val severityRationale: String,
    val verificationStatus: FindingVerificationStatus,
    val reportStatus: FindingReportStatus = FindingReportStatus.DRAFT,
    val cwe: String? = null,
    val location: String? = null,
    val evidence: List<EvidenceRecord> = emptyList(),
    val discoveredAtEpochMs: Long = 0L,
)

fun validateFinding(finding: Finding): List<String> = buildList {
    if (finding.id.isBlank()) add("Finding id is required.")
    if (finding.title.isBlank()) add("Finding title is required.")
    if (finding.severityRationale.isBlank()) add("Severity rationale is required.")

    val evidenceIds = finding.evidence.map { it.id.trim() }
    if (evidenceIds.any { it.isEmpty() }) add("Evidence ids must be non-blank.")
    if (evidenceIds.size != evidenceIds.distinct().size) add("Evidence ids must be unique.")
    if (finding.evidence.any { it.summary.isBlank() }) add("Evidence summaries must be non-blank.")

    if (finding.verificationStatus == FindingVerificationStatus.VERIFIED && finding.evidence.isEmpty()) {
        add("Verified findings require at least one evidence record.")
    }
}
