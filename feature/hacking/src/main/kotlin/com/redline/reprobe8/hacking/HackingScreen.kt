package com.redline.reprobe8.hacking

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.redline.reprobe8.agent.engagement.EngagementScope
import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.engagement.EngagementStatus
import com.redline.reprobe8.agent.skills.Skill
import com.redline.reprobe8.agent.skills.SkillCatalog
import com.redline.reprobe8.agent.skills.SkillParser
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRegistry
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.plugin.theme.ReProbeColors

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

private val LOCAL_TOOLS = listOf(
    ProbeToolSpec(
        id = "usb.descriptors",
        title = "USB descriptor tree",
        description = "Read-only OTG descriptor enumeration from the Host Descriptor Engine.",
        risk = ToolRisk.READ_ONLY,
        availability = ToolAvailability.AVAILABLE,
        requiredPermissions = emptyList(),
        inputHint = "none",
    ),
    ProbeToolSpec(
        id = "selfdiag.snapshot",
        title = "Host readiness snapshot",
        description = "Battery, memory, thermal and permission audit.",
        risk = ToolRisk.READ_ONLY,
        availability = ToolAvailability.AVAILABLE,
        requiredPermissions = emptyList(),
        inputHint = "none",
    ),
    ProbeToolSpec(
        id = "net.tcp_probe",
        title = "TCP service probe",
        description = "Approved local-network probe from the Network milestone.",
        risk = ToolRisk.ACTIVE,
        availability = ToolAvailability.PLANNED,
        requiredPermissions = listOf("android.permission.ACCESS_LOCAL_NETWORK"),
        inputHint = "host:port",
    ),
    ProbeToolSpec(
        id = "ble.gatt",
        title = "BLE GATT explorer",
        description = "Approved BLE discovery, GATT read and scoped write checks.",
        risk = ToolRisk.ACTIVE,
        availability = ToolAvailability.PLANNED,
        requiredPermissions = listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"),
        inputHint = "device address",
    ),
    ProbeToolSpec(
        id = "re.binary_triage",
        title = "Binary triage",
        description = "Read-only format, strings, imports and mitigation inspection.",
        risk = ToolRisk.READ_ONLY,
        availability = ToolAvailability.PLANNED,
        requiredPermissions = emptyList(),
        inputHint = "file",
    ),
    ProbeToolSpec(
        id = "usb.raw_endpoint",
        title = "Raw USB endpoint workbench",
        description = "Human-approved active endpoint work; never autonomous.",
        risk = ToolRisk.DESTRUCTIVE,
        availability = ToolAvailability.PLANNED,
        requiredPermissions = emptyList(),
        inputHint = "device + endpoint",
    ),
)

@Composable
fun HackingScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val catalog = remember(context) { loadSkillCatalog(context) }
    val registry = remember { ToolRegistry(LOCAL_TOOLS) }

    var skillQuery by rememberSaveable { mutableStateOf("") }
    val filteredSkills = remember(catalog, skillQuery) {
        if (skillQuery.isBlank()) catalog.all() else catalog.search(skillQuery, limit = 10)
    }
    var selectedSkill by remember { mutableStateOf<Skill?>(null) }

    var targetInput by rememberSaveable { mutableStateOf("") }
    var authorizationRef by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var engagementError by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<EngagementSession?>(null) }
    var sessionStatus by remember { mutableStateOf<EngagementStatus?>(null) }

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
            StatusPill("OFFLINE", ReProbeColors.Online)
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("PHASE 0 · SCAFFOLD", ReProbeColors.Crimson)
            StatusPill("PASSIVE ONLY / NO ACTIVE EXECUTION", ReProbeColors.Warning)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "The Decepticon Docker/LangGraph runtime is not bundled. This mode carries its curated skills, scope/approval model, tool contract and evidence schema into the phone's local environment.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        Spacer(Modifier.height(18.dp))
        SectionTitle("SKILLS", "${catalog.all().size} OFFLINE PLAYBOOKS")
        OutlinedTextField(
            value = skillQuery,
            onValueChange = { skillQuery = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = {
                Text("FILTER SKILLS", style = MaterialTheme.typography.labelSmall)
            },
        )
        Spacer(Modifier.height(8.dp))
        if (filteredSkills.isEmpty()) {
            Text(
                text = "No offline skill matches that filter.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
        } else {
            filteredSkills.forEach { skill ->
                SkillRow(skill = skill, onRead = { selectedSkill = skill })
                Spacer(Modifier.height(8.dp))
            }
        }

        Spacer(Modifier.height(18.dp))
        SectionTitle("ENGAGEMENT", "SCOPE + HUMAN APPROVAL")
        OutlinedTextField(
            value = targetInput,
            onValueChange = {
                targetInput = it
                engagementError = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = {
                Text("SCOPE TARGETS (COMMA SEPARATED)", style = MaterialTheme.typography.labelSmall)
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
            label = {
                Text("AUTHORIZATION REFERENCE", style = MaterialTheme.typography.labelSmall)
            },
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = confirmed,
                onCheckedChange = { confirmed = it },
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "I confirm I own or am explicitly authorized to test these targets.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
        }
        if (engagementError != null) {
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
                }
            },
            enabled = confirmed,
        ) {
            Text(
                text = "CREATE SCOPED SESSION",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
        }

        session?.let { activeSession ->
            Spacer(Modifier.height(10.dp))
            EngagementCard(
                session = activeSession,
                status = sessionStatus,
                onApprove = {
                    activeSession.approve()
                    sessionStatus = activeSession.status
                },
                onAbort = {
                    activeSession.abort()
                    sessionStatus = activeSession.status
                },
            )
        }

        Spacer(Modifier.height(18.dp))
        SectionTitle("TOOLS", "${registry.all().size} IN CONTRACT")
        Text(
            text = "Phase 0 has no execution. Active/destructive leaves require an approved engagement plus a per-call approval; planned probes stay visible but unavailable.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(8.dp))
        registry.all().forEach { tool ->
            ToolRow(tool)
            Spacer(Modifier.height(7.dp))
        }

        Spacer(Modifier.height(18.dp))
        SectionTitle("FINDINGS", "EVIDENCE-BACKED SCHEMA")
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
                    text = "Schema is ready: severity + rationale, verification status, report status, CWE/location, evidence IDs. VERIFIED findings require at least one evidence record and duplicate evidence IDs are rejected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Skills derived from BitterSecurity/Decepticon (Apache-2.0, commit 76849b1). No Decepticon runtime or Docker stack is bundled.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }

    selectedSkill?.let { skill ->
        SkillDialog(skill = skill, onDismiss = { selectedSkill = null })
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
private fun SectionTitle(title: String, detail: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.Crimson,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
    Spacer(Modifier.height(7.dp))
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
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
private fun EngagementCard(
    session: EngagementSession,
    status: EngagementStatus?,
    onApprove: () -> Unit,
    onAbort: () -> Unit,
) {
    val displayStatus = status ?: session.status
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "LOCAL ENGAGEMENT",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.weight(1f))
                StatusPill(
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
                    Button(onClick = onApprove) {
                        Text(
                            text = "APPROVE ENGAGEMENT",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
                EngagementStatus.APPROVED -> {
                    Text(
                        text = "Approved. Active tools still require a per-call approval; Phase 0 executes nothing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.Online,
                    )
                }
                else -> {
                    Text(
                        text = "Session is ${displayStatus.name.lowercase()}; no tool execution is available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
            if (displayStatus == EngagementStatus.AWAITING_APPROVAL || displayStatus == EngagementStatus.APPROVED) {
                TextButton(onClick = onAbort) {
                    Text(
                        text = "ABORT SESSION",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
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
                StatusPill(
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
private fun SkillDialog(skill: Skill, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = skill.name,
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}
