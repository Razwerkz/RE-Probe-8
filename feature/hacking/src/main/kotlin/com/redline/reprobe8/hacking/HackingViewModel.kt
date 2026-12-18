package com.redline.reprobe8.hacking

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.redline.reprobe8.agent.engagement.EngagementScope
import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.engagement.EngagementStatus
import com.redline.reprobe8.agent.engagement.ToolAuthorization
import com.redline.reprobe8.agent.findings.Finding
import com.redline.reprobe8.agent.skills.SkillCatalog
import com.redline.reprobe8.agent.skills.SkillParser
import com.redline.reprobe8.agent.workspace.WorkspaceSnapshot
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.toolRunBlockedReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val SKILL_ASSET_PATHS = listOf(
    "decepticon-skills/mobile-android.md",
    "decepticon-skills/iot-ble-gatt.md",
    "decepticon-skills/recon-mobile-security.md",
    "decepticon-skills/recon-passive.md",
    "decepticon-skills/recon-web-api-enumeration.md",
    "decepticon-skills/reverser-triage.md",
    "decepticon-skills/reverser-android-malware.md",
    "decepticon-skills/reverser-firmware.md",
    "decepticon-skills/shared-finding-protocol.md",
    "decepticon-skills/shared-opsec.md",
)

data class RetestApproval(
    val finding: Finding,
    val tool: AgentTool,
    val arguments: Map<String, String>,
    val target: String?,
)

data class HackingUiState(
    val session: EngagementSession? = null,
    val sessionStatus: EngagementStatus? = null,
    val agentRunning: Boolean = false,
    val agentLogs: List<String> = emptyList(),
    val agentResult: String? = null,
    val agentError: String? = null,
    val workspaceSnapshot: WorkspaceSnapshot = WorkspaceSnapshot(),
    val retestMessage: String? = null,
    val pendingRetest: RetestApproval? = null,
    val pendingApproval: AgentApprovalRequest? = null,
    val skillCatalog: SkillCatalog? = null,
)

class HackingViewModel(
    val workspace: EngagementWorkspace,
    val toolbox: AgentToolbox,
    private val agent: HackingAgent,
    private val skillLoader: () -> SkillCatalog = { SkillCatalog(emptyList()) },
    private val providerBlockedReason: () -> String? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _uiState = MutableStateFlow(HackingUiState(workspaceSnapshot = workspace.snapshot()))
    val uiState: StateFlow<HackingUiState> = _uiState.asStateFlow()

    val registry get() = toolbox.registry

    private var agentJob: Job? = null
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch(ioDispatcher) {
            val catalog = try {
                skillLoader()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                SkillCatalog(emptyList())
            }
            _uiState.update { it.copy(skillCatalog = catalog) }
        }
    }

    fun createEngagement(targetInput: String, authorizationRef: String): Boolean {
        if (_uiState.value.agentRunning) return false
        val targets = targetInput.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val created = EngagementSession.create(
            EngagementScope(
                targets = targets,
                authorizationRef = authorizationRef.trim(),
            ),
        ) ?: return false
        created.submitForApproval()
        agentJob?.cancel()
        agentJob = null
        resolvePendingApproval(false)
        approvalDeferred = null
        workspace.clear()
        _uiState.update {
            it.copy(
                session = created,
                sessionStatus = created.status,
                agentLogs = emptyList(),
                agentResult = null,
                agentError = null,
                workspaceSnapshot = workspace.snapshot(),
                retestMessage = null,
                pendingRetest = null,
                pendingApproval = null,
            )
        }
        return true
    }

    fun approveEngagement(): Boolean {
        val session = _uiState.value.session ?: return false
        val approved = session.approve()
        _uiState.update { it.copy(sessionStatus = session.status) }
        return approved
    }

    fun abortEngagement(): Boolean {
        val session = _uiState.value.session ?: return false
        val aborted = session.abort()
        resolvePendingApproval(false)
        _uiState.update {
            it.copy(
                sessionStatus = session.status,
                pendingRetest = null,
            )
        }
        return aborted
    }

    fun newEngagement() {
        agentJob?.cancel()
        agentJob = null
        resolvePendingApproval(false)
        approvalDeferred = null
        workspace.clear()
        _uiState.update {
            it.copy(
                session = null,
                sessionStatus = null,
                agentRunning = false,
                agentLogs = emptyList(),
                agentResult = null,
                agentError = null,
                workspaceSnapshot = workspace.snapshot(),
                retestMessage = null,
                pendingRetest = null,
                pendingApproval = null,
            )
        }
    }

    fun clearAgentError() {
        _uiState.update { it.copy(agentError = null) }
    }

    fun setAgentError(message: String) {
        _uiState.update { it.copy(agentError = message) }
    }

    fun runAgent(objective: String): Boolean {
        val current = _uiState.value
        if (current.agentRunning) return false
        val activeSession = current.session ?: return false
        providerBlockedReason()?.let { blockedReason ->
            _uiState.update { it.copy(agentError = blockedReason) }
            return false
        }
        if (objective.isBlank()) {
            _uiState.update { it.copy(agentError = "Enter a goal.") }
            return false
        }
        _uiState.update {
            it.copy(
                agentRunning = true,
                agentLogs = emptyList(),
                agentResult = null,
                agentError = null,
            )
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            fun updateOwned(transform: (HackingUiState) -> HackingUiState) {
                if (agentJob === self) _uiState.update(transform)
            }
            try {
                val result = agent.run(
                    session = activeSession,
                    objective = objective.trim(),
                    onLog = { line ->
                        updateOwned { it.copy(agentLogs = it.agentLogs + line) }
                    },
                    requestApproval = { request ->
                        if (agentJob !== self) throw CancellationException("Agent run was superseded.")
                        val deferred = CompletableDeferred<Boolean>()
                        approvalDeferred = deferred
                        updateOwned { it.copy(pendingApproval = request) }
                        try {
                            deferred.await()
                        } finally {
                            if (agentJob === self) {
                                if (approvalDeferred === deferred) approvalDeferred = null
                                _uiState.update { state ->
                                    if (state.pendingApproval === request) {
                                        state.copy(pendingApproval = null)
                                    } else {
                                        state
                                    }
                                }
                            }
                        }
                    },
                )
                updateOwned { it.copy(agentResult = result) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                updateOwned {
                    it.copy(agentError = "Agent failed: ${error.message ?: error::class.simpleName}")
                }
            } finally {
                if (agentJob === self) {
                    _uiState.update {
                        it.copy(
                            workspaceSnapshot = workspace.snapshot(),
                            agentRunning = false,
                        )
                    }
                }
            }
        }
        agentJob = job
        job.start()
        return true
    }

    fun resolvePendingApproval(granted: Boolean) {
        approvalDeferred?.complete(granted)
    }

    fun retestCandidate(finding: Finding): RetestApproval? {
        val state = _uiState.value
        val activeSession = state.session ?: return null
        if ((state.sessionStatus ?: activeSession.status) != EngagementStatus.APPROVED) return null
        if (activeSession.status != EngagementStatus.APPROVED) return null
        val evidence = finding.evidence.lastOrNull {
            it.toolId != null && it.toolId != FINDING_RECORD_TOOL_ID
        } ?: return null
        val tool = toolbox.find(evidence.toolId ?: return null) ?: return null
        val target = tool.targetArgument?.let { evidence.arguments[it] }
        return RetestApproval(
            finding = finding,
            tool = tool,
            arguments = evidence.arguments,
            target = target,
        )
    }

    fun onRetestRequested(finding: Finding) {
        val candidate = retestCandidate(finding) ?: return
        val activeSession = _uiState.value.session ?: return
        when (val authorization = activeSession.authorizeTool(candidate.tool.spec, candidate.target)) {
            is ToolAuthorization.Allowed -> launchRetest(candidate)
            is ToolAuthorization.NeedsApproval -> {
                _uiState.update { it.copy(pendingRetest = candidate) }
            }

            is ToolAuthorization.Denied -> {
                _uiState.update { it.copy(retestMessage = "Retest denied: ${authorization.reason}") }
            }
        }
    }

    fun dismissPendingRetest() {
        _uiState.update { it.copy(pendingRetest = null) }
    }

    fun approvePendingRetest() {
        val request = _uiState.value.pendingRetest ?: return
        val activeSession = _uiState.value.session
        _uiState.update { it.copy(pendingRetest = null) }
        val approved = activeSession != null &&
            activeSession.approveToolCall(request.tool.spec.id, request.target) &&
            activeSession.authorizeTool(request.tool.spec, request.target) is ToolAuthorization.Allowed
        if (approved) {
            launchRetest(request)
        } else {
            _uiState.update { it.copy(retestMessage = "Retest approval could not be recorded.") }
        }
    }

    fun launchRetest(request: RetestApproval) {
        val state = _uiState.value
        if (state.agentRunning) return
        if (state.session == null) return
        val candidate = retestCandidate(request.finding) ?: return
        _uiState.update {
            it.copy(
                agentRunning = true,
                retestMessage = "Retesting ${request.finding.id}…",
            )
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            fun updateOwned(transform: (HackingUiState) -> HackingUiState) {
                if (agentJob === self) _uiState.update(transform)
            }
            try {
                val result = try {
                    candidate.tool.execute(candidate.arguments)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    "Tool failed: ${error.message ?: error::class.simpleName}"
                }
                currentCoroutineContext().ensureActive()
                if (agentJob !== self) throw CancellationException("Retest run was superseded.")
                workspace.recordRetest(
                    findingId = request.finding.id,
                    toolId = candidate.tool.spec.id,
                    arguments = candidate.arguments,
                    result = result,
                )
                updateOwned {
                    it.copy(
                        workspaceSnapshot = workspace.snapshot(),
                        retestMessage = "Retest ${request.finding.id}: " +
                            result.lineSequence().firstOrNull()?.take(180).orEmpty(),
                        agentRunning = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                updateOwned { it.copy(agentRunning = false, retestMessage = null) }
                throw cancelled
            }
        }
        agentJob = job
        job.start()
    }

    companion object {
        fun factory(context: Context, client: LlmClientApi): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                val workspace = EngagementWorkspace()
                val toolbox = AgentToolbox.forDevice(appContext, workspace)
                HackingViewModel(
                    workspace = workspace,
                    toolbox = toolbox,
                    agent = HackingAgent(client, toolbox),
                    skillLoader = { loadSkillCatalog(appContext) },
                    providerBlockedReason = { client.providerInfo.toolRunBlockedReason },
                )
            }
        }
    }
}

private fun loadSkillCatalog(context: Context): SkillCatalog {
    val skills = SKILL_ASSET_PATHS.mapNotNull { path ->
        val markdown = runCatching {
            context.assets.open(path).bufferedReader().use { it.readText() }
        }.getOrNull() ?: return@mapNotNull null
        SkillParser.parse(path, markdown)
    }
    return SkillCatalog(skills)
}
