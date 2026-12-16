package com.redline.reprobe8.hacking

import android.content.Context
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRegistry
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.bluetooth.BleGattOutcome
import com.redline.reprobe8.bluetooth.BleProbeEngine
import com.redline.reprobe8.bluetooth.BleScanOutcome
import com.redline.reprobe8.llm.LlmFunctionSpec
import com.redline.reprobe8.llm.LlmToolSpec
import com.redline.reprobe8.network.NetworkProbeEngine
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.selfdiag.HostTelemetryCollector
import com.redline.reprobe8.selfdiag.buildSelfDiagReport
import com.redline.reprobe8.usb.UsbHostCollector
import com.redline.reprobe8.usb.formatUsbDeviceTree
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class AgentTool(
    val spec: ProbeToolSpec,
    val schema: JsonObject,
    val targetArgument: String? = null,
    val execute: suspend (Map<String, String>) -> String,
)

internal data class DeviceToolTemplate(
    val spec: ProbeToolSpec,
    val schema: JsonObject,
    val targetArgument: String? = null,
)

const val FINDING_RECORD_TOOL_ID = "finding.record"

/** Parses flattened JSON tool arguments; malformed input yields an empty map. */
fun parseToolArguments(text: String): Map<String, String> = runCatching {
    Json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject.mapValues { (_, value) ->
        (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
    }
}.getOrDefault(emptyMap())

class AgentToolbox(
    val tools: List<AgentTool>,
    val workspace: EngagementWorkspace = EngagementWorkspace(),
) {
    val registry: ToolRegistry = ToolRegistry(tools.map { it.spec })

    fun find(name: String): AgentTool? = tools.firstOrNull { it.spec.id == name }

    fun toolSpecs(): List<LlmToolSpec> = tools
        .filter { it.spec.availability == ToolAvailability.AVAILABLE }
        .map { tool ->
            LlmToolSpec(
                function = LlmFunctionSpec(
                    name = tool.spec.id,
                    description = "${tool.spec.title}: ${tool.spec.description}",
                    parameters = tool.schema,
                ),
            )
        }

    companion object {
        internal fun deviceToolTemplates(): List<DeviceToolTemplate> = listOf(
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "usb.descriptors",
                    title = "USB descriptor tree",
                    description = "Read-only OTG descriptor enumeration from the Host Descriptor Engine.",
                    risk = ToolRisk.READ_ONLY,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = emptyList(),
                    inputHint = "none",
                ),
                schema = objectSchema(emptyMap()),
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "selfdiag.snapshot",
                    title = "Host readiness snapshot",
                    description = "Battery, memory, thermal and permission audit.",
                    risk = ToolRisk.READ_ONLY,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = emptyList(),
                    inputHint = "none",
                ),
                schema = objectSchema(emptyMap()),
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "ble.scan",
                    title = "BLE advertiser scan",
                    description = "Passive BLE scan for 5 seconds (process-wide 4 scans per 30s throttle).",
                    risk = ToolRisk.READ_ONLY,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = listOf(
                        DeclaredPermissions.BLUETOOTH_SCAN,
                        DeclaredPermissions.BLUETOOTH_CONNECT,
                        DeclaredPermissions.ACCESS_FINE_LOCATION,
                    ),
                    inputHint = "none",
                ),
                schema = objectSchema(emptyMap()),
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "net.tcp_probe",
                    title = "TCP service probe",
                    description = "Connect to a scoped host/port and report reachability. Active tool: requires per-call approval.",
                    risk = ToolRisk.ACTIVE,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = listOf(DeclaredPermissions.ACCESS_LOCAL_NETWORK),
                    inputHint = "host, port",
                ),
                schema = objectSchema(
                    mapOf(
                        "host" to stringProp("Target host inside the approved scope"),
                        "port" to intProp("TCP port 1..65535"),
                    ),
                ),
                targetArgument = "host",
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "net.http_probe",
                    title = "HTTP/TLS evidence probe",
                    description = "Fetch an in-scope http(s) URL without following redirects and report status, headers and TLS certificate details. Active tool: requires per-call approval.",
                    risk = ToolRisk.ACTIVE,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = listOf(DeclaredPermissions.ACCESS_LOCAL_NETWORK),
                    inputHint = "host, optional port/scheme/path",
                ),
                schema = objectSchema(
                    properties = mapOf(
                        "host" to stringProp("Target host inside the approved scope"),
                        "port" to intProp("Optional port; defaults to 443 for https or 80 for http"),
                        "scheme" to stringProp("Optional http or https; defaults to https"),
                        "path" to stringProp("Optional request path; defaults to /"),
                    ),
                    required = listOf("host"),
                ),
                targetArgument = "host",
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = "ble.gatt",
                    title = "BLE GATT explorer",
                    description = "Read-only GATT service/characteristic discovery for a scoped Bluetooth address. Active tool: requires per-call approval.",
                    risk = ToolRisk.ACTIVE,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = listOf(DeclaredPermissions.BLUETOOTH_CONNECT),
                    inputHint = "address",
                ),
                schema = objectSchema(
                    mapOf("address" to stringProp("Bluetooth address inside the approved scope")),
                ),
                targetArgument = "address",
            ),
            DeviceToolTemplate(
                spec = ProbeToolSpec(
                    id = FINDING_RECORD_TOOL_ID,
                    title = "Record evidence-backed finding",
                    description = "Record a finding for the current engagement using the evidence collected so far. Call after gathering tool results.",
                    risk = ToolRisk.READ_ONLY,
                    availability = ToolAvailability.AVAILABLE,
                    requiredPermissions = emptyList(),
                    inputHint = "title, severity, severity_rationale, cwe?, location?",
                ),
                schema = objectSchema(
                    properties = mapOf(
                        "title" to stringProp("Concise finding title"),
                        "severity" to stringProp("INFORMATIONAL, LOW, MEDIUM, HIGH or CRITICAL"),
                        "severity_rationale" to stringProp("Why this severity applies"),
                        "cwe" to stringProp("Optional CWE identifier"),
                        "location" to stringProp("Optional affected location or component"),
                    ),
                    required = listOf("title", "severity", "severity_rationale"),
                ),
            ),
        )

        fun forDevice(context: Context, workspace: EngagementWorkspace = EngagementWorkspace()): AgentToolbox {
            val appContext = context.applicationContext
            val networkEngine = NetworkProbeEngine(appContext)
            val bleEngine = BleProbeEngine(appContext)
            val templates = deviceToolTemplates().associateBy { it.spec.id }

            fun tool(id: String, execute: suspend (Map<String, String>) -> String): AgentTool {
                val template = templates.getValue(id)
                return AgentTool(
                    spec = template.spec,
                    schema = template.schema,
                    targetArgument = template.targetArgument,
                    execute = execute,
                )
            }

            return AgentToolbox(
                listOf(
                    tool("usb.descriptors") {
                        val snapshot = UsbHostCollector(appContext).collect()
                        if (snapshot.devices.isEmpty()) {
                            "No USB devices attached."
                        } else {
                            snapshot.devices.joinToString("\n---\n") { formatUsbDeviceTree(it) }
                        }
                    },
                    tool("selfdiag.snapshot") {
                        buildSelfDiagReport(HostTelemetryCollector(appContext).collect())
                            .toCompactPromptJson()
                    },
                    tool("ble.scan") {
                        when (val result = bleEngine.scanBle(5_000L)) {
                            is BleScanOutcome.Success -> {
                                val lines = result.result.devices.map { device ->
                                    String.format(
                                        Locale.US,
                                        "%s %s RSSI=%d UUIDs=%d",
                                        device.name ?: "(unnamed)",
                                        device.address,
                                        device.rssi,
                                        device.serviceUuids.size,
                                    )
                                }
                                if (lines.isEmpty()) "No BLE devices found." else lines.joinToString("\n")
                            }
                            is BleScanOutcome.Throttled -> {
                                val waitSeconds = (result.retryAfterMs + 999L) / 1000L
                                "BLE scan throttled: wait ${waitSeconds}s (4 scans per 30s)."
                            }
                            is BleScanOutcome.Failure -> result.message
                        }
                    },
                    tool("net.tcp_probe") { args ->
                        val host = args["host"].orEmpty().trim()
                        val port = args["port"]?.trim()?.toIntOrNull()
                        if (host.isBlank() || port == null || port !in 1..65535) {
                            "Missing host or invalid port."
                        } else {
                            when (val result = networkEngine.probeTcp(host, port)) {
                                is NetworkProbeEngine.ProbeResult.Success ->
                                    "TCP $host:$port reachable\n" + result.lines.joinToString("\n")
                                is NetworkProbeEngine.ProbeResult.Failure -> result.message
                            }
                        }
                    },
                    tool("net.http_probe") { args ->
                        val host = args["host"].orEmpty().trim()
                        val scheme = args["scheme"]?.trim()?.lowercase()?.ifBlank { "https" } ?: "https"
                        val port = args["port"]?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
                        val path = args["path"]?.trim()?.takeIf { it.isNotEmpty() } ?: "/"
                        when {
                            host.isBlank() -> "Missing host."
                            scheme != "http" && scheme != "https" -> "Scheme must be http or https."
                            port != null && port !in 1..65535 -> "Invalid port; use 1..65535."
                            else -> {
                                val effectivePort = port ?: if (scheme == "https") 443 else 80
                                val urlHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                                val urlPath = if (path.startsWith("/")) path else "/$path"
                                val url = "$scheme://$urlHost:$effectivePort$urlPath"
                                when (val result = networkEngine.probeHttpTls(url)) {
                                    is NetworkProbeEngine.ProbeResult.Success ->
                                        result.lines.joinToString("\n")
                                    is NetworkProbeEngine.ProbeResult.Failure -> result.message
                                }
                            }
                        }
                    },
                    tool("ble.gatt") { args ->
                        val address = args["address"].orEmpty().trim()
                        if (address.isBlank()) {
                            "Missing Bluetooth address."
                        } else {
                            when (val result = bleEngine.exploreGatt(address, 6_000L)) {
                                is BleGattOutcome.Success -> result.lines.joinToString("\n")
                                is BleGattOutcome.Failure -> result.message
                            }
                        }
                    },
                    tool(FINDING_RECORD_TOOL_ID) { args ->
                        workspace.recordFinding(
                            title = args["title"].orEmpty(),
                            severityInput = args["severity"].orEmpty(),
                            severityRationale = args["severity_rationale"].orEmpty(),
                            cwe = args["cwe"],
                            location = args["location"],
                        ).fold(
                            onSuccess = { finding ->
                                "Recorded ${finding.id}: ${finding.title} " +
                                    "[${finding.severity}, ${finding.verificationStatus}, evidence=${finding.evidence.size}]"
                            },
                            onFailure = { error ->
                                "Finding rejected: ${error.message ?: "invalid finding"}"
                            },
                        )
                    },
                ),
                workspace = workspace,
            )
        }

        fun objectSchema(
            properties: Map<String, JsonObject>,
            required: List<String> = properties.keys.toList(),
        ): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                properties.forEach { (name, schema) -> put(name, schema) }
            }
            val requiredKeys = required.filter { it in properties }
            if (requiredKeys.isNotEmpty()) {
                putJsonArray("required") {
                    requiredKeys.forEach { add(JsonPrimitive(it)) }
                }
            }
        }

        private fun stringProp(description: String): JsonObject = buildJsonObject {
            put("type", "string")
            put("description", description)
        }

        private fun intProp(description: String): JsonObject = buildJsonObject {
            put("type", "integer")
            put("description", description)
        }
    }
}
