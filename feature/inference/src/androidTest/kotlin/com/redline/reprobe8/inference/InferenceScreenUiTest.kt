package com.redline.reprobe8.inference

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.FALLBACK_MODELS
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ServerStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InferenceScreenUiTest {

    @get:Rule
    val compose = createComposeRule()

    private class UiTestLlmClient : LlmClientApi {
        var streamCalls = 0
        override val providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = flowOf(ServerStatus.ONLINE)
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = FALLBACK_MODELS
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
            val answer = if (streamCalls++ == 0) {
                "DNS resolution looks fine"
            } else {
                "TLS handshake looks fine"
            }
            return flowOf(
                ChatStreamEvent.ContentDelta(answer),
                ChatStreamEvent.Completed(
                    finishReason = "stop",
                    contentChars = answer.length,
                    reasoningChars = 0,
                    truncated = false,
                ),
            )
        }
    }

    private fun setContent(viewModel: InferenceViewModel, client: LlmClientApi) {
        compose.setContent {
            MaterialTheme {
                InferenceScreen(
                    client = client,
                    serverStatus = ServerStatus.ONLINE,
                    providerInfo = LOCAL_LLM_PROVIDER_INFO,
                    llmBaseUrl = "http://127.0.0.1:8080/v1",
                    onOpenSettings = {},
                    onRetryConnection = {},
                    viewModel = viewModel,
                )
            }
        }
    }

    private fun createViewModel(): Pair<InferenceViewModel, UiTestLlmClient> {
        val client = UiTestLlmClient()
        return InferenceViewModel(client) to client
    }

    private fun sendAndWait(viewModel: InferenceViewModel, text: String, expectedMessages: Int) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.sendMessage(text)
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            val state = viewModel.uiState.value
            state.messages.size == expectedMessages && !state.isStreaming
        }
        compose.waitForIdle()
    }

    @Test
    fun dialogsOpenFromToolbarAndClose() {
        val (viewModel, client) = createViewModel()
        setContent(viewModel, client)

        compose.onNodeWithText("CONTEXT DETAILS").performClick()
        compose.onNodeWithText("CONTEXT WINDOW").assertIsDisplayed()
        compose.onNodeWithText("No messages yet.").assertIsDisplayed()
        compose.onNodeWithText("CLOSE").performClick()
        compose.onNodeWithText("CONTEXT WINDOW").assertDoesNotExist()

        compose.onNodeWithText("SYSTEM PROMPT").performClick()
        compose.onNodeWithText("PRESET").assertIsDisplayed()
        compose.onNodeWithText("Report writer").assertIsDisplayed()
        compose.onNodeWithText("CLOSE").performClick()
        compose.onNodeWithText("PRESET").assertDoesNotExist()

        compose.onNodeWithText("HISTORY").performClick()
        compose.onNodeWithText("CONVERSATION HISTORY").assertIsDisplayed()
        compose.onNodeWithText("No saved sessions yet.").assertIsDisplayed()
        compose.onNodeWithText("CLOSE").performClick()
        compose.onNodeWithText("CONVERSATION HISTORY").assertDoesNotExist()
    }

    @Test
    fun searchFiltersNavigatesAndRestoresTranscriptWhenClosed() {
        val (viewModel, client) = createViewModel()
        setContent(viewModel, client)
        sendAndWait(viewModel, "Check DNS", expectedMessages = 2)
        sendAndWait(viewModel, "Check TLS handshake", expectedMessages = 4)

        compose.onNodeWithText("SEARCH").performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("TLS")
        compose.waitForIdle()

        compose.onNodeWithText("0 / 2").assertIsDisplayed()
        compose.onNodeWithText("NEXT").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("1 / 2").assertIsDisplayed()
        compose.onNodeWithText("PREV").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()

        compose.onNodeWithText("ONLY MATCHES: OFF").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ONLY MATCHES: ON").assertIsDisplayed()
        compose.onNodeWithText("Check DNS").assertDoesNotExist()

        compose.onNodeWithText("SEARCH").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("ONLY MATCHES: ON").assertDoesNotExist()
        compose.onNodeWithText("Check TLS handshake").assertIsDisplayed()
    }

    @Test
    fun attachmentChipShowsAndRemovesPendingTextFile() {
        val (viewModel, client) = createViewModel()
        setContent(viewModel, client)

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.attachTextFile("notes.txt", "hello".toByteArray())
        }
        compose.waitForIdle()

        compose.onNodeWithText("Attached: notes.txt (5 bytes)").assertIsDisplayed()
        compose.onNodeWithText("REMOVE").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Attached: notes.txt (5 bytes)").assertDoesNotExist()
    }

    @Test
    fun assistantBubbleShowsProviderAndModelMetadata() {
        val (viewModel, client) = createViewModel()
        setContent(viewModel, client)
        sendAndWait(viewModel, "Hello", expectedMessages = 2)

        compose.onNodeWithText(
            "Local server (llama.cpp) · ${FALLBACK_MODELS.first().id}",
        ).assertIsDisplayed()
    }
}
