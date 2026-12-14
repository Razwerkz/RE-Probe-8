package com.redline.reprobe8.nano

object NanoErrorMapper {

    fun retryDelaySeconds(retryDelayMs: Long?): Long? =
        retryDelayMs?.takeIf { it > 0L }?.let { (it + 999L) / 1000L }

    fun userMessage(error: Throwable): String {
        val nano = error as? NanoException
        val retry = nano?.let { retryDelaySeconds(it.retryDelayMs) }
        return when (nano?.code) {
            NanoErrorCodes.BUSY -> buildString {
                append("Gemini Nano is busy")
                if (retry != null) append(" — retry in ${retry}s")
                append(".")
            }

            NanoErrorCodes.BATTERY_QUOTA -> buildString {
                append("Gemini Nano battery quota exceeded; switch to Local server in Settings or try again later")
                if (retry != null) append(" (retry in ${retry}s)")
                append(".")
            }

            NanoErrorCodes.BACKGROUND_BLOCKED ->
                "Gemini Nano only runs while RE Probe 8 is in the foreground."

            NanoErrorCodes.NOT_AVAILABLE,
            NanoErrorCodes.NEEDS_SYSTEM_UPDATE,
            NanoErrorCodes.FEATURE_NOT_FOUND,
            NanoErrorCodes.AICORE_INCOMPATIBLE,
            -> "Gemini Nano is unavailable or needs an update (${error.message}); open Settings → Gemini Nano (AICore) to check AICore."

            NanoErrorCodes.NOT_ENOUGH_DISK_SPACE ->
                "Not enough free storage to download Gemini Nano; free space and retry in Settings → Gemini Nano (AICore)."

            NanoErrorCodes.REQUEST_TOO_LARGE ->
                "Gemini Nano request is too large for the model context; shorten the prompt or switch provider in Settings → Gemini Nano (AICore)."

            NanoErrorCodes.REQUEST_TOO_SMALL ->
                "Gemini Nano request is too small; add more input and retry from Settings → Gemini Nano (AICore)."

            else -> "Gemini Nano failed: ${error.message ?: error::class.simpleName}; check Settings → Gemini Nano (AICore) for availability."
        }
    }
}
