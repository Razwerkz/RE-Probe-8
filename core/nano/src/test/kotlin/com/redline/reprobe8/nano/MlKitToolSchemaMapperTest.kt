package com.redline.reprobe8.nano

import com.google.mlkit.genai.common.FunctionArgValue
import com.google.mlkit.genai.schema.tools.FunctionType
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MlKitToolSchemaMapperTest {

    @Test
    fun `maps object tool schema to ML Kit function declaration`() {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("host") {
                    put("type", "string")
                    put("description", "Target host")
                }
                putJsonObject("port") {
                    put("type", "integer")
                    put("description", "TCP port")
                }
                putJsonObject("tls") {
                    put("type", "boolean")
                }
            }
            putJsonArray("required") {
                add(JsonPrimitive("host"))
                add(JsonPrimitive("port"))
            }
        }

        val declaration = MlKitToolSchemaMapper.toFunctionDeclaration(
            NanoToolDeclaration(
                name = "net.tcp_probe",
                description = "Probe a scoped TCP port",
                parametersSchema = schema,
            ),
        )

        assertEquals("net.tcp_probe", declaration.name)
        assertEquals("Probe a scoped TCP port", declaration.description)
        val parameters = declaration.parameters!!
        assertEquals(FunctionType.OBJECT, parameters.type)
        val properties = parameters.properties.orEmpty()
        val host = properties.getValue("host")
        assertEquals(FunctionType.STRING, host.type)
        assertEquals("Target host", host.description)
        val port = properties.getValue("port")
        assertEquals(FunctionType.INTEGER, port.type)
        assertEquals(FunctionType.BOOLEAN, properties.getValue("tls").type)
        assertEquals(listOf("host", "port"), parameters.required)
    }

    @Test
    fun `maps nested array schemas`() {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("targets") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
            }
        }
        val declaration = MlKitToolSchemaMapper.toFunctionDeclaration(
            NanoToolDeclaration("batch", "Batch", schema),
        )
        val items = declaration.parameters!!.properties.orEmpty().getValue("targets")
        assertEquals(FunctionType.ARRAY, items.type)
        assertEquals(FunctionType.STRING, items.items!!.type)
    }

    @Test
    fun `rejects unsupported schema types with NanoException`() {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("thing") { put("type", "mystery") }
            }
        }
        val error = runCatching {
            MlKitToolSchemaMapper.toFunctionDeclaration(NanoToolDeclaration("bad", "Bad", schema))
        }.exceptionOrNull()

        assertTrue(error is NanoException)
        assertTrue(error!!.message!!.contains("Unsupported tool schema type"))
    }

    @Test
    fun `converts function arg values to json object string and back`() {
        val args = mapOf(
            "host" to FunctionArgValue.StringValue("127.0.0.1"),
            "port" to FunctionArgValue.IntValue(8080),
            "big" to FunctionArgValue.LongValue(9_000_000_000L),
            "ratio" to FunctionArgValue.DoubleValue(1.5),
            "tls" to FunctionArgValue.BoolValue(false),
            "tags" to FunctionArgValue.ListValue(listOf(FunctionArgValue.StringValue("a"))),
            "nested" to FunctionArgValue.MapValue(
                mapOf("depth" to FunctionArgValue.IntValue(2)),
            ),
        )

        val json = MlKitToolSchemaMapper.toJsonArguments(args)
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(json).jsonObject
        assertEquals("127.0.0.1", parsed.getValue("host").jsonPrimitive.content)
        assertEquals(8080, parsed.getValue("port").jsonPrimitive.content.toInt())
        assertFalse(parsed.getValue("tls").jsonPrimitive.content.toBoolean())
        assertEquals("a", (parsed.getValue("tags") as kotlinx.serialization.json.JsonArray)[0].jsonPrimitive.content)

        val roundTrip = MlKitToolSchemaMapper.toFunctionArgValues(json)
        assertEquals(args, roundTrip)
        assertEquals("{}", MlKitToolSchemaMapper.toJsonArguments(emptyMap()))
        assertTrue(MlKitToolSchemaMapper.toFunctionArgValues("not json").isEmpty())
        assertTrue(MlKitToolSchemaMapper.toFunctionArgValues("[]").isEmpty())
    }

    @Test
    fun `rejects unsupported schema keywords clearly`() {
        val schemas = listOf(
            buildJsonObject {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("mode") {
                        put("type", "string")
                        putJsonArray("enum") { add(JsonPrimitive("fast")) }
                    }
                }
            },
            buildJsonObject {
                put("type", "object")
                putJsonArray("oneOf") { add(JsonPrimitive("x")) }
            },
            buildJsonObject {
                put("type", "object")
                put("additionalProperties", JsonPrimitive(false))
            },
        )
        schemas.forEach { schema ->
            val error = runCatching {
                MlKitToolSchemaMapper.toFunctionDeclaration(NanoToolDeclaration("bad", "Bad", schema))
            }.exceptionOrNull()

            assertTrue(error is NanoException)
            assertTrue(error!!.message!!.contains("Unsupported tool schema keyword"))
        }
    }
}
