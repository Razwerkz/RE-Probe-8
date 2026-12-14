package com.redline.reprobe8.hacking

import android.content.Context
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRegistry
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.bluetooth.BleGattOutcome
import com.redline.reprobe8.bluetooth.BleProbeEngine
import com.redline.reprobe8.bluetooth.BleScanOutcome
import com.redline.reprobe8.bluetooth.PERMISSION_ACCESS_FINE_LOCATION
import com.redline.reprobe8.bluetooth.PERMISSION_BLUETOOTH_CONNECT
import com.redline.reprobe8.bluetooth.PERMISSION_BLUETOOTH_SCAN
import com.redline.reprobe8.llm.LlmFunctionSpec
import com.redline.reprobe8.llm.LlmToolSpec
import com.redline.reprobe8.network.NetworkProbeEngine
import com.redline.reprobe8.network.PERMISSION_ACCESS_LOCAL_NETWORK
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

/** Parses flattened JSON tool arguments; malformed input yields an empty map. */
fun parseToolArguments(text: String): Map<String, String> = runCatching {
    Json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject.mapValues { (_, value) ->
        (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
    }
}.getOrDefault(emptyMap())

class AgentToolbox(val tools: List<AgentTool>) {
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
        fun forDevice(context: Context): AgentToolbox {
            val appContext = context.applicationContext
            val networkEngine = NetworkProbeEngine(appContext)
            val bleEngine = BleProbeEngine(appContext)
            return AgentToolbox(
                listOf(
                    AgentTool(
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
                        execute = {
                            val snapshot = UsbHostCollector(appContext).collect()
                            if (snapshot.devices.isEmpty()) {
                                "No USB devices attached."
                            } else {
                                snapshot.devices.joinToString("\n---\n") { formatUsbDeviceTree(it) }
                            }
                        },
                    ),
                    AgentTool(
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
                        execute = {
                            buildSelfDiagReport(HostTelemetryCollector(appContext).collect())
                                .toCompactPromptJson()
                        },
                    ),
                    AgentTool(
                        spec = ProbeToolSpec(
                            id = "ble.scan",
                            title = "BLE advertiser scan",
                            description = "Passive BLE scan for 5 seconds (process-wide 4 scans per 30s throttle).",
                            risk = ToolRisk.READ_ONLY,
                            availability = ToolAvailability.AVAILABLE,
                            requiredPermissions = listOf(
                                PERMISSION_BLUETOOTH_SCAN,
                                PERMISSION_BLUETOOTH_CONNECT,
                                PERMISSION_ACCESS_FINE_LOCATION,
                            ),
                            inputHint = "none",
                        ),
                        schema = objectSchema(emptyMap()),
                        execute = {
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
                    ),
                    AgentTool(
                        spec = ProbeToolSpec(
                            id = "net.tcp_probe",
                            title = "TCP service probe",
                            description = "Connect to a scoped host/port and report reachability. Active tool: requires per-call approval.",
                            risk = ToolRisk.ACTIVE,
                            availability = ToolAvailability.AVAILABLE,
                            requiredPermissions = listOf(PERMISSION_ACCESS_LOCAL_NETWORK),
                            inputHint = "host, port",
                        ),
                        schema = objectSchema(
                            mapOf(
                                "host" to stringProp("Target host inside the approved scope"),
                                "port" to intProp("TCP port 1..65535"),
                            ),
                        ),
                        targetArgument = "host",
                        execute = { args ->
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
                    ),
                    AgentTool(
                        spec = ProbeToolSpec(
                            id = "ble.gatt",
                            title = "BLE GATT explorer",
                            description = "Read-only GATT service/characteristic discovery for a scoped Bluetooth address. Active tool: requires per-call approval.",
                            risk = ToolRisk.ACTIVE,
                            availability = ToolAvailability.AVAILABLE,
                            requiredPermissions = listOf(PERMISSION_BLUETOOTH_CONNECT),
                            inputHint = "address",
                        ),
                        schema = objectSchema(
                            mapOf("address" to stringProp("Bluetooth address inside the approved scope")),
                        ),
                        targetArgument = "address",
                        execute = { args ->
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
                    ),
                ),
            )
        }

        fun objectSchema(properties: Map<String, JsonObject>): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                properties.forEach { (name, schema) -> put(name, schema) }
            }
            if (properties.isNotEmpty()) {
                putJsonArray("required") {
                    properties.keys.forEach { add(JsonPrimitive(it)) }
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
