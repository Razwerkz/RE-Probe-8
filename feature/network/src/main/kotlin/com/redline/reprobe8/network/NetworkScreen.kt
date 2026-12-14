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
import com.redline.reprobe8.plugin.theme.ReProbeColors
import kotlinx.coroutines.launch

@Composable
fun NetworkScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val engine = remember(context) { NetworkProbeEngine(context) }
    val scope = rememberCoroutineScope()
    val requestedPermission = remember { PERMISSION_ACCESS_LOCAL_NETWORK }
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
            StatusPill(
                text = if (permissionGranted) "PERMISSION GRANTED" else "PERMISSION NEEDED",
                color = if (permissionGranted) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("MANUAL / READ-ONLY PROBES", ReProbeColors.Crimson)
            StatusPill("BOUNDED TIMEOUTS", ReProbeColors.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "All actions are user-initiated and time-bounded. HTTP/TLS probes do not follow redirects; no payloads or brute-force scans are sent.",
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
        SectionTitle("TCP PROBE", "HOST + PORT")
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
                        text = "${hostInput.trim()}:${portInput.ifBlank { "80" }.trim()}",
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

        Spacer(Modifier.height(18.dp))
        SectionTitle("HTTP / TLS PROBE", "NO REDIRECTS")
        OutlinedTextField(
            value = urlInput,
            onValueChange = { urlInput = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("HTTP(S) URL", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !isProbing,
            onClick = {
                withPermission {
                    launchProbe { engine.probeHttpTls(urlInput) }
                }
            },
        ) {
            Text("HTTP/TLS PROBE", style = MaterialTheme.typography.labelMedium, color = Color.White)
        }

        Spacer(Modifier.height(18.dp))
        SectionTitle("DISCOVERY", "BOUNDED WINDOWS")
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
            text = "Network probes stay on the phone unless you enter another target. Cleartext HTTP is permitted only for 127.0.0.1/localhost by the app network security config.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }

    result?.let { probeResult ->
        NetworkResultDialog(result = probeResult, onDismiss = { result = null })
    }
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
private fun NetworkResultDialog(
    result: NetworkProbeEngine.ProbeResult,
    onDismiss: () -> Unit,
) {
    val title = when (result) {
        is NetworkProbeEngine.ProbeResult.Success -> result.title
        is NetworkProbeEngine.ProbeResult.Failure -> "NETWORK PROBE FAILED"
    }
    val lines = when (result) {
        is NetworkProbeEngine.ProbeResult.Success -> result.lines
        is NetworkProbeEngine.ProbeResult.Failure -> listOf(result.message)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                lines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(3.dp))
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
