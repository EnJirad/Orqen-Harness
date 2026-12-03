package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.supervisor.AgentHealthRecord
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.SupervisorOperationalStatus
import java.util.Locale

enum class AgentModelVisualSeverity {
    CONNECTED_GREEN,
    TESTING_AMBER,
    WARNING_AMBER,
    ERROR_RED,
    NEUTRAL,
}

data class ResolvedAgentModelUiStatus(
    val severity: AgentModelVisualSeverity,
    val statusBadgeLabel: String,
    val detailMessage: String,
    val showProblemBanner: Boolean,
    val showRecoveredGreenBanner: Boolean,
    val canRetestModel: Boolean,
    val isTestingNow: Boolean,
    val effectiveConnectionLevel: Int,
)

enum class ChatBannerVisualKind {
    CONNECTED_RECOVERED_GREEN,
    ACTIVE_WORKING_GREEN,
    TESTING_MODEL_AMBER,
    WARNING_AMBER,
    ERROR_RED,
    AWAITING_CONFIRM_PRIMARY,
    IDLE_NEUTRAL,
}

data class ResolvedChatBannerState(
    val kind: ChatBannerVisualKind,
    val headline: String,
    val showIssueDetail: Boolean,
    val issueDetailText: String,
    val slotsNeedingTest: List<AgentSlot>,
    val recoveredSlotNames: List<String>,
    val testingSlotNames: List<String>,
)

/**
 * Pure-Kotlin UI status resolver for model verification, automatic reconnection, and visual
 * recovery across Chat, Manager, Dashboard, and Live Logs screens.
 *
 * Ensures that once a model is verified usable ([ModelVerificationPhase.READY]) or is actively
 * working in chat, stale error/warning indicators immediately clear and turn green instead of
 * remaining stuck showing outdated failure states.
 */
object ModelHealthUiResolver {

    private val HARD_ERROR_HEALTH_STATES = setOf(
        AgentHealthState.PROVIDER_ERROR,
        AgentHealthState.TIMEOUT,
        AgentHealthState.UNAVAILABLE,
    )

    private val SOFT_WARNING_HEALTH_STATES = setOf(
        AgentHealthState.RECOVERING,
        AgentHealthState.RATE_LIMITED,
        AgentHealthState.SUSPECTED_STALL,
    )

    fun isDegradedHealthState(state: AgentHealthState?): Boolean =
        state != null && (state in HARD_ERROR_HEALTH_STATES || state in SOFT_WARNING_HEALTH_STATES)

    fun resolveAgentStatus(
        agent: AgentState,
        healthRecord: AgentHealthRecord?,
        verificationState: ModelVerificationState,
        isProviderConnected: Boolean,
        locale: Locale = Locale.getDefault(),
    ): ResolvedAgentModelUiStatus {
        val isThai = locale.language.equals("th", ignoreCase = true)
        val modelLabel = ModelSwitchVerification.modelLabel(agent.config)
        val healthState = healthRecord?.healthState

        if (!agent.config.isEnabled) {
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.NEUTRAL,
                statusBadgeLabel = if (isThai) "ปิดใช้งาน" else "Disabled",
                detailMessage = if (isThai) "Agent ถูกปิดใช้งาน" else "Agent disabled",
                showProblemBanner = false,
                showRecoveredGreenBanner = false,
                canRetestModel = false,
                isTestingNow = false,
                effectiveConnectionLevel = if (isProviderConnected) 2 else 0,
            )
        }

        if (verificationState.phase == ModelVerificationPhase.CHECKING) {
            val safeMsg = UiDisplaySafety.sanitizeForDisplay(verificationState.message).trim()
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.TESTING_AMBER,
                statusBadgeLabel = if (isThai) "กำลังทดสอบโมเดล..." else "Testing model...",
                detailMessage = safeMsg.ifBlank {
                    if (isThai) "กำลังทดสอบการเชื่อมต่อโมเดล $modelLabel..." else "Testing model $modelLabel..."
                },
                showProblemBanner = false,
                showRecoveredGreenBanner = false,
                canRetestModel = false,
                isTestingNow = true,
                effectiveConnectionLevel = 1,
            )
        }

        // Verified READY overrides any stale error/paused state so UI turns green immediately.
        if (verificationState.phase == ModelVerificationPhase.READY) {
            val badge = when {
                agent.isWorking -> if (isThai) "กำลังทำงาน" else "Working"
                isThai -> "ต่อโมเดลสำเร็จ"
                else -> "Model Connected"
            }
            val detail = if (isThai) {
                "ต่อโมเดลสำเร็จ ($modelLabel) · พร้อมทำงานต่อทันที"
            } else {
                "Model connected ($modelLabel) — ready to resume"
            }
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.CONNECTED_GREEN,
                statusBadgeLabel = badge,
                detailMessage = detail,
                showProblemBanner = false,
                showRecoveredGreenBanner = true,
                canRetestModel = false,
                isTestingNow = false,
                effectiveConnectionLevel = 2,
            )
        }

        if (verificationState.phase == ModelVerificationPhase.UNUSABLE) {
            val safeErr = UiDisplaySafety.sanitizeForDisplay(verificationState.message).trim()
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.ERROR_RED,
                statusBadgeLabel = if (isThai) "โมเดลไม่พร้อมใช้งาน" else "Model Unavailable",
                detailMessage = safeErr.ifBlank {
                    if (isThai) "โมเดล $modelLabel ยังไม่พร้อมใช้งาน" else "Model $modelLabel unavailable"
                },
                showProblemBanner = true,
                showRecoveredGreenBanner = false,
                canRetestModel = true,
                isTestingNow = false,
                effectiveConnectionLevel = 0,
            )
        }

        // Active working agent in chat clears stale red/amber problem banners.
        if (agent.isWorking && agent.activityState.activity != ActivityType.ERROR) {
            val taskOrAction = sanitizeFirstNonBlank(
                agent.activityState.currentTask.takeIf { !it.equals("Idle", ignoreCase = true) },
                agent.activityState.lastAction.takeIf { !it.equals("Idle", ignoreCase = true) },
            )
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.CONNECTED_GREEN,
                statusBadgeLabel = if (isThai) "กำลังทำงาน" else "Working",
                detailMessage = taskOrAction.ifBlank {
                    if (isThai) "กำลังทำงานด้วยโมเดล $modelLabel" else "Working on $modelLabel"
                },
                showProblemBanner = false,
                showRecoveredGreenBanner = false,
                canRetestModel = false,
                isTestingNow = false,
                effectiveConnectionLevel = 2,
            )
        }

        val isHardError = !isProviderConnected ||
            agent.activityState.activity == ActivityType.ERROR ||
            healthState in HARD_ERROR_HEALTH_STATES

        if (isHardError) {
            val badge = when {
                !isProviderConnected || healthState == AgentHealthState.UNAVAILABLE ->
                    if (isThai) "ขาดการเชื่อมต่อ" else "Disconnected"
                healthState == AgentHealthState.TIMEOUT ->
                    if (isThai) "หมดเวลารอ" else "Timed Out"
                else ->
                    if (isThai) "ติดปัญหาโมเดล" else "Model Error"
            }
            val rawErr = sanitizeFirstNonBlank(
                healthRecord?.recentProviderErrors?.lastOrNull(),
                agent.activityState.errorDetail,
            )
            val detail = when {
                !isProviderConnected ->
                    if (isThai) "ยังไม่เชื่อมต่อบัญชีหรือ API Key ($modelLabel)" else "Provider not connected ($modelLabel)"
                rawErr.isNotBlank() -> rawErr
                else ->
                    if (isThai) "โมเดล $modelLabel ขัดข้อง — กดทดสอบเพื่อเชื่อมต่อใหม่" else "Model $modelLabel encountered an error — tap to retest"
            }
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.ERROR_RED,
                statusBadgeLabel = badge,
                detailMessage = detail,
                showProblemBanner = true,
                showRecoveredGreenBanner = false,
                canRetestModel = true,
                isTestingNow = false,
                effectiveConnectionLevel = if (!isProviderConnected) 0 else 1,
            )
        }

        val isSoftWarning = agent.isPaused ||
            agent.activityState.activity == ActivityType.PAUSED ||
            healthState in SOFT_WARNING_HEALTH_STATES

        if (isSoftWarning) {
            val badge = when (healthState) {
                AgentHealthState.RATE_LIMITED -> if (isThai) "ติดจำกัดอัตรา" else "Rate Limited"
                AgentHealthState.RECOVERING -> if (isThai) "กำลังกู้คืน" else "Recovering"
                AgentHealthState.SUSPECTED_STALL -> if (isThai) "ตอบสนองช้า" else "Stalled"
                else -> if (isThai) "หยุดพักชั่วคราว" else "Paused"
            }
            val rawWarn = sanitizeFirstNonBlank(
                healthRecord?.recentProviderErrors?.lastOrNull(),
                agent.activityState.errorDetail,
                agent.activityState.lastAction.takeIf { !it.equals("Idle", ignoreCase = true) },
            )
            val detail = rawWarn.ifBlank {
                if (isThai) "โมเดล $modelLabel ถูกพักไว้ — กดทดสอบเพื่อทำต่อทันที" else "Model $modelLabel paused — tap to retest and resume"
            }
            return ResolvedAgentModelUiStatus(
                severity = AgentModelVisualSeverity.WARNING_AMBER,
                statusBadgeLabel = badge,
                detailMessage = detail,
                showProblemBanner = true,
                showRecoveredGreenBanner = false,
                canRetestModel = true,
                isTestingNow = false,
                effectiveConnectionLevel = 1,
            )
        }

        val isHealthyGreen = agent.activityState.activity == ActivityType.COMPLETED ||
            healthState == AgentHealthState.HEALTHY
        val badge = when (agent.activityState.activity) {
            ActivityType.COMPLETED -> if (isThai) "เสร็จสมบูรณ์" else "Completed"
            ActivityType.WAITING -> if (isThai) "พร้อมรอรับงาน" else "Ready"
            else -> if (isThai) "พร้อมใช้งาน" else "Idle"
        }
        val lastNote = sanitizeFirstNonBlank(
            agent.activityState.lastAction.takeIf { !it.equals("Idle", ignoreCase = true) },
        )
        return ResolvedAgentModelUiStatus(
            severity = if (isHealthyGreen) AgentModelVisualSeverity.CONNECTED_GREEN else AgentModelVisualSeverity.NEUTRAL,
            statusBadgeLabel = badge,
            detailMessage = lastNote.ifBlank {
                if (isThai) "สถานะปกติ · พร้อมรับงาน ($modelLabel)" else "Healthy · Ready ($modelLabel)"
            },
            showProblemBanner = false,
            showRecoveredGreenBanner = false,
            canRetestModel = false,
            isTestingNow = false,
            effectiveConnectionLevel = if (isProviderConnected) 2 else 0,
        )
    }

    fun resolveChatBannerState(
        agents: List<AgentState>,
        isTeamRunning: Boolean,
        teamBannerHealth: TeamBannerHealth,
        teamBannerMessage: String?,
        teamBannerDetail: String?,
        activeWorkingCount: Int,
        leadWorkingName: String?,
        leadWorkingActivityLabel: String?,
        isAnyTyping: Boolean,
        typingAgentName: String?,
        hasStreaming: Boolean,
        awaitingStartConfirmation: Boolean,
        pendingDirectivesCount: Int,
        verificationStates: Map<String, ModelVerificationState>,
        locale: Locale = Locale.getDefault(),
    ): ResolvedChatBannerState {
        val isThai = locale.language.equals("th", ignoreCase = true)
        val enabledAgents = agents.filter { it.config.isEnabled }.ifEmpty { agents }

        val testingAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.CHECKING
        }
        val unusableAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.UNUSABLE
        }
        val readyAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.READY
        }
        val erroredAgents = enabledAgents.filter { agent ->
            val phase = verificationStates[agent.config.slot.id]?.phase
            phase != ModelVerificationPhase.READY &&
                phase != ModelVerificationPhase.CHECKING &&
                agent.activityState.activity == ActivityType.ERROR
        }
        val pausedAgents = enabledAgents.filter { agent ->
            val phase = verificationStates[agent.config.slot.id]?.phase
            phase != ModelVerificationPhase.READY &&
                phase != ModelVerificationPhase.CHECKING &&
                phase != ModelVerificationPhase.UNUSABLE &&
                agent.activityState.activity != ActivityType.ERROR &&
                (agent.isPaused || agent.activityState.activity == ActivityType.PAUSED)
        }

        val readyNames = readyAgents.map { it.config.name.ifBlank { it.config.slot.defaultName } }
        val testingNames = testingAgents.map { it.config.name.ifBlank { it.config.slot.defaultName } }
        val isStaleWarningOrDisconnect =
            (readyAgents.isNotEmpty() || activeWorkingCount > 0 || isAnyTyping || hasStreaming) &&
                unusableAgents.isEmpty() &&
                erroredAgents.isEmpty()

        val safeBannerMsg = UiDisplaySafety.sanitizeForDisplay(teamBannerMessage).trim()
        val safeBannerDetail = UiDisplaySafety.sanitizeForDisplay(teamBannerDetail).trim()
        val directiveSuffix = if (pendingDirectivesCount > 0) " (+$pendingDirectivesCount)" else ""

        if (testingAgents.isNotEmpty()) {
            val names = testingNames.joinToString(", ")
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.TESTING_MODEL_AMBER,
                headline = if (isThai) {
                    "กำลังทดสอบโมเดล: $names..."
                } else {
                    "Testing model connection: $names..."
                },
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = readyNames,
                testingSlotNames = testingNames,
            )
        }

        if (unusableAgents.isNotEmpty()) {
            val first = unusableAgents.first()
            val firstMsg = UiDisplaySafety.sanitizeForDisplay(
                verificationStates[first.config.slot.id]?.message,
            ).trim()
            val names = unusableAgents.joinToString(", ") { it.config.name.ifBlank { it.config.slot.defaultName } }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ERROR_RED,
                headline = if (isThai) {
                    "โมเดลไม่พร้อมใช้งาน ($names) · กดทดสอบอีกครั้ง"
                } else {
                    "Model unavailable ($names) · Tap to retest"
                },
                showIssueDetail = firstMsg.isNotBlank() || safeBannerDetail.isNotBlank(),
                issueDetailText = firstMsg.ifBlank { safeBannerDetail },
                slotsNeedingTest = unusableAgents.map { it.config.slot },
                recoveredSlotNames = readyNames,
                testingSlotNames = emptyList(),
            )
        }

        if (!isStaleWarningOrDisconnect && teamBannerHealth == TeamBannerHealth.DISCONNECTED) {
            val slots = (erroredAgents.ifEmpty { enabledAgents }).map { it.config.slot }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ERROR_RED,
                headline = safeBannerMsg.ifBlank {
                    if (isThai) "โมเดลหลุดการเชื่อมต่อ · กดทดสอบโมเดลเพื่อต่อใหม่" else "Model disconnected · Tap Test Model to reconnect"
                },
                showIssueDetail = safeBannerDetail.isNotBlank(),
                issueDetailText = safeBannerDetail,
                slotsNeedingTest = slots,
                recoveredSlotNames = readyNames,
                testingSlotNames = emptyList(),
            )
        }

        if (!isStaleWarningOrDisconnect && teamBannerHealth == TeamBannerHealth.WARNING) {
            val slots = ((erroredAgents + pausedAgents).distinctBy { it.config.slot }.ifEmpty { enabledAgents }).map { it.config.slot }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.WARNING_AMBER,
                headline = safeBannerMsg.ifBlank {
                    if (isThai) "โมเดลขัดข้องชั่วคราว · กดทดสอบโมเดลได้ทันที" else "Temporary model issue · Tap Test Model"
                },
                showIssueDetail = safeBannerDetail.isNotBlank(),
                issueDetailText = safeBannerDetail,
                slotsNeedingTest = slots,
                recoveredSlotNames = readyNames,
                testingSlotNames = emptyList(),
            )
        }

        if (erroredAgents.isNotEmpty()) {
            val names = erroredAgents.joinToString(", ") { it.config.name.ifBlank { it.config.slot.defaultName } }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ERROR_RED,
                headline = if (isThai) {
                    "พบข้อผิดพลาดโมเดล ($names) · กดทดสอบเพื่อต่อใหม่ทันที"
                } else {
                    "Model issue ($names) · Tap to retest and resume"
                },
                showIssueDetail = safeBannerDetail.isNotBlank(),
                issueDetailText = safeBannerDetail,
                slotsNeedingTest = erroredAgents.map { it.config.slot },
                recoveredSlotNames = readyNames,
                testingSlotNames = emptyList(),
            )
        }

        if (readyAgents.isNotEmpty()) {
            val names = readyNames.joinToString(", ")
            val headline = if (activeWorkingCount > 0 || hasStreaming) {
                if (isThai) {
                    "ต่อโมเดลสำเร็จ ($names) · กำลังทำงานต่อ $activeWorkingCount/${agents.size}$directiveSuffix"
                } else {
                    "Model connected ($names) · Resumed $activeWorkingCount/${agents.size}$directiveSuffix"
                }
            } else {
                if (isThai) {
                    "ต่อโมเดลสำเร็จ ($names) · พร้อมทำงานต่อทันที"
                } else {
                    "Model connected ($names) · Ready to resume"
                }
            }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.CONNECTED_RECOVERED_GREEN,
                headline = headline,
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = readyNames,
                testingSlotNames = emptyList(),
            )
        }

        if (isAnyTyping && activeWorkingCount == 0) {
            val who = typingAgentName?.takeIf { it.isNotBlank() } ?: "AI"
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ACTIVE_WORKING_GREEN,
                headline = if (isThai) "$who กำลังคิด..." else "$who is thinking...",
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = emptyList(),
                testingSlotNames = emptyList(),
            )
        }

        if (activeWorkingCount > 0 || hasStreaming) {
            val headline = if (!leadWorkingName.isNullOrBlank()) {
                val act = leadWorkingActivityLabel?.takeIf { it.isNotBlank() } ?: if (isThai) "กำลังทำงาน" else "Working"
                if (isThai) {
                    "กำลังทำงาน $activeWorkingCount/${agents.size} · $leadWorkingName: $act$directiveSuffix"
                } else {
                    "Working $activeWorkingCount/${agents.size} · $leadWorkingName: $act$directiveSuffix"
                }
            } else {
                if (isThai) "ทีม AI กำลังทำงาน$directiveSuffix" else "AI Team working$directiveSuffix"
            }
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ACTIVE_WORKING_GREEN,
                headline = headline,
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = emptyList(),
                testingSlotNames = emptyList(),
            )
        }

        if (awaitingStartConfirmation) {
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.AWAITING_CONFIRM_PRIMARY,
                headline = if (isThai) "SPV รอยืนยันการทำงานต่อจากเจ้าของบริษัท" else "SPV awaiting confirmation to proceed",
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = emptyList(),
                testingSlotNames = emptyList(),
            )
        }

        if (pausedAgents.isNotEmpty() && !isTeamRunning) {
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.WARNING_AMBER,
                headline = if (isThai) {
                    "พักงาน (${pausedAgents.size}/${agents.size} ตัว) · กดทดสอบโมเดลเพื่อต่อทันที"
                } else {
                    "Paused (${pausedAgents.size}/${agents.size}) · Tap to retest model"
                },
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = pausedAgents.map { it.config.slot },
                recoveredSlotNames = emptyList(),
                testingSlotNames = emptyList(),
            )
        }

        if (isTeamRunning) {
            val countSuffix = if (pendingDirectivesCount > 0) " ($pendingDirectivesCount)" else ""
            return ResolvedChatBannerState(
                kind = ChatBannerVisualKind.ACTIVE_WORKING_GREEN,
                headline = if (isThai) "ทีม AI กำลังทำงานอยู่$countSuffix" else "AI Team is running$countSuffix",
                showIssueDetail = false,
                issueDetailText = "",
                slotsNeedingTest = emptyList(),
                recoveredSlotNames = emptyList(),
                testingSlotNames = emptyList(),
            )
        }

        val enabledCount = agents.count { it.config.isEnabled }
        return ResolvedChatBannerState(
            kind = ChatBannerVisualKind.IDLE_NEUTRAL,
            headline = if (isThai) {
                "ทีมพร้อมรับคำสั่ง ($enabledCount/${agents.size} AI)"
            } else {
                "Team ready ($enabledCount/${agents.size} AI)"
            },
            showIssueDetail = false,
            issueDetailText = "",
            slotsNeedingTest = emptyList(),
            recoveredSlotNames = emptyList(),
            testingSlotNames = emptyList(),
        )
    }

    fun resolveManagerOverviewStatus(
        snapshotStatus: SupervisorOperationalStatus?,
        isTeamRunning: Boolean,
        awaitingStartConfirmation: Boolean,
        agents: List<AgentState>,
        verificationStates: Map<String, ModelVerificationState>,
        locale: Locale = Locale.getDefault(),
    ): Pair<String, AgentModelVisualSeverity> {
        val isThai = locale.language.equals("th", ignoreCase = true)
        val enabledAgents = agents.filter { it.config.isEnabled }.ifEmpty { agents }
        val checkingAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.CHECKING
        }
        if (checkingAgents.isNotEmpty()) {
            return (if (isThai) "กำลังทดสอบและเชื่อมต่อโมเดล..." else "Testing model connection...") to
                AgentModelVisualSeverity.TESTING_AMBER
        }

        val readyAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.READY
        }
        val unusableAgents = enabledAgents.filter {
            verificationStates[it.config.slot.id]?.phase == ModelVerificationPhase.UNUSABLE
        }
        val erroredAgents = enabledAgents.filter { agent ->
            val phase = verificationStates[agent.config.slot.id]?.phase
            phase != ModelVerificationPhase.READY && agent.activityState.activity == ActivityType.ERROR
        }

        if (snapshotStatus in setOf(
                SupervisorOperationalStatus.BLOCKED,
                SupervisorOperationalStatus.RECOVERING,
                SupervisorOperationalStatus.PAUSED,
            ) && readyAgents.isNotEmpty() && unusableAgents.isEmpty() && erroredAgents.isEmpty()
        ) {
            val activeNow = isTeamRunning || enabledAgents.any { it.isWorking }
            val text = if (activeNow) {
                if (isThai) "ต่อโมเดลสำเร็จ · กำลังทำงานต่อ" else "Model connected · Resuming work"
            } else {
                if (isThai) "ต่อโมเดลสำเร็จ · พร้อมทำงานต่อทันที" else "Model connected · Ready to resume"
            }
            return text to AgentModelVisualSeverity.CONNECTED_GREEN
        }

        return when (snapshotStatus) {
            SupervisorOperationalStatus.PLANNING ->
                (if (isThai) "กำลังวิเคราะห์และวางแผนงาน" else "Analyzing & planning") to AgentModelVisualSeverity.NEUTRAL
            SupervisorOperationalStatus.SUPERVISING ->
                (if (isThai) "กำลังควบคุมและสั่งงานทีม" else "Supervising team") to AgentModelVisualSeverity.CONNECTED_GREEN
            SupervisorOperationalStatus.VERIFYING ->
                (if (isThai) "กำลังตรวจสอบคุณภาพและผลทดสอบ" else "Verifying quality & tests") to AgentModelVisualSeverity.NEUTRAL
            SupervisorOperationalStatus.RECOVERING ->
                (if (isThai) "กำลังกู้คืนขั้นตอนอัตโนมัติ" else "Auto-recovering step") to AgentModelVisualSeverity.WARNING_AMBER
            SupervisorOperationalStatus.REASSIGNING ->
                (if (isThai) "กำลังสลับมอบหมายงานให้เอเจนต์สำรอง" else "Reassigning to backup agent") to AgentModelVisualSeverity.WARNING_AMBER
            SupervisorOperationalStatus.COMPLETED ->
                (if (isThai) "ทำงานเสร็จสมบูรณ์แล้ว" else "Completed") to AgentModelVisualSeverity.CONNECTED_GREEN
            SupervisorOperationalStatus.PAUSED ->
                (if (isThai) "พักการทำงานชั่วคราว" else "Paused") to AgentModelVisualSeverity.WARNING_AMBER
            SupervisorOperationalStatus.BLOCKED ->
                (if (isThai) "รอการแก้ไขหรือคำสั่งเพิ่มเติม" else "Blocked — action needed") to AgentModelVisualSeverity.ERROR_RED
            SupervisorOperationalStatus.CANCELLED ->
                (if (isThai) "ยกเลิกงานแล้ว" else "Cancelled") to AgentModelVisualSeverity.NEUTRAL
            SupervisorOperationalStatus.IDLE ->
                (if (isThai) "พร้อมรับคำสั่ง" else "Ready") to AgentModelVisualSeverity.CONNECTED_GREEN
            null -> when {
                awaitingStartConfirmation ->
                    (if (isThai) "รอยืนยันเริ่มงานในแชท" else "Awaiting confirmation in chat") to AgentModelVisualSeverity.NEUTRAL
                isTeamRunning ->
                    (if (isThai) "ทีมกำลังทำงานอยู่" else "Team running") to AgentModelVisualSeverity.CONNECTED_GREEN
                else ->
                    (if (isThai) "พร้อมรับคำสั่งใหม่" else "Ready for new tasks") to AgentModelVisualSeverity.CONNECTED_GREEN
            }
        }
    }

    private fun sanitizeFirstNonBlank(vararg candidates: String?): String {
        for (raw in candidates) {
            if (!raw.isNullOrBlank()) {
                val cleaned = UiDisplaySafety.sanitizeForDisplay(raw).trim()
                if (cleaned.isNotBlank()) return cleaned
            }
        }
        return ""
    }
}
