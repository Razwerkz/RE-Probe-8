package com.redline.reprobe8.nano

import kotlinx.coroutines.flow.Flow

interface NanoBackend {
    suspend fun probe(config: NanoModelConfig): NanoCapabilities
    fun download(config: NanoModelConfig): Flow<NanoDownloadEvent>
    suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int
    fun generate(config: NanoModelConfig, request: NanoGenerateRequest): Flow<NanoStreamEvent>
    fun close() {}
}
