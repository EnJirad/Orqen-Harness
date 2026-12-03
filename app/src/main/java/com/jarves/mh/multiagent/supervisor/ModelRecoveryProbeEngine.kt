package com.jarves.mh.multiagent.supervisor

import com.jarves.mh.multiagent.engine.ClassifiedError
import com.jarves.mh.multiagent.engine.ExecutionErrorCategory
import com.jarves.mh.multiagent.model.ModelProbeDiagnosis
import com.jarves.mh.multiagent.model.ModelProbeOutcome
import com.jarves.mh.multiagent.model.ModelProbeRawResult
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.model.ModelVerificationTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Pluggable executor that probes whether a specific (providerId, modelId) pair is currently usable.
 */
fun interface ModelProbeExecutor {
    suspend fun probe(providerId: String, modelId: String, agentId: String?): ModelProbeRawResult
}

/**
 * Bounded configuration for error-triggered and periodic model recovery probing.
 */
data class ModelRecoveryProbeConfig(
    val autoProbeOnError: Boolean = true,
    val probeTimeoutMs: Long = 15_000L,
    val maxAutoProbesPerStep: Int = 2,
    val minAutoProbeIntervalMs: Long = 5_000L,
    val periodicWaitProbeIntervalMs: Long = 30_000L,
    val probeOnAuthFailure: Boolean = false,
)

/**
 * Pure, bounded recovery-probe engine that retests failing models to distinguish genuine model
 * failures from transient app-side disconnects, deduplicates concurrent probes for the same
 * (agentId, providerId, modelId), and publishes authoritative [ModelVerificationState] snapshots.
 */
class ModelRecoveryProbeEngine(
    private val probeExecutor: ModelProbeExecutor? = null,
    val config: ModelRecoveryProbeConfig = ModelRecoveryProbeConfig(),
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val _verificationStates = MutableStateFlow<Map<String, ModelVerificationState>>(emptyMap())
    val verificationStates: StateFlow<Map<String, ModelVerificationState>> = _verificationStates.asStateFlow()

    private val inFlightProbes = ConcurrentHashMap<String, CompletableDeferred<ModelProbeOutcome>>()
    private val autoProbeCountPerStep = ConcurrentHashMap<String, Int>()
    private val lastProbeAtMsByModel = ConcurrentHashMap<String, Long>()

    fun hasExecutor(): Boolean = probeExecutor != null

    fun stateFor(agentId: String): ModelVerificationState =
        _verificationStates.value[agentId] ?: ModelVerificationState()

    fun shouldAutoProbeForError(
        stepId: String,
        agentId: String,
        providerId: String,
        modelId: String,
        error: ClassifiedError,
        nowMs: Long = nowProvider(),
    ): Boolean {
        if (probeExecutor == null || !config.autoProbeOnError) return false
        if (error.category == ExecutionErrorCategory.INVALID_MODEL) return false
        if (error.category == ExecutionErrorCategory.AUTH_FAILURE && !config.probeOnAuthFailure) return false
        if ((autoProbeCountPerStep[stepId] ?: 0) >= config.maxAutoProbesPerStep) return false
        val key = "${providerId.trim()}:${modelId.trim()}"
        val lastAt = lastProbeAtMsByModel[key]
        if (lastAt != null && (nowMs - lastAt) < config.minAutoProbeIntervalMs) return false
        return true
    }

    fun shouldRunPeriodicWaitProbe(
        providerId: String,
        modelId: String,
        nowMs: Long = nowProvider(),
    ): Boolean {
        if (probeExecutor == null || config.periodicWaitProbeIntervalMs <= 0L) return false
        val key = "${providerId.trim()}:${modelId.trim()}"
        val lastAt = lastProbeAtMsByModel[key] ?: return true
        return (nowMs - lastAt) >= config.periodicWaitProbeIntervalMs
    }

    suspend fun probeModel(
        agentId: String,
        providerId: String,
        modelId: String,
        trigger: ModelVerificationTrigger,
        previousError: ClassifiedError? = null,
        stepId: String? = null,
        onStatePublished: ((ModelVerificationState) -> Unit)? = null,
    ): ModelProbeOutcome {
        val cleanProvider = providerId.trim()
        val cleanModel = modelId.trim()
        val executor = probeExecutor
        if (executor == null) {
            val raw = ModelProbeRawResult(
                isSuccess = false,
                message = "No model probe executor configured",
            )
            val (state, classified) = ModelSwitchVerification.resolveRetest(
                providerId = cleanProvider,
                modelId = cleanModel,
                probeResult = raw,
                trigger = trigger,
                previousError = previousError,
                resumedImmediately = false,
                checkedAtMs = nowProvider(),
            )
            publishState(agentId, state, onStatePublished)
            return ModelProbeOutcome(
                agentId = agentId,
                providerId = cleanProvider,
                modelId = cleanModel,
                verificationState = state,
                diagnosis = state.diagnosis,
                classifiedError = classified,
                resumedWorkImmediately = false,
                wokeSleepingWait = false,
                deduplicated = false,
            )
        }

        val inflightKey = "$agentId:$cleanProvider:$cleanModel"
        val myDeferred = CompletableDeferred<ModelProbeOutcome>()
        val existing = inFlightProbes.putIfAbsent(inflightKey, myDeferred)
        if (existing != null) {
            return existing.await().copy(deduplicated = true)
        }

        try {
            val startedAt = nowProvider()
            val checking = ModelSwitchVerification.checkingRetest(
                providerId = cleanProvider,
                modelId = cleanModel,
                trigger = trigger,
                checkedAtMs = startedAt,
            )
            publishState(agentId, checking, onStatePublished)

            val modelKey = "$cleanProvider:$cleanModel"
            lastProbeAtMsByModel[modelKey] = startedAt
            if (trigger == ModelVerificationTrigger.ERROR_AUTO_RETEST && !stepId.isNullOrBlank()) {
                autoProbeCountPerStep.merge(stepId, 1, Int::plus)
            }

            val rawResult = try {
                val timeout = config.probeTimeoutMs.coerceAtLeast(100L)
                withTimeout(timeout) {
                    executor.probe(cleanProvider, cleanModel, agentId)
                }
            } catch (_: TimeoutCancellationException) {
                val elapsed = (nowProvider() - startedAt).coerceAtLeast(0L)
                ModelProbeRawResult(
                    isSuccess = false,
                    message = "Model probe timed out after ${config.probeTimeoutMs}ms",
                    latencyMs = elapsed,
                )
            } catch (cancel: CancellationException) {
                myDeferred.cancel(cancel)
                throw cancel
            } catch (err: Throwable) {
                val elapsed = (nowProvider() - startedAt).coerceAtLeast(0L)
                ModelProbeRawResult(
                    isSuccess = false,
                    message = err.message ?: err.javaClass.simpleName,
                    latencyMs = elapsed,
                )
            }

            val finishedAt = nowProvider()
            val effectiveLatency = if (rawResult.latencyMs > 0L) {
                rawResult.latencyMs
            } else {
                (finishedAt - startedAt).coerceAtLeast(0L)
            }
            val normalizedRaw = rawResult.copy(latencyMs = effectiveLatency)
            val (resolvedState, classified) = ModelSwitchVerification.resolveRetest(
                providerId = cleanProvider,
                modelId = cleanModel,
                probeResult = normalizedRaw,
                trigger = trigger,
                previousError = previousError,
                resumedImmediately = normalizedRaw.isSuccess,
                checkedAtMs = finishedAt,
            )
            publishState(agentId, resolvedState, onStatePublished)
            val outcome = ModelProbeOutcome(
                agentId = agentId,
                providerId = cleanProvider,
                modelId = cleanModel,
                verificationState = resolvedState,
                diagnosis = resolvedState.diagnosis,
                classifiedError = classified,
                resumedWorkImmediately = resolvedState.isUsable,
                wokeSleepingWait = false,
                deduplicated = false,
            )
            myDeferred.complete(outcome)
            return outcome
        } finally {
            inFlightProbes.remove(inflightKey, myDeferred)
            if (!myDeferred.isCompleted) {
                myDeferred.cancel()
            }
        }
    }

    fun markExternalVerified(
        agentId: String,
        providerId: String,
        modelId: String,
        trigger: ModelVerificationTrigger = ModelVerificationTrigger.MANUAL_SWITCH,
        diagnosis: ModelProbeDiagnosis = ModelProbeDiagnosis.RECONNECTED_USABLE,
        latencyMs: Long = 0L,
        resumedImmediately: Boolean = true,
    ) {
        val cleanProvider = providerId.trim()
        val cleanModel = modelId.trim()
        val message = when (diagnosis) {
            ModelProbeDiagnosis.APP_RECONNECT_RECOVERED -> ModelSwitchVerification.MESSAGE_APP_RECONNECT_RECOVERED
            else -> ModelSwitchVerification.MESSAGE_MODEL_RECONNECTED
        }
        val state = ModelVerificationState(
            phase = com.jarves.mh.multiagent.model.ModelVerificationPhase.READY,
            modelId = cleanModel,
            message = if (latencyMs > 0L) "$message (${latencyMs}ms)" else message,
            providerId = cleanProvider,
            trigger = trigger,
            diagnosis = diagnosis,
            latencyMs = latencyMs,
            checkedAtMs = nowProvider(),
            resumedImmediately = resumedImmediately,
        )
        publishState(agentId, state, null)
    }

    fun clearStepBudget(stepId: String) {
        autoProbeCountPerStep.remove(stepId)
    }

    fun clearAll() {
        autoProbeCountPerStep.clear()
        lastProbeAtMsByModel.clear()
        _verificationStates.value = emptyMap()
    }

    private fun publishState(
        agentId: String,
        state: ModelVerificationState,
        onStatePublished: ((ModelVerificationState) -> Unit)?,
    ) {
        _verificationStates.update { it + (agentId to state) }
        onStatePublished?.invoke(state)
    }
}
