package com.redline.reprobe8.agent.workspace

import com.redline.reprobe8.agent.findings.EvidenceRecord
import com.redline.reprobe8.agent.findings.Finding

/**
 * Clean-room phone-local exploration workspace models.
 *
 * The workflow is intentionally small: a goal produces tool intents, executed
 * intents yield facts and evidence, and recorded findings cite that evidence.
 */
enum class IntentStatus {
    PLANNED,
    COMPLETED,
    FAILED,
    DENIED,
    REJECTED,
    SKIPPED,
}

data class ExplorationGoal(
    val id: String,
    val text: String,
    val createdAtEpochMs: Long = 0L,
)

data class ExplorationIntent(
    val id: String,
    val goalId: String,
    val toolId: String,
    val title: String,
    val target: String? = null,
    val argumentsSummary: String = "",
    val status: IntentStatus = IntentStatus.PLANNED,
    val resultSummary: String? = null,
    val createdAtEpochMs: Long = 0L,
)

data class ExplorationFact(
    val id: String,
    val intentId: String?,
    val goalId: String?,
    val toolId: String,
    val target: String?,
    val summary: String,
    val evidenceId: String? = null,
    val createdAtEpochMs: Long = 0L,
)

data class TargetCoverage(
    val target: String,
    val tested: Boolean,
    val intentCount: Int,
    val factCount: Int,
    val findingCount: Int,
)

data class CoverageSummary(
    val targets: List<TargetCoverage>,
    val totalTargets: Int = targets.size,
    val testedTargets: Int = targets.count { it.tested },
) {
    val percent: Int
        get() = if (totalTargets == 0) 0 else (testedTargets * 100) / totalTargets
}

data class WorkspaceSnapshot(
    val goals: List<ExplorationGoal> = emptyList(),
    val intents: List<ExplorationIntent> = emptyList(),
    val facts: List<ExplorationFact> = emptyList(),
    val findings: List<Finding> = emptyList(),
    val evidence: List<EvidenceRecord> = emptyList(),
)

object WorkspaceMetrics {
    fun coverage(
        scopeTargets: List<String>,
        snapshot: WorkspaceSnapshot,
    ): CoverageSummary {
        val targets = scopeTargets
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        val rows = targets.map { target ->
            val intents = snapshot.intents.count { it.target.equals(target, ignoreCase = true) }
            val facts = snapshot.facts.count { it.target.equals(target, ignoreCase = true) }
            val findingCount = snapshot.findings.count { finding ->
                finding.location.equals(target, ignoreCase = true) ||
                    finding.evidence.any { it.target.equals(target, ignoreCase = true) }
            }
            TargetCoverage(
                target = target,
                tested = intents > 0 || facts > 0 || findingCount > 0,
                intentCount = intents,
                factCount = facts,
                findingCount = findingCount,
            )
        }
        return CoverageSummary(targets = rows)
    }
}
