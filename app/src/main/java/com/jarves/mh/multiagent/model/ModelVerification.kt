package com.jarves.mh.multiagent.model

/**
 * Domain models for the "instant model switch" flow.
 *
 * Owner requirement: after the user changes the model of an AI agent and taps save, the agent must
 * be verified immediately and, when the new model is usable, continue working right away instead of
 * waiting for a quota reset or a manual resume.
 *
 * These types are intentionally pure (no Android / no coroutines) so the decision logic below can be
 * unit-tested without a device.
 */
enum class ModelVerificationPhase {
    /** No verification has run for this agent slot yet. */
    IDLE,

    /** The probe is in flight — the UI should show a short "checking" state. */
    CHECKING,

    /** The new model answered: the agent was resumed and can run its next turn immediately. */
    READY,

    /** The new model could not be used; the agent stays paused and the reason is surfaced. */
    UNUSABLE,
}

/** Immutable snapshot of the last model-switch verification for a single agent slot. */
data class ModelVerificationState(
    val phase: ModelVerificationPhase = ModelVerificationPhase.IDLE,
    val modelId: String = "",
    val message: String = "",
) {
    val isInProgress: Boolean get() = phase == ModelVerificationPhase.CHECKING
    val isUsable: Boolean get() = phase == ModelVerificationPhase.READY
    val isTerminal: Boolean get() = phase == ModelVerificationPhase.READY || phase == ModelVerificationPhase.UNUSABLE
}

/**
 * Pure decision logic for a model switch. Kept separate from [com.jarves.mh.runtime.TeamAgentRunner]
 * so the exact branching (ready vs. unusable, message fallbacks, blank model ids) is testable.
 */
object ModelSwitchVerification {

    const val MESSAGE_MODEL_UNAVAILABLE: String = "Model unavailable"
    const val MESSAGE_MODEL_READY: String = "Model ready — agent resumed"

    /**
     * Returns true when either the provider id or model id changed between [previous] and [updated]
     * (ignoring leading/trailing whitespace).
     */
    fun didModelOrProviderChange(previous: AgentConfig, updated: AgentConfig): Boolean =
        previous.providerId.trim() != updated.providerId.trim() ||
            previous.modelId.trim() != updated.modelId.trim()

    /**
     * Human-readable model label for an agent config: the selected model, otherwise the provider id,
     * otherwise the slot name. Never blank so UI labels stay readable.
     */
    fun modelLabel(config: AgentConfig): String =
        config.modelId.trim()
            .ifBlank { config.providerId.trim() }
            .ifBlank { config.slot.defaultName }

    /** The "checking" snapshot published while the probe runs. */
    fun checking(modelId: String): ModelVerificationState = ModelVerificationState(
        phase = ModelVerificationPhase.CHECKING,
        modelId = modelId.trim(),
        message = "Checking " + modelId.trim().ifBlank { "model" } + " ...",
    )

    /**
     * Resolves a finished probe into a terminal state.
     *
     * @param modelId label of the model that was probed.
     * @param probeSucceeded whether the new model is usable.
     * @param probeMessage raw message from the connection test / CLI check (may be blank).
     */
    fun resolve(
        modelId: String,
        probeSucceeded: Boolean,
        probeMessage: String,
    ): ModelVerificationState {
        val label = modelId.trim()
        val detail = probeMessage.trim()
        return if (probeSucceeded) {
            ModelVerificationState(
                phase = ModelVerificationPhase.READY,
                modelId = label,
                message = MESSAGE_MODEL_READY,
            )
        } else {
            ModelVerificationState(
                phase = ModelVerificationPhase.UNUSABLE,
                modelId = label,
                message = detail.ifBlank { MESSAGE_MODEL_UNAVAILABLE },
            )
        }
    }
}
