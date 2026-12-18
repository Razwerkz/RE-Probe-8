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
    private val lock = Any()

    @Volatile
    var status: EngagementStatus = initialState
        private set

    private val approvedToolCalls = mutableSetOf<Pair<String, String?>>()

    fun submitForApproval(): Boolean = synchronized(lock) {
        if (status != EngagementStatus.DRAFT) return@synchronized false
        status = EngagementStatus.AWAITING_APPROVAL
        true
    }

    fun approve(): Boolean = synchronized(lock) {
        if (status != EngagementStatus.AWAITING_APPROVAL) return@synchronized false
        status = EngagementStatus.APPROVED
        true
    }

    fun pause(): Boolean = synchronized(lock) {
        if (status != EngagementStatus.APPROVED) return@synchronized false
        approvedToolCalls.clear()
        status = EngagementStatus.PAUSED
        true
    }

    fun resume(): Boolean = synchronized(lock) {
        if (status != EngagementStatus.PAUSED) return@synchronized false
        status = EngagementStatus.APPROVED
        true
    }

    fun abort(): Boolean = synchronized(lock) {
        if (status in TERMINAL_ENGAGEMENT_STATES) return@synchronized false
        approvedToolCalls.clear()
        status = EngagementStatus.ABORTED
        true
    }

    fun complete(): Boolean = synchronized(lock) {
        if (status != EngagementStatus.APPROVED && status != EngagementStatus.PAUSED) {
            return@synchronized false
        }
        approvedToolCalls.clear()
        status = EngagementStatus.COMPLETED
        true
    }

    fun authorizeTool(tool: ProbeToolSpec, target: String?): ToolAuthorization = synchronized(lock) {
        if (status != EngagementStatus.APPROVED) {
            return@synchronized ToolAuthorization.Denied(
                "Engagement is ${status.name.lowercase()}; approve it before any tool call.",
            )
        }
        if (tool.risk != ToolRisk.READ_ONLY && target.isNullOrBlank()) {
            return@synchronized ToolAuthorization.Denied(
                "Active tools require an explicit in-scope target.",
            )
        }
        if (target != null && !scope.isInScope(target)) {
            return@synchronized ToolAuthorization.Denied("Target is outside the approved engagement scope.")
        }
        if (tool.availability == ToolAvailability.PLANNED) {
            return@synchronized ToolAuthorization.Denied("Tool is planned and not yet executable.")
        }
        if (tool.risk == ToolRisk.READ_ONLY) {
            return@synchronized ToolAuthorization.Allowed
        }
        val key = tool.id to target?.trim()?.lowercase()
        if (approvedToolCalls.remove(key)) {
            ToolAuthorization.Allowed
        } else {
            ToolAuthorization.NeedsApproval(toolId = tool.id, target = target)
        }
    }

    fun approveToolCall(toolId: String, target: String?): Boolean = synchronized(lock) {
        if (status != EngagementStatus.APPROVED) return@synchronized false
        if (target.isNullOrBlank()) return@synchronized false
        if (!scope.isInScope(target)) return@synchronized false
        approvedToolCalls += toolId to target.trim().lowercase()
        true
    }

    companion object Factory {
        fun create(scope: EngagementScope): EngagementSession? {
            if (scope.targets.none { it.isNotBlank() }) return null
            if (scope.authorizationRef.isBlank()) return null
            return EngagementSession(scope = scope, initialState = EngagementStatus.DRAFT)
        }
    }
}
