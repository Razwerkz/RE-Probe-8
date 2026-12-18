package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.nano.MlKitToolSchemaMapper
import com.redline.reprobe8.nano.NanoToolDeclaration
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolsTest {

    @Test
    fun `parseToolArguments flattens json primitives and tolerates malformed input`() {
        val parsed = parseToolArguments("""{"host":"127.0.0.1","port":8080,"tls":false,"nested":{"a":1}}""")
        assertEquals("127.0.0.1", parsed["host"])
        assertEquals("8080", parsed["port"])
        assertEquals("false", parsed["tls"])
        assertEquals("""{"a":1}""", parsed["nested"])

        assertTrue(parseToolArguments("").isEmpty())
        assertTrue(parseToolArguments("   ").isEmpty())
        assertTrue(parseToolArguments("not json").isEmpty())
        assertTrue(parseToolArguments("[1,2,3]").isEmpty())
    }

    @Test
    fun `object schema lists properties and required keys`() {
        val schema = AgentToolbox.objectSchema(
            mapOf(
                "host" to JsonPrimitive("h").let { kotlinx.serialization.json.buildJsonObject { put("type", it) } },
            ),
        )
        val obj = schema.jsonObject
        assertEquals("object", obj.getValue("type").jsonPrimitive.content)
        assertEquals(
            "h",
            obj.getValue("properties").jsonObject.getValue("host").jsonObject.getValue("type").jsonPrimitive.content,
        )
        assertEquals(
            "host",
            obj.getValue("required").jsonArray.single().jsonPrimitive.content,
        )
        assertFalse(schema.toString().contains("required\":[]"))

        val empty = AgentToolbox.objectSchema(emptyMap()).jsonObject
        assertFalse(empty.containsKey("required"))
        assertEquals("object", empty.getValue("type").jsonPrimitive.content)
        assertTrue(empty.getValue("properties").jsonObject.isEmpty())
    }

    @Test
    fun `toolbox exposes only available tools to the model and keeps full registry`() {
        val available = AgentTool(
            spec = ProbeToolSpec(
                id = "selfdiag.snapshot",
                title = "Host readiness snapshot",
                description = "Battery, memory, thermal and permission audit.",
                risk = ToolRisk.READ_ONLY,
                availability = ToolAvailability.AVAILABLE,
                requiredPermissions = emptyList(),
                inputHint = "none",
            ),
            schema = AgentToolbox.objectSchema(emptyMap()),
            execute = { "ok" },
        )
        val planned = AgentTool(
            spec = ProbeToolSpec(
                id = "net.tcp_probe",
                title = "TCP probe",
                description = "Planned",
                risk = ToolRisk.ACTIVE,
                availability = ToolAvailability.PLANNED,
                requiredPermissions = emptyList(),
                inputHint = "host",
            ),
            schema = AgentToolbox.objectSchema(emptyMap()),
            execute = { "never" },
        )
        val toolbox = AgentToolbox(listOf(available, planned))

        assertEquals(listOf("selfdiag.snapshot", "net.tcp_probe"), toolbox.registry.all().map { it.id })
        assertEquals(available, toolbox.find("selfdiag.snapshot"))
        assertNull(toolbox.find("missing"))
        val specs = toolbox.toolSpecs()
        assertEquals(listOf("selfdiag.snapshot"), specs.map { it.function.name })
        assertTrue(specs.single().function.description.contains("Host readiness snapshot"))
        assertEquals("object", specs.single().function.parameters.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun `parseEvidenceIds accepts separate and json array forms and ignores blank input`() {
        assertEquals(listOf("EV-1", "EV-2"), parseEvidenceIds("EV-1, EV-2"))
        assertEquals(listOf("EV-1", "EV-2"), parseEvidenceIds(" EV-1  EV-2 "))
        assertEquals(listOf("EV-1", "EV-2"), parseEvidenceIds("""["EV-1","EV-2"]"""))
        assertNull(parseEvidenceIds(null))
        assertNull(parseEvidenceIds("   "))
        assertNull(parseEvidenceIds("[]"))
    }

    @Test
    fun `finding record schema exposes optional evidence ids`() {
        val templates = AgentToolbox.deviceToolTemplates()
        val template = templates.first { it.spec.id == FINDING_RECORD_TOOL_ID }
        val properties = template.schema.jsonObject.getValue("properties").jsonObject
        assertTrue(properties.containsKey("evidence_ids"))
        assertEquals("string", properties.getValue("evidence_ids").jsonObject.getValue("type").jsonPrimitive.content)
        assertTrue(template.spec.inputHint.contains("evidence_ids"))
    }

    @Test
    fun `all live agent tool schemas convert to ML Kit declarations`() {
        val templates = AgentToolbox.deviceToolTemplates()
        assertEquals(
            listOf("usb.descriptors", "selfdiag.snapshot", "ble.scan", "net.tcp_probe", "net.http_probe", "net.banner_probe", "net.tls_probe", "net.mdns_discover", "net.ssdp_discover", "net.local_snapshot", "net.port_inventory", "wifi.survey", "bt.classic_scan", "device.sensor_snapshot", "ble.gatt", FINDING_RECORD_TOOL_ID),
            templates.map { it.spec.id },
        )
        val toolbox = AgentToolbox(
            templates.map { template ->
                AgentTool(
                    spec = template.spec,
                    schema = template.schema,
                    targetArgument = template.targetArgument,
                    execute = { "" },
                )
            },
        )
        val specs = toolbox.toolSpecs()
        assertEquals(16, specs.size)
        specs.forEach { spec ->
            val declaration = MlKitToolSchemaMapper.toFunctionDeclaration(
                NanoToolDeclaration(
                    name = spec.function.name,
                    description = spec.function.description,
                    parametersSchema = spec.function.parameters,
                ),
            )
            assertEquals(spec.function.name, declaration.name)
            assertTrue(declaration.parameters != null)
        }
    }
}
