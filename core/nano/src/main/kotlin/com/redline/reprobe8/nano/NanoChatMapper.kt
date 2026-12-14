package com.redline.reprobe8.nano

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest

object NanoChatMapper {

    fun toGenerateRequest(request: ChatRequest, enableThinking: Boolean = false): NanoGenerateRequest {
        val systemInstruction = request.messages
            .filter { it.role == ChatMessage.ROLE_SYSTEM }
            .map { it.content.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
            .ifBlank { null }

        val toolNamesById = mutableMapOf<String, String>()
        request.messages.forEach { message ->
            if (message.role == ChatMessage.ROLE_ASSISTANT) {
                message.toolCalls.forEach { call ->
                    if (call.id.isNotBlank()) {
                        toolNamesById[call.id] = call.function.name
                    }
                }
            }
        }

        val contents = mutableListOf<NanoContent>()
        val pendingToolResponses = mutableListOf<NanoPart.FunctionResponse>()

        fun flushToolResponses() {
            if (pendingToolResponses.isNotEmpty()) {
                contents += NanoContent(NanoRole.USER, pendingToolResponses.toList())
                pendingToolResponses.clear()
            }
        }

        request.messages.forEach { message ->
            when (message.role) {
                ChatMessage.ROLE_SYSTEM -> Unit
                ChatMessage.ROLE_USER -> {
                    flushToolResponses()
                    if (message.content.isNotEmpty()) {
                        contents += NanoContent(NanoRole.USER, listOf(NanoPart.Text(message.content)))
                    }
                }
                ChatMessage.ROLE_ASSISTANT -> {
                    flushToolResponses()
                    val parts = mutableListOf<NanoPart>()
                    if (message.content.isNotBlank()) {
                        parts += NanoPart.Text(message.content)
                    }
                    message.toolCalls.forEach { call ->
                        parts += NanoPart.FunctionCall(
                            id = call.id.takeIf { it.isNotBlank() },
                            name = call.function.name,
                            argumentsJson = call.function.arguments.ifBlank { "{}" },
                        )
                    }
                    if (parts.isNotEmpty()) {
                        contents += NanoContent(NanoRole.MODEL, parts)
                    }
                }
                ChatMessage.ROLE_TOOL -> {
                    val callId = message.toolCallId
                    pendingToolResponses += NanoPart.FunctionResponse(
                        id = callId,
                        name = callId?.let { toolNamesById[it] } ?: "unknown_tool",
                        responseText = message.content,
                    )
                }
                else -> {
                    flushToolResponses()
                    if (message.content.isNotBlank()) {
                        contents += NanoContent(NanoRole.USER, listOf(NanoPart.Text(message.content)))
                    }
                }
            }
        }
        flushToolResponses()

        val tools = request.tools.map { tool ->
            NanoToolDeclaration(
                name = tool.function.name,
                description = tool.function.description,
                parametersSchema = tool.function.parameters,
            )
        }

        return NanoGenerateRequest(
            systemInstruction = systemInstruction,
            contents = contents,
            tools = tools,
            maxOutputTokens = request.maxTokens,
            enableThinking = enableThinking,
        )
    }
}
