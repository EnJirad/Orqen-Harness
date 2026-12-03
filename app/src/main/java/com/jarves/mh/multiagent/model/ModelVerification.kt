package com.jarves.mh.multiagent.model

import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.engine.StructuredErrorClassifier
import com.jarves.mh.multiagent.persistence.SecretSanitizer
import com.jarves.mh.multiagent.supervisor.AgentHealthRecord
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.ModelConnectionState

/**
 * Domain models for the "instant model switch" and "error-triggered model retest & auto-reconnect"
 * flows.
 *
 * Owner requirements:
 * 1. After the user changes the model of an AI agent and taps save, verify immediately and resume.
 * 2. When a model fails or hits an error, retest that model immediately to distinguish whether the
 *    model itself is broken or the app simply failed to reconnect; if usable, resume immediately
 *    without waiting, and flip all status/banner indicators to green ("connected & healthy").
 *
 * These types are intentionally pure (no Android / no coroutines) so the decision logic below can be
 * unit-tested without a device.
 */
enum class ModelVerificationPhase {
    /** No verification has run for this agent slot yet. */
    IDLE,

    /** The probe is in flight — the UI should show a short "checking" state. */
    CHECKING,

    /** The model answered: the agent is green/connected and can run its next turn immediately. */
    READY,

    /** The model could not be used; the agent stays paused/degraded and the reason is surfaced. */
    UNUSABLE,
}

/** What triggered a model verification probe. */
enum class ModelVerificationTrigger {
    MANUAL_SWITCH,
    ERROR_AUTO_RETEST,
    MANUAL_RETEST,
    PERIODIC_RECOVERY_PROBE,
}

/** Semantic diagnosis produced by probing a model after an error or manual switch. */
enum class ModelProbeDiagnosis {
    NONE,
    RECONNECTED_USABLE,
    APP_RECONNECT_RECOVERED,
    QUOTA_OR_RATE_LIMITED,
    AUTH_REQUIRED,
    INVALID_MODEL,
    PROVIDER_UNREACHABLE,
    MODEL_ERROR,
}

/** Unified green/amber/red status tone for the team & supervisor status banners. */
enum class HealthBannerTone {
    GREEN_HEALTHY,
    AMBER_CHECKING,
    RED_ISSUE,
}

/** Raw probe outcome returned by a provider/CLI probe before classification. */
data class ModelProbeRawResult(
    val isSuccess: Boolean,
    val message: String,
    val latencyMs: Long = 0L,
    val httpStatusCode: Int? = null,
    val errorDetail: String? = null,
)

/** Full outcome of a model recovery probe including classification and immediate-resume flags. */
data class ModelProbeOutcome(
    val agentId: String,
    val providerId: String,
    val modelId: String,
    val verificationState: ModelVerificationState,
    val diagnosis: ModelProbeDiagnosis,
    val classifiedError: ClassifiedError? = null,
    val resumedWorkImmediately: Boolean = false,
    val wokeSleepingWait: Boolean = false,
    val deduplicated: Boolean = false,
)

/** Immutable snapshot of the last model verification / retest for a single agent slot. */
data class ModelVerificationState(
    val phase: ModelVerificationPhase = ModelVerificationPhase.IDLE,
    val modelId: String = "",
    val message: String = "",
    val providerId: String = "",
    val trigger: ModelVerificationTrigger = ModelVerificationTrigger.MANUAL_SWITCH,
    val diagnosis: ModelProbeDiagnosis = ModelProbeDiagnosis.NONE,
    val latencyMs: Long = 0L,
    val checkedAtMs: Long = 0L,
    val resumedImmediately: Boolean = false,
) {
    val isInProgress: Boolean get() = phase == ModelVerificationPhase.CHECKING
    val isUsable: Boolean get() = phase == ModelVerificationPhase.READY
    val isGreenConnected: Boolean get() = phase == ModelVerificationPhase.READY
    val isTerminal: Boolean get() = phase == ModelVerificationPhase.READY || phase == ModelVerificationPhase.UNUSABLE
}

/**
 * Pure decision logic for model switch verification and error-triggered model retesting.
 * Kept separate from [com.jarves.mh.runtime.TeamAgentRunner] so branching and status resolution
 * are exhaustively unit-testable.
 */
object ModelSwitchVerification {

    const val MESSAGE_MODEL_UNAVAILABLE: String = "Model unavailable"
    const val MESSAGE_MODEL_READY: String = "Model ready — agent resumed"
    const val MESSAGE_MODEL_RECONNECTED: String = "Model reconnected — ready to resume immediately"
    const val MESSAGE_APP_RECONNECT_RECOVERED: String = "Model healthy (app reconnected) — resuming immediately"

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

    /** The "checking" snapshot published while a manual model-switch probe runs. */
    fun checking(modelId: String): ModelVerificationState = ModelVerificationState(
        phase = ModelVerificationPhase.CHECKING,
        modelId = modelId.trim(),
        message = "Checking " + modelId.trim().ifBlank { "model" } + " ...",
    )

    /** The "checking" snapshot published while an auto or manual retest probe runs. */
    fun checkingRetest(
        providerId: String,
        modelId: String,
        trigger: ModelVerificationTrigger = ModelVerificationTrigger.ERROR_AUTO_RETEST,
        checkedAtMs: Long = System.currentTimeMillis(),
    ): ModelVerificationState {
        val cleanModel = modelId.trim()
        val label = cleanModel.ifBlank { providerId.trim().ifBlank { "model" } }
        return ModelVerificationState(
            phase = ModelVerificationPhase.CHECKING,
            modelId = cleanModel,
            message = "Testing $label ...",
            providerId = providerId.trim(),
            trigger = trigger,
            diagnosis = ModelProbeDiagnosis.NONE,
            checkedAtMs = checkedAtMs,
            resumedImmediately = false,
        )
    }

    /**
     * Resolves a finished probe into a terminal state (legacy 3-arg helper preserved for compatibility).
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
                diagnosis = ModelProbeDiagnosis.RECONNECTED_USABLE,
            )
        } else {
            ModelVerificationState(
                phase = ModelVerificationPhase.UNUSABLE,
                modelId = label,
                message = detail.ifBlank { MESSAGE_MODEL_UNAVAILABLE },
                diagnosis = ModelProbeDiagnosis.MODEL_ERROR,
            )
        }
    }

    /**
     * Resolves a finished retest probe into both a rich [ModelVerificationState] and an optional
     * [ClassifiedError] (null on success) distinguishing genuine model failures from transient
     * app-level disconnects / idle streams / timeouts.
     */
    fun resolveRetest(
        providerId: String,
        modelId: String,
        probeResult: ModelProbeRawResult,
        trigger: ModelVerificationTrigger,
        previousError: ClassifiedError? = null,
        resumedImmediately: Boolean = false,
        checkedAtMs: Long = System.currentTimeMillis(),
    ): Pair<ModelVerificationState, ClassifiedError?> {
        val cleanProvider = providerId.trim()
        val label = modelId.trim()
        if (probeResult.isSuccess) {
            val isAppReconnect = previousError != null && previousError.category in setOf(
                ExecutionErrorCategory.IDLE_STREAM,
                ExecutionErrorCategory.TIMEOUT,
                ExecutionErrorCategory.CLI_CRASH,
                ExecutionErrorCategory.NETWORK_ERROR,
                ExecutionErrorCategory.UNKNOWN,
            )
            val diagnosis = if (isAppReconnect) {
                ModelProbeDiagnosis.APP_RECONNECT_RECOVERED
            } else {
                ModelProbeDiagnosis.RECONNECTED_USABLE
            }
            val baseMessage = if (isAppReconnect) {
                MESSAGE_APP_RECONNECT_RECOVERED
            } else {
                MESSAGE_MODEL_RECONNECTED
            }
            val msg = if (probeResult.latencyMs > 0L) {
                "$baseMessage (${probeResult.latencyMs}ms)"
            } else {
                baseMessage
            }
            return ModelVerificationState(
                phase = ModelVerificationPhase.READY,
                modelId = label,
                message = msg,
                providerId = cleanProvider,
                trigger = trigger,
                diagnosis = diagnosis,
                latencyMs = probeResult.latencyMs,
                checkedAtMs = checkedAtMs,
                resumedImmediately = resumedImmediately,
            ) to null
        }

        val rawErrorText = probeResult.message.trim()
            .ifBlank { probeResult.errorDetail.orEmpty().trim() }
            .ifBlank { MESSAGE_MODEL_UNAVAILABLE }
        val classified = StructuredErrorClassifier.classify(
            message = rawErrorText,
            httpStatusCode = probeResult.httpStatusCode,
        )
        val diagnosis = when (classified.category) {
            ExecutionErrorCategory.QUOTA_EXHAUSTED,
            ExecutionErrorCategory.RATE_LIMIT -> ModelProbeDiagnosis.QUOTA_OR_RATE_LIMITED
            ExecutionErrorCategory.AUTH_FAILURE -> ModelProbeDiagnosis.AUTH_REQUIRED
            ExecutionErrorCategory.INVALID_MODEL -> ModelProbeDiagnosis.INVALID_MODEL
            ExecutionErrorCategory.NETWORK_ERROR,
            ExecutionErrorCategory.TIMEOUT,
            ExecutionErrorCategory.IDLE_STREAM -> ModelProbeDiagnosis.PROVIDER_UNREACHABLE
            ExecutionErrorCategory.CLI_CRASH,
            ExecutionErrorCategory.PARTIAL_WRITE_CONFLICT,
            ExecutionErrorCategory.UNKNOWN -> ModelProbeDiagnosis.MODEL_ERROR
        }
        val safeDetail = SecretSanitizer.sanitize(probeResult.message.trim().ifBlank { classified.userExplanation })
            .ifBlank { MESSAGE_MODEL_UNAVAILABLE }
        return ModelVerificationState(
            phase = ModelVerificationPhase.UNUSABLE,
            modelId = label,
            message = safeDetail,
            providerId = cleanProvider,
            trigger = trigger,
            diagnosis = diagnosis,
            latencyMs = probeResult.latencyMs,
            checkedAtMs = checkedAtMs,
            resumedImmediately = false,
        ) to classified
    }
}

/**
 * Aggregated team model health snapshot used by UI & ViewModels so green/amber/red status banners
 * never stick on stale error messages once a model passes verification or resumes working.
 */
data class TeamModelHealthSummary(
    val tone: HealthBannerTone,
    val headline: String,
    val detail: String? = null,
    val shouldClearStaleErrorBanner: Boolean = false,
    val reconnectedAgentIds: List<String> = emptyList(),
    val checkingAgentIds: List<String> = emptyList(),
    val failingAgentIds: List<String> = emptyList(),
)

/**
 * Pure reconciler that converts per-agent [ModelVerificationState], [AgentHealthRecord], and
 * [AgentState] into an authoritative [TeamModelHealthSummary] and reconciled [AgentState].
 */
object ModelHealthStatusResolver {

    private val DEGRADED_HEALTH_STATES = setOf(
        AgentHealthState.PROVIDER_ERROR,
        AgentHealthState.RATE_LIMITED,
        AgentHealthState.TIMEOUT,
        AgentHealthState.UNAVAILABLE,
    )

    fun reconcileAgentAfterSuccessfulProbe(
        agent: AgentState,
        modelLabel: String = ModelSwitchVerification.modelLabel(agent.config),
        isThai: Boolean = true,
    ): AgentState {
        val cleanModel = modelLabel.ifBlank { ModelSwitchVerification.modelLabel(agent.config) }
        val readyAction = if (isThai) {
            "เชื่อมต่อโมเดล $cleanModel สำเร็จ — พร้อมทำงานต่อทันที"
        } else {
            "Connected to $cleanModel — ready to run"
        }
        val nextActivity = if (!agent.isWorking &&
            (agent.activityState.activity == ActivityType.ERROR || agent.activityState.activity == ActivityType.PAUSED)
        ) {
            ActivityType.WAITING
        } else {
            agent.activityState.activity
        }
        return agent.copy(
            lifecycleState = if (agent.isWorking) agent.lifecycleState else AgentLifecycleState.IDLE,
            isPaused = false,
            activityState = agent.activityState.copy(
                activity = nextActivity,
                lastAction = readyAction,
                startedAtElapsedMs = if (agent.isWorking) agent.activityState.startedAtElapsedMs else 0L,
                errorDetail = null,
            ),
        )
    }

    fun resolveTeamHealth(
        agents: List<AgentState>,
        verificationStates: Map<String, ModelVerificationState>,
        healthRecords: Map<String, AgentHealthRecord> = emptyMap(),
        previousBannerError: String? = null,
        isThai: Boolean = true,
    ): TeamModelHealthSummary {
        val enabledAgents = agents.filter { it.config.isEnabled }
        val checkingIds = mutableListOf<String>()
        val checkingNames = mutableListOf<String>()
        val reconnectedIds = mutableListOf<String>()
        val reconnectedNames = mutableListOf<String>()
        val failingIds = mutableListOf<String>()
        val failingDetails = mutableListOf<String>()

        for (agent in enabledAgents) {
            val slotId = agent.config.slot.id
            val ver = verificationStates[slotId]
            val health = healthRecords[slotId]
            when {
                ver?.phase == ModelVerificationPhase.CHECKING -> {
                    checkingIds.add(slotId)
                    checkingNames.add(agent.config.name)
                }
                ver?.phase == ModelVerificationPhase.UNUSABLE -> {
                    failingIds.add(slotId)
                    val msg = SecretSanitizer.sanitize(ver.message).ifBlank { ModelSwitchVerification.MESSAGE_MODEL_UNAVAILABLE }
                    failingDetails.add("${agent.config.name} (${ver.modelId.ifBlank { agent.config.modelId }}): $msg")
                }
                ver?.phase == ModelVerificationPhase.READY -> {
                    reconnectedIds.add(slotId)
                    reconnectedNames.add(agent.config.name)
                }
                agent.activityState.activity == ActivityType.ERROR ||
                    health?.healthState in DEGRADED_HEALTH_STATES ||
                    health?.connectionState == ModelConnectionState.DISCONNECTED -> {
                    failingIds.add(slotId)
                    val rawReason = agent.activityState.errorDetail
                        ?: health?.recentProviderErrors?.lastOrNull()
                        ?: health?.healthState?.name
                        ?: "Model issue"
                    failingDetails.add("${agent.config.name}: ${SecretSanitizer.sanitize(rawReason)}")
                }
            }
        }

        if (checkingIds.isNotEmpty()) {
            val headline = if (isThai) {
                "กำลังทดสอบการเชื่อมต่อโมเดล (${checkingNames.joinToString(", ")})..."
            } else {
                "Testing model connection (${checkingNames.joinToString(", ")})..."
            }
            return TeamModelHealthSummary(
                tone = HealthBannerTone.AMBER_CHECKING,
                headline = headline,
                detail = null,
                shouldClearStaleErrorBanner = false,
                reconnectedAgentIds = reconnectedIds,
                checkingAgentIds = checkingIds,
                failingAgentIds = failingIds,
            )
        }

        if (failingIds.isNotEmpty()) {
            val headline = if (isThai) {
                "พบปัญหาโมเดล (${failingIds.size} ตัว) · แตะเพื่อทดสอบใหม่"
            } else {
                "Model issue (${failingIds.size} agent(s)) · Tap to retest"
            }
            return TeamModelHealthSummary(
                tone = HealthBannerTone.RED_ISSUE,
                headline = headline,
                detail = failingDetails.joinToString("\n"),
                shouldClearStaleErrorBanner = false,
                reconnectedAgentIds = reconnectedIds,
                checkingAgentIds = emptyList(),
                failingAgentIds = failingIds,
            )
        }

        if (reconnectedIds.isNotEmpty()) {
            val headline = if (isThai) {
                "ต่อโมเดลสำเร็จ (${reconnectedNames.joinToString(", ")}) · พร้อมทำงานต่อ"
            } else {
                "Model connected (${reconnectedNames.joinToString(", ")}) · Ready to resume"
            }
            return TeamModelHealthSummary(
                tone = HealthBannerTone.GREEN_HEALTHY,
                headline = headline,
                detail = null,
                shouldClearStaleErrorBanner = true,
                reconnectedAgentIds = reconnectedIds,
                checkingAgentIds = emptyList(),
                failingAgentIds = emptyList(),
            )
        }

        val headline = if (isThai) {
            "โมเดลทั้งหมดเชื่อมต่อปกติ (${enabledAgents.size}/${agents.size} AI)"
        } else {
            "All models connected (${enabledAgents.size}/${agents.size} AI)"
        }
        return TeamModelHealthSummary(
            tone = HealthBannerTone.GREEN_HEALTHY,
            headline = headline,
            detail = null,
            shouldClearStaleErrorBanner = !previousBannerError.isNullOrBlank(),
            reconnectedAgentIds = emptyList(),
            checkingAgentIds = emptyList(),
            failingAgentIds = emptyList(),
        )
    }
}
