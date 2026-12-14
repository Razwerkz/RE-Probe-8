package com.redline.reprobe8.nano

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.ExperimentalGenAiApi
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.FunctionCall
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.StreamingCallback
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.Feature
import com.google.mlkit.genai.prompt.FunctionCallPart
import com.google.mlkit.genai.prompt.FunctionResponsePart
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow

@OptIn(ExperimentalGenAiApi::class)
class MlKitNanoBackend : NanoBackend {
    private val clients = mutableMapOf<NanoModelConfig, GenerativeModel>()

    override suspend fun probe(config: NanoModelConfig): NanoCapabilities = try {
        val model = clientFor(config)
        val status = when (model.checkStatus()) {
            FeatureStatus.AVAILABLE -> NanoFeatureStatus.AVAILABLE
            FeatureStatus.DOWNLOADABLE -> NanoFeatureStatus.DOWNLOADABLE
            FeatureStatus.DOWNLOADING -> NanoFeatureStatus.DOWNLOADING
            else -> NanoFeatureStatus.UNAVAILABLE
        }
        if (status == NanoFeatureStatus.AVAILABLE) {
            val baseModelName = runCatching { model.getBaseModelName() }.getOrNull()
            val tokenLimit = runCatching { model.getTokenLimit() }.getOrNull() ?: 4096
            val features = runCatching { model.getAvailableFeatures() }.getOrDefault(emptyList())
            NanoCapabilities(
                status = status,
                config = config,
                baseModelName = baseModelName,
                tokenLimit = tokenLimit,
                functionCalling = features.contains(Feature.FUNCTION_CALLING),
                thinking = features.contains(Feature.THINKING_MODE),
            )
        } else {
            NanoCapabilities(status = status, config = config)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        NanoCapabilities(
            status = NanoFeatureStatus.UNAVAILABLE,
            config = config,
            error = NanoErrorMapper.userMessage(error.toNanoException()),
        )
    }

    override fun download(config: NanoModelConfig): Flow<NanoDownloadEvent> = flow {
        try {
            val model = clientFor(config)
            var totalBytes = 0L
            model.download().collect { status ->
                when (status) {
                    is DownloadStatus.DownloadStarted -> {
                        totalBytes = status.bytesToDownload
                        emit(NanoDownloadEvent.Started(totalBytes))
                    }

                    is DownloadStatus.DownloadProgress -> {
                        emit(NanoDownloadEvent.Progress(status.totalBytesDownloaded, totalBytes))
                    }

                    DownloadStatus.DownloadCompleted -> emit(NanoDownloadEvent.Completed)
                    is DownloadStatus.DownloadFailed -> emit(
                        NanoDownloadEvent.Failed(NanoErrorMapper.userMessage(status.e.toNanoException())),
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            emit(NanoDownloadEvent.Failed(NanoErrorMapper.userMessage(error.toNanoException())))
        }
    }

    override suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int = try {
        clientFor(config).countTokens(buildRequest(request)).totalTokens
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        throw error.toNanoException()
    }

    override fun generate(
        config: NanoModelConfig,
        request: NanoGenerateRequest,
    ): Flow<NanoStreamEvent> = callbackEventFlow { onText, onThought, onCall ->
        try {
            val model = clientFor(config)
            val mlKitRequest = buildRequest(request)
            val callback = object : StreamingCallback {
                override fun onNewText(additionalText: String) {
                    if (additionalText.isNotEmpty()) onText(additionalText)
                }

                override fun onNewThought(additionalThought: String) {
                    if (additionalThought.isNotEmpty()) onThought(additionalThought)
                }

                override fun onNewFunctionCall(functionCall: FunctionCall) {
                    onCall(functionCall)
                }
            }
            val response = model.generateContent(mlKitRequest, callback)
            response.candidates.firstOrNull()?.functionCalls.orEmpty().map { it.toNanoFunctionCall() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            throw error.toNanoException()
        }
    }

    override fun close() {
        val snapshot = synchronized(clients) {
            val all = clients.values.toList()
            clients.clear()
            all
        }
        snapshot.forEach { model ->
            try {
                model.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun clientFor(config: NanoModelConfig): GenerativeModel = synchronized(clients) {
        clients.getOrPut(config) {
            Generation.getClient(
                generationConfig {
                    modelConfig = modelConfig {
                        releaseStage = when (config.releaseStage) {
                            NanoReleaseStage.STABLE -> ModelReleaseStage.STABLE
                            NanoReleaseStage.PREVIEW -> ModelReleaseStage.PREVIEW
                        }
                        preference = when (config.preference) {
                            NanoPreference.FULL -> ModelPreference.FULL
                            NanoPreference.FAST -> ModelPreference.FAST
                        }
                    }
                },
            )
        }
    }

    private fun buildRequest(request: NanoGenerateRequest): GenerateContentRequest {
        val contents = request.contents.map { content ->
            val builder = Content.Builder()
            builder.role = when (content.role) {
                NanoRole.USER -> Content.Role.USER
                NanoRole.MODEL -> Content.Role.MODEL
            }
            content.parts.forEach { part ->
                builder.addPart(
                    when (part) {
                        is NanoPart.Text -> TextPart(part.text)
                        is NanoPart.FunctionCall -> FunctionCallPart(
                            FunctionCall(
                                name = part.name,
                                arguments = MlKitToolSchemaMapper.toFunctionArgValues(part.argumentsJson),
                                id = part.id,
                            ),
                        )

                        is NanoPart.FunctionResponse -> FunctionResponsePart(
                            id = part.id,
                            name = part.name,
                            response = mapOf("result" to part.responseText),
                        )
                    },
                )
            }
            builder.build()
        }
        val builder = GenerateContentRequest.Builder(contents)
        request.systemInstruction?.let { builder.systemInstruction = SystemInstruction(it) }
        builder.maxOutputTokens = request.maxOutputTokens
        builder.enableThinking = request.enableThinking
        if (request.tools.isNotEmpty()) {
            builder.setTools(request.tools.map { MlKitToolSchemaMapper.toFunctionDeclaration(it) })
        }
        return builder.build()
    }

}

internal fun FunctionCall.toNanoFunctionCall(): NanoFunctionCall = NanoFunctionCall(
    id = id,
    name = name,
    argumentsJson = MlKitToolSchemaMapper.toJsonArguments(arguments),
)

internal fun callbackEventFlow(
    start: suspend (
        onText: (String) -> Unit,
        onThought: (String) -> Unit,
        onCall: (FunctionCall) -> Unit,
    ) -> List<NanoFunctionCall>,
): Flow<NanoStreamEvent> {
    return channelFlow {
        val producer: ProducerScope<NanoStreamEvent> = this
        val streamedCalls = mutableListOf<NanoFunctionCall>()
        val finalCalls = start(
            { text -> if (text.isNotEmpty()) producer.trySend(NanoStreamEvent.TextDelta(text)) },
            { thought -> if (thought.isNotEmpty()) producer.trySend(NanoStreamEvent.ThoughtDelta(thought)) },
            { call -> synchronized(streamedCalls) { streamedCalls += call.toNanoFunctionCall() } },
        )
        val calls = finalCalls.ifEmpty { synchronized(streamedCalls) { streamedCalls.toList() } }
        if (calls.isNotEmpty()) {
            send(NanoStreamEvent.ToolCalls(calls))
        }
    }.buffer(Channel.UNLIMITED)
}

internal fun Throwable.toNanoException(): NanoException {
    val error = this
    if (error is NanoException) return error
    if (error is GenAiException) {
        val code = when (error.errorCode) {
            GenAiException.ErrorCode.BUSY -> NanoErrorCodes.BUSY
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED -> NanoErrorCodes.BATTERY_QUOTA
            GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED -> NanoErrorCodes.BACKGROUND_BLOCKED
            GenAiException.ErrorCode.NOT_AVAILABLE -> NanoErrorCodes.NOT_AVAILABLE
            GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE -> NanoErrorCodes.NEEDS_SYSTEM_UPDATE
            GenAiException.ErrorCode.FEATURE_NOT_FOUND -> NanoErrorCodes.FEATURE_NOT_FOUND
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE -> NanoErrorCodes.AICORE_INCOMPATIBLE
            GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE -> NanoErrorCodes.NOT_ENOUGH_DISK_SPACE
            GenAiException.ErrorCode.REQUEST_TOO_LARGE -> NanoErrorCodes.REQUEST_TOO_LARGE
            GenAiException.ErrorCode.REQUEST_TOO_SMALL -> NanoErrorCodes.REQUEST_TOO_SMALL
            else -> null
        }
        val retryDelayMs = runCatching { error.retryDelay.toMillis() }.getOrNull()
        return NanoException(
            code = code,
            retryDelayMs = retryDelayMs,
            message = error.message ?: "AICore error ${error.errorCode}",
        )
    }
    return NanoException(
        code = null,
        retryDelayMs = null,
        message = error.message ?: error::class.simpleName ?: "ML Kit GenAI error",
    )
}
