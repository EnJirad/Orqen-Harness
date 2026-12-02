package com.jarves.mh.multiagent.engine

/**
 * SIVE Phase 1.4 — bounded retry controller.
 *
 * Why this exists: the old pipeline retried anything that failed, without classifying the failure
 * first. A deterministic failure (a genuine compile error, a rejected review) was retried until the
 * step budget ran out, and a transient one could be retried forever by different call sites that
 * each kept their own counter.
 *
 * Rules enforced here:
 *  - Only failures that can actually change on a retry are retried. Transient infrastructure
 *    failures and timeouts qualify; deterministic failures do not, unless the inputs genuinely
 *    changed since the previous attempt.
 *  - Retries are bounded by an explicit attempt limit. When the limit is reached the controller
 *    escalates instead of silently starting another round.
 *  - Backoff is exponential with jitter, so several agents failing together do not retry in
 *    lockstep.
 *  - The original failure reason is preserved in every decision, so an escalation always carries
 *    the real cause rather than "retries exhausted".
 *
 * This file has no Android imports: it is pure logic and is executed on a plain JVM by
 * `scripts/run-sive-unit-tests.sh`.
 */

/** How a failure should be treated when deciding whether another attempt can help. */
enum class FailureKind {
    /** Infrastructure hiccup (connection reset, 429/502/503, temporary file lock). A retry may succeed. */
    TRANSIENT,

    /** Same input will produce the same failure (compile error, assertion failure, rejected review). */
    DETERMINISTIC,

    /** The attempt exceeded its budget. The work may still have been progressing, so a retry is allowed. */
    TIMEOUT,

    /** Explicitly cancelled. Never retried automatically. */
    CANCELLED,

    /** Not enough information to classify. Retried once, then escalated. */
    UNKNOWN,
    ;

    /** Only these categories may be retried without the inputs changing. */
    val isRetryable: Boolean
        get() = this == TRANSIENT || this == TIMEOUT || this == UNKNOWN
}

/** Retry limits for one operation class. Bounds are explicit, never implied. */
data class RetryPolicy(
    /** Total attempts including the first one. 3 means at most 2 retries. */
    val maxAttempts: Int = 3,
    val baseDelayMs: Long = 2_000L,
    val maxDelayMs: Long = 120_000L,
    val backoffMultiplier: Double = 2.0,
    /** Randomisation applied to the computed delay, as a fraction of it. */
    val jitterFraction: Double = 0.25,
)

/** The outcome of asking "may this failure be retried?". */
data class RetryDecision(
    val shouldRetry: Boolean,
    /** 1-based number of the attempt that just failed. */
    val failedAttempt: Int,
    /** Delay before the next attempt. 0 when no retry will happen. */
    val nextDelayMs: Long,
    /** True when the caller must stop retrying and escalate to the Supervisor. */
    val escalate: Boolean,
    /** Always carries the real failure cause, never just "retries exhausted". */
    val reason: String,
    val failureKind: FailureKind,
)

object RetryController {
    private val TRANSIENT_SIGNATURES = listOf(
        Regex("""(?i)\b(connection\s+(reset|refused|aborted)|broken\s+pipe|socket\s+timeout)\b"""),
        Regex("""(?i)\b(rate\s*limit|too\s+many\s+requests|429)\b"""),
        Regex("""(?i)\b(5\d\d)\b"""),
        Regex("""(?i)\b(temporar(y|ily)\s+(unavailable|failure)|try\s+again)\b"""),
        Regex("""(?i)\b(timeout|timed\s+out)\b"""),
        Regex("""(?i)\b(resource\s+busy|file\s+lock|locked\s+by\s+another\s+process|EAGAIN)\b"""),
        Regex("""(?i)\b(dns|name\s+resolution|no\s+route\s+to\s+host)\b"""),
        Regex("""(?i)\b(out\s+of\s+memory|heap\s+space|unable\s+to\s+start\s+daemon)\b"""),
    )

    private val DETERMINISTIC_SIGNATURES = listOf(
        Regex("""(?i)\b(compilation\s+error|unresolved\s+reference|syntax\s+error|type\s+mismatch)\b"""),
        Regex("""(?i)\b(assertion(?:error)?|expected:<.+>\s+but\s+was:<.+>)\b"""),
        Regex("""(?i)\b(no\s+tests\s+found|task\s+'.+'\s+not\s+found)\b"""),
        Regex("""(?i)\b(permission\s+denied|unauthorized|forbidden|401|403)\b"""),
        Regex("""(?i)\b(REVIEW_REJECTED|CHANGES_REQUESTED)\b"""),
    )

    /**
     * Classifies a failure from its message, exit code and timeout flag.
     *
     * Explicit signals win over text: a timeout flag or a cancellation is never re-read as
     * "transient" because the log happened to contain the word "timeout".
     */
    fun classify(
        message: String?,
        exitCode: Int? = null,
        timedOut: Boolean = false,
        cancelled: Boolean = false,
    ): FailureKind {
        if (cancelled) return FailureKind.CANCELLED
        if (timedOut) return FailureKind.TIMEOUT
        val text = message?.trim().orEmpty()
        if (text.isEmpty()) return FailureKind.UNKNOWN

        // A deterministic signature always wins: retrying a compile error burns an entire budget.
        if (DETERMINISTIC_SIGNATURES.any { it.containsMatchIn(text) }) return FailureKind.DETERMINISTIC
        if (TRANSIENT_SIGNATURES.any { it.containsMatchIn(text) }) return FailureKind.TRANSIENT
        if (exitCode != null && exitCode != 0) return FailureKind.DETERMINISTIC
        return FailureKind.UNKNOWN
    }

    /**
     * Decides whether another attempt is allowed.
     *
     * @param failedAttempt 1-based number of the attempt that just failed.
     * @param inputChanged true when the caller actually modified the inputs (source, prompt,
     *   configuration) since the previous attempt. This is the only way a deterministic failure
     *   becomes retryable.
     */
    fun decide(
        kind: FailureKind,
        failedAttempt: Int,
        policy: RetryPolicy = RetryPolicy(),
        inputChanged: Boolean = false,
        cause: String? = null,
        jitter: (Double) -> Double = { it -> Math.random() * 2.0 * it - it },
    ): RetryDecision {
        val attempt = failedAttempt.coerceAtLeast(1)
        val causeText = cause?.trim()?.takeIf { it.isNotEmpty() }

        fun stop(escalate: Boolean, why: String, failureKind: FailureKind = kind): RetryDecision =
            RetryDecision(
                shouldRetry = false,
                failedAttempt = attempt,
                nextDelayMs = 0L,
                escalate = escalate,
                reason = if (causeText != null) "$why Cause: $causeText" else why,
                failureKind = failureKind,
            )

        if (kind == FailureKind.CANCELLED) {
            return stop(escalate = false, why = "Operation was cancelled; automatic retry is disabled.")
        }

        val retryable = kind.isRetryable || inputChanged
        if (!retryable) {
            return stop(
                escalate = true,
                why = "Deterministic failure; retrying the same inputs cannot succeed. Escalating to the Supervisor.",
            )
        }

        val maxAttempts = policy.maxAttempts.coerceAtLeast(1)
        if (attempt >= maxAttempts) {
            return stop(
                escalate = true,
                why = "Retry limit reached ($attempt/$maxAttempts attempts used). Escalating to the Supervisor.",
            )
        }

        return RetryDecision(
            shouldRetry = true,
            failedAttempt = attempt,
            nextDelayMs = backoffDelayMs(attempt, policy, jitter),
            escalate = false,
            reason = buildString {
                append("Attempt $attempt/$maxAttempts failed (${kind.name.lowercase()}); retrying. ")
                if (inputChanged) append("Inputs changed since the previous attempt. ")
                if (causeText != null) append("Cause: $causeText")
            }.trim(),
            failureKind = kind,
        )
    }

    /**
     * Exponential backoff for the delay *after* [failedAttempt], clamped to the policy maximum and
     * then jittered. Jitter never produces a negative delay.
     */
    fun backoffDelayMs(
        failedAttempt: Int,
        policy: RetryPolicy = RetryPolicy(),
        jitter: (Double) -> Double = { it -> Math.random() * 2.0 * it - it },
    ): Long {
        val attempt = failedAttempt.coerceAtLeast(1)
        val exponential = policy.baseDelayMs.toDouble() *
            Math.pow(policy.backoffMultiplier, (attempt - 1).toDouble())
        val clamped = exponential.coerceAtMost(policy.maxDelayMs.toDouble())
        val jittered = clamped * (1.0 + jitter(policy.jitterFraction))
        return jittered.toLong().coerceIn(0L, policy.maxDelayMs)
    }
}

/**
 * Prevents two call sites from retrying the same operation at the same time.
 *
 * Keyed by operation identity (workspace + task + step + command). A caller that cannot claim the
 * key must not start a second concurrent retry; it should observe the existing one instead.
 */
class RetryGate {
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun tryClaim(key: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val previous = inFlight.putIfAbsent(key, nowMillis)
        if (previous == null) return true
        // A claim older than [staleAfterMillis] is treated as leaked rather than permanently held.
        // Use atomic compare-and-replace so two concurrent threads cannot both claim the same expired slot.
        if (nowMillis - previous > staleAfterMillis) {
            return inFlight.replace(key, previous, nowMillis)
        }
        return false
    }

    fun release(key: String) {
        inFlight.remove(key)
    }

    fun isClaimed(key: String): Boolean = inFlight.containsKey(key)

    fun clear() = inFlight.clear()

    companion object {
        const val staleAfterMillis: Long = 45 * 60 * 1000L
    }
}
