package com.redline.reprobe8

import androidx.lifecycle.ViewModel
import com.redline.reprobe8.llm.DelegatingLlmClient
import com.redline.reprobe8.llm.LlmClientApi

/**
 * Holds the stable delegating LLM clients in the Activity ViewModelStore so an
 * InferenceViewModel retained across Activity recreation keeps a valid client
 * wrapper whose delegate is updated to the new composition's live clients.
 */
class RetainedLlmClients : ViewModel() {
    private var inference: DelegatingLlmClient? = null
    private var hacking: DelegatingLlmClient? = null

    fun inferenceClient(initial: LlmClientApi): DelegatingLlmClient =
        inference ?: DelegatingLlmClient(initial).also { inference = it }

    fun hackingClient(initial: LlmClientApi): DelegatingLlmClient =
        hacking ?: DelegatingLlmClient(initial).also { hacking = it }
}
