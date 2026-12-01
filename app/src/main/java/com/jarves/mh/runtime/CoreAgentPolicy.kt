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
     */
    const val MAX_TURNS: Int = 24

    /** Absolute clamp, so a misconfigured caller cannot ask for an unbounded loop. */
    const val MAX_TURNS_HARD_CAP: Int = 40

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

    /** How much of one tool result an agent sees. Keeps the tail, where build errors live. */
    const val MAX_TOOL_RESULT_CHARS: Int = 8_000

    /**
     * Message window kept for context. Tool calls and their results are single units; pruning is
     * done at turn boundaries so a `tool` message can never be orphaned from its `assistant`
     * tool-call message (providers reject that pairing).
     */
    const val MAX_CONTEXT_MESSAGES: Int = 8

    /** Parallel tool calls executed per turn. */
    const val MAX_TOOL_CALLS_PER_TURN: Int = 6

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
