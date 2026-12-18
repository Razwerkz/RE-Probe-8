package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.findings.EvidenceRecord
import com.redline.reprobe8.agent.findings.Finding
import com.redline.reprobe8.agent.findings.FindingReportStatus
import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import com.redline.reprobe8.agent.findings.validateFinding
import com.redline.reprobe8.agent.workspace.CoverageSummary
import com.redline.reprobe8.agent.workspace.ExplorationFact
import com.redline.reprobe8.agent.workspace.ExplorationGoal
import com.redline.reprobe8.agent.workspace.ExplorationIntent
import com.redline.reprobe8.agent.workspace.IntentStatus
import com.redline.reprobe8.agent.workspace.WorkspaceMetrics
import com.redline.reprobe8.agent.workspace.WorkspaceSnapshot

internal fun normalizeLocationTarget(raw: String?): String? {
    val trimmed = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val withoutScheme = trimmed.substringAfter("://", trimmed)
    val authority = withoutScheme
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    val host = when {
        authority.startsWith("[") -> authority.substringBefore(']').removePrefix("[")
        authority.count { it == ':' } == 1 -> authority.substringBefore(':')
        else -> authority
    }.trimEnd('.')
    return host.takeIf { it.isNotEmpty() }
}

/**
 * Phone-local, in-memory engagement workspace.
 *
 * Goals lead to tool intents; executing an intent records evidence and a fact;
 * findings cite collected evidence. The goal/intent/fact/coverage workflow is
 * inspired by public ARTEX concepts and implemented independently for Android.
 */
class EngagementWorkspace {
    private val lock = Any()
    private val goals = mutableListOf<ExplorationGoal>()
    private val intents = mutableListOf<ExplorationIntent>()
    private val facts = mutableListOf<ExplorationFact>()
    private val evidence = mutableListOf<EvidenceRecord>()
    private val findings = mutableListOf<Finding>()
    private var nextGoalId = 1
    private var nextIntentId = 1
    private var nextFactId = 1
    private var nextEvidenceId = 1
    private var nextFindingId = 1

    fun beginRun(goalText: String): ExplorationGoal = synchronized(lock) {
        val goal = ExplorationGoal(
            id = "GOAL-${nextGoalId++}",
            text = goalText.trim(),
            createdAtEpochMs = System.currentTimeMillis(),
        )
        goals += goal
        goal
    }

    fun startIntent(
        goalId: String,
        toolId: String,
        title: String,
        target: String?,
        arguments: Map<String, String>,
    ): ExplorationIntent = synchronized(lock) {
        val intent = ExplorationIntent(
            id = "INT-${nextIntentId++}",
            goalId = goalId,
            toolId = toolId,
            title = title,
            target = target?.trim()?.takeIf { it.isNotBlank() },
            argumentsSummary = arguments.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "{}" },
            status = IntentStatus.PLANNED,
            createdAtEpochMs = System.currentTimeMillis(),
        )
        intents += intent
        intent
    }

    fun finishIntent(
        intentId: String,
        status: IntentStatus,
        resultSummary: String? = null,
    ): ExplorationIntent? = synchronized(lock) {
        val index = intents.indexOfFirst { it.id == intentId }
        if (index < 0) return@synchronized null
        val updated = intents[index].copy(
            status = status,
            resultSummary = resultSummary?.trim()?.takeIf { it.isNotBlank() }?.take(240),
        )
        intents[index] = updated
        updated
    }

    /** Completes an intent, records its evidence and derives a fact from the result. */
    fun recordToolResult(
        intentId: String,
        toolId: String,
        arguments: Map<String, String>,
        result: String,
    ): RecordedToolResult? = synchronized(lock) {
        val index = intents.indexOfFirst { it.id == intentId }
        if (index < 0) return@synchronized null
        val target = targetFrom(arguments)
        val firstLine = firstLine(result)
        val failed = result.startsWith("Tool failed:", ignoreCase = true)
        val updated = intents[index].copy(
            status = if (failed) IntentStatus.FAILED else IntentStatus.COMPLETED,
            resultSummary = firstLine.take(240),
        )
        intents[index] = updated
        val record = newEvidence(toolId, target, arguments, result)
        val fact = ExplorationFact(
            id = "FACT-${nextFactId++}",
            intentId = updated.id,
            goalId = updated.goalId,
            toolId = toolId,
            target = target,
            summary = firstLine.take(240),
            evidenceId = record.id,
            createdAtEpochMs = System.currentTimeMillis(),
        )
        facts += fact
        RecordedToolResult(intent = updated, fact = fact, evidence = record)
    }

    fun recordEvidence(
        toolId: String,
        args: Map<String, String>,
        result: String,
    ): EvidenceRecord = synchronized(lock) {
        newEvidence(toolId, targetFrom(args), args, result)
    }

    fun recordFinding(
        title: String,
        severityInput: String,
        severityRationale: String,
        cwe: String? = null,
        location: String? = null,
        evidenceIds: List<String>? = null,
    ): Result<Finding> = synchronized(lock) {
        val severity = FindingSeverity.entries.firstOrNull {
            it.name.equals(severityInput.trim(), ignoreCase = true)
        } ?: return@synchronized Result.failure(
            IllegalArgumentException(
                "Invalid severity '$severityInput'; use INFORMATIONAL, LOW, MEDIUM, HIGH or CRITICAL.",
            ),
        )
        val evidenceResult = selectEvidenceForFinding(evidenceIds, location)
        if (evidenceResult.isFailure) {
            val error = evidenceResult.exceptionOrNull()
                ?: IllegalArgumentException("Invalid evidence selection.")
            return@synchronized Result.failure(error)
        }
        val collectedEvidence = evidenceResult.getOrThrow()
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

    /** Appends a fresh retest observation to an existing finding and fact ledger. */
    fun recordRetest(
        findingId: String,
        toolId: String,
        arguments: Map<String, String>,
        result: String,
    ): EvidenceRecord? = synchronized(lock) {
        val index = findings.indexOfFirst { it.id == findingId }
        if (index < 0) return@synchronized null
        val target = targetFrom(arguments)
        val record = newEvidence(toolId, target, arguments, result, summaryPrefix = "retest")
        val updated = findings[index].copy(evidence = findings[index].evidence + record)
        findings[index] = updated
        facts += ExplorationFact(
            id = "FACT-${nextFactId++}",
            intentId = null,
            goalId = goals.lastOrNull()?.id,
            toolId = toolId,
            target = target,
            summary = "Retest ${findingId}: ${firstLine(result).take(220)}",
            evidenceId = record.id,
            createdAtEpochMs = System.currentTimeMillis(),
        )
        record
    }

    fun snapshot(): WorkspaceSnapshot = synchronized(lock) {
        WorkspaceSnapshot(
            goals = goals.toList(),
            intents = intents.toList(),
            facts = facts.toList(),
            findings = findings.toList(),
            evidence = evidence.toList(),
        )
    }

    fun coverage(scopeTargets: List<String>): CoverageSummary =
        WorkspaceMetrics.coverage(scopeTargets, snapshot())

    fun evidenceSnapshot(): List<EvidenceRecord> = synchronized(lock) { evidence.toList() }

    fun clear() = synchronized(lock) {
        goals.clear()
        intents.clear()
        facts.clear()
        evidence.clear()
        findings.clear()
        nextGoalId = 1
        nextIntentId = 1
        nextFactId = 1
        nextEvidenceId = 1
        nextFindingId = 1
    }

    private fun selectEvidenceForFinding(
        evidenceIds: List<String>?,
        location: String?,
    ): Result<List<EvidenceRecord>> {
        if (evidenceIds != null) {
            val byId = evidence.associateBy { it.id }
            val requested = evidenceIds.map { it.trim() }
            val missing = requested.firstOrNull { it.isEmpty() || it !in byId }
            if (missing != null) {
                return Result.failure(IllegalArgumentException("Unknown evidence id '$missing'."))
            }
            return Result.success(requested.map { byId.getValue(it) })
        }
        if (evidence.isEmpty()) return Result.success(emptyList())
        val currentGoalId = goals.lastOrNull()?.id
        val currentGoalEvidenceIds = if (currentGoalId == null) {
            emptySet()
        } else {
            facts.asSequence()
                .filter { it.goalId == currentGoalId }
                .mapNotNull { it.evidenceId }
                .toSet()
        }
        val normalizedLocation = normalizeLocationTarget(location)
        val currentGoalEvidence = evidence.filter { it.id in currentGoalEvidenceIds }
        val matchesLocation: (EvidenceRecord) -> Boolean = { record ->
            normalizedLocation != null &&
                normalizeLocationTarget(record.target) == normalizedLocation
        }
        val selected = when {
            normalizedLocation != null -> {
                currentGoalEvidence.filter(matchesLocation).ifEmpty {
                    evidence.filter(matchesLocation).ifEmpty {
                        currentGoalEvidence.ifEmpty { listOfNotNull(evidence.lastOrNull()) }
                    }
                }
            }

            else -> currentGoalEvidence.ifEmpty { listOfNotNull(evidence.lastOrNull()) }
        }
        return Result.success(selected)
    }

    private fun newEvidence(
        toolId: String,
        target: String?,
        arguments: Map<String, String>,
        result: String,
        summaryPrefix: String? = null,
    ): EvidenceRecord {
        val firstLine = firstLine(result)
        val summary = buildString {
            if (summaryPrefix != null) append(summaryPrefix).append(" · ")
            append(toolId)
            if (target != null) append(" @ ").append(target)
            append(": ")
            append(firstLine.take(180))
        }
        val record = EvidenceRecord(
            id = "EV-${nextEvidenceId++}",
            summary = summary,
            artifactPath = null,
            toolId = toolId,
            target = target,
            arguments = arguments.toMap(),
        )
        evidence += record
        return record
    }

    private fun targetFrom(args: Map<String, String>): String? =
        args["host"]?.trim()?.takeIf { it.isNotBlank() }
            ?: args["address"]?.trim()?.takeIf { it.isNotBlank() }
            ?: args["url"]?.trim()?.takeIf { it.isNotBlank() }

    private fun firstLine(result: String): String =
        result.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "ok" }

    data class RecordedToolResult(
        val intent: ExplorationIntent,
        val fact: ExplorationFact,
        val evidence: EvidenceRecord,
    )
}
