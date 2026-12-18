package com.redline.reprobe8.network

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeLinesDialog
import com.redline.reprobe8.plugin.ui.ProbeSectionTitle
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import kotlinx.coroutines.launch

@Composable
fun NetworkScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val engine = remember(context) { NetworkProbeEngine(context) }
    val scope = rememberCoroutineScope()
    val requestedPermission = remember { DeclaredPermissions.ACCESS_LOCAL_NETWORK }
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, requestedPermission) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
        if (granted) {
            pendingAction?.invoke()
        }
        pendingAction = null
    }
    var isProbing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<NetworkProbeEngine.ProbeResult?>(null) }

    fun withPermission(action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(context, requestedPermission) ==
            PackageManager.PERMISSION_GRANTED
        permissionGranted = granted
        if (granted) {
            action()
        } else {
            pendingAction = action
            launcher.launch(requestedPermission)
        }
    }

    fun launchProbe(block: suspend () -> NetworkProbeEngine.ProbeResult) {
        if (isProbing) return
        isProbing = true
        scope.launch {
            result = block()
            isProbing = false
        }
    }

    var hostInput by rememberSaveable { mutableStateOf("127.0.0.1") }
    var portInput by rememberSaveable { mutableStateOf("8080") }
    var urlInput by rememberSaveable { mutableStateOf("http://127.0.0.1:8080/health") }
    var allowSelfSigned by rememberSaveable { mutableStateOf(false) }
    var sweepSubnet by rememberSaveable { mutableStateOf("192.168.1") }
    var wolMacInput by rememberSaveable { mutableStateOf("") }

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
                    text = "NETWORK PROBES",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Local network workbench",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            ProbeStatusPill(
                text = if (permissionGranted) "PERMISSION GRANTED" else "PERMISSION NEEDED",
                color = if (permissionGranted) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProbeStatusPill("MANUAL / READ-ONLY PROBES", ReProbeColors.Crimson)
            ProbeStatusPill("BOUNDED TIMEOUTS", ReProbeColors.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "All actions are user-initiated and time-bounded. HTTP/TLS probes do not follow redirects; mDNS discovery resolves addresses, port and TXT records; the /24 sweep only performs TCP connects; Wake-on-LAN sends the standard magic packet.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        if (!permissionGranted) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                pendingAction = null
                launcher.launch(requestedPermission)
            }) {
                Text(
                    text = "GRANT LOCAL NETWORK ACCESS",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("TCP PROBE", "HOST + PORT")
        OutlinedTextField(
            value = hostInput,
            onValueChange = { hostInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("HOST", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = portInput,
            onValueChange = { portInput = it.filter(Char::isDigit) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("PORT", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !isProbing,
            onClick = {
                withPermission {
                    val parsed = NetworkTargetParser.parseHostPort(
                        text = formatHostPortText(hostInput, portInput.ifBlank { "80" }.trim()),
                    )
                    parsed.fold(
                        onSuccess = { target ->
                            launchProbe { engine.probeTcp(target.host, target.port) }
                        },
                        onFailure = { error ->
                            result = NetworkProbeEngine.ProbeResult.Failure(
                                error.message ?: "Invalid host/port.",
                            )
                        },
                    )
                }
            },
        ) {
            Text("TCP PROBE", style = MaterialTheme.typography.labelMedium, color = Color.White)
        }

        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !isProbing,
                onClick = {
                    withPermission {
                        val parsed = NetworkTargetParser.parseHostPort(
                            text = formatHostPortText(hostInput, portInput.ifBlank { "80" }.trim()),
                        )
                        parsed.fold(
                            onSuccess = { target ->
                                launchProbe { engine.probeBanner(target.host, target.port) }
                            },
                            onFailure = { error ->
                                result = NetworkProbeEngine.ProbeResult.Failure(
                                    error.message ?: "Invalid host/port.",
                                )
                            },
                        )
                    }
                },
            ) {
                Text("BANNER PROBE", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
            Button(
                enabled = !isProbing,
                onClick = {
                    withPermission {
                        val parsed = NetworkTargetParser.parseHostPort(
                            text = formatHostPortText(hostInput, portInput.ifBlank { "443" }.trim()),
                        )
                        parsed.fold(
                            onSuccess = { target ->
                                launchProbe { engine.probeTls(target.host, target.port) }
                            },
                            onFailure = { error ->
                                result = NetworkProbeEngine.ProbeResult.Failure(
                                    error.message ?: "Invalid host/port.",
                                )
                            },
                        )
                    }
                },
            ) {
                Text("TLS PROBE", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("HTTP / TLS PROBE", "NO REDIRECTS")
        OutlinedTextField(
            value = urlInput,
            onValueChange = { urlInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("HTTP(S) URL", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = allowSelfSigned,
                onCheckedChange = { allowSelfSigned = it },
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "ALLOW SELF-SIGNED CERTIFICATES (INSPECTION ONLY)",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !isProbing,
            onClick = {
                withPermission {
                    launchProbe { engine.probeHttpTls(urlInput, allowSelfSigned = allowSelfSigned) }
                }
            },
        ) {
            Text("HTTP/TLS PROBE", style = MaterialTheme.typography.labelMedium, color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("DISCOVERY", "BOUNDED WINDOWS")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !isProbing,
                onClick = { withPermission { launchProbe { engine.discoverMdns() } } },
            ) {
                Text("MDNS DISCOVERY", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
            Button(
                enabled = !isProbing,
                onClick = { withPermission { launchProbe { engine.discoverSsdp() } } },
            ) {
                Text("SSDP DISCOVERY", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !isProbing,
            onClick = { launchProbe { engine.localSnapshot() } },
        ) {
            Text("LOCAL SNAPSHOT", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("LAN /24 SWEEP", "10 S CAP · TCP CONNECT")
        Text(
            text = "Sweeps hosts .1–.254 on TCP ports 80, 443, 22, 445 and 8080 with bounded concurrency and a 10 second cap. No payloads are sent.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = sweepSubnet,
            onValueChange = { sweepSubnet = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("SUBNET (A.B.C OR A.B.C.0/24)", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(7.dp))
        Button(
            enabled = !isProbing && LanSweep.subnetPrefix24(sweepSubnet) != null,
            onClick = { withPermission { launchProbe { engine.sweepLan(sweepSubnet) } } },
        ) {
            Text("SWEEP /24", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("WAKE-ON-LAN", "MAGIC PACKET")
        OutlinedTextField(
            value = wolMacInput,
            onValueChange = { wolMacInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("TARGET MAC", style = MaterialTheme.typography.labelSmall) },
        )
        val normalizedWolMac = WakeOnLan.normalizeMac(wolMacInput)
        if (wolMacInput.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = if (normalizedWolMac != null) {
                    "Normalized $normalizedWolMac · broadcast 255.255.255.255:9"
                } else {
                    "Enter a valid MAC address such as AA:BB:CC:DD:EE:FF."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (normalizedWolMac != null) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }
        Spacer(Modifier.height(7.dp))
        Button(
            enabled = !isProbing && normalizedWolMac != null,
            onClick = { withPermission { launchProbe { engine.sendWakeOnLan(wolMacInput) } } },
        ) {
            Text("SEND WOL", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }

        if (isProbing) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "PROBE IN PROGRESS…",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(18.dp))
        Text(
            text = "Network probes stay on the phone unless you enter another target. Cleartext HTTP is permitted only for 127.0.0.1, localhost and ::1 by the app network security config.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }

    result?.let { probeResult ->
        val title = when (probeResult) {
            is NetworkProbeEngine.ProbeResult.Success -> probeResult.title
            is NetworkProbeEngine.ProbeResult.Failure -> "NETWORK PROBE FAILED"
        }
        val lines = when (probeResult) {
            is NetworkProbeEngine.ProbeResult.Success -> probeResult.lines
            is NetworkProbeEngine.ProbeResult.Failure -> listOf(probeResult.message)
        }
        val report = buildString {
            appendLine(title)
            lines.forEach { appendLine(it) }
        }.trimEnd()
        ProbeLinesDialog(
            title = title,
            lines = lines,
            onDismiss = { result = null },
            onSendToInference = {
                onSendToInference(report)
                result = null
            },
            onSaveToLocker = {
                CaptureRelay.saveText(
                    mode = "NETWORK",
                    title = title,
                    text = report,
                    mimeType = "text/plain",
                    tags = listOf("network"),
                )
            },
        )
    }
}
