package com.jarves.mh.runtime

import com.jarves.mh.provider.core.ApiProtocol

/**
 * One capability policy for every ORQEN agent.
 *
 * Before this existed, each execution path carried its own hard-coded numbers, and they had drifted
 * apart in ways nothing justified:
 *
 * | path                              | turn budget            |
 * |-----------------------------------|------------------------|
 * | Claude Code CLI (`--max-turns`)    | 25                     |
 * | API team agent (`runApiProvider`)  | 18                     |
 * | `AgenticToolLoop` default          | 10, then clamped to 20 |
 *
 * The result was that "the same agent" behaved differently depending on which provider it happened
 * to be bound to — a team agent on an API provider silently gave up after 18 turns where the same
 * agent on a CLI would have kept working. Capability must not depend on the transport.
 *
 * Everything an agent is allowed to do and everything it can spend is defined here, so equality is
 * a property of the code rather than of which call site happened to run.
 */
object CoreAgentPolicy {

    /**
     * Turns a single agent may take to finish one step. Applies to CLI and API providers alike.
     * Generous enough for full discover -> plan -> edit -> test -> self-correct -> report cycles.
     */
    const val MAX_TURNS: Int = 32

    /** Absolute clamp, so a misconfigured caller cannot ask for an unbounded loop. */
    const val MAX_TURNS_HARD_CAP: Int = 48

    /**
     * Ceiling for ONE model request, not for the whole task.
     *
     * The loop used to be wrapped in a single 30-minute `withTimeout`, which killed work that was
     * progressing normally through many short turns. A stalled request is the thing worth timing
     * out; productive turns are bounded by [MAX_TURNS] instead.
     */
    const val PER_TURN_TIMEOUT_MS: Long = 10 * 60_000L

    /**
     * Safety ceiling for a whole step. Checked *between* turns so a working agent is never cut off
     * mid-turn; when it trips, the result is reported as incomplete rather than as success.
     */
    const val STEP_BUDGET_MS: Long = 90 * 60_000L

    /** How much of one tool result an agent sees. Preserves full files and compiler error tails. */
    const val MAX_TOOL_RESULT_CHARS: Int = 16_000

    /**
     * Message window kept for context. Tool calls and their results are single units; pruning is
     * done at turn boundaries so a `tool` message can never be orphaned from its `assistant`
     * tool-call message (providers reject that pairing).
     */
    const val MAX_CONTEXT_MESSAGES: Int = 24

    /** Parallel tool calls executed per turn (enables parallel file reads, searches, and edits). */
    const val MAX_TOOL_CALLS_PER_TURN: Int = 8

    /**
     * Unified 6-phase Antigravity-grade engineering execution protocol injected into every ORQEN
     * agent (API, CLI, and Parallel Swarm) so every agent works with the same discipline:
     * Discover -> Plan -> Surgical Edit -> Test & Verify -> Self-Correct -> Concise Summary.
     */
    fun antigravityExecutionProtocol(
        readOnly: Boolean = false,
        githubOnlyCi: Boolean = BuildModePolicy.githubOnly,
    ): String {
        if (readOnly) {
            return """
                [ENGINEERING PROTOCOL — DISCOVERY & ANALYSIS]
                1. DISCOVER FIRST: Never guess file paths, symbols, or behavior. Batch read-only calls (`list_dir`, `search_files`, `read_file`) in parallel to verify facts directly from the codebase.
                2. BE PRECISE & HONEST: Cite exact file paths and symbols you actually observed. Never claim to have modified files in read-only/chat mode.
                3. CONCISE REPORT: Present findings, root causes, and a concrete step-by-step plan clearly and concisely in the user's language.
            """.trimIndent()
        }
        val verifyStep = if (githubOnlyCi) {
            "4. VERIFY VIA GITHUB ACTIONS: Add/update focused unit tests for new behavior, then commit and push to GitHub so GitHub Actions runs ALL tests and APK builds remotely (never run local `gradle`/`./gradlew` on this device)."
        } else {
            "4. VERIFY WITH REAL EXECUTION: Add/update focused unit tests for new behavior and run the fastest targeted verification command (e.g., unit tests or compile check). Never claim a fix works without real execution evidence."
        }
        return """
            [ANTIGRAVITY-GRADE ENGINEERING PROTOCOL — FOLLOW EVERY PHASE]
            1. DISCOVER BEFORE EDITING: Never assume file paths, function signatures, or parameter names. First batch read-only tool calls (`list_dir`, `search_files`, `read_file`) in parallel to inspect existing code and call sites.
            2. PLAN SURGICALLY: Break the request into minimal, ordered steps targeting only the exact files required. Preserve existing architecture, conventions, and unrelated features.
            3. SURGICAL EDITS: Prefer `edit_file` with exact target blocks over rewriting whole files; batch independent file edits in parallel. Keep code clean, idiomatic, and null-safe.
            $verifyStep
            5. SELF-CORRECT ON ERRORS: If compilation or any test fails, read the exact `file:line` error, inspect the real declaration with `read_file`/`search_files`, fix the root cause surgically, and re-verify until exit code 0. Never stop on the first compiler error and never fake a pass.
            6. CONCISE EVIDENCE-BACKED SUMMARY: Finish with a clear, structured summary in the user's language covering: (a) what was changed grouped by feature with exact file paths, (b) real verification/test results, and (c) git/CI status if pushed.
        """.trimIndent()
    }

    fun turns(requested: Int = MAX_TURNS): Int = requested.coerceIn(1, MAX_TURNS_HARD_CAP)

    /**
     * Whether this provider can execute native function calling.
     *
     * When it cannot, the loop falls back to the text protocol so no provider loses the ability to
     * act — the fallback is a compatibility path, not a second-class citizen.
     */
    fun supportsNativeTools(protocol: ApiProtocol): Boolean = when (protocol) {
        ApiProtocol.OPENAI_CHAT,
        ApiProtocol.ANTHROPIC_MESSAGES,
        ApiProtocol.GEMINI_DEV_API,
        -> true
        ApiProtocol.ANTIGRAVITY_OAUTH -> false
    }

    /**
     * Stable per-agent conversation identity for session-routed providers.
     *
     * Keyed on the agent *and* the project: keying on the provider alone (the old behaviour) made
     * every agent in every project share one remote session, which is exactly the cross-project
     * context mixing the isolation policy forbids.
     */
    fun sessionIdFor(agentId: String, projectSlug: String): String {
        val agent = agentId.trim().ifBlank { "agent" }.replace(Regex("[^A-Za-z0-9_.-]"), "-").take(40)
        val project = projectSlug.trim().ifBlank { "project" }.replace(Regex("[^A-Za-z0-9_.-]"), "-").take(40)
        return "orqen-$project-$agent"
    }
}
