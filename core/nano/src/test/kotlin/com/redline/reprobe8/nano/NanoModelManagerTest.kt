package com.redline.reprobe8.nano

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NanoModelManagerTest {

    private class FakeNanoBackend : NanoBackend {
        val probeResults = mutableMapOf<NanoModelConfig, NanoCapabilities>()
        val probeCalls = mutableListOf<NanoModelConfig>()
        val downloadFlows = mutableMapOf<NanoModelConfig, Flow<NanoDownloadEvent>>()
        val downloadCalls = mutableListOf<NanoModelConfig>()
        var downloadFactory: ((NanoModelConfig, Int) -> Flow<NanoDownloadEvent>)? = null
        var activeDownloads = 0
        var maxConcurrentDownloads = 0
        var throwOnProbe: Exception? = null
        var closed = false

        override suspend fun probe(config: NanoModelConfig): NanoCapabilities {
            probeCalls += config
            throwOnProbe?.let { throw it }
            return probeResults[config]
                ?: error("No probe result configured for $config")
        }

        override fun download(config: NanoModelConfig): Flow<NanoDownloadEvent> {
            downloadCalls += config
            val callIndex = downloadCalls.size
            return downloadFactory?.invoke(config, callIndex)
                ?: downloadFlows[config]
                ?: emptyFlow()
        }

        override suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int = 0

        override fun generate(config: NanoModelConfig, request: NanoGenerateRequest): Flow<NanoStreamEvent> =
            emptyFlow()

        override fun close() {
            closed = true
        }
    }

    private fun caps(
        config: NanoModelConfig,
        status: NanoFeatureStatus,
        functionCalling: Boolean = false,
        baseModelName: String? = "nano-v4",
        tokenLimit: Int = 4096,
        error: String? = null,
    ) = NanoCapabilities(
        status = status,
        config = config,
        baseModelName = baseModelName,
        tokenLimit = tokenLimit,
        functionCalling = functionCalling,
        error = error,
    )

    private val stable = NanoModelConfig.STABLE_DEFAULT
    private val preview = NanoModelConfig.PREVIEW_FAST

    @Test
    fun `stable available with function calling wins without probing preview`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.AVAILABLE, functionCalling = true)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertEquals(stable, state.activeConfig)
        assertTrue(state.isAvailable)
        assertTrue(state.toolCallingSupported)
        assertEquals(listOf(stable), backend.probeCalls)
    }

    @Test
    fun `preview fast is selected when stable lacks function calling and preview has it`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.AVAILABLE, functionCalling = false)
            probeResults[preview] = caps(preview, NanoFeatureStatus.AVAILABLE, functionCalling = true)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(preview, state.capabilities?.config)
        assertEquals(preview, state.activeConfig)
        assertTrue(state.toolCallingSupported)
        assertEquals(listOf(stable, preview), backend.probeCalls)
    }

    @Test
    fun `preview is selected when stable unavailable and preview available`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.UNAVAILABLE)
            probeResults[preview] = caps(preview, NanoFeatureStatus.AVAILABLE)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(preview, state.capabilities?.config)
        assertTrue(state.isAvailable)
        assertFalse(state.toolCallingSupported)
    }

    @Test
    fun `stable unavailable is reported when preview is also unavailable`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.UNAVAILABLE, error = "no nano")
            probeResults[preview] = caps(preview, NanoFeatureStatus.UNAVAILABLE, error = "no preview")
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertEquals(NanoFeatureStatus.UNAVAILABLE, state.status)
        assertEquals("no nano", state.capabilities?.error)
        assertFalse(state.isAvailable)
    }

    @Test
    fun `downloadable stable stays active`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            probeResults[preview] = caps(preview, NanoFeatureStatus.UNAVAILABLE)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertEquals(NanoFeatureStatus.DOWNLOADABLE, state.status)
    }

    @Test
    fun `downloadable preview is selected when stable is unavailable`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.UNAVAILABLE)
            probeResults[preview] = caps(preview, NanoFeatureStatus.DOWNLOADABLE)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(preview, state.capabilities?.config)
        assertEquals(NanoFeatureStatus.DOWNLOADABLE, state.status)
    }

    @Test
    fun `download updates progress and refreshes after completion`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            downloadFlows[stable] = flow {
                emit(NanoDownloadEvent.Started(100L))
                emit(NanoDownloadEvent.Progress(40L, 100L))
                gate.await()
                probeResults[stable] = caps(stable, NanoFeatureStatus.AVAILABLE)
                emit(NanoDownloadEvent.Completed)
            }
        }
        val manager = NanoModelManager(backend)
        manager.refresh()

        val job = launch { manager.download() }
        runCurrent()

        val mid = manager.state.value
        assertTrue(mid.downloading)
        assertEquals(40L, mid.downloadedBytes)
        assertEquals(100L, mid.totalBytes)
        assertEquals(listOf(stable), backend.downloadCalls)

        gate.complete(Unit)
        job.join()

        val done = manager.state.value
        assertFalse(done.downloading)
        assertNull(done.error)
        assertEquals(NanoFeatureStatus.AVAILABLE, done.status)
        assertTrue(done.isAvailable)
    }

    @Test
    fun `download failure records error and clears downloading`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            downloadFlows[stable] = flow {
                emit(NanoDownloadEvent.Started(100L))
                emit(NanoDownloadEvent.Failed("network unavailable"))
            }
        }
        val manager = NanoModelManager(backend)
        manager.refresh()

        val state = manager.download()

        assertFalse(state.downloading)
        assertEquals("network unavailable", state.error)
        assertEquals(NanoFeatureStatus.DOWNLOADABLE, state.status)
    }

    @Test
    fun `probe exception becomes unavailable capabilities without throwing`() = runTest {
        val backend = FakeNanoBackend().apply {
            throwOnProbe = IllegalStateException("aicore missing")
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(NanoFeatureStatus.UNAVAILABLE, state.status)
        assertTrue(state.capabilities?.error?.contains("aicore missing") == true)
        assertEquals(stable, state.activeConfig)
    }

    @Test
    fun `close delegates to backend`() {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        manager.close()
        assertTrue(backend.closed)
    }

    @Test
    fun `downloadable stable is not replaced by available preview without function calling`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            probeResults[preview] = caps(preview, NanoFeatureStatus.AVAILABLE, functionCalling = false)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertEquals(NanoFeatureStatus.DOWNLOADABLE, state.status)
    }

    @Test
    fun `downloading stable is not replaced by available preview with function calling`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADING)
            probeResults[preview] = caps(preview, NanoFeatureStatus.AVAILABLE, functionCalling = true)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertEquals(NanoFeatureStatus.DOWNLOADING, state.status)
    }

    @Test
    fun `available stable without function calling keeps stable when preview also lacks it`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.AVAILABLE, functionCalling = false)
            probeResults[preview] = caps(preview, NanoFeatureStatus.AVAILABLE, functionCalling = false)
        }
        val manager = NanoModelManager(backend)

        val state = manager.refresh()

        assertEquals(stable, state.capabilities?.config)
        assertFalse(state.toolCallingSupported)
    }

    @Test
    fun `poll refresh preserves download failure until explicit refresh`() = runTest {
        val backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            downloadFlows[stable] = flow {
                emit(NanoDownloadEvent.Failed("network unavailable"))
            }
        }
        val manager = NanoModelManager(backend)
        manager.refresh()

        val failed = manager.download()
        assertEquals("network unavailable", failed.error)

        backend.probeResults[stable] = caps(stable, NanoFeatureStatus.AVAILABLE)
        val polled = manager.refresh()
        assertEquals(NanoFeatureStatus.AVAILABLE, polled.status)
        assertEquals("network unavailable", polled.error)

        val cleared = manager.refresh(clearDownloadError = true)
        assertEquals(NanoFeatureStatus.AVAILABLE, cleared.status)
        assertNull(cleared.error)
    }

    @Test
    fun `overlapping downloads are serialized`() = runTest {
        val gate = CompletableDeferred<Unit>()
        lateinit var backend: FakeNanoBackend
        backend = FakeNanoBackend().apply {
            probeResults[stable] = caps(stable, NanoFeatureStatus.DOWNLOADABLE)
            downloadFactory = { _, index ->
                flow {
                    backend.activeDownloads += 1
                    backend.maxConcurrentDownloads = maxOf(
                        backend.maxConcurrentDownloads,
                        backend.activeDownloads,
                    )
                    if (index == 1) gate.await()
                    backend.activeDownloads -= 1
                    emit(NanoDownloadEvent.Completed)
                }
            }
        }
        val manager = NanoModelManager(backend)
        manager.refresh()

        val first = launch { manager.download() }
        runCurrent()
        val second = launch { manager.download() }
        runCurrent()
        assertEquals(1, backend.downloadCalls.size)

        gate.complete(Unit)
        first.join()
        second.join()

        assertEquals(2, backend.downloadCalls.size)
        assertEquals(1, backend.maxConcurrentDownloads)
    }
}
