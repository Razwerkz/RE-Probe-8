package com.redline.reprobe8.plugin

import com.redline.reprobe8.diagnostics.CaptureLockerIssue
import com.redline.reprobe8.diagnostics.CaptureLockerStore
import com.redline.reprobe8.diagnostics.CaptureRecord
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PendingReInput(
    val name: String,
    val bytes: ByteArray,
    val sourceLabel: String? = null,
)

/**
 * Process-wide relay that lets Capture Locker items open directly in the RE
 * workbench. The destination screen consumes the pending value once.
 */
object ReInputRelay {
    private val _pending = MutableStateFlow<PendingReInput?>(null)
    val pending: StateFlow<PendingReInput?> = _pending.asStateFlow()

    fun submit(name: String, bytes: ByteArray, sourceLabel: String? = null) {
        _pending.value = PendingReInput(name = name, bytes = bytes, sourceLabel = sourceLabel)
    }

    fun consume() {
        _pending.value = null
    }
}

fun captureInferencePrompt(record: CaptureRecord, payloadBytes: ByteArray? = null): String = buildString {
    appendLine("CAPTURE: ${record.title} (${record.mode})")
    appendLine("MIME: ${record.mimeType} · CREATED: ${record.createdAtEpochMs}")
    if (record.tags.isNotEmpty()) {
        appendLine("TAGS: ${record.tags.joinToString(", ")}")
    }
    if (record.textPayload != null) {
        appendLine("TEXT:")
        appendLine(record.textPayload)
    } else if (payloadBytes != null) {
        appendLine("BINARY ${payloadBytes.size} BYTES")
        appendLine(
            payloadBytes.take(256).joinToString(" ") { value ->
                String.format(Locale.US, "%02X", value.toInt() and 0xFF)
            },
        )
    } else {
        appendLine("Payload unavailable.")
    }
}.trimEnd()

class CaptureLockerController(
    private val store: CaptureLockerStore,
) {
    private val _records = MutableStateFlow(store.load())
    val records: StateFlow<List<CaptureRecord>> = _records.asStateFlow()
    val lastLoadIssue: CaptureLockerIssue? get() = store.lastLoadIssue

    fun refresh(): List<CaptureRecord> {
        val loaded = store.load()
        _records.value = loaded
        return loaded
    }

    fun saveText(
        mode: String,
        title: String,
        text: String,
        mimeType: String = "application/json",
        tags: List<String> = emptyList(),
    ): CaptureRecord? = store.saveText(
        mode = mode,
        title = title,
        text = text,
        mimeType = mimeType,
        tags = tags,
    ).getOrNull()?.also { refresh() }

    fun saveBinary(
        mode: String,
        title: String,
        bytes: ByteArray,
        fileName: String = "capture.bin",
        mimeType: String = "application/octet-stream",
        tags: List<String> = emptyList(),
    ): CaptureRecord? = store.saveBinary(
        mode = mode,
        title = title,
        bytes = bytes,
        fileName = fileName,
        mimeType = mimeType,
        tags = tags,
    ).getOrNull()?.also { refresh() }

    fun delete(id: String): Boolean {
        val deleted = store.delete(id)
        if (deleted) refresh()
        return deleted
    }

    fun payloadBytes(record: CaptureRecord): ByteArray? =
        record.textPayload?.toByteArray(Charsets.UTF_8) ?: store.readBlob(record)

    fun openInRe(record: CaptureRecord): Boolean {
        val bytes = payloadBytes(record) ?: return false
        ReInputRelay.submit(record.title, bytes, record.mode)
        return true
    }
}

/**
 * Process-wide facade installed by the app with an app-private locker store.
 * Feature modules call this facade without needing Android context access.
 */
object CaptureRelay {
    private val controllerRef = AtomicReference<CaptureLockerController?>(null)

    fun install(controller: CaptureLockerController?) {
        controllerRef.set(controller)
    }

    fun controller(): CaptureLockerController? = controllerRef.get()

    fun saveText(
        mode: String,
        title: String,
        text: String,
        mimeType: String = "application/json",
        tags: List<String> = emptyList(),
    ): CaptureRecord? = controllerRef.get()?.saveText(mode, title, text, mimeType, tags)

    fun saveBinary(
        mode: String,
        title: String,
        bytes: ByteArray,
        fileName: String = "capture.bin",
        mimeType: String = "application/octet-stream",
        tags: List<String> = emptyList(),
    ): CaptureRecord? = controllerRef.get()?.saveBinary(mode, title, bytes, fileName, mimeType, tags)

    fun payloadBytes(record: CaptureRecord): ByteArray? =
        controllerRef.get()?.payloadBytes(record)

    fun openInRe(record: CaptureRecord): Boolean =
        controllerRef.get()?.openInRe(record) ?: false
}
