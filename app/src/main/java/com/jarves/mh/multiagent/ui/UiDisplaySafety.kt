package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.ui.ChatTextSanitizer

/**
 * Pure-Kotlin UI display safety, bounded-memory windowing, and thumbnail sizing helpers.
 *
 * Keeps secrets out of displayed UI text, clipboard payloads, and logs, and caps oversized
 * terminal/code/log buffers so Compose layouts stay responsive on long-running sessions.
 */
object UiDisplaySafety {
    const val DEFAULT_MAX_LOG_LINES = 40
    const val DEFAULT_MAX_LOG_LINE_CHARS = 500
    const val DEFAULT_MAX_TERMINAL_COMMANDS = 150
    const val DEFAULT_MAX_LIVE_OUTPUT_CHARS = 24_000
    const val DEFAULT_MAX_CODE_DISPLAY_LINES = 5_000
    const val DEFAULT_MAX_PREVIEW_HTML_BYTES = 1_048_576
    const val DEFAULT_FEED_PAGE_SIZE = 100

    data class BoundedListWindow<T>(
        val items: List<T>,
        val totalCount: Int,
        val omittedCount: Int,
    )

    data class BoundedCodeSnapshot(
        val lines: List<String>,
        val totalLines: Int,
        val wasTruncated: Boolean,
    )

    private val HEAD_TAG_REGEX = Regex("<head>", RegexOption.IGNORE_CASE)

    fun sanitizeForDisplay(raw: String?): String {
        val redacted = SecretSanitizer.sanitize(raw)
        return ChatTextSanitizer.stripCorruptedNullRuns(redacted)
    }

    fun sanitizeAndBoundLine(
        raw: String,
        maxChars: Int = DEFAULT_MAX_LOG_LINE_CHARS,
    ): String {
        val safeMax = maxChars.coerceAtLeast(16)
        val sanitized = SecretSanitizer.sanitize(raw)
        if (sanitized.length <= safeMax) return sanitized
        return sanitized.take(safeMax) + "… [truncated]"
    }

    fun boundLogWindow(
        lines: List<String>,
        maxLines: Int = DEFAULT_MAX_LOG_LINES,
        maxCharsPerLine: Int = DEFAULT_MAX_LOG_LINE_CHARS,
    ): List<String> {
        val limit = maxLines.coerceAtLeast(0)
        if (limit == 0 || lines.isEmpty()) return emptyList()
        return lines.takeLast(limit).map { line ->
            sanitizeAndBoundLine(line, maxChars = maxCharsPerLine)
        }
    }

    fun <T> boundTailWindow(
        items: List<T>,
        maxItems: Int,
    ): BoundedListWindow<T> {
        val limit = maxItems.coerceAtLeast(0)
        if (limit == 0 || items.isEmpty()) {
            return BoundedListWindow(
                items = emptyList(),
                totalCount = items.size,
                omittedCount = items.size,
            )
        }
        val visible = if (items.size <= limit) items else items.takeLast(limit)
        return BoundedListWindow(
            items = visible,
            totalCount = items.size,
            omittedCount = (items.size - visible.size).coerceAtLeast(0),
        )
    }

    fun sanitizeAndBoundLiveOutput(
        raw: String,
        maxChars: Int = DEFAULT_MAX_LIVE_OUTPUT_CHARS,
    ): String {
        val safeMax = maxChars.coerceAtLeast(16)
        val sanitized = SecretSanitizer.sanitize(raw)
        if (sanitized.length <= safeMax) return sanitized
        return "[… older output trimmed to preserve memory …]\n" + sanitized.takeLast(safeMax)
    }

    fun boundCodeLines(
        code: String,
        maxDisplayLines: Int = DEFAULT_MAX_CODE_DISPLAY_LINES,
    ): BoundedCodeSnapshot {
        val limit = maxDisplayLines.coerceAtLeast(1)
        val allLines = code.split('\n')
        return if (allLines.size > limit) {
            BoundedCodeSnapshot(
                lines = allLines.take(limit),
                totalLines = allLines.size,
                wasTruncated = true,
            )
        } else {
            BoundedCodeSnapshot(
                lines = allLines,
                totalLines = allLines.size,
                wasTruncated = false,
            )
        }
    }

    fun prepareWebPreviewHtml(
        rawHtml: String,
        baseDirUrl: String,
        maxChars: Int = DEFAULT_MAX_PREVIEW_HTML_BYTES,
    ): String {
        val bounded = if (maxChars > 0 && rawHtml.length > maxChars) {
            rawHtml.take(maxChars)
        } else {
            rawHtml
        }
        return when {
            bounded.contains("<base ", ignoreCase = true) -> bounded
            HEAD_TAG_REGEX.containsMatchIn(bounded) ->
                HEAD_TAG_REGEX.replaceFirst(bounded, "<head><base href=\"$baseDirUrl\">")
            else -> "<base href=\"$baseDirUrl\">$bounded"
        }
    }

    fun computeThumbnailSampleSize(
        width: Int,
        height: Int,
        maxDimensionPx: Int,
    ): Int {
        if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return 1
        var sample = 1
        while ((width / sample) > maxDimensionPx || (height / sample) > maxDimensionPx) {
            sample *= 2
        }
        return sample
    }

    fun formatHealthBadgeLabel(
        state: AgentHealthState,
        consecutiveFailures: Int,
    ): String {
        val base = when (state) {
            AgentHealthState.RECOVERING -> "Recovering"
            AgentHealthState.RATE_LIMITED -> "Rate Limited"
            AgentHealthState.TIMEOUT -> "Timed Out"
            AgentHealthState.SUSPECTED_STALL -> "Stalled"
            AgentHealthState.PROVIDER_ERROR -> "Provider Error"
            AgentHealthState.UNAVAILABLE -> "Unavailable"
            AgentHealthState.HEALTHY -> "Healthy"
            AgentHealthState.BUSY -> "Busy"
            AgentHealthState.IDLE -> "Idle"
            AgentHealthState.DISABLED -> "Disabled"
        }
        val isDegraded = state in setOf(
            AgentHealthState.RECOVERING,
            AgentHealthState.RATE_LIMITED,
            AgentHealthState.TIMEOUT,
            AgentHealthState.SUSPECTED_STALL,
            AgentHealthState.PROVIDER_ERROR,
            AgentHealthState.UNAVAILABLE,
        )
        return if (isDegraded && consecutiveFailures > 0) {
            "$base ($consecutiveFailures)"
        } else {
            base
        }
    }

    /**
     * Emoji-free, secret-safe single-line label for an agent's instant model-switch verification
     * state, suitable for compact badges on agent cards and detail banners.
     */
    fun formatModelVerificationBadgeLabel(state: ModelVerificationState): String {
        val safeModel = sanitizeForDisplay(state.modelId).trim()
        val safeMsg = sanitizeForDisplay(state.message).trim()
        return when (state.phase) {
            ModelVerificationPhase.IDLE -> ""
            ModelVerificationPhase.CHECKING ->
                if (safeModel.isNotBlank()) "Verifying $safeModel..." else "Verifying model..."
            ModelVerificationPhase.READY ->
                if (safeModel.isNotBlank()) "Ready · Resumed ($safeModel)" else "Ready · Resumed"
            ModelVerificationPhase.UNUSABLE -> {
                val reason = safeMsg.ifBlank { "Model unavailable" }.take(96)
                "Unavailable · $reason"
            }
        }
    }
}
