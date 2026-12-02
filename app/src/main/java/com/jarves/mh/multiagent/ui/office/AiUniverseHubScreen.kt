package com.jarves.mh.multiagent.ui.office

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.model.Project
import com.jarves.mh.multiagent.engine.MultiPartExecutionPlan
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent
import com.jarves.mh.multiagent.office.OfficePersistenceManager
import com.jarves.mh.multiagent.office.UniverseViewMode
import com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot
import com.jarves.mh.multiagent.tasks.TeamTask
import com.jarves.mh.multiagent.ui.AiUniverse3DScreen
import com.jarves.mh.provider.core.ProviderConfig
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Top-level AI Universe Hub hosting two independent, switchable views:
 * 1. [UniverseViewMode.GALAXY] — Existing [AiUniverse3DScreen] star constellation (untouched).
 * 2. [UniverseViewMode.OFFICE] — Living Isometric Pixel-Art [AiOfficeScreen].
 */
@Composable
fun AiUniverseHubScreen(
    activeProject: Project?,
    allProjects: List<Project>,
    workspaceDir: File,
    agents: List<AgentState>,
    tasks: List<TeamTask>,
    multiPartPlan: MultiPartExecutionPlan?,
    activeSnapshot: SupervisorUiSnapshot?,
    collaborationEvents: List<PrioritizedCollaborationEvent>,
    providerConfigs: List<ProviderConfig>,
    isTeamRunning: Boolean,
    ownerName: String = "",
    activeChatTargetSlots: Set<AgentSlot> = emptySet(),
    onSelectProject: (Project) -> Unit = {},
    onOpenAgentConfig: (AgentSlot) -> Unit = {},
    onOpenChat: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    val persistence = remember(workspaceDir.absolutePath) {
        OfficePersistenceManager(File(workspaceDir, ".orqen/ai_office_config.json"))
    }
    var selectedViewMode by rememberSaveable(activeProject?.id) {
        mutableStateOf(UniverseViewMode.GALAXY)
    }
    var hasUserSwitched by remember(activeProject?.id) { mutableStateOf(false) }

    LaunchedEffect(workspaceDir.absolutePath) {
        val loaded = withContext(Dispatchers.IO) { persistence.load() }
        if (!hasUserSwitched) {
            selectedViewMode = loaded.lastViewMode
        }
    }

    val onSwitchViewMode: (UniverseViewMode) -> Unit = { nextMode ->
        hasUserSwitched = true
        selectedViewMode = nextMode
        coroutineScope.launch(Dispatchers.IO) {
            val current = persistence.load()
            persistence.save(current.copy(lastViewMode = nextMode))
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Two-tab AI Universe Mode Selector (AI Galaxy | AI Office)
        Surface(
            color = if (selectedViewMode == UniverseViewMode.OFFICE) {
                OfficePixelArtPalette.HudSurface
            } else {
                Color(0xFF050A18)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f),
                    border = BorderStroke(
                        width = 0.9.dp,
                        color = if (selectedViewMode == UniverseViewMode.OFFICE) {
                            OfficePixelArtPalette.HudBorder
                        } else {
                            Color(0xFF334155)
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        UniverseModeTab(
                            label = stringResource(R.string.universe_tab_galaxy),
                            icon = Icons.Default.AutoAwesome,
                            selected = selectedViewMode == UniverseViewMode.GALAXY,
                            selectedAccent = Color(0xFF38BDF8),
                            onClick = { onSwitchViewMode(UniverseViewMode.GALAXY) },
                        )
                        UniverseModeTab(
                            label = stringResource(R.string.universe_tab_office),
                            icon = Icons.Default.Apartment,
                            selected = selectedViewMode == UniverseViewMode.OFFICE,
                            selectedAccent = Color(0xFFD97706),
                            onClick = { onSwitchViewMode(UniverseViewMode.OFFICE) },
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (selectedViewMode) {
                UniverseViewMode.GALAXY -> AiUniverse3DScreen(
                    activeProject = activeProject,
                    allProjects = allProjects,
                    agents = agents,
                    tasks = tasks,
                    multiPartPlan = multiPartPlan,
                    activeSnapshot = activeSnapshot,
                    collaborationEvents = collaborationEvents,
                    providerConfigs = providerConfigs,
                    isTeamRunning = isTeamRunning,
                    ownerName = ownerName,
                    activeChatTargetSlots = activeChatTargetSlots,
                    onSelectProject = onSelectProject,
                    onOpenAgentConfig = onOpenAgentConfig,
                )

                UniverseViewMode.OFFICE -> AiOfficeScreen(
                    workspaceDir = workspaceDir,
                    agents = agents,
                    tasks = tasks,
                    activeSnapshot = activeSnapshot,
                    collaborationEvents = collaborationEvents,
                    isTeamRunning = isTeamRunning,
                    ownerName = ownerName,
                    activeChatTargetSlots = activeChatTargetSlots,
                    onOpenChat = onOpenChat,
                    onOpenAgentConfig = onOpenAgentConfig,
                    currentViewModeProvider = { selectedViewMode },
                )
            }
        }
    }
}

@Composable
private fun UniverseModeTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    selectedAccent: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) selectedAccent.copy(alpha = 0.22f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, selectedAccent.copy(alpha = 0.8f)) else null,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) selectedAccent else Color(0xFF94A3B8),
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = if (selected) Color.White else Color(0xFF94A3B8),
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}
