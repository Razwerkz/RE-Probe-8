package com.redline.reprobe8.hacking

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.agent.engagement.EngagementScope
import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.engagement.EngagementStatus
import com.redline.reprobe8.agent.findings.Finding
import com.redline.reprobe8.agent.findings.FindingSeverity
import com.redline.reprobe8.agent.findings.FindingVerificationStatus
import com.redline.reprobe8.agent.skills.Skill
import com.redline.reprobe8.agent.skills.SkillCatalog
import com.redline.reprobe8.agent.skills.SkillParser
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.toolRunBlockedReason
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeSectionTitle
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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

@Composable
fun HackingScreen(client: LlmClientApi, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val catalog = remember(context) { loadSkillCatalog(context) }
    val ledger = remember { FindingLedger() }
    val toolbox = remember(context, ledger) { AgentToolbox.forDevice(context, ledger) }
    val registry = toolbox.registry
    val providerInfo by remember(client) { client.providerInfoFlow() }.collectAsStateWithLifecycle(
        initialValue = client.providerInfo,
    )
    val agent = remember(client, toolbox) { HackingAgent(client, toolbox) }
    val scope = rememberCoroutineScope()

    var showSkills by rememberSaveable { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }

    var targetInput by rememberSaveable { mutableStateOf("") }
    var authorizationRef by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var engagementError by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<EngagementSession?>(null) }
    var sessionStatus by remember { mutableStateOf<EngagementStatus?>(null) }

    var objective by rememberSaveable { mutableStateOf("") }
    var agentRunning by remember { mutableStateOf(false) }
    var agentLogs by remember { mutableStateOf<List<String>>(emptyList()) }
    var agentResult by remember { mutableStateOf<String?>(null) }
    var agentError by remember { mutableStateOf<String?>(null) }
    var findings by remember { mutableStateOf<List<Finding>>(emptyList()) }
    var pendingApproval by remember { mutableStateOf<AgentApprovalRequest?>(null) }
    var approvalDeferred by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "LOCAL AGENT KIT // HACKING",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Decepticon, phone-local",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            ProbeStatusPill(
                text = providerInfo.label.uppercase(),
                color = if (providerInfo.availability == LlmProviderAvailability.AVAILABLE) {
                    ReProbeColors.Online
                } else {
                    ReProbeColors.Warning
                },
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProbeStatusPill("LOCAL TOOLS LIVE", ReProbeColors.Crimson)
            ProbeStatusPill("PASSIVE DEFAULT · ACTIVE NEEDS SIGN-OFF", ReProbeColors.Warning)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Phone-local authorized tools. Tools run only inside an approved engagement; active tools pause for per-call approval.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { showSkills = true },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "BROWSE SKILLS · ${catalog.all().size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
            Button(
                onClick = { showTools = true },
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "BROWSE TOOLS · ${registry.all().size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("1 · SET UP ENGAGEMENT", "SCOPE + APPROVAL")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = ReProbeColors.Steel,
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                val activeSession = session
                if (activeSession == null) {
                    Text(
                        text = "Enter the targets and authorization reference, confirm authorization, then create the engagement.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = targetInput,
                        onValueChange = {
                            targetInput = it
                            engagementError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !agentRunning,
                        label = {
                            Text("TARGETS (COMMA SEPARATED)", style = MaterialTheme.typography.labelSmall)
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = authorizationRef,
                        onValueChange = {
                            authorizationRef = it
                            engagementError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !agentRunning,
                        label = {
                            Text("AUTHORIZATION REFERENCE", style = MaterialTheme.typography.labelSmall)
                        },
                        supportingText = {
                            Text(
                                text = "Ticket, RoE, contract, or written approval reference.",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = confirmed,
                            onCheckedChange = { confirmed = it },
                            enabled = !agentRunning,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "I own or am authorized to test these targets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                    if (engagementError != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "ERROR // $engagementError",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            val targets = targetInput.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            val created = EngagementSession.create(
                                EngagementScope(
                                    targets = targets,
                                    authorizationRef = authorizationRef.trim(),
                                ),
                            )
                            if (created == null) {
                                engagementError = "At least one target and an authorization reference are required."
                            } else {
                                created.submitForApproval()
                                session = created
                                sessionStatus = created.status
                                agentError = null
                                agentLogs = emptyList()
                                agentResult = null
                                ledger.clear()
                                findings = emptyList()
                            }
                        },
                        enabled = confirmed && !agentRunning,
                    ) {
                        Text(
                            text = "CREATE ENGAGEMENT",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                } else {
                    EngagementSummary(
                        session = activeSession,
                        status = sessionStatus,
                        approveEnabled = !agentRunning,
                        onApprove = {
                            activeSession.approve()
                            sessionStatus = activeSession.status
                        },
                        onAbort = {
                            activeSession.abort()
                            sessionStatus = activeSession.status
                            approvalDeferred?.complete(false)
                        },
                        onNewEngagement = {
                            session = null
                            sessionStatus = null
                            targetInput = ""
                            authorizationRef = ""
                            confirmed = false
                            engagementError = null
                            agentError = null
                            agentLogs = emptyList()
                            agentResult = null
                            ledger.clear()
                            findings = emptyList()
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("2 · RUN AGENT", providerInfo.label.uppercase())
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = ReProbeColors.Steel,
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                val activeSession = session
                val activeStatus = activeSession?.let { sessionStatus ?: it.status }
                if (activeSession == null || activeStatus != EngagementStatus.APPROVED) {
                    val lockedMessage = when {
                        activeSession == null -> "Create an engagement in step 1 to enable the agent."
                        activeStatus == EngagementStatus.AWAITING_APPROVAL ->
                            "Approve the engagement in step 1 to enable the agent."
                        else -> "Create a new engagement in step 1 to enable the agent."
                    }
                    Text(
                        text = lockedMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                } else {
                    Text(
                        text = "Up to 3 rounds. Active tools pause for approval. Out-of-scope targets are denied.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    providerInfo.toolRunBlockedReason?.let { blockedReason ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "⚠ $blockedReason",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = objective,
                        onValueChange = {
                            objective = it
                            agentError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        label = {
                            Text("OBJECTIVE", style = MaterialTheme.typography.labelSmall)
                        },
                    )
                    if (agentError != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "ERROR // $agentError",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            when {
                                providerInfo.toolRunBlockedReason != null ->
                                    agentError = providerInfo.toolRunBlockedReason

                                objective.isBlank() -> agentError = "Enter an objective."
                                agentRunning -> Unit
                                else -> {
                                    agentRunning = true
                                    agentLogs = emptyList()
                                    agentResult = null
                                    agentError = null
                                    scope.launch {
                                        try {
                                            val result = agent.run(
                                                session = activeSession,
                                                objective = objective.trim(),
                                                onLog = { line -> agentLogs = agentLogs + line },
                                                requestApproval = { request ->
                                                    val deferred = CompletableDeferred<Boolean>()
                                                    pendingApproval = request
                                                    approvalDeferred = deferred
                                                    try {
                                                        deferred.await()
                                                    } finally {
                                                        pendingApproval = null
                                                        approvalDeferred = null
                                                    }
                                                },
                                            )
                                            agentResult = result
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (error: Exception) {
                                            agentError = "Agent failed: ${error.message ?: error::class.simpleName}"
                                        } finally {
                                            findings = ledger.snapshot()
                                            agentRunning = false
                                        }
                                    }
                                }
                            }
                        },
                        enabled = !agentRunning && providerInfo.toolRunBlockedReason == null,
                    ) {
                        Text(
                            text = if (agentRunning) "AGENT RUNNING…" else "RUN AGENT",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                    if (agentResult != null) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = ReProbeColors.Charcoal,
                            border = BorderStroke(1.dp, ReProbeColors.Border),
                        ) {
                            Column(modifier = Modifier.padding(11.dp)) {
                                Text(
                                    text = "AGENT RESULT",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Crimson,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = agentResult ?: "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ReProbeColors.TextPrimary,
                                )
                            }
                        }
                    }
                    if (agentLogs.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = ReProbeColors.Charcoal,
                            border = BorderStroke(1.dp, ReProbeColors.Border),
                        ) {
                            Column(modifier = Modifier.padding(11.dp)) {
                                Text(
                                    text = "AGENT TRACE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Crimson,
                                )
                                Spacer(Modifier.height(4.dp))
                                agentLogs.forEach { line ->
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            lineHeight = 16.sp,
                                        ),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("FINDINGS", "${findings.size} RECORDED")
        if (findings.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "NO FINDINGS RECORDED",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = "Findings are recorded by the agent with ${FINDING_RECORD_TOOL_ID} after gathering tool evidence. VERIFIED findings require at least one evidence record and duplicate evidence IDs are rejected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
        } else {
            findings.forEach { finding ->
                FindingCard(finding)
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Skills derived from BitterSecurity/Decepticon (Apache-2.0, commit 76849b1). No Decepticon runtime or Docker stack is bundled.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }

    if (showSkills) {
        SkillsBrowserDialog(catalog = catalog, onDismiss = { showSkills = false })
    }

    if (showTools) {
        ToolsBrowserDialog(tools = registry.all(), onDismiss = { showTools = false })
    }

    pendingApproval?.let { request ->
        AlertDialog(
            onDismissRequest = { approvalDeferred?.complete(false) },
            title = {
                Text(
                    text = "APPROVE ACTIVE TOOL CALL",
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Column {
                    Text(
                        text = "${request.tool.spec.title} (${request.tool.spec.id})",
                        style = MaterialTheme.typography.labelLarge,
                        color = ReProbeColors.TextPrimary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Risk: ${request.tool.spec.risk.name}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.Warning,
                    )
                    Text(
                        text = "Target: ${request.target ?: "(none)"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextPrimary,
                    )
                    Text(
                        text = "Engagement scope: ${request.scopeTargets.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Arguments: ${request.call.function.arguments}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "This approves one call for this exact target only.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { approvalDeferred?.complete(true) }) {
                    Text("APPROVE ONCE", style = MaterialTheme.typography.labelSmall)
                }
            },
            dismissButton = {
                TextButton(onClick = { approvalDeferred?.complete(false) }) {
                    Text("REJECT", style = MaterialTheme.typography.labelSmall)
                }
            },
        )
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

@Composable
private fun ToolsBrowserDialog(
    tools: List<ProbeToolSpec>,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "TOOLS · ${tools.size} AVAILABLE",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Tools run only inside an approved engagement. ACTIVE tools pause for per-call approval.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(8.dp))
                tools.forEach { tool ->
                    ToolRow(tool)
                    Spacer(Modifier.height(7.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

@Composable
private fun SkillRow(skill: Skill, onRead: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(11.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = skill.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = ReProbeColors.TextPrimary,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = skill.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(6.dp))
                TextButton(onClick = onRead) {
                    Text(
                        text = "READ",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
            }
            Text(
                text = skill.tags.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EngagementSummary(
    session: EngagementSession,
    status: EngagementStatus?,
    approveEnabled: Boolean,
    onApprove: () -> Unit,
    onAbort: () -> Unit,
    onNewEngagement: () -> Unit,
) {
    val displayStatus = status ?: session.status
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "SCOPE",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.weight(1f))
            ProbeStatusPill(
                text = displayStatus.name,
                color = when (displayStatus) {
                    EngagementStatus.APPROVED -> ReProbeColors.Online
                    EngagementStatus.AWAITING_APPROVAL -> ReProbeColors.Warning
                    EngagementStatus.ABORTED, EngagementStatus.COMPLETED -> ReProbeColors.Danger
                    else -> ReProbeColors.TextSecondary
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Targets: ${session.scope.targets.joinToString()}",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextPrimary,
        )
        Text(
            text = "Authorization: ${session.scope.authorizationRef}",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(8.dp))
        when (displayStatus) {
            EngagementStatus.AWAITING_APPROVAL -> {
                Text(
                    text = "Review the scope above, then approve to enable the agent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Button(onClick = onApprove, enabled = approveEnabled) {
                    Text(
                        text = "APPROVE ENGAGEMENT",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
                TextButton(onClick = onAbort) {
                    Text(
                        text = "ABORT",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )
                }
            }
            EngagementStatus.APPROVED -> {
                Text(
                    text = "Approved. Continue to step 2.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.Online,
                )
                TextButton(onClick = onAbort) {
                    Text(
                        text = "ABORT",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )
                }
            }
            else -> {
                Text(
                    text = "Engagement ${displayStatus.name.lowercase()}; tools are disabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Button(onClick = onNewEngagement) {
                    Text(
                        text = "NEW ENGAGEMENT",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolRow(tool: ProbeToolSpec) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(7.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tool.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.TextPrimary,
                )
                Spacer(Modifier.weight(1f))
                ProbeStatusPill(
                    text = tool.risk.name,
                    color = when (tool.risk) {
                        ToolRisk.READ_ONLY -> ReProbeColors.Online
                        ToolRisk.ACTIVE -> ReProbeColors.Warning
                        ToolRisk.DESTRUCTIVE -> ReProbeColors.Danger
                    },
                )
            }
            Spacer(Modifier.height(3.dp))
            Text(
                text = tool.description,
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "${tool.availability.name} · ${tool.inputHint}" +
                    if (tool.risk != ToolRisk.READ_ONLY) " · APPROVAL REQUIRED" else "",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun FindingCard(finding: Finding) {
    val severityColor = when (finding.severity) {
        FindingSeverity.CRITICAL, FindingSeverity.HIGH -> ReProbeColors.Danger
        FindingSeverity.MEDIUM -> ReProbeColors.Warning
        FindingSeverity.LOW, FindingSeverity.INFORMATIONAL -> ReProbeColors.Online
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, severityColor.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${finding.id} · ${finding.title}",
                    style = MaterialTheme.typography.labelLarge,
                    color = ReProbeColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                ProbeStatusPill(finding.severity.name, severityColor)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${finding.verificationStatus} · ${finding.reportStatus}",
                style = MaterialTheme.typography.labelSmall,
                color = if (finding.verificationStatus == FindingVerificationStatus.VERIFIED) ReProbeColors.Online else ReProbeColors.Warning,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = finding.severityRationale,
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
            if (!finding.cwe.isNullOrBlank() || !finding.location.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = listOfNotNull(
                        finding.cwe?.takeIf { it.isNotBlank() }?.let { "CWE: $it" },
                        finding.location?.takeIf { it.isNotBlank() }?.let { "LOCATION: $it" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
            if (finding.evidence.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "EVIDENCE (${finding.evidence.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                finding.evidence.forEach { item ->
                    Text(
                        text = "${item.id}: ${item.summary}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SkillsBrowserDialog(
    catalog: SkillCatalog,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<Skill?>(null) }
    val filtered = remember(catalog, query) {
        if (query.isBlank()) catalog.all() else catalog.search(query, limit = 10)
    }
    val skill = selected
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = skill?.name ?: "SKILLS · ${catalog.all().size} OFFLINE PLAYBOOKS",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (skill == null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = {
                            Text("FILTER SKILLS", style = MaterialTheme.typography.labelSmall)
                        },
                    )
                    Spacer(Modifier.height(8.dp))
                    if (filtered.isEmpty()) {
                        Text(
                            text = "No offline skill matches that filter.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    } else {
                        filtered.forEach { item ->
                            SkillRow(skill = item, onRead = { selected = item })
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                } else {
                    Text(
                        text = skill.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = skill.tags.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = skill.body,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
        },
        confirmButton = {
            if (skill == null) {
                TextButton(onClick = onDismiss) {
                    Text("CLOSE", style = MaterialTheme.typography.labelSmall)
                }
            } else {
                TextButton(onClick = { selected = null }) {
                    Text("← BACK", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        dismissButton = if (skill != null) {
            {
                TextButton(onClick = onDismiss) {
                    Text("CLOSE", style = MaterialTheme.typography.labelSmall)
                }
            }
        } else {
            null
        },
    )
}
