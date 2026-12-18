package com.redline.reprobe8

import androidx.lifecycle.ViewModel
import com.redline.reprobe8.llm.DelegatingLlmClient
import com.redline.reprobe8.llm.LlmClient
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.nano.MlKitNanoBackend
import com.redline.reprobe8.nano.NanoBackend
import com.redline.reprobe8.nano.NanoLlmClient
import com.redline.reprobe8.nano.NanoModelManager

/**
 * Holds the stable delegating LLM clients and owns the composition-scoped
 * llama.cpp / Gemini Nano stacks in the Activity ViewModelStore. Activity
 * recreation therefore never closes clients underneath a retained
 * InferenceViewModel; they are closed only when the ViewModelStore clears.
 */
class RetainedLlmClients(
    private val localClientFactory: (String) -> LlmClientApi = { baseUrl -> LlmClient(baseUrl) },
    private val nanoBackendFactory: () -> NanoBackend = { MlKitNanoBackend() },
    private val nanoManagerFactory: (NanoBackend) -> NanoModelManager = { backend ->
        NanoModelManager(backend)
    },
    private val nanoClientFactory: (NanoBackend, NanoModelManager) -> LlmClientApi = { backend, manager ->
        NanoLlmClient(backend, manager)
    },
) : ViewModel() {
    private class NanoStack(
        val manager: NanoModelManager,
        val client: LlmClientApi,
    )

    private var inference: DelegatingLlmClient? = null
    private var hacking: DelegatingLlmClient? = null
    private var localClient: LlmClientApi? = null
    private var localBaseUrl: String? = null
    private var nanoStack: NanoStack? = null

    fun inferenceClient(initial: LlmClientApi): DelegatingLlmClient =
        inference ?: DelegatingLlmClient(initial).also { inference = it }

    fun hackingClient(initial: LlmClientApi): DelegatingLlmClient =
        hacking ?: DelegatingLlmClient(initial).also { hacking = it }

    fun localClient(baseUrl: String): LlmClientApi {
        val current = localClient
        if (current != null && localBaseUrl == baseUrl) return current
        current?.close()
        return localClientFactory(baseUrl).also { created ->
            localClient = created
            localBaseUrl = baseUrl
        }
    }

    fun nanoManager(): NanoModelManager = ensureNanoStack().manager

    fun nanoClient(): LlmClientApi = ensureNanoStack().client

    private fun ensureNanoStack(): NanoStack =
        nanoStack ?: run {
            val backend = nanoBackendFactory()
            val manager = nanoManagerFactory(backend)
            NanoStack(manager = manager, client = nanoClientFactory(backend, manager))
        }.also { nanoStack = it }

    override fun onCleared() {
        localClient?.close()
        localClient = null
        localBaseUrl = null
        nanoStack?.manager?.close()
        nanoStack = null
        super.onCleared()
    }
}
