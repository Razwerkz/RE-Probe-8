package com.redline.reprobe8.nano

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LlmFunctionSpec
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.LlmToolSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NanoChatMapperTest {

    @Test
    fun `maps system and user and plain assistant turns`() {
        val request = ChatRequest(
            model = "gemini-nano",
            messages = listOf(
                ChatMessage.system("System A"),
                ChatMessage.system("   "),
                ChatMessage.system("System B"),
                ChatMessage.user("Hello"),
                ChatMessage.assistant("Hi there"),
            ),
            maxTokens = 512,
        )

        val mapped = NanoChatMapper.toGenerateRequest(request)

        assertEquals("System A\n\nSystem B", mapped.systemInstruction)
        assertEquals(
            listOf(
                NanoContent(NanoRole.USER, listOf(NanoPart.Text("Hello"))),
                NanoContent(NanoRole.MODEL, listOf(NanoPart.Text("Hi there"))),
            ),
            mapped.contents,
        )
        assertEquals(512, mapped.maxOutputTokens)
        assertTrue(mapped.tools.isEmpty())
        assertFalse(mapped.enableThinking)
    }

    @Test
    fun `omits blank system instruction`() {
        val mapped = NanoChatMapper.toGenerateRequest(
            ChatRequest(
                model = "gemini-nano",
                messages = listOf(ChatMessage.system("  "), ChatMessage.user("Hello")),
            ),
        )
        assertNull(mapped.systemInstruction)
        assertEquals(1, mapped.contents.size)
    }

    @Test
    fun `maps assistant tool calls and groups consecutive tool responses`() {
        val request = ChatRequest(
            model = "gemini-nano",
            messages = listOf(
                ChatMessage.user("Run diagnostics"),
                ChatMessage.assistantToolCalls(
                    listOf(
                        LlmToolCall(
                            id = "call_a",
                            function = LlmFunctionCall(name = "selfdiag.snapshot", arguments = ""),
                        ),
                        LlmToolCall(
                            id = "call_b",
                            function = LlmFunctionCall(
                                name = "net.tcp_probe",
                                arguments = """{"host":"127.0.0.1","port":8080}""",
                            ),
                        ),
                        LlmToolCall(
                            id = "call_c",
                            function = LlmFunctionCall(name = "ble.gatt", arguments = "not-json"),
                        ),
                    ),
                ),
                ChatMessage.tool("call_a", "snapshot-ok"),
                ChatMessage.tool("call_b", "reachable"),
                ChatMessage(role = ChatMessage.ROLE_TOOL, content = "orphan", toolCallId = null),
            ),
            maxTokens = 1024,
        )

        val mapped = NanoChatMapper.toGenerateRequest(request)

        assertEquals(3, mapped.contents.size)
        assertEquals(NanoRole.MODEL, mapped.contents[1].role)
        assertEquals(
            listOf(
                NanoPart.FunctionCall("call_a", "selfdiag.snapshot", "{}"),
                NanoPart.FunctionCall("call_b", "net.tcp_probe", """{"host":"127.0.0.1","port":8080}"""),
                NanoPart.FunctionCall("call_c", "ble.gatt", "not-json"),
            ),
            mapped.contents[1].parts,
        )
        assertEquals(NanoRole.USER, mapped.contents[2].role)
        assertEquals(
            listOf(
                NanoPart.FunctionResponse("call_a", "selfdiag.snapshot", "snapshot-ok"),
                NanoPart.FunctionResponse("call_b", "net.tcp_probe", "reachable"),
                NanoPart.FunctionResponse(null, "unknown_tool", "orphan"),
            ),
            mapped.contents[2].parts,
        )
    }

    @Test
    fun `maps tool declarations and thinking flag`() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("host", JsonPrimitive("host")) })
        }
        val request = ChatRequest(
            model = "gemini-nano",
            messages = listOf(ChatMessage.user("probe")),
            tools = listOf(
                LlmToolSpec(
                    function = LlmFunctionSpec(
                        name = "net.tcp_probe",
                        description = "Probe a TCP port",
                        parameters = schema,
                    ),
                ),
            ),
            maxTokens = 2048,
        )

        val mapped = NanoChatMapper.toGenerateRequest(request, enableThinking = true)

        assertEquals(
            listOf(
                NanoToolDeclaration(
                    name = "net.tcp_probe",
                    description = "Probe a TCP port",
                    parametersSchema = schema,
                ),
            ),
            mapped.tools,
        )
        assertEquals(2048, mapped.maxOutputTokens)
        assertTrue(mapped.enableThinking)
    }

    @Test
    fun `assistant text with tool calls keeps leading text part`() {
        val request = ChatRequest(
            model = "gemini-nano",
            messages = listOf(
                ChatMessage.assistantToolCalls(
                    toolCalls = listOf(
                        LlmToolCall(id = "c1", function = LlmFunctionCall(name = "ble.scan", arguments = "{}")),
                    ),
                    content = "Checking BLE",
                ),
            ),
        )

        val mapped = NanoChatMapper.toGenerateRequest(request)

        assertEquals(
            listOf(
                NanoPart.Text("Checking BLE"),
                NanoPart.FunctionCall("c1", "ble.scan", "{}"),
            ),
            mapped.contents.single().parts,
        )
    }
}
