package com.redline.reprobe8.nano

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class NanoModelState(
    val capabilities: NanoCapabilities? = null,
    val downloading: Boolean = false,
    val downloadedBytes: Long? = null,
    val totalBytes: Long? = null,
    val error: String? = null,
) {
    val status: NanoFeatureStatus
        get() = capabilities?.status ?: NanoFeatureStatus.UNAVAILABLE
    val isAvailable: Boolean
        get() = status == NanoFeatureStatus.AVAILABLE
    val activeConfig: NanoModelConfig?
        get() = capabilities?.config
    val toolCallingSupported: Boolean
        get() = capabilities?.functionCalling == true
    val baseModelName: String?
        get() = capabilities?.baseModelName
    val tokenLimit: Int
        get() = capabilities?.tokenLimit ?: DEFAULT_TOKEN_LIMIT

    private companion object {
        const val DEFAULT_TOKEN_LIMIT = 4096
    }
}

class NanoModelManager(
    private val backend: NanoBackend,
    private val stableConfig: NanoModelConfig = NanoModelConfig.STABLE_DEFAULT,
    private val previewConfig: NanoModelConfig = NanoModelConfig.PREVIEW_FAST,
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(NanoModelState())
    val state: StateFlow<NanoModelState> = _state.asStateFlow()

    suspend fun refresh(clearDownloadError: Boolean = false): NanoModelState = mutex.withLock {
        refreshLocked(clearDownloadError)
    }

    suspend fun download(): NanoModelState = mutex.withLock {
        if (_state.value.capabilities == null) refreshLocked(clearDownloadError = true)
        val config = _state.value.activeConfig ?: stableConfig
        _state.update {
            it.copy(
                downloading = true,
                downloadedBytes = 0L,
                totalBytes = null,
                error = null,
            )
        }
        var failure: String? = null
        var completed = false
        try {
            backend.download(config).collect { event ->
                when (event) {
                    is NanoDownloadEvent.Started -> _state.update {
                        it.copy(totalBytes = event.totalBytes, downloadedBytes = 0L)
                    }

                    is NanoDownloadEvent.Progress -> _state.update {
                        it.copy(downloadedBytes = event.downloadedBytes, totalBytes = event.totalBytes)
                    }

                    NanoDownloadEvent.Completed -> completed = true

                    is NanoDownloadEvent.Failed -> {
                        failure = event.message
                        _state.update {
                            it.copy(downloading = false, error = event.message)
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(downloading = false) }
            throw cancelled
        }
        if (failure == null && completed) {
            val refreshed = refreshLocked(clearDownloadError = true)
            _state.update { current ->
                current.copy(
                    capabilities = refreshed.capabilities ?: current.capabilities,
                    downloading = false,
                    downloadedBytes = null,
                    totalBytes = null,
                    error = refreshed.error ?: refreshed.capabilities?.error,
                )
            }
        } else {
            _state.update {
                it.copy(
                    downloading = false,
                    downloadedBytes = null,
                    totalBytes = null,
                    error = failure ?: it.error,
                )
            }
        }
        _state.value
    }

    fun close() {
        backend.close()
    }

    private suspend fun refreshLocked(clearDownloadError: Boolean): NanoModelState {
        val selected = probeAndSelect()
        _state.update { current ->
            current.copy(
                capabilities = selected,
                error = selected.error ?: if (clearDownloadError) null else current.error,
            )
        }
        return _state.value
    }

    private suspend fun probeAndSelect(): NanoCapabilities {
        val stable = probeSafely(stableConfig)
        if (stable.status == NanoFeatureStatus.AVAILABLE && stable.functionCalling) {
            return stable
        }
        val preview = probeSafely(previewConfig)
        return when {
            preview.status == NanoFeatureStatus.AVAILABLE && (
                stable.status == NanoFeatureStatus.UNAVAILABLE ||
                    (stable.status == NanoFeatureStatus.AVAILABLE &&
                        !stable.functionCalling &&
                        preview.functionCalling)
                ) -> preview

            stable.status != NanoFeatureStatus.UNAVAILABLE -> stable
            preview.status != NanoFeatureStatus.UNAVAILABLE -> preview
            else -> stable
        }
    }

    private suspend fun probeSafely(config: NanoModelConfig): NanoCapabilities = try {
        backend.probe(config)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        NanoCapabilities(
            status = NanoFeatureStatus.UNAVAILABLE,
            config = config,
            error = error.message ?: error::class.simpleName,
        )
    }
}
