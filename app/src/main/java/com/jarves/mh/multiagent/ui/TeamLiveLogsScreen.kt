package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.multiagent.model.ActivityType
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.multiagent.supervisor.AgentHealthRecord
import com.jarves.mh.multiagent.supervisor.AgentHealthState
import com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot
import com.jarves.mh.ui.theme.OrqenObsidian
import com.jarves.mh.ui.theme.OrqenSurface
import com.jarves.mh.ui.theme.PocketOrange

/**
 * Dedicated Live Agent Activity Log view preserving ORQEN's visual language.
 * Shows every AI agent separately in real time: current role, model, active status,
 * exact current task/step, active tool/action, and timestamped live execution logs.
 */
@Composable
fun TeamLiveLogsScreen(
    projectName: String,
    agents: List<AgentState>,
    agentLiveLogs: Map<AgentSlot, List<String>>,
    isTeamRunning: Boolean,
    supervisorSnapshot: SupervisorUiSnapshot? = null,
    modelVerificationStates: Map<String, ModelVerificationState> = emptyMap(),
    onRetestAgentModel: ((AgentSlot) -> Unit)? = null,
    onClose: () -> Unit,
) {
    var selectedFilter by remember { mutableStateOf<AgentSlot?>(null) }
    val expandedCards = remember { mutableStateMapOf<AgentSlot, Boolean>() }

    val enabledAgents = remember(agents) { agents.filter { it.config.isEnabled } }
    val workingCount = remember(enabledAgents) { enabledAgents.count { it.isWorking } }
    val visibleAgents = remember(agents, selectedFilter) {
        val base = agents.filter { it.config.isEnabled }.ifEmpty { agents }
        if (selectedFilter == null) base else base.filter { it.config.slot == selectedFilter }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = OrqenShapes.IconMedium,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier
                    .size(32.dp)
                    .clickable { onClose() },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Close Live Logs",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Live Agent Logs · $projectName",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (isTeamRunning) {
                        "กำลังทำงาน $workingCount/${enabledAgents.size} ตัว"
                    } else {
                        "พร้อมทำงาน (${enabledAgents.size} Agents)"
                    },
                    fontSize = 11.sp,
                    color = if (isTeamRunning) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (isTeamRunning) Color(0xFF14532D) else MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(
                    0.8.dp,
                    if (isTeamRunning) Color(0xFF22C55E) else MaterialTheme.colorScheme.outlineVariant,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(OrqenShapes.StatusIndicator)
                            .background(if (isTeamRunning) Color(0xFF4ADE80) else Color(0xFF94A3B8)),
                    )
                    Text(
                        text = if (isTeamRunning) "LIVE" else "IDLE",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isTeamRunning) Color(0xFFDCFCE7) else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Supervisor task progress banner (when a supervised task is active)
        if (supervisorSnapshot != null && supervisorSnapshot.totalSteps > 0) {
            val progress = (supervisorSnapshot.completedSteps.toFloat() / supervisorSnapshot.totalSteps.toFloat()).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "ความคืบหน้างาน: ${supervisorSnapshot.completedSteps}/${supervisorSnapshot.totalSteps} ขั้นตอน (${supervisorSnapshot.activePhase})",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${(progress * 100).toInt()}%",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = PocketOrange,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = PocketOrange,
                )
                if (supervisorSnapshot.statusDetail.isNotBlank()) {
                    val safeDetail = remember(supervisorSnapshot.statusDetail) {
                        UiDisplaySafety.sanitizeForDisplay(supervisorSnapshot.statusDetail)
                    }
                    Text(
                        text = safeDetail,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Filter chips (All vs individual AI agents)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LiveFilterChip(
                label = "ทั้งหมด (${enabledAgents.size})",
                selected = selectedFilter == null,
                accentColor = PocketOrange,
                isActive = isTeamRunning,
                onClick = { selectedFilter = null },
            )
            enabledAgents.forEach { ag ->
                val accent = agentSlotAccentColor(ag.config.slot)
                LiveFilterChip(
                    label = ag.config.name.ifBlank { ag.config.slot.id },
                    selected = selectedFilter == ag.config.slot,
                    accentColor = accent,
                    isActive = ag.isWorking,
                    onClick = {
                        selectedFilter = if (selectedFilter == ag.config.slot) null else ag.config.slot
                    },
                )
            }
        }

        HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

        // Per-agent live status & log cards
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(visibleAgents, key = { it.config.slot.id }) { agent ->
                val logs = agentLiveLogs[agent.config.slot].orEmpty()
                val healthRecord = supervisorSnapshot?.agentHealth?.get(agent.config.slot.id)
                val isExpanded = expandedCards[agent.config.slot] ?: (selectedFilter != null)
                AgentLiveLogCard(
                    agent = agent,
                    logs = logs,
                    healthRecord = healthRecord,
                    modelVerificationState = modelVerificationStates[agent.config.slot.id] ?: ModelVerificationState(),
                    onRetestModel = onRetestAgentModel?.let { cb -> { cb(agent.config.slot) } },
                    expanded = isExpanded,
                    onToggleExpand = {
                        expandedCards[agent.config.slot] = !isExpanded
                    },
                )
            }
        }
    }
}

@Composable
private fun LiveFilterChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (selected) accentColor.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (selected) 1.2.dp else 0.8.dp,
            color = if (selected) accentColor else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (isActive) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(OrqenShapes.StatusIndicator)
                        .background(Color(0xFF4ADE80)),
                )
            }
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) accentColor else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun AgentLiveLogCard(
    agent: AgentState,
    logs: List<String>,
    healthRecord: AgentHealthRecord? = null,
    modelVerificationState: ModelVerificationState = ModelVerificationState(),
    onRetestModel: (() -> Unit)? = null,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val accent = agentSlotAccentColor(agent.config.slot)
    val resolvedStatus = remember(agent, healthRecord, modelVerificationState) {
        ModelHealthUiResolver.resolveAgentStatus(
            agent = agent,
            healthRecord = healthRecord,
            verificationState = modelVerificationState,
            isProviderConnected = healthRecord?.healthState != AgentHealthState.UNAVAILABLE,
        )
    }
    val act = agent.activityState.activity
    val statusColor = when {
        resolvedStatus.showRecoveredGreenBanner -> OrqenSemanticColors.ConnectedGreenBright
        resolvedStatus.isTestingNow -> OrqenSemanticColors.TestingAmber
        else -> when (act) {
            ActivityType.WRITING_CODE,
            ActivityType.REVIEWING,
            ActivityType.FIXING_BUG,
            ActivityType.ANALYZING,
            ActivityType.PLANNING,
            ActivityType.BUILDING_APK,
            -> Color(0xFF4ADE80)
            ActivityType.ERROR -> Color(0xFFF87171)
            ActivityType.PAUSED -> Color(0xFFFBBF24)
            else -> Color(0xFF94A3B8)
        }
    }
    val statusLabel = when {
        resolvedStatus.showRecoveredGreenBanner -> resolvedStatus.statusBadgeLabel
        resolvedStatus.isTestingNow -> resolvedStatus.statusBadgeLabel
        else -> when (act) {
            ActivityType.WRITING_CODE -> "กำลังเขียนโค้ด"
            ActivityType.REVIEWING -> "กำลังตรวจสอบ/QA"
            ActivityType.FIXING_BUG -> "กำลังแก้บั๊ก"
            ActivityType.ANALYZING -> "กำลังวิเคราะห์"
            ActivityType.PLANNING -> "กำลังวางแผน"
            ActivityType.BUILDING_APK -> "กำลังบิลด์ APK"
            ActivityType.ERROR -> "เกิดข้อผิดพลาด"
            ActivityType.PAUSED -> "หยุดชั่วคราว"
            else -> "รอรับงาน"
        }
    }
    val statusIcon = when {
        resolvedStatus.showRecoveredGreenBanner -> Icons.Default.CheckCircle
        resolvedStatus.isTestingNow -> Icons.Default.HourglassEmpty
        else -> when (act) {
            ActivityType.ERROR -> Icons.Default.ErrorOutline
            ActivityType.PAUSED -> Icons.Default.PauseCircle
            ActivityType.WAITING -> Icons.Default.HourglassEmpty
            ActivityType.COMPLETED -> Icons.Default.CheckCircle
            else -> Icons.Default.Build
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (agent.isWorking) 1.2.dp else 0.8.dp,
            color = if (agent.isWorking) accent.copy(alpha = 0.75f) else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Agent identity + live status pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(OrqenShapes.StatusIndicator)
                        .background(accent),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = agent.config.name.ifBlank { agent.config.slot.id },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                        Text(
                            text = agent.config.role.title,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "${agent.config.providerId} · ${agent.config.modelId.ifBlank { "default" }}",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusColor.copy(alpha = 0.16f),
                    border = BorderStroke(0.7.dp, statusColor.copy(alpha = 0.6f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = statusLabel,
                            tint = statusColor,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = statusLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                        )
                    }
                }
            }

            // Current task, recovery health state & active tool/action
            val currentTask = remember(agent.activityState.currentTask) {
                UiDisplaySafety.sanitizeForDisplay(agent.activityState.currentTask).trim()
            }
            val lastAction = remember(agent.activityState.lastAction) {
                UiDisplaySafety.sanitizeForDisplay(agent.activityState.lastAction).trim()
            }
            val degradedHealth = if (resolvedStatus.showRecoveredGreenBanner || !resolvedStatus.showProblemBanner) {
                null
            } else {
                healthRecord?.takeIf {
                    it.healthState in setOf(
                        AgentHealthState.RECOVERING,
                        AgentHealthState.RATE_LIMITED,
                        AgentHealthState.TIMEOUT,
                        AgentHealthState.SUSPECTED_STALL,
                        AgentHealthState.PROVIDER_ERROR,
                        AgentHealthState.UNAVAILABLE,
                    )
                }
            }
            if (degradedHealth != null || (resolvedStatus.showProblemBanner && modelVerificationState.phase != ModelVerificationPhase.UNUSABLE)) {
                val healthColor = when (degradedHealth?.healthState) {
                    AgentHealthState.RECOVERING -> OrqenSemanticColors.TestingAmber
                    AgentHealthState.RATE_LIMITED,
                    AgentHealthState.SUSPECTED_STALL,
                    -> OrqenSemanticColors.TestingAmber
                    else -> OrqenSemanticColors.AlertRed
                }
                val healthLabel = if (degradedHealth != null) {
                    remember(degradedHealth.healthState, degradedHealth.consecutiveFailures) {
                        UiDisplaySafety.formatHealthBadgeLabel(
                            state = degradedHealth.healthState,
                            consecutiveFailures = degradedHealth.consecutiveFailures,
                        )
                    }
                } else {
                    resolvedStatus.statusBadgeLabel
                }
                val recentErr = if (degradedHealth != null) {
                    remember(degradedHealth.recentProviderErrors) {
                        degradedHealth.recentProviderErrors.lastOrNull()?.let {
                            UiDisplaySafety.sanitizeAndBoundLine(it, maxChars = 160)
                        }.orEmpty()
                    }
                } else {
                    resolvedStatus.detailMessage
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(healthColor.copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = healthLabel,
                        tint = healthColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = healthLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = healthColor,
                        )
                        if (recentErr.isNotBlank()) {
                            Text(
                                text = recentErr,
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onRetestModel != null && resolvedStatus.canRetestModel) {
                        ModelRetestActionButton(
                            isTesting = resolvedStatus.isTestingNow,
                            onClick = onRetestModel,
                            compact = true,
                        )
                    }
                }
            }
            if (modelVerificationState.phase != ModelVerificationPhase.IDLE) {
                ModelVerificationStatusChip(
                    state = modelVerificationState,
                    onRetestModel = onRetestModel,
                )
            }
            if (currentTask.isNotBlank() || lastAction.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (currentTask.isNotBlank()) {
                        Text(
                            text = "งาน: $currentTask",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (lastAction.isNotBlank()) {
                        Text(
                            text = "สถานะล่าสุด: $lastAction",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Per-agent live log console
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(OrqenObsidian)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpand() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = "Logs",
                            tint = accent,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Live Log (${logs.size} รายการ)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFE2E8F0),
                        )
                    }
                    if (logs.size > 5) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (expanded) "ย่อ" else "ดูทั้งหมด",
                                fontSize = 10.sp,
                                color = PocketOrange,
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = PocketOrange,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }

                if (logs.isEmpty()) {
                    Text(
                        text = "ยังไม่มี log การทำงานล่าสุด — รอรับงานจาก Supervisor",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF64748B),
                    )
                } else {
                    val displayed = remember(logs, expanded) {
                        UiDisplaySafety.boundLogWindow(
                            lines = logs,
                            maxLines = if (expanded) UiDisplaySafety.DEFAULT_MAX_LOG_LINES else 5,
                            maxCharsPerLine = UiDisplaySafety.DEFAULT_MAX_LOG_LINE_CHARS,
                        )
                    }
                    displayed.forEach { entry ->
                        val lineColor = when {
                            entry.contains("ERROR", ignoreCase = true) ||
                                entry.contains("FAILED", ignoreCase = true) ||
                                entry.contains("REJECTED", ignoreCase = true) -> Color(0xFFFCA5A5)
                            entry.contains("TOOL_", ignoreCase = true) ||
                                entry.contains("AUTO_UNBLOCK", ignoreCase = true) -> Color(0xFFFCD34D)
                            entry.contains("COMPLETED", ignoreCase = true) ||
                                entry.contains("PASSED", ignoreCase = true) -> Color(0xFF86EFAC)
                            else -> Color(0xFFCBD5E1)
                        }
                        Text(
                            text = entry,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            color = lineColor,
                        )
                    }
                }
            }
        }
    }
}

private fun agentSlotAccentColor(slot: AgentSlot): Color = when (slot) {
    AgentSlot.AGENT_1 -> Color(0xFFF97316) // SPV / Manager - Orange
    AgentSlot.AGENT_2 -> Color(0xFF38BDF8) // Dev - Sky Blue
    AgentSlot.AGENT_3 -> Color(0xFFA78BFA) // Specialist - Purple
    AgentSlot.AGENT_4 -> Color(0xFF4ADE80) // Tester - Emerald Green
}
