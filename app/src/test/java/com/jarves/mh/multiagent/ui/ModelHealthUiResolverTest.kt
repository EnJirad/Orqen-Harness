package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentActivityState
import com.jarves.mh.multiagent.model.AgentConfig
import com.jarves.mh.multiagent.model.AgentLifecycleState
import com.jarves.mh.multiagent.model.AgentRole
import com.jarves.mh.multiagent.model.AgentRoleType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.ModelSwitchVerification
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.supervisor.AgentHealthRecord
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.SupervisorOperationalStatus
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelHealthUiResolverTest {

    private fun testAgent(
        slot: AgentSlot = AgentSlot.AGENT_1,
        name: String = "SPV",
        modelId: String = "gemini-3.8-flash-high",
        activity: ActivityType = ActivityType.WAITING,
        isWorking: Boolean = false,
        isPaused: Boolean = false,
        isEnabled: Boolean = true,
        errorDetail: String? = null,
    ): AgentState {
        return AgentState(
            config = AgentConfig(
                slot = slot,
                name = name,
                role = AgentRole(
                    type = AgentRoleType.TEAM_LEADER,
                    systemInstructions = "Lead",
                    responsibilities = listOf("Plan"),
                ),
                providerId = "preset-antigravity",
                modelId = modelId,
                isEnabled = isEnabled,
            ),
            activityState = AgentActivityState(
                activity = activity,
                currentTask = if (isWorking) "Executing task" else "",
                lastAction = if (activity == ActivityType.ERROR) "Failed upstream" else "Idle",
                errorDetail = errorDetail,
            ),
            lifecycleState = if (isWorking) AgentLifecycleState.EXECUTING else AgentLifecycleState.IDLE,
            isWorking = isWorking,
            isPaused = isPaused,
        )
    }

    @Test
    fun verifiedReadyOverridesStaleProviderErrorAndTurnsGreen() {
        val staleErroredAgent = testAgent(
            activity = ActivityType.ERROR,
            isPaused = true,
            errorDetail = "HTTP 503 upstream timeout",
        )
        val staleHealth = AgentHealthRecord(
            agentId = AgentSlot.AGENT_1.id,
            providerId = "preset-antigravity",
            modelId = "gemini-3.8-flash-high",
            healthState = AgentHealthState.PROVIDER_ERROR,
            consecutiveFailures = 3,
            recentProviderErrors = listOf("HTTP 503 upstream timeout"),
        )
        val readyVerification = ModelSwitchVerification.resolve(
            modelId = "gemini-3.8-flash-high",
            probeSucceeded = true,
            probeMessage = "200 OK",
        )

        val resolved = ModelHealthUiResolver.resolveAgentStatus(
            agent = staleErroredAgent,
            healthRecord = staleHealth,
            verificationState = readyVerification,
            isProviderConnected = true,
            locale = Locale("th", "TH"),
        )

        assertEquals(AgentModelVisualSeverity.CONNECTED_GREEN, resolved.severity)
        assertFalse(resolved.showProblemBanner)
        assertTrue(resolved.showRecoveredGreenBanner)
        assertFalse(resolved.canRetestModel)
        assertFalse(resolved.isTestingNow)
        assertEquals(2, resolved.effectiveConnectionLevel)
        assertTrue(resolved.detailMessage.contains("gemini-3.8-flash-high"))
    }

    @Test
    fun activeWorkingAgentClearsStaleDegradedHealthBanner() {
        val workingAgent = testAgent(
            slot = AgentSlot.AGENT_2,
            name = "Dev",
            activity = ActivityType.WRITING_CODE,
            isWorking = true,
        )
        val staleRateLimit = AgentHealthRecord(
            agentId = AgentSlot.AGENT_2.id,
            providerId = "preset-antigravity",
            modelId = "gemini-3.8-flash-high",
            healthState = AgentHealthState.RATE_LIMITED,
            consecutiveFailures = 2,
            recentProviderErrors = listOf("HTTP 429 transient"),
        )

        val resolved = ModelHealthUiResolver.resolveAgentStatus(
            agent = workingAgent,
            healthRecord = staleRateLimit,
            verificationState = ModelVerificationState(),
            isProviderConnected = true,
            locale = Locale.ENGLISH,
        )

        assertEquals(AgentModelVisualSeverity.CONNECTED_GREEN, resolved.severity)
        assertFalse(resolved.showProblemBanner)
        assertFalse(resolved.canRetestModel)
        assertEquals(2, resolved.effectiveConnectionLevel)
    }

    @Test
    fun checkingPhaseShowsTestingAmberAndDisablesDuplicateRetest() {
        val agent = testAgent(activity = ActivityType.ERROR)
        val checking = ModelSwitchVerification.checking("claude-sonnet-4-6")

        val resolved = ModelHealthUiResolver.resolveAgentStatus(
            agent = agent,
            healthRecord = null,
            verificationState = checking,
            isProviderConnected = true,
            locale = Locale("th", "TH"),
        )

        assertEquals(AgentModelVisualSeverity.TESTING_AMBER, resolved.severity)
        assertTrue(resolved.isTestingNow)
        assertFalse(resolved.canRetestModel)
        assertFalse(resolved.showProblemBanner)
        assertEquals(1, resolved.effectiveConnectionLevel)
    }

    @Test
    fun unusableAndDegradedStatesExposeRetestActionAndRedactSecrets() {
        val agent = testAgent(activity = ActivityType.ERROR)
        val unusable = ModelSwitchVerification.resolve(
            modelId = "gpt-4o",
            probeSucceeded = false,
            probeMessage = "HTTP 401 Bearer sk-proj-superSecretToken1234567890",
        )
        val resolvedUnusable = ModelHealthUiResolver.resolveAgentStatus(
            agent = agent,
            healthRecord = null,
            verificationState = unusable,
            isProviderConnected = true,
            locale = Locale.ENGLISH,
        )
        assertEquals(AgentModelVisualSeverity.ERROR_RED, resolvedUnusable.severity)
        assertTrue(resolvedUnusable.showProblemBanner)
        assertTrue(resolvedUnusable.canRetestModel)
        assertEquals(0, resolvedUnusable.effectiveConnectionLevel)
        assertFalse(resolvedUnusable.detailMessage.contains("superSecretToken1234567890"))
        assertTrue(resolvedUnusable.detailMessage.contains("[REDACTED"))

        val pausedAgent = testAgent(activity = ActivityType.PAUSED, isPaused = true)
        val rateLimited = AgentHealthRecord(
            agentId = AgentSlot.AGENT_1.id,
            providerId = "preset-openai",
            modelId = "gpt-4o",
            healthState = AgentHealthState.RATE_LIMITED,
            recentProviderErrors = listOf("429 Authorization: Token topSecretValue99"),
        )
        val resolvedPaused = ModelHealthUiResolver.resolveAgentStatus(
            agent = pausedAgent,
            healthRecord = rateLimited,
            verificationState = ModelVerificationState(),
            isProviderConnected = true,
            locale = Locale.ENGLISH,
        )
        assertEquals(AgentModelVisualSeverity.WARNING_AMBER, resolvedPaused.severity)
        assertTrue(resolvedPaused.showProblemBanner)
        assertTrue(resolvedPaused.canRetestModel)
        assertFalse(resolvedPaused.detailMessage.contains("topSecretValue99"))

        val disconnected = ModelHealthUiResolver.resolveAgentStatus(
            agent = testAgent(),
            healthRecord = null,
            verificationState = ModelVerificationState(),
            isProviderConnected = false,
            locale = Locale.ENGLISH,
        )
        assertEquals(AgentModelVisualSeverity.ERROR_RED, disconnected.severity)
        assertTrue(disconnected.canRetestModel)
        assertEquals(0, disconnected.effectiveConnectionLevel)
    }

    @Test
    fun chatBannerClearsStaleWarningAndTurnsGreenWhenModelVerifiedReady() {
        val spv = testAgent(slot = AgentSlot.AGENT_1, name = "SPV", activity = ActivityType.WAITING)
        val dev = testAgent(slot = AgentSlot.AGENT_2, name = "Dev", activity = ActivityType.WRITING_CODE, isWorking = true)
        val readyState = ModelSwitchVerification.resolve("gemini-3.8-flash-high", probeSucceeded = true, probeMessage = "OK")

        val resolved = ModelHealthUiResolver.resolveChatBannerState(
            agents = listOf(spv, dev),
            isTeamRunning = true,
            teamBannerHealth = TeamBannerHealth.WARNING,
            teamBannerMessage = "SPV พบปัญหาชั่วคราว",
            teamBannerDetail = "สาเหตุ: stale timeout error",
            activeWorkingCount = 1,
            leadWorkingName = "Dev",
            leadWorkingActivityLabel = "Writing Code",
            isAnyTyping = false,
            typingAgentName = null,
            hasStreaming = false,
            awaitingStartConfirmation = false,
            pendingDirectivesCount = 0,
            verificationStates = mapOf(AgentSlot.AGENT_1.id to readyState),
            locale = Locale("th", "TH"),
        )

        assertEquals(ChatBannerVisualKind.CONNECTED_RECOVERED_GREEN, resolved.kind)
        assertFalse(resolved.showIssueDetail)
        assertEquals("", resolved.issueDetailText)
        assertTrue(resolved.slotsNeedingTest.isEmpty())
        assertEquals(listOf("SPV"), resolved.recoveredSlotNames)
    }

    @Test
    fun chatBannerClearsStaleWarningWhenAgentActivelyWorkingInChat() {
        val spv = testAgent(slot = AgentSlot.AGENT_1, name = "SPV", activity = ActivityType.PLANNING, isWorking = true)
        val resolved = ModelHealthUiResolver.resolveChatBannerState(
            agents = listOf(spv),
            isTeamRunning = true,
            teamBannerHealth = TeamBannerHealth.WARNING,
            teamBannerMessage = "AI issue",
            teamBannerDetail = "old error detail",
            activeWorkingCount = 1,
            leadWorkingName = "SPV",
            leadWorkingActivityLabel = "Planning",
            isAnyTyping = false,
            typingAgentName = null,
            hasStreaming = true,
            awaitingStartConfirmation = false,
            pendingDirectivesCount = 1,
            verificationStates = emptyMap(),
            locale = Locale.ENGLISH,
        )

        assertEquals(ChatBannerVisualKind.ACTIVE_WORKING_GREEN, resolved.kind)
        assertFalse(resolved.showIssueDetail)
        assertTrue(resolved.slotsNeedingTest.isEmpty())
    }

    @Test
    fun chatBannerSurfacesSlotsNeedingTestForErroredAndUnusableAgents() {
        val spv = testAgent(slot = AgentSlot.AGENT_1, name = "SPV", activity = ActivityType.ERROR)
        val dev = testAgent(slot = AgentSlot.AGENT_2, name = "Dev", activity = ActivityType.WAITING)
        val unusable = ModelSwitchVerification.resolve("gpt-4o", probeSucceeded = false, probeMessage = "HTTP 502")

        val resolved = ModelHealthUiResolver.resolveChatBannerState(
            agents = listOf(spv, dev),
            isTeamRunning = false,
            teamBannerHealth = TeamBannerHealth.RUNNING,
            teamBannerMessage = null,
            teamBannerDetail = null,
            activeWorkingCount = 0,
            leadWorkingName = null,
            leadWorkingActivityLabel = null,
            isAnyTyping = false,
            typingAgentName = null,
            hasStreaming = false,
            awaitingStartConfirmation = false,
            pendingDirectivesCount = 0,
            verificationStates = mapOf(AgentSlot.AGENT_2.id to unusable),
            locale = Locale.ENGLISH,
        )

        assertEquals(ChatBannerVisualKind.ERROR_RED, resolved.kind)
        assertEquals(listOf(AgentSlot.AGENT_2), resolved.slotsNeedingTest)
        assertTrue(resolved.showIssueDetail)
    }

    @Test
    fun managerOverviewTurnsGreenWhenStaleBlockedRecoversViaModelVerification() {
        val spv = testAgent(slot = AgentSlot.AGENT_1, name = "SPV", activity = ActivityType.WAITING)
        val ready = ModelSwitchVerification.resolve("gemini-3.8-flash-high", probeSucceeded = true, probeMessage = "OK")

        val (headline, severity) = ModelHealthUiResolver.resolveManagerOverviewStatus(
            snapshotStatus = SupervisorOperationalStatus.BLOCKED,
            isTeamRunning = false,
            awaitingStartConfirmation = false,
            agents = listOf(spv),
            verificationStates = mapOf(AgentSlot.AGENT_1.id to ready),
            locale = Locale("th", "TH"),
        )

        assertEquals(AgentModelVisualSeverity.CONNECTED_GREEN, severity)
        assertTrue(headline.contains("ต่อโมเดลสำเร็จ"))
    }

    @Test
    fun allResolvedLabelsAreNonBlankAndEmojiFreeInThaiAndEnglish() {
        val locales = listOf(Locale.ENGLISH, Locale("th", "TH"))
        val phases = listOf(
            ModelVerificationState(),
            ModelSwitchVerification.checking("gemini-3.8-flash-high"),
            ModelSwitchVerification.resolve("gemini-3.8-flash-high", probeSucceeded = true, probeMessage = "OK"),
            ModelSwitchVerification.resolve("gemini-3.8-flash-high", probeSucceeded = false, probeMessage = "HTTP 503"),
        )
        val healthStates = listOf(null) + AgentHealthState.entries

        for (locale in locales) {
            for (phaseState in phases) {
                for (healthState in healthStates) {
                    val healthRec = healthState?.let {
                        AgentHealthRecord(
                            agentId = AgentSlot.AGENT_1.id,
                            providerId = "preset-antigravity",
                            modelId = "gemini-3.8-flash-high",
                            healthState = it,
                            recentProviderErrors = listOf("sample error"),
                        )
                    }
                    val status = ModelHealthUiResolver.resolveAgentStatus(
                        agent = testAgent(
                            activity = if (healthState == AgentHealthState.PROVIDER_ERROR) ActivityType.ERROR else ActivityType.WAITING,
                        ),
                        healthRecord = healthRec,
                        verificationState = phaseState,
                        isProviderConnected = healthState != AgentHealthState.UNAVAILABLE,
                        locale = locale,
                    )
                    assertTrue(status.statusBadgeLabel.isNotBlank())
                    assertTrue(status.detailMessage.isNotBlank())
                    assertNoEmojis(status.statusBadgeLabel)
                    assertNoEmojis(status.detailMessage)
                }
            }
            val banner = ModelHealthUiResolver.resolveChatBannerState(
                agents = listOf(testAgent()),
                isTeamRunning = false,
                teamBannerHealth = TeamBannerHealth.RUNNING,
                teamBannerMessage = null,
                teamBannerDetail = null,
                activeWorkingCount = 0,
                leadWorkingName = null,
                leadWorkingActivityLabel = null,
                isAnyTyping = false,
                typingAgentName = null,
                hasStreaming = false,
                awaitingStartConfirmation = false,
                pendingDirectivesCount = 0,
                verificationStates = emptyMap(),
                locale = locale,
            )
            assertTrue(banner.headline.isNotBlank())
            assertNoEmojis(banner.headline)
        }
    }

    private fun assertNoEmojis(text: String) {
        val hasEmoji = text.codePoints().anyMatch { cp ->
            cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
        }
        assertFalse("UI label must not contain emojis: $text", hasEmoji)
    }
}
