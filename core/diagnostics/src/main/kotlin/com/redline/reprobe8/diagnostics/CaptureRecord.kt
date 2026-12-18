package com.redline.reprobe8.diagnostics

import kotlinx.serialization.Serializable

@Serializable
data class CaptureRecord(
    val id: String,
    val mode: String,
    val title: String,
    val createdAtEpochMs: Long,
    val mimeType: String,
    val textPayload: String? = null,
    val binaryFileName: String? = null,
    val tags: List<String> = emptyList(),
)
