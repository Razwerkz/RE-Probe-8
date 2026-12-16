package com.redline.reprobe8.agent.engagement

import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk

data class EngagementScope(
    val targets: List<String>,
    val authorizationRef: String,
    val note: String = "",
) {
    fun isInScope(target: String): Boolean =
        targets.any { it.trim().equals(target.trim(), ignoreCase = true) }
}

enum class EngagementStatus {
    DRAFT,
    AWAITING_APPROVAL,
    APPROVED,
    PAUSED,
    COMPLETED,
    ABORTED,
}

sealed interface ToolAuthorization {
    data object Allowed : ToolAuthorization
    data class NeedsApproval(val toolId: String, val target: String?) : ToolAuthorization
    data class Denied(val reason: String) : ToolAuthorization
}

private val TERMINAL_ENGAGEMENT_STATES = setOf(EngagementStatus.COMPLETED, EngagementStatus.ABORTED)

/**
 * Phone-local engagement state. Approval and scope live in the model, not in
 * the UI or the LLM. Active tools require explicit single-use approval.
 */
class EngagementSession private constructor(
    val scope: EngagementScope,
    initialState: EngagementStatus,
) {
    var status: EngagementStatus = initialState
        private set

    private val approvedToolCalls = mutableSetOf<Pair<String, String?>>()

    fun submitForApproval(): Boolean {
        if (status != EngagementStatus.DRAFT) return false
        status = EngagementStatus.AWAITING_APPROVAL
        return true
    }

    fun approve(): Boolean {
        if (status != EngagementStatus.AWAITING_APPROVAL) return false
        status = EngagementStatus.APPROVED
        return true
    }

    fun pause(): Boolean {
        if (status != EngagementStatus.APPROVED) return false
        approvedToolCalls.clear()
        status = EngagementStatus.PAUSED
        return true
    }

    fun resume(): Boolean {
        if (status != EngagementStatus.PAUSED) return false
        status = EngagementStatus.APPROVED
        return true
    }

    fun abort(): Boolean {
        if (status in TERMINAL_ENGAGEMENT_STATES) return false
        approvedToolCalls.clear()
        status = EngagementStatus.ABORTED
        return true
    }

    fun complete(): Boolean {
        if (status != EngagementStatus.APPROVED && status != EngagementStatus.PAUSED) return false
        approvedToolCalls.clear()
        status = EngagementStatus.COMPLETED
        return true
    }

    fun authorizeTool(tool: ProbeToolSpec, target: String?): ToolAuthorization {
        if (status != EngagementStatus.APPROVED) {
            return ToolAuthorization.Denied(
                "Engagement is ${status.name.lowercase()}; approve it before any tool call.",
            )
        }
        if (tool.risk != ToolRisk.READ_ONLY && target.isNullOrBlank()) {
            return ToolAuthorization.Denied("Active tools require an explicit in-scope target.")
        }
        if (target != null && !scope.isInScope(target)) {
            return ToolAuthorization.Denied("Target is outside the approved engagement scope.")
        }
        if (tool.availability == ToolAvailability.PLANNED) {
            return ToolAuthorization.Denied("Tool is planned and not yet executable.")
        }
        if (tool.risk == ToolRisk.READ_ONLY) {
            return ToolAuthorization.Allowed
        }
        val key = tool.id to target?.trim()?.lowercase()
        return if (approvedToolCalls.remove(key)) {
            ToolAuthorization.Allowed
        } else {
            ToolAuthorization.NeedsApproval(toolId = tool.id, target = target)
        }
    }

    fun approveToolCall(toolId: String, target: String?): Boolean {
        if (status != EngagementStatus.APPROVED) return false
        if (target.isNullOrBlank()) return false
        if (!scope.isInScope(target)) return false
        approvedToolCalls += toolId to target.trim().lowercase()
        return true
    }

    companion object Factory {
        fun create(scope: EngagementScope): EngagementSession? {
            if (scope.targets.none { it.isNotBlank() }) return null
            if (scope.authorizationRef.isBlank()) return null
            return EngagementSession(scope = scope, initialState = EngagementStatus.DRAFT)
        }
    }
}
