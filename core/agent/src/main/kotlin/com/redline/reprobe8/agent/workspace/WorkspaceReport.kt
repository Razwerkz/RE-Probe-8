package com.redline.reprobe8.agent.workspace

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Renders a self-contained, phone-local Markdown engagement report.
 * No network calls or file writes happen here.
 */
object WorkspaceReport {
    fun renderMarkdown(
        scopeTargets: List<String>,
        authorizationRef: String?,
        snapshot: WorkspaceSnapshot,
        generatedAtEpochMs: Long = System.currentTimeMillis(),
    ): String = buildString {
        appendLine("# RE Probe 8 Hacking Engagement Report")
        appendLine()
        appendLine("Generated: ${formatTime(generatedAtEpochMs)}")
        appendLine("Scope targets: ${scopeTargets.joinToString(", ").ifBlank { "(none)" }}")
        appendLine("Authorization reference: ${authorizationRef?.takeIf { it.isNotBlank() } ?: "(none)"}")
        appendLine("Workspace: phone-local goal/intent/fact exploration; no external runtime bundled.")
        appendLine()

        val coverage = WorkspaceMetrics.coverage(scopeTargets, snapshot)
        appendLine("## Coverage")
        appendLine("${coverage.testedTargets} / ${coverage.totalTargets} targets tested (${coverage.percent}%)")
        if (coverage.targets.isEmpty()) {
            appendLine("- No scope targets recorded.")
        } else {
            coverage.targets.forEach { row ->
                val state = if (row.tested) "TESTED" else "UNTESTED"
                appendLine(
                    "- ${row.target}: $state · ${row.intentCount} intents, ${row.factCount} facts, ${row.findingCount} findings",
                )
            }
        }
        appendLine()

        appendLine("## Goals")
        if (snapshot.goals.isEmpty()) {
            appendLine("- No goals recorded.")
        } else {
            snapshot.goals.forEach { goal ->
                appendLine("- ${goal.id}: ${goal.text}")
            }
        }
        appendLine()

        appendLine("## Intents")
        if (snapshot.intents.isEmpty()) {
            appendLine("- No intents recorded.")
        } else {
            snapshot.intents.forEach { intent ->
                val target = intent.target?.let { " @ $it" }.orEmpty()
                val result = intent.resultSummary?.let { " → ${it.take(180)}" }.orEmpty()
                appendLine("- ${intent.id} [${intent.status}] ${intent.toolId}$target$result")
            }
        }
        appendLine()

        appendLine("## Facts")
        if (snapshot.facts.isEmpty()) {
            appendLine("- No facts recorded.")
        } else {
            snapshot.facts.forEach { fact ->
                val evidence = fact.evidenceId?.let { " ($it)" }.orEmpty()
                appendLine("- ${fact.id}: ${fact.summary}$evidence")
            }
        }
        appendLine()

        appendLine("## Findings")
        if (snapshot.findings.isEmpty()) {
            appendLine("- No findings recorded.")
        } else {
            snapshot.findings.forEach { finding ->
                appendLine(
                    "### ${finding.id} · ${finding.title}",
                )
                appendLine("- Severity: ${finding.severity}")
                appendLine("- Status: ${finding.verificationStatus} / ${finding.reportStatus}")
                appendLine("- Rationale: ${finding.severityRationale}")
                finding.cwe?.takeIf { it.isNotBlank() }?.let { appendLine("- CWE: $it") }
                finding.location?.takeIf { it.isNotBlank() }?.let { appendLine("- Location: $it") }
                if (finding.evidence.isEmpty()) {
                    appendLine("- Evidence: none")
                } else {
                    appendLine("- Evidence:")
                    finding.evidence.forEach { evidence ->
                        appendLine("  - ${evidence.id}: ${evidence.summary}")
                    }
                }
                appendLine()
            }
        }

        appendLine("## Evidence")
        if (snapshot.evidence.isEmpty()) {
            appendLine("- No evidence recorded.")
        } else {
            snapshot.evidence.forEach { evidence ->
                appendLine("- ${evidence.id}: ${evidence.summary}")
            }
        }
    }.trimEnd() + "\n"

    private fun formatTime(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(epochMs))
}
