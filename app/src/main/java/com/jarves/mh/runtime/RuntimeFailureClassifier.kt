package com.jarves.mh.runtime

/**
 * Why a runtime session failed, which decides whether retrying can help.
 *
 * Key rotation used to fire for any failure whose message contained "quota", "rate limit" or
 * "429", so a transient throttle re-ran the whole CLI boot and re-sent the full prompt under the
 * next key. Only [AUTH] is a key problem; the other kinds are retried against the same key.
 */
enum class RuntimeFailureKind {
    /** The credential itself is rejected: rotating to another saved key can help. */
    AUTH,

    /** The provider throttled or the account hit a quota: retry later on the same key. */
    RATE_LIMIT,

    /** Network, timeout or 5xx: retry on the same key with backoff. */
    TRANSIENT,

    /** Anything else: no automatic retry, the failure is surfaced. */
    FATAL,
}

object RuntimeFailureClassifier {

    /** Attempts allowed per failure kind, including the first try. */
    fun maxAttempts(kind: RuntimeFailureKind): Int = when (kind) {
        RuntimeFailureKind.AUTH -> 3
        RuntimeFailureKind.RATE_LIMIT -> 3
        RuntimeFailureKind.TRANSIENT -> 2
        RuntimeFailureKind.FATAL -> 1
    }

    /** Exponential backoff with a cap, so a retry storm cannot hammer the provider. */
    fun backoffMillis(attempt: Int): Long {
        val bounded = attempt.coerceIn(0, 6)
        val base = 750L shl bounded
        return base.coerceAtMost(30_000L)
    }

    fun classify(reason: String): RuntimeFailureKind {
        val value = reason.lowercase()
        if (value.isBlank()) return RuntimeFailureKind.FATAL
        // Checked before AUTH on purpose: "session expired" contains "expired", but the key is
        // fine. The bridge has already dropped the stale session, so a retry starts a fresh one.
        if (SESSION_MARKERS.any { it in value }) return RuntimeFailureKind.TRANSIENT
        if (AUTH_MARKERS.any { it in value }) return RuntimeFailureKind.AUTH
        if (THROTTLE_MARKERS.any { it in value }) return RuntimeFailureKind.RATE_LIMIT
        if (TRANSIENT_MARKERS.any { it in value }) return RuntimeFailureKind.TRANSIENT
        return RuntimeFailureKind.FATAL
    }

    /** True when the failure is worth another attempt at all. */
    fun isRetryable(reason: String): Boolean = classify(reason) != RuntimeFailureKind.FATAL

    private val SESSION_MARKERS = listOf(
        "session expired",
        "session not found",
        "no conversation found",
        "conversation not found",
        "invalid session",
        "resume failed",
    )

    private val AUTH_MARKERS = listOf(
        "api key",
        "authentication",
        "unauthorized",
        "invalid key",
        "user not found",
        "http 401",
        "http 403",
        "expired",
    )

    private val THROTTLE_MARKERS = listOf(
        "rate limit",
        "rate_limit",
        "http 429",
        "quota",
        "too many requests",
        "overloaded",
    )

    private val TRANSIENT_MARKERS = listOf(
        "timeout",
        "timed out",
        "connection",
        "network",
        "econn",
        "socket",
        "http 500",
        "http 502",
        "http 503",
        "http 504",
        "temporarily unavailable",
    )
}
