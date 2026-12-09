package com.jarves.mh.multiagent.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.ui.viewinterop.AndroidView
import com.jarves.mh.R
import com.jarves.mh.model.Project
import com.jarves.mh.multiagent.chat.GroupChatMessage
import com.jarves.mh.multiagent.chat.GroupMessageType
import com.jarves.mh.multiagent.chat.ProjectBackNavigationAction
import com.jarves.mh.multiagent.chat.ProjectChatSession
import com.jarves.mh.multiagent.chat.ProjectWorkspaceNavigationPolicy
import com.jarves.mh.multiagent.git.GitPushPromptState
import com.jarves.mh.multiagent.locks.FileLock
import com.jarves.mh.multiagent.model.*
import com.jarves.mh.multiagent.supervisor.ContinuousExecutionConfig
import com.jarves.mh.multiagent.tasks.ProjectPart
import com.jarves.mh.multiagent.tasks.TeamTask
import com.jarves.mh.multiagent.ui.workspace.EditorSyncBanner
import com.jarves.mh.multiagent.ui.workspace.EditorSyncStatus
import com.jarves.mh.multiagent.ui.workspace.LiveEditorState
import com.jarves.mh.multiagent.ui.workspace.LiveFileEditorSyncEngine
import com.jarves.mh.multiagent.ui.workspace.LocalGitStatusDialog
import com.jarves.mh.multiagent.ui.workspace.LocalGitStatusReader
import com.jarves.mh.multiagent.ui.workspace.LocalGitStatusSnapshot
import com.jarves.mh.multiagent.ui.workspace.LocalWorkspaceFileWatcher
import com.jarves.mh.multiagent.ui.workspace.UnsavedChangesDialog
import com.jarves.mh.multiagent.ui.workspace.WorkspaceFileNode
import com.jarves.mh.multiagent.ui.workspace.WorkspaceFileTreeLoader
import com.jarves.mh.multiagent.ui.workspace.WorkspaceSyncStatusBar
import com.jarves.mh.multiagent.ui.workspace.WatcherTransportMode
import com.jarves.mh.network.GitHubRepository
import com.jarves.mh.provider.core.EstimatedUsage
import com.jarves.mh.provider.core.LocalUsage
import com.jarves.mh.provider.core.OfficialQuota
import com.jarves.mh.provider.core.ProviderConfig
import com.jarves.mh.runtime.AntigravityAuthState
import com.jarves.mh.ui.FileTypeIcon
import com.jarves.mh.ui.GitHubAuthStatus
import com.jarves.mh.ui.theme.OrqenObsidian
import com.jarves.mh.ui.theme.OrqenSurface
import com.jarves.mh.ui.theme.PocketOrange
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TeamWorkspaceTab(val icon: ImageVector) {
    CHAT(Icons.AutoMirrored.Filled.Chat),
    FILES(Icons.Default.Folder),
    SUPERVISOR(Icons.Default.Hub),
    TERMINAL(Icons.Default.Terminal),
    PREVIEW(Icons.Default.Preview),
    SETTINGS(Icons.Default.Settings),
}

/**
 * Snapshot of the user's current view inside a Team Project Workspace so Back navigation always
 * returns to the exact previous screen/tab (e.g. Live Logs -> previous tab, Manager -> Chat)
 * instead of jumping straight back to the first/home screen.
 */
data class WorkspaceNavState(
    val tab: TeamWorkspaceTab = TeamWorkspaceTab.CHAT,
    val liveLogsOpen: Boolean = false,
    val mcpSettingsOpen: Boolean = false,
)

class WorkspaceNavigationBackStack(
    initial: WorkspaceNavState = WorkspaceNavState(),
) {
    private val history = ArrayDeque<WorkspaceNavState>()
    var current: WorkspaceNavState = initial
        private set

    fun navigateTo(next: WorkspaceNavState): WorkspaceNavState {
        if (next == current) return current
        history.addLast(current)
        if (history.size > 32) {
            history.removeFirst()
        }
        current = next
        return current
    }

    fun popBack(): WorkspaceNavState? {
        val previous = history.removeLastOrNull() ?: return null
        current = previous
        return previous
    }

    fun depth(): Int = history.size
}

/**
 * Full 5-tab AI Team Project Workspace (mirrors Solo Workspace UX):
 * 1. Chat (Unified CEO + Agents Group Chat with live owner steering)
 * 2. Files (Browse & edit real files in /team_workspaces/<projectId>)
 * 3. Terminal (Run real Linux PRoot commands inside /team_workspaces/<projectId>)
 * 4. Preview (Dual-mode: Web Preview + Android App UI Preview)
 * 5. Settings (Configure 2-4 AI agents, roles, models, isolated accounts, quota, feed)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamWorkspaceScreen(
    project: Project,
    projects: List<Project>,
    soloProjects: List<Project>,
    agents: List<AgentState>,
    tasks: List<TeamTask>,
    parts: List<ProjectPart>,
    currentPartNumber: Int,
    fileLocks: List<FileLock>,
    messages: List<GroupChatMessage>,
    agentLiveLogs: Map<AgentSlot, List<String>> = emptyMap(),
    teamTerminalOutput: String,
    teamTerminalRunning: Boolean,
    isTeamRunning: Boolean,
    teamBannerHealth: TeamBannerHealth = TeamBannerHealth.RUNNING,
    teamBannerMessage: String? = null,
    teamBannerDetail: String? = null,
    ownerName: String = "",
    typingAgentName: String? = null,
    typingAgentSlot: AgentSlot? = null,
    typingAgents: Map<AgentSlot, String> = emptyMap(),
    streamingAgentName: String? = null,
    streamingAgentSlot: AgentSlot? = null,
    streamingText: String = "",
    awaitingStartConfirmation: Boolean = false,
    hasGitRemote: Boolean = false,
    gitPushRunning: Boolean = false,
    autoPushGitEnabled: Boolean = false,
    parallelSwarmEnabled: Boolean = true,
    onToggleParallelSwarm: (Boolean) -> Unit = {},
    collaborationEvents: List<com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent> = emptyList(),
    runningTeamProjectId: String?,
    runningTeamProjectName: String?,
    activeSupervisedTaskId: String? = null,
    supervisorSnapshots: Map<String, com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot> = emptyMap(),
    modelVerificationStates: Map<String, ModelVerificationState> = emptyMap(),
    onRetestAgentModel: ((AgentSlot) -> Unit)? = null,
    pendingDirectivesCount: Int,
    officialQuota: OfficialQuota?,
    estimatedUsage: EstimatedUsage?,
    localUsage: LocalUsage,
    providerConfigs: List<ProviderConfig>,
    teamAgentAntigravityAuth: Map<AgentSlot, AntigravityAuthState>,
    defaultAntigravityAuth: AntigravityAuthState,
    hasProviderApiKey: (String) -> Boolean,
    allProviderQuotas: Map<String, OfficialQuota>,
    allProviderEstimated: Map<String, EstimatedUsage>,
    continuousConfig: ContinuousExecutionConfig,
    githubAuthStatus: GitHubAuthStatus,
    githubLogin: String?,
    githubUserCode: String?,
    githubMessage: String?,
    githubRepositories: List<GitHubRepository>,
    githubRepositoriesLoading: Boolean,
    gitCloneRunning: Boolean,
    projectImporting: Boolean,
    onBackToFolders: () -> Unit,
    onSendGroupMessage: (text: String, type: GroupMessageType, targetSlot: AgentSlot?) -> Unit,
    onSendGroupMessageWithImages: ((text: String, type: GroupMessageType, targetSlot: AgentSlot?, imageUris: List<Uri>) -> Unit)? = null,
    onClearGroupChat: () -> Unit = {},
    chatSessions: List<ProjectChatSession> = emptyList(),
    activeChatId: String? = null,
    isChatHistoryLoading: Boolean = false,
    onNewChat: (() -> Unit)? = null,
    onSelectChat: ((String) -> Unit)? = null,
    onPushToGit: (gitUrl: String?) -> Unit = {},
    gitPushAuthPrompt: GitPushPromptState = GitPushPromptState(),
    onConnectGitHubForPush: (() -> Unit)? = null,
    onDismissGitPushAuthPrompt: () -> Unit = {},
    onCommitLocalCheckpoint: (message: String, onDone: (String) -> Unit) -> Unit = { _, onDone -> onDone("Commit handler not configured") },
    onSafePullFromGit: (onDone: (String) -> Unit) -> Unit = { onDone -> onDone("Pull handler not configured") },
    onOpenArtifactUrl: (String) -> Unit = {},
    onSaveAbsoluteFileCopy: (sourcePath: String, destUri: Uri) -> Unit = { _, _ -> },
    apkDeliveryState: ApkDeliveryUiState? = null,
    onRetryApkDelivery: (() -> Unit)? = null,
    onDismissApkDelivery: (() -> Unit)? = null,
    managerQueueSnapshot: com.jarves.mh.multiagent.engine.ManagerTaskQueueSnapshot? = null,
    onToggleAutoPushGit: (Boolean) -> Unit = {},
    onRunTeamTerminalCommand: (String) -> Unit,
    onClearTeamTerminal: () -> Unit,
    onJumpToRunningProject: () -> Unit,
    onSelectProject: (Project) -> Unit,
    onCreateProject: (String) -> Unit,
    onCloneFromSolo: (Project) -> Unit,
    onDeleteTeamProject: (Project) -> Unit,
    onImportZip: (Uri) -> Unit,
    onCloneGit: (String) -> Unit,
    onStartGitHubLogin: () -> Unit,
    onGenerateNewGitHubCode: () -> Unit,
    onRefreshGitHub: () -> Unit,
    onDisconnectGitHub: () -> Unit,
    onCloneGitHub: (GitHubRepository) -> Unit,
    onAddAgent: () -> Unit,
    onRemoveAgent: (AgentSlot) -> Unit,
    onUpdateContinuousConfig: (ContinuousExecutionConfig) -> Unit,
    onStartTeam: () -> Unit,
    isTeamPaused: Boolean = false,
    onPauseTeam: () -> Unit,
    onResumeTeam: () -> Unit,
    onStopTeam: () -> Unit,
    onOpenAgentDetail: (AgentSlot) -> Unit,
    onToggleAgentEnabled: (AgentSlot) -> Unit,
    onOpenQuotaDashboard: () -> Unit,
    onOpenActivityFeed: () -> Unit,
    onClearCollaborationEvents: () -> Unit = {},
    onReleaseFileLock: (String, AgentSlot) -> Unit,
    onNextPart: () -> Unit,
    mcpManager: com.jarves.mh.mcp.McpConnectionManager? = null,
    onOpenGlobalMcpSettings: () -> Unit = {},
    onAutoOptimizeModels: () -> Unit = {},
    onUploadTeamFiles: (parentRelPath: String, uris: List<Uri>, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onCreateTeamFolder: (parentRelPath: String, folderName: String, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onRenameTeamEntry: (relPath: String, newName: String, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onDeleteTeamEntry: (relPath: String, onDone: () -> Unit) -> Unit = { _, _ -> },
    onSaveTeamFileCopy: (relPath: String, destUri: Uri) -> Unit = { _, _ -> },
    onShareTeamFile: (relPath: String) -> Unit = {},
    onDownloadTeamZip: (relPaths: List<String>, destUri: Uri) -> Unit = { _, _ -> },
    initialChatDraft: String = "",
    onChatDraftChanged: (String) -> Unit = {},
    onStartImplementation: (() -> Unit)? = null,
    onCancelThinkingAgent: (AgentSlot) -> Unit = {},
    onOpenLiveVoice: () -> Unit = {},
) {
    val navBackStack = remember(project.id) { WorkspaceNavigationBackStack() }
    var activeTab by rememberSaveable(project.id) { mutableStateOf(TeamWorkspaceTab.CHAT) }
    var showTeamMcpSettings by remember { mutableStateOf(false) }
    var showLiveLogsOverlay by rememberSaveable(project.id) { mutableStateOf(false) }
    var showGitHubPushConnectDialog by remember { mutableStateOf(false) }

    fun applyNavState(next: WorkspaceNavState) {
        activeTab = next.tab
        showLiveLogsOverlay = next.liveLogsOpen
        showTeamMcpSettings = next.mcpSettingsOpen
    }

    fun navigateWorkspaceTo(
        tab: TeamWorkspaceTab = activeTab,
        liveLogsOpen: Boolean = false,
        mcpSettingsOpen: Boolean = false,
    ) {
        val next = navBackStack.navigateTo(
            WorkspaceNavState(
                tab = tab,
                liveLogsOpen = liveLogsOpen,
                mcpSettingsOpen = mcpSettingsOpen,
            ),
        )
        applyNavState(next)
    }

    fun navigateWorkspaceBack() {
        val popped = navBackStack.popBack()
        if (popped != null) {
            applyNavState(popped)
        } else if (showLiveLogsOverlay) {
            showLiveLogsOverlay = false
        } else if (showTeamMcpSettings) {
            showTeamMcpSettings = false
        } else {
            onBackToFolders()
        }
    }

    val chatListState = rememberSaveable(project.id, activeChatId, saver = LazyListState.Saver) { LazyListState() }
    var chatInitialScrollDone by rememberSaveable(project.id, activeChatId) { mutableStateOf(false) }
    var pendingFileToOpen by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val canonicalWorkspace = remember(project.id, project.slug) {
        val safeId = com.jarves.mh.multiagent.workspace.CanonicalWorkspaceResolver.sanitizeProjectDirId(project.id)
        val guestSlug = com.jarves.mh.multiagent.workspace.CanonicalWorkspaceResolver.sanitizeGuestSlug(
            project.slug.ifBlank { safeId },
        )
        val hostDir = File(
            File(context.filesDir, com.jarves.mh.multiagent.workspace.CanonicalWorkspaceResolver.TEAM_WORKSPACES_ROOT_NAME),
            safeId,
        )
        com.jarves.mh.multiagent.workspace.CanonicalWorkspace(
            projectId = safeId,
            hostDir = hostDir,
            guestSlug = guestSlug,
            guestMountPath = "/workspace/$guestSlug",
        )
    }
    val workspaceDir = canonicalWorkspace.hostDir
    LaunchedEffect(workspaceDir.path) {
        withContext(Dispatchers.IO) {
            runCatching { if (!workspaceDir.exists()) workspaceDir.mkdirs() }
        }
    }

    // Resolve encrypted ApiKeyVault lookups off the Main Thread so entering a project or switching
    // tabs never triggers AndroidKeyStore Binder IPC / AES-GCM decryption during Compose layout.
    val providerIdsToProbe = remember(providerConfigs, agents) {
        (providerConfigs.map { it.id } + agents.map { it.config.providerId }).distinct().sorted()
    }
    val resolvedApiKeyPresence by produceState<Map<String, Boolean>?>(
        initialValue = null,
        key1 = providerIdsToProbe,
        key2 = hasProviderApiKey,
    ) {
        value = withContext(Dispatchers.IO) {
            providerIdsToProbe.associateWith { id ->
                runCatching { hasProviderApiKey(id) }.getOrDefault(false)
            }
        }
    }
    val fastHasProviderApiKey: (String) -> Boolean = remember(resolvedApiKeyPresence) {
        { id -> resolvedApiKeyPresence?.get(id) == true }
    }

    BackHandler {
        navigateWorkspaceBack()
    }

    val effectiveConnectGitHubForPush: () -> Unit = onConnectGitHubForPush ?: onStartGitHubLogin

    GitPushAuthPromptDialog(
        prompt = gitPushAuthPrompt,
        onConnectGitHub = {
            showGitHubPushConnectDialog = true
            effectiveConnectGitHubForPush()
        },
        onDismiss = onDismissGitPushAuthPrompt,
    )

    if (showGitHubPushConnectDialog) {
        GitHubPushConnectProgressDialog(
            githubAuthStatus = githubAuthStatus,
            githubLogin = githubLogin,
            githubUserCode = githubUserCode,
            githubMessage = githubMessage,
            canRetryPush = hasGitRemote,
            gitPushRunning = gitPushRunning,
            onRetryLogin = effectiveConnectGitHubForPush,
            onGenerateNewCode = onGenerateNewGitHubCode,
            onPushNow = { onPushToGit(null) },
            onDismiss = { showGitHubPushConnectDialog = false },
        )
    }

    val teamKeyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val topLeftBackAction = ProjectWorkspaceNavigationPolicy.resolveTopLeftArrowAction(
                        liveLogsOpen = showLiveLogsOverlay,
                        mcpSettingsOpen = showTeamMcpSettings,
                    )
                    Surface(
                        shape = OrqenShapes.IconMedium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .size(34.dp)
                            .clickable {
                                when (topLeftBackAction) {
                                    ProjectBackNavigationAction.EXIT_PROJECT_TO_HOME -> onBackToFolders()
                                    ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK -> navigateWorkspaceBack()
                                }
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = if (topLeftBackAction == ProjectBackNavigationAction.EXIT_PROJECT_TO_HOME) {
                                    "Back to projects"
                                } else {
                                    "Back"
                                },
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Text(
                        text = if (showLiveLogsOverlay) {
                            "Live Logs"
                        } else when (activeTab) {
                            TeamWorkspaceTab.CHAT -> stringResource(R.string.tab_chat)
                            TeamWorkspaceTab.FILES -> stringResource(R.string.tab_files)
                            TeamWorkspaceTab.TERMINAL -> stringResource(R.string.tab_terminal)
                            TeamWorkspaceTab.SUPERVISOR -> stringResource(R.string.tab_manager)
                            TeamWorkspaceTab.PREVIEW -> stringResource(R.string.tab_preview)
                            TeamWorkspaceTab.SETTINGS -> stringResource(R.string.tab_settings)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    val liveWorkingCount = remember(agents) { agents.count { it.config.isEnabled && it.isWorking } }
                    val liveEnabledCount = remember(agents) { agents.count { it.config.isEnabled } }
                    Surface(
                        shape = OrqenShapes.Badge,
                        color = if (showLiveLogsOverlay) PocketOrange.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            0.8.dp,
                            if (showLiveLogsOverlay || liveWorkingCount > 0) Color(0xFF22C55E).copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.clickable {
                            if (showLiveLogsOverlay) {
                                navigateWorkspaceBack()
                            } else {
                                navigateWorkspaceTo(tab = activeTab, liveLogsOpen = true, mcpSettingsOpen = false)
                            }
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(OrqenShapes.StatusIndicator)
                                    .background(if (liveWorkingCount > 0) Color(0xFF4ADE80) else Color(0xFF94A3B8)),
                            )
                            Text(
                                text = if (liveWorkingCount > 0) "Live $liveWorkingCount/$liveEnabledCount" else "Live Logs",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                    Surface(
                        shape = OrqenShapes.Badge,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                        modifier = Modifier.clickable { onOpenLiveVoice() },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = stringResource(R.string.live_voice),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = stringResource(R.string.live_voice),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                )
            }
        },
        bottomBar = {
            if (!teamKeyboardVisible) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    TeamWorkspaceTab.entries.forEach { tab ->
                        val labelText = when (tab) {
                            TeamWorkspaceTab.CHAT -> stringResource(R.string.tab_chat)
                            TeamWorkspaceTab.FILES -> stringResource(R.string.tab_files)
                            TeamWorkspaceTab.TERMINAL -> stringResource(R.string.tab_terminal)
                            TeamWorkspaceTab.SUPERVISOR -> stringResource(R.string.tab_manager)
                            TeamWorkspaceTab.PREVIEW -> stringResource(R.string.tab_preview)
                            TeamWorkspaceTab.SETTINGS -> stringResource(R.string.tab_settings)
                        }
                        NavigationBarItem(
                            selected = !showLiveLogsOverlay && activeTab == tab,
                            onClick = {
                                if (showLiveLogsOverlay || activeTab != tab || showTeamMcpSettings) {
                                    navigateWorkspaceTo(tab = tab, liveLogsOpen = false, mcpSettingsOpen = false)
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = labelText) },
                            label = { Text(labelText, fontSize = 10.sp, maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimary,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                indicatorColor = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .then(if (teamKeyboardVisible) Modifier.navigationBarsPadding() else Modifier),
        ) {
            var workspaceBounds by remember { mutableStateOf(IntSize.Zero) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { workspaceBounds = it },
            ) {
            if (showLiveLogsOverlay) {
                val activeSnap = activeSupervisedTaskId?.let { supervisorSnapshots[it] }
                    ?: supervisorSnapshots.values.lastOrNull()
                TeamLiveLogsScreen(
                    projectName = project.name,
                    agents = agents,
                    agentLiveLogs = agentLiveLogs,
                    isTeamRunning = isTeamRunning && runningTeamProjectId == project.id,
                    supervisorSnapshot = activeSnap,
                    modelVerificationStates = modelVerificationStates,
                    onRetestAgentModel = onRetestAgentModel,
                    onClose = { navigateWorkspaceBack() },
                )
            } else when (activeTab) {
                TeamWorkspaceTab.CHAT -> {
                    val hasDisconnectedAgent = remember(
                        agents,
                        teamAgentAntigravityAuth,
                        defaultAntigravityAuth,
                        providerConfigs,
                        modelVerificationStates,
                        resolvedApiKeyPresence,
                    ) {
                        val keyPresence = resolvedApiKeyPresence
                        agents.filter { it.config.isEnabled }.any { agent ->
                            if (modelVerificationStates[agent.config.slot.id]?.phase == ModelVerificationPhase.READY) {
                                false
                            } else {
                                val cfg = providerConfigs.firstOrNull { it.id == agent.config.providerId }
                                val isAgy = agent.config.providerId == "preset-antigravity" || cfg?.type?.name == "ANTIGRAVITY"
                                if (isAgy) {
                                    val own = teamAgentAntigravityAuth[agent.config.slot]
                                    val eff = if (own != null && own.status != com.jarves.mh.runtime.AntigravityAuthStatus.SIGNED_OUT) own else defaultAntigravityAuth
                                    eff.status == com.jarves.mh.runtime.AntigravityAuthStatus.SIGNED_OUT || eff.status == com.jarves.mh.runtime.AntigravityAuthStatus.ERROR
                                } else {
                                    keyPresence != null && keyPresence[agent.config.providerId] != true
                                }
                            }
                        }
                    }
                    val effectiveHealth = when {
                        teamBannerHealth != TeamBannerHealth.RUNNING -> teamBannerHealth
                        hasDisconnectedAgent -> TeamBannerHealth.DISCONNECTED
                        else -> TeamBannerHealth.RUNNING
                    }
                    CentralGroupChatScreen(
                        teamName = project.name,
                        messages = messages,
                        agents = agents,
                        agentLiveLogs = agentLiveLogs,
                        isTeamRunning = isTeamRunning && runningTeamProjectId == project.id,
                        teamBannerHealth = effectiveHealth,
                        teamBannerMessage = teamBannerMessage,
                        teamBannerDetail = teamBannerDetail,
                        modelVerificationStates = modelVerificationStates,
                        onRetestAgentModel = onRetestAgentModel,
                        ownerName = ownerName,
                        typingAgentName = typingAgentName,
                        typingAgentSlot = typingAgentSlot,
                        typingAgents = typingAgents,
                        streamingAgentName = streamingAgentName,
                        streamingAgentSlot = streamingAgentSlot,
                        streamingText = streamingText,
                        awaitingStartConfirmation = awaitingStartConfirmation,
                        pendingDirectivesCount = pendingDirectivesCount,
                        listState = chatListState,
                        initialScrollDone = chatInitialScrollDone,
                        onInitialScrollDone = { chatInitialScrollDone = true },
                        onClearChat = onClearGroupChat,
                        chatSessions = chatSessions,
                        activeChatId = activeChatId,
                        isHistoryLoading = isChatHistoryLoading,
                        onNewChat = onNewChat,
                        onSelectChat = onSelectChat,
                        hasGitRemote = hasGitRemote,
                        gitPushRunning = gitPushRunning,
                        githubAuthStatus = githubAuthStatus,
                        githubLogin = githubLogin,
                        githubUserCode = githubUserCode,
                        githubMessage = githubMessage,
                        onConnectGitHubForPush = effectiveConnectGitHubForPush,
                        onGenerateNewGitHubCode = onGenerateNewGitHubCode,
                        parallelSwarmEnabled = parallelSwarmEnabled,
                        onToggleParallelSwarm = onToggleParallelSwarm,
                        onPushToGit = onPushToGit,
                        onOpenArtifactUrl = onOpenArtifactUrl,
                        apkDeliveryState = apkDeliveryState,
                        onRetryApkDelivery = onRetryApkDelivery,
                        onDismissApkDelivery = onDismissApkDelivery,
                        onOpenPreview = { navigateWorkspaceTo(tab = TeamWorkspaceTab.PREVIEW) },
                        onOpenFile = { path ->
                            pendingFileToOpen = path
                            navigateWorkspaceTo(tab = TeamWorkspaceTab.FILES)
                        },
                        draftConversationKey = "team:${project.id}:${activeChatId.orEmpty()}",
                        initialDraftText = initialChatDraft,
                        onDraftTextChanged = onChatDraftChanged,
                        onStartImplementation = onStartImplementation,
                        onCancelThinkingAgent = onCancelThinkingAgent,
                        showBackButton = false,
                        onSendMessageWithImages = onSendGroupMessageWithImages,
                        onSendMessage = onSendGroupMessage,
                        onOpenLiveVoice = onOpenLiveVoice,
                        onBack = { navigateWorkspaceBack() },
                        onExitProject = onBackToFolders,
                    )
                }

                TeamWorkspaceTab.FILES -> TeamFilesTab(
                    projectName = project.name,
                    workspaceDir = workspaceDir,
                    initialFilePathToOpen = pendingFileToOpen,
                    onConsumedInitialFile = { pendingFileToOpen = null },
                    hasGitRemote = hasGitRemote,
                    gitPushRunning = gitPushRunning,
                    autoPushGitEnabled = autoPushGitEnabled,
                    githubAuthStatus = githubAuthStatus,
                    githubLogin = githubLogin,
                    onConnectGitHub = {
                        showGitHubPushConnectDialog = true
                        effectiveConnectGitHubForPush()
                    },
                    onPushToGit = onPushToGit,
                    onCommitLocalCheckpoint = onCommitLocalCheckpoint,
                    onSafePullFromGit = onSafePullFromGit,
                    onOpenArtifactUrl = onOpenArtifactUrl,
                    apkDeliveryState = apkDeliveryState,
                    onSaveAbsoluteFileCopy = onSaveAbsoluteFileCopy,
                    onUploadFiles = onUploadTeamFiles,
                    onCreateFolder = onCreateTeamFolder,
                    onRenameEntry = onRenameTeamEntry,
                    onDeleteEntry = onDeleteTeamEntry,
                    onSaveFileCopy = onSaveTeamFileCopy,
                    onShareFile = onShareTeamFile,
                    onDownloadZip = onDownloadTeamZip,
                    onBack = onBackToFolders,
                )

                TeamWorkspaceTab.TERMINAL -> TeamTerminalTab(
                    projectName = project.name,
                    projectSlug = canonicalWorkspace.guestSlug,
                    output = teamTerminalOutput,
                    isRunning = teamTerminalRunning,
                    collaborationEvents = collaborationEvents,
                    onRunCommand = onRunTeamTerminalCommand,
                    onClear = onClearTeamTerminal,
                    onClearLogs = onClearCollaborationEvents,
                    onBack = onBackToFolders,
                )

                TeamWorkspaceTab.SUPERVISOR -> ManagerWorkspaceScreen(
                    project = project,
                    allProjects = projects,
                    workspaceDir = workspaceDir,
                    agents = agents,
                    tasks = tasks,
                    collaborationEvents = collaborationEvents,
                    providerConfigs = providerConfigs,
                    teamAgentAntigravityAuth = teamAgentAntigravityAuth,
                    defaultAntigravityAuth = defaultAntigravityAuth,
                    hasProviderApiKey = fastHasProviderApiKey,
                    activeSupervisedTaskId = activeSupervisedTaskId,
                    supervisorSnapshots = supervisorSnapshots,
                    queueSnapshot = managerQueueSnapshot,
                    modelVerificationStates = modelVerificationStates,
                    onRetestAgentModel = onRetestAgentModel,
                    isTeamRunning = isTeamRunning || awaitingStartConfirmation,
                    awaitingStartConfirmation = awaitingStartConfirmation,
                    ownerName = ownerName,
                    activeChatTargetSlots = buildSet {
                        addAll(typingAgents.keys)
                        typingAgentSlot?.let { add(it) }
                        streamingAgentSlot?.let { add(it) }
                    },
                    onSelectProject = onSelectProject,
                    onOpenAgentDetail = onOpenAgentDetail,
                    onOpenPlanFile = { rel ->
                        pendingFileToOpen = rel
                        navigateWorkspaceTo(tab = TeamWorkspaceTab.FILES)
                    },
                    onOpenChat = { navigateWorkspaceTo(tab = TeamWorkspaceTab.CHAT) },
                    onBack = { navigateWorkspaceBack() },
                )

                TeamWorkspaceTab.PREVIEW -> TeamDualPreviewTab(
                    projectName = project.name,
                    workspaceDir = workspaceDir,
                    onRunInTerminal = { cmd ->
                        onRunTeamTerminalCommand(cmd)
                        navigateWorkspaceTo(tab = TeamWorkspaceTab.TERMINAL)
                    },
                    onBack = { navigateWorkspaceBack() },
                )

                TeamWorkspaceTab.SETTINGS -> if (showTeamMcpSettings && mcpManager != null) {
                    TeamMcpSettingsScreen(
                        workspaceId = project.id,
                        teamName = project.name,
                        manager = mcpManager,
                        agents = agents,
                        onOpenGlobalMcpSettings = {
                            showTeamMcpSettings = false
                            onOpenGlobalMcpSettings()
                        },
                        onBack = { navigateWorkspaceBack() },
                    )
                } else TeamDashboardScreen(
                    teamName = project.name,
                    workspacePath = "/team_workspaces/${canonicalWorkspace.projectId} (PRoot: ${canonicalWorkspace.guestMountPath})",
                    projects = projects,
                    soloProjects = soloProjects,
                    activeProject = project,
                    githubAuthStatus = githubAuthStatus,
                    githubLogin = githubLogin,
                    githubUserCode = githubUserCode,
                    githubMessage = githubMessage,
                    githubRepositories = githubRepositories,
                    githubRepositoriesLoading = githubRepositoriesLoading,
                    gitCloneRunning = gitCloneRunning,
                    projectImporting = projectImporting,
                    agents = agents,
                    tasks = tasks,
                    parts = parts,
                    currentPartNumber = currentPartNumber,
                    fileLocks = fileLocks,
                    officialQuota = officialQuota,
                    estimatedUsage = estimatedUsage,
                    localUsage = localUsage,
                    providerConfigs = providerConfigs,
                    teamAgentAntigravityAuth = teamAgentAntigravityAuth,
                    defaultAntigravityAuth = defaultAntigravityAuth,
                    hasProviderApiKey = fastHasProviderApiKey,
                    allProviderQuotas = allProviderQuotas,
                    allProviderEstimated = allProviderEstimated,
                    continuousConfig = continuousConfig,
                    autoPushGitEnabled = autoPushGitEnabled,
                    onToggleAutoPushGit = onToggleAutoPushGit,
                    parallelSwarmEnabled = parallelSwarmEnabled,
                    onToggleParallelSwarm = onToggleParallelSwarm,
                    isTeamRunning = isTeamRunning || awaitingStartConfirmation,
                    runningTeamProjectId = runningTeamProjectId,
                    runningTeamProjectName = runningTeamProjectName,
                    activeSupervisedTaskId = activeSupervisedTaskId,
                    supervisorSnapshots = supervisorSnapshots,
                    modelVerificationStates = modelVerificationStates,
                    onRetestAgentModel = onRetestAgentModel,
                    onBackToProjects = onBackToFolders,
                    onJumpToRunningProject = onJumpToRunningProject,
                    onSelectProject = onSelectProject,
                    onCreateProject = onCreateProject,
                    onCloneFromSolo = onCloneFromSolo,
                    onDeleteTeamProject = onDeleteTeamProject,
                    onImportZip = onImportZip,
                    onCloneGit = onCloneGit,
                    onStartGitHubLogin = onStartGitHubLogin,
                    onGenerateNewGitHubCode = onGenerateNewGitHubCode,
                    onRefreshGitHub = onRefreshGitHub,
                    onDisconnectGitHub = onDisconnectGitHub,
                    onCloneGitHub = onCloneGitHub,
                    onAddAgent = onAddAgent,
                    onRemoveAgent = onRemoveAgent,
                    onUpdateContinuousConfig = onUpdateContinuousConfig,
                    onStartTeam = onStartTeam,
                    isTeamPaused = isTeamPaused,
                    onPauseTeam = onPauseTeam,
                    onResumeTeam = onResumeTeam,
                    onStopTeam = onStopTeam,
                    onOpenAgentChat = { activeTab = TeamWorkspaceTab.CHAT },
                    onOpenAgentDetail = onOpenAgentDetail,
                    onToggleAgentEnabled = onToggleAgentEnabled,
                    onOpenQuotaDashboard = onOpenQuotaDashboard,
                    onOpenActivityFeed = onOpenActivityFeed,
                    onOpenTeamMcpSettings = {
                        if (mcpManager != null) showTeamMcpSettings = true else onOpenGlobalMcpSettings()
                    },
                    onAutoOptimizeModels = onAutoOptimizeModels,
                    onReleaseFileLock = onReleaseFileLock,
                    onOpenGroupChat = { activeTab = TeamWorkspaceTab.CHAT },
                    onOpenProviderSettings = {},
                    onNextPart = onNextPart,
                )
            }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeamFilesTab(
    projectName: String,
    workspaceDir: File,
    initialFilePathToOpen: String? = null,
    onConsumedInitialFile: () -> Unit = {},
    hasGitRemote: Boolean = false,
    gitPushRunning: Boolean = false,
    autoPushGitEnabled: Boolean = false,
    githubAuthStatus: GitHubAuthStatus = GitHubAuthStatus.DISCONNECTED,
    githubLogin: String? = null,
    onConnectGitHub: (() -> Unit)? = null,
    onPushToGit: (gitUrl: String?) -> Unit = {},
    onCommitLocalCheckpoint: (message: String, onDone: (String) -> Unit) -> Unit = { _, onDone -> onDone("Commit handler not configured") },
    onSafePullFromGit: (onDone: (String) -> Unit) -> Unit = { onDone -> onDone("Pull handler not configured") },
    onOpenArtifactUrl: (String) -> Unit = {},
    apkDeliveryState: ApkDeliveryUiState? = null,
    onSaveAbsoluteFileCopy: (sourcePath: String, destUri: Uri) -> Unit = { _, _ -> },
    onUploadFiles: (parentRelPath: String, uris: List<Uri>, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onCreateFolder: (parentRelPath: String, folderName: String, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onRenameEntry: (relPath: String, newName: String, onDone: () -> Unit) -> Unit = { _, _, _ -> },
    onDeleteEntry: (relPath: String, onDone: () -> Unit) -> Unit = { _, _ -> },
    onSaveFileCopy: (relPath: String, destUri: Uri) -> Unit = { _, _ -> },
    onShareFile: (relPath: String) -> Unit = {},
    onDownloadZip: (relPaths: List<String>, destUri: Uri) -> Unit = { _, _ -> },
    onBack: () -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }
    var lastSyncTimestampMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    var selectedFile by remember(workspaceDir.canonicalPath) { mutableStateOf<File?>(null) }
    var editorState by remember(workspaceDir.canonicalPath) { mutableStateOf<LiveEditorState?>(null) }
    var showUnsavedExitDialog by remember { mutableStateOf(false) }
    var expandedDirs by rememberSaveable(workspaceDir.canonicalPath) { mutableStateOf(emptyList<String>()) }
    var visibleLimit by remember(workspaceDir.canonicalPath) { mutableIntStateOf(WorkspaceFileTreeLoader.DEFAULT_PAGE_SIZE) }
    var highlightedFilePath by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedRelPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var pendingRenameRelPath by remember { mutableStateOf<String?>(null) }
    var renameEntryInput by remember { mutableStateOf("") }
    var pendingDeleteRelPath by remember { mutableStateOf<String?>(null) }
    var pendingDownloadSingleRelPath by remember { mutableStateOf<String?>(null) }
    var pendingDownloadSingleAbsPath by remember { mutableStateOf<String?>(null) }
    var pendingZipPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var showGitStatusDialog by remember { mutableStateOf(false) }
    var gitStatusSnapshot by remember(workspaceDir.canonicalPath) {
        mutableStateOf(
            LocalGitStatusSnapshot(
                isGitRepository = false,
                branch = "main",
                upstreamBranch = null,
                hasRemote = hasGitRemote,
                commitsAhead = 0,
                commitsBehind = 0,
                changes = emptyList(),
                hasMergeConflicts = false,
                gitBinaryAvailable = true,
            ),
        )
    }
    var selectedDiffRelPath by remember { mutableStateOf<String?>(null) }
    var selectedDiffText by remember { mutableStateOf("") }
    var diffLoading by remember { mutableStateOf(false) }
    var gitActionRunning by remember { mutableStateOf(false) }
    var gitActionMessage by remember { mutableStateOf<String?>(null) }

    val filesListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    val watcher = remember(workspaceDir.canonicalPath) { LocalWorkspaceFileWatcher(workspaceDir) }
    val watcherMode by watcher.mode.collectAsState()

    DisposableEffect(watcher, lifecycleOwner) {
        watcher.start(coroutineScope)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                watcher.requestImmediateResync()
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            watcher.close()
        }
    }

    LaunchedEffect(watcher) {
        watcher.events.collect { event ->
            lastSyncTimestampMs = event.timestampMs
            refreshTick++
        }
    }

    LaunchedEffect(workspaceDir.canonicalPath, refreshTick) {
        gitStatusSnapshot = withContext(Dispatchers.IO) {
            LocalGitStatusReader.inspect(workspaceDir)
        }
    }

    val uploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            onUploadFiles("", uris) {
                watcher.requestImmediateResync()
                refreshTick++
            }
        }
    }
    val saveSingleFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val rel = pendingDownloadSingleRelPath
        val abs = pendingDownloadSingleAbsPath
        pendingDownloadSingleRelPath = null
        pendingDownloadSingleAbsPath = null
        if (uri != null) {
            when {
                !abs.isNullOrBlank() -> onSaveAbsoluteFileCopy(abs, uri)
                !rel.isNullOrBlank() -> onSaveFileCopy(rel, uri)
            }
        }
    }
    val saveZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val paths = pendingZipPaths
        pendingZipPaths = emptyList()
        if (uri != null) {
            onDownloadZip(paths, uri)
            selectionMode = false
            selectedRelPaths = emptySet()
        }
    }

    fun closeSelectedFileSafely() {
        val current = editorState
        if (current != null && current.isDirty) {
            showUnsavedExitDialog = true
        } else {
            selectedFile = null
            editorState = null
            showUnsavedExitDialog = false
        }
    }

    fun saveEditorStateAsync(forceOverwrite: Boolean = false, closeOnSuccess: Boolean = false) {
        val snapshot = editorState ?: return
        editorState = snapshot.copy(status = EditorSyncStatus.SAVING, errorMessage = null)
        coroutineScope.launch {
            val saved = withContext(Dispatchers.IO) {
                LiveFileEditorSyncEngine.saveAtomic(
                    workspaceDir = workspaceDir,
                    state = snapshot,
                    forceOverwriteOnConflict = forceOverwrite,
                )
            }
            val latest = editorState
            if (selectedFile?.canonicalPath != snapshot.file.canonicalPath || latest == null) {
                return@launch
            }
            val merged = when {
                latest.editorContent != snapshot.editorContent && saved.status == EditorSyncStatus.SYNCED ->
                    LiveFileEditorSyncEngine.onUserEdit(saved, latest.editorContent)
                latest.editorContent != snapshot.editorContent ->
                    saved.copy(editorContent = latest.editorContent)
                else -> saved
            }
            editorState = merged
            if (saved.status == EditorSyncStatus.SYNCED) {
                lastSyncTimestampMs = System.currentTimeMillis()
                watcher.requestImmediateResync()
                refreshTick++
                if (closeOnSuccess && !merged.isDirty) {
                    selectedFile = null
                    editorState = null
                    showUnsavedExitDialog = false
                }
            }
        }
    }

    if (showUnsavedExitDialog) {
        val activeState = editorState
        if (activeState != null) {
            UnsavedChangesDialog(
                fileName = activeState.file.name,
                hasConflict = activeState.status == EditorSyncStatus.CONFLICT,
                onSaveAndClose = {
                    saveEditorStateAsync(
                        forceOverwrite = activeState.status == EditorSyncStatus.CONFLICT,
                        closeOnSuccess = true,
                    )
                },
                onDiscardAndClose = {
                    selectedFile = null
                    editorState = null
                    showUnsavedExitDialog = false
                },
                onKeepEditing = { showUnsavedExitDialog = false },
            )
        }
    }

    if (showGitStatusDialog) {
        LocalGitStatusDialog(
            status = gitStatusSnapshot,
            autoPushGitEnabled = autoPushGitEnabled,
            hasGitRemote = hasGitRemote,
            gitPushRunning = gitPushRunning,
            githubAuthStatus = githubAuthStatus,
            githubLogin = githubLogin,
            onConnectGitHub = onConnectGitHub,
            diffLoading = diffLoading,
            selectedDiffRelPath = selectedDiffRelPath,
            selectedDiffText = selectedDiffText,
            gitActionMessage = gitActionMessage,
            gitActionRunning = gitActionRunning,
            onRefreshGitStatus = {
                coroutineScope.launch {
                    gitStatusSnapshot = withContext(Dispatchers.IO) {
                        LocalGitStatusReader.inspect(workspaceDir)
                    }
                }
            },
            onInspectDiff = { relPath ->
                selectedDiffRelPath = relPath
                diffLoading = true
                coroutineScope.launch {
                    val diff = withContext(Dispatchers.IO) {
                        LocalGitStatusReader.readDiff(workspaceDir, relPath)
                    }
                    selectedDiffText = diff.ifBlank { "(No diff available for selection)" }
                    diffLoading = false
                }
            },
            onCommitLocalOnly = { msg ->
                gitActionRunning = true
                gitActionMessage = null
                onCommitLocalCheckpoint(msg) { resultMsg ->
                    gitActionRunning = false
                    gitActionMessage = resultMsg
                    watcher.requestImmediateResync()
                    refreshTick++
                    coroutineScope.launch {
                        gitStatusSnapshot = withContext(Dispatchers.IO) {
                            LocalGitStatusReader.inspect(workspaceDir)
                        }
                    }
                }
            },
            onSafePull = {
                gitActionRunning = true
                gitActionMessage = null
                onSafePullFromGit { resultMsg ->
                    gitActionRunning = false
                    gitActionMessage = resultMsg
                    watcher.requestImmediateResync()
                    refreshTick++
                    coroutineScope.launch {
                        gitStatusSnapshot = withContext(Dispatchers.IO) {
                            LocalGitStatusReader.inspect(workspaceDir)
                        }
                    }
                }
            },
            onRequestCommitAndPush = {
                showGitStatusDialog = false
                onPushToGit(null)
            },
            onDismiss = { showGitStatusDialog = false },
        )
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("New Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(onClick = {
                    val clean = newFolderName.trim()
                    if (clean.isNotBlank()) {
                        onCreateFolder("", clean) {
                            watcher.requestImmediateResync()
                            refreshTick++
                        }
                        newFolderName = ""
                        showNewFolderDialog = false
                    }
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") }
            },
        )
    }

    pendingRenameRelPath?.let { relToRename ->
        AlertDialog(
            onDismissRequest = { pendingRenameRelPath = null },
            title = { Text("Rename") },
            text = {
                OutlinedTextField(
                    value = renameEntryInput,
                    onValueChange = { renameEntryInput = it },
                    label = { Text("New name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = renameEntryInput.isNotBlank(),
                    onClick = {
                        onRenameEntry(relToRename, renameEntryInput.trim()) {
                            watcher.requestImmediateResync()
                            refreshTick++
                        }
                        pendingRenameRelPath = null
                    },
                ) { Text("Rename") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameRelPath = null }) { Text("Cancel") }
            },
        )
    }

    pendingDeleteRelPath?.let { relToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteRelPath = null },
            title = { Text("Delete '$relToDelete'?") },
            text = { Text("This removes the file or folder from the team workspace permanently.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                    onClick = {
                        onDeleteEntry(relToDelete) {
                            watcher.requestImmediateResync()
                            refreshTick++
                        }
                        val openRel = selectedFile?.let { WorkspaceFileTreeLoader.resolveRelativePath(workspaceDir, it) }
                        if (openRel == relToDelete) {
                            selectedFile = null
                            editorState = null
                        }
                        pendingDeleteRelPath = null
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteRelPath = null }) { Text("Cancel") }
            },
        )
    }

    // When clicking a file chip in Chat: expand ONLY that file's parent folders & highlight it in the tree!
    LaunchedEffect(initialFilePathToOpen, workspaceDir) {
        val requested = initialFilePathToOpen?.trim()?.removePrefix("/") ?: return@LaunchedEffect
        if (requested.isBlank()) return@LaunchedEffect
        val target = withContext(Dispatchers.IO) {
            val direct = File(workspaceDir, requested)
            when {
                direct.isFile -> direct
                else -> workspaceDir.walkTopDown()
                    .onEnter { dir -> dir.name !in LocalWorkspaceFileWatcher.DEFAULT_IGNORED_DIRS }
                    .maxDepth(WorkspaceFileTreeLoader.MAX_TREE_DEPTH)
                    .filter { it.isFile }
                    .firstOrNull { f ->
                        val rel = WorkspaceFileTreeLoader.resolveRelativePath(workspaceDir, f)
                        rel.equals(requested, ignoreCase = true) ||
                            rel.endsWith("/$requested", ignoreCase = true) ||
                            f.name.equals(requested.substringAfterLast('/'), ignoreCase = true)
                    }
            }
        }
        if (target != null && target.isFile) {
            val relPath = WorkspaceFileTreeLoader.resolveRelativePath(workspaceDir, target)
            val segments = relPath.split('/')
            val parentFolders = (1 until segments.size).map { depth -> segments.take(depth).joinToString("/") }
            expandedDirs = parentFolders
            highlightedFilePath = relPath
            selectedFile = null
            editorState = null
            refreshTick++
        }
        onConsumedInitialFile()
    }

    // Load selected file initially on Dispatchers.IO.
    LaunchedEffect(selectedFile?.canonicalPath) {
        val file = selectedFile ?: run {
            editorState = null
            return@LaunchedEffect
        }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { LiveFileEditorSyncEngine.loadFile(workspaceDir, file) }.getOrNull()
        }
        if (selectedFile?.canonicalPath == file.canonicalPath) {
            editorState = loaded
        }
    }

    // Keep disk synchronization active EVEN WHILE a file is open in the editor/viewer.
    LaunchedEffect(refreshTick, selectedFile?.canonicalPath) {
        val current = editorState ?: return@LaunchedEffect
        val openTarget = selectedFile ?: return@LaunchedEffect
        if (current.file.canonicalPath != openTarget.canonicalPath) return@LaunchedEffect
        if (current.status == EditorSyncStatus.SAVING) return@LaunchedEffect
        val reconciled = withContext(Dispatchers.IO) {
            LiveFileEditorSyncEngine.reconcileWithDisk(current, autoReloadWhenClean = true)
        }
        val latest = editorState
        if (selectedFile?.canonicalPath != openTarget.canonicalPath || latest == null) {
            return@LaunchedEffect
        }
        val merged = LiveFileEditorSyncEngine.mergeAsyncReconcileResult(
            latestState = latest,
            snapshotBeforeIo = current,
            reconciled = reconciled,
        )
        if (merged != null && merged != latest) {
            editorState = merged
        }
    }

    val expandedSet = remember(expandedDirs) { expandedDirs.toSet() }

    var treeNodes by remember(workspaceDir.canonicalPath) { mutableStateOf<List<WorkspaceFileNode>>(emptyList()) }
    var totalEntryCount by remember(workspaceDir.canonicalPath) { mutableIntStateOf(0) }
    var hasMoreNodes by remember(workspaceDir.canonicalPath) { mutableStateOf(false) }

    LaunchedEffect(workspaceDir.canonicalPath, refreshTick, expandedDirs, visibleLimit, searchQuery) {
        val q = searchQuery.trim()
        if (q.isBlank()) {
            val snapshot = withContext(Dispatchers.IO) {
                WorkspaceFileTreeLoader.loadVisibleTree(
                    workspaceDir = workspaceDir,
                    expandedDirs = expandedDirs,
                    visibleLimit = visibleLimit,
                )
            }
            treeNodes = snapshot.nodes
            totalEntryCount = snapshot.totalEntryCount
            hasMoreNodes = snapshot.hasMore
            if (snapshot.prunedExpandedDirs != expandedDirs) {
                expandedDirs = snapshot.prunedExpandedDirs
            }
        } else {
            val matches = withContext(Dispatchers.IO) {
                WorkspaceFileTreeLoader.searchWorkspaceFiles(
                    workspaceDir = workspaceDir,
                    query = q,
                    maxResults = maxOf(500, visibleLimit),
                )
            }
            treeNodes = matches
            totalEntryCount = matches.size
            hasMoreNodes = false
        }
        lastSyncTimestampMs = System.currentTimeMillis()
    }

    if (selectedFile != null) {
        val currentFile = selectedFile!!
        val activeEditor = editorState
        val rel = remember(currentFile.absolutePath, workspaceDir.canonicalPath) {
            WorkspaceFileTreeLoader.resolveRelativePath(workspaceDir, currentFile)
        }
        val isImageFile = activeEditor?.isImage
            ?: (currentFile.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp"))
        val isApkFile = activeEditor?.isApk ?: currentFile.extension.equals("apk", ignoreCase = true)
        val isBinaryFile = activeEditor?.isBinary ?: (!isImageFile && !isApkFile &&
            currentFile.extension.lowercase() in setOf("so", "dex", "jar", "aar", "zip", "zst", "gz", "tar", "pdf", "mp4", "mp3", "o", "a", "bin", "class"))

        BackHandler(enabled = true) {
            closeSelectedFileSafely()
        }

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    windowInsets = WindowInsets(0, 0, 0, 0),
                    navigationIcon = {
                        IconButton(onClick = { closeSelectedFileSafely() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Column {
                            Text(rel, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (activeEditor != null) {
                                val syncSubtitle = when (activeEditor.status) {
                                    EditorSyncStatus.SYNCED -> "Synced with local disk"
                                    EditorSyncStatus.AUTO_RELOADED -> "Auto-reloaded from disk"
                                    EditorSyncStatus.MODIFIED_LOCALLY -> "Unsaved local edits"
                                    EditorSyncStatus.OUTDATED_EXTERNAL_UPDATE -> "Disk update available"
                                    EditorSyncStatus.CONFLICT -> "Conflict: external + local edits"
                                    EditorSyncStatus.DELETED_EXTERNALLY -> "Deleted on disk"
                                    EditorSyncStatus.SAVING -> "Saving..."
                                    EditorSyncStatus.SAVE_ERROR -> "Save error"
                                }
                                Text(
                                    text = syncSubtitle,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = {
                            watcher.requestImmediateResync()
                            refreshTick++
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload Status")
                        }
                        IconButton(onClick = {
                            pendingDownloadSingleRelPath = rel
                            saveSingleFileLauncher.launch(currentFile.name)
                        }) {
                            Icon(Icons.Default.Download, contentDescription = "Download")
                        }
                        IconButton(onClick = { onShareFile(rel) }) {
                            Icon(Icons.Default.Share, contentDescription = "Share")
                        }
                        if (!isImageFile && !isApkFile && !isBinaryFile && activeEditor != null && !activeEditor.isTruncated) {
                            TextButton(
                                enabled = activeEditor.status != EditorSyncStatus.SAVING,
                                onClick = {
                                    saveEditorStateAsync(
                                        forceOverwrite = activeEditor.status == EditorSyncStatus.CONFLICT,
                                        closeOnSuccess = false,
                                    )
                                },
                            ) {
                                Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold)
                            }
                        }
                    },
                )
            },
        ) { pad ->
            Column(Modifier.fillMaxSize().padding(pad).padding(12.dp)) {
                if (activeEditor != null) {
                    EditorSyncBanner(
                        state = activeEditor,
                        onReloadLatest = {
                            val snapshot = activeEditor
                            coroutineScope.launch {
                                val reloaded = withContext(Dispatchers.IO) {
                                    LiveFileEditorSyncEngine.reloadLatestFromDisk(workspaceDir, snapshot)
                                }
                                if (selectedFile?.canonicalPath == snapshot.file.canonicalPath) {
                                    editorState = reloaded
                                }
                            }
                        },
                        onSaveLocal = { force ->
                            saveEditorStateAsync(forceOverwrite = force, closeOnSuccess = false)
                        },
                        onCloseDeletedFile = {
                            selectedFile = null
                            editorState = null
                        },
                    )
                }

                if (isApkFile) {
                    val apkBytes = activeEditor?.latestDiskVersion?.sizeBytes ?: 0L
                    val sizeMb = String.format(java.util.Locale.US, "%.1f MB", apkBytes / (1024.0 * 1024.0))
                    val safeArtifactUrl = apkDeliveryState?.artifactDownloadUrl
                        ?.takeIf { com.jarves.mh.multiagent.engine.ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it) }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = OrqenSemanticColors.Success.copy(alpha = 0.12f),
                            border = BorderStroke(1.2.dp, OrqenSemanticColors.Success.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Default.Android, contentDescription = "APK", tint = OrqenSemanticColors.Success, modifier = Modifier.size(48.dp))
                                Text(currentFile.name, fontWeight = FontWeight.Bold, fontSize = 15.sp, textAlign = TextAlign.Center)
                                Text("$sizeMb · Android Package (APK)", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (safeArtifactUrl != null) {
                                    Button(
                                        onClick = { onOpenArtifactUrl(safeArtifactUrl) },
                                        colors = ButtonDefaults.buttonColors(containerColor = OrqenSemanticColors.Success),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
                                        Spacer(Modifier.width(8.dp))
                                        Text(APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                } else {
                                    Text(
                                        text = "ดาวน์โหลด APK จากหน้า GitHub Actions Artifact ผ่านเบราว์เซอร์หลังการบิลด์เสร็จสมบูรณ์",
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                                Button(
                                    onClick = {
                                        pendingDownloadSingleRelPath = rel
                                        saveSingleFileLauncher.launch(currentFile.name)
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3A3A3A)),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color.White)
                                    Spacer(Modifier.width(8.dp))
                                    Text("บันทึกไฟล์สำเนา", fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }
                } else if (isBinaryFile) {
                    val binBytes = activeEditor?.latestDiskVersion?.sizeBytes ?: 0L
                    val sizeKb = String.format(java.util.Locale.US, "%.1f KB", binBytes / 1024.0)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(42.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(currentFile.name, fontWeight = FontWeight.Bold, fontSize = 14.sp, textAlign = TextAlign.Center)
                            Text("Binary file · $sizeKb", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(
                                onClick = {
                                    pendingDownloadSingleRelPath = rel
                                    saveSingleFileLauncher.launch(currentFile.name)
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("ดาวน์โหลดไฟล์")
                            }
                        }
                    }
                } else if (isImageFile) {
                    val imageVersionKey = activeEditor?.latestDiskVersion?.contentSha256 ?: ""
                    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                        initialValue = null,
                        key1 = currentFile.absolutePath,
                        key2 = imageVersionKey,
                    ) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                android.graphics.BitmapFactory.decodeFile(currentFile.absolutePath, bounds)
                                var sample = 1
                                while ((bounds.outWidth / sample) > 1280 || (bounds.outHeight / sample) > 1280) {
                                    sample *= 2
                                }
                                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                                android.graphics.BitmapFactory.decodeFile(currentFile.absolutePath, opts)?.asImageBitmap()
                            }.getOrNull()
                        }
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (bmp != null) {
                            androidx.compose.foundation.Image(
                                bitmap = bmp!!,
                                contentDescription = currentFile.name,
                                modifier = Modifier.fillMaxSize().padding(8.dp),
                            )
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                        }
                    }
                } else if (activeEditor == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                } else {
                    var isEditMode by remember(rel) { mutableStateOf(false) }
                    val isMd = remember(currentFile.name) { isMarkdownFileName(currentFile.name) }
                    val langBadge = remember(currentFile.name) { detectFileLanguageBadge(currentFile.name) }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    text = langBadge,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            if (activeEditor.lastSavedAtMs != null && !activeEditor.isDirty) {
                                Text("Saved", color = OrqenSemanticColors.Success, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        if (!activeEditor.isTruncated) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Row(Modifier.padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (!isEditMode) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        modifier = Modifier.clickable { isEditMode = false },
                                    ) {
                                        Text(
                                            text = "Preview",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (!isEditMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isEditMode) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        modifier = Modifier.clickable { isEditMode = true },
                                    ) {
                                        Text(
                                            text = "Edit",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isEditMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (isEditMode && !activeEditor.isTruncated) {
                        OutlinedTextField(
                            value = activeEditor.editorContent,
                            onValueChange = { updated ->
                                editorState = LiveFileEditorSyncEngine.onUserEdit(activeEditor, updated)
                            },
                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (isMd) {
                        FormattedMarkdownDocumentView(
                            markdown = activeEditor.editorContent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        SyntaxHighlightedCodeView(
                            code = activeEditor.editorContent,
                            fileName = currentFile.name,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        return
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text("$projectName · ${stringResource(R.string.tab_files)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        val countLabel = if (hasMoreNodes) {
                            "${treeNodes.size} of $totalEntryCount items"
                        } else {
                            "$totalEntryCount items"
                        }
                        Text(countLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    if (selectionMode) {
                        TextButton(
                            enabled = selectedRelPaths.isNotEmpty(),
                            onClick = {
                                pendingZipPaths = selectedRelPaths.toList()
                                saveZipLauncher.launch("${projectName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}-selected.zip")
                            },
                        ) {
                            Text("ZIP (${selectedRelPaths.size})", fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                        IconButton(onClick = { selectionMode = false; selectedRelPaths = emptySet() }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel Selection")
                        }
                    } else {
                        IconButton(onClick = { uploadLauncher.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Default.UploadFile, contentDescription = "Upload Files")
                        }
                        IconButton(onClick = { showNewFolderDialog = true }) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = "New Folder")
                        }
                        IconButton(onClick = { selectionMode = true; selectedRelPaths = emptySet() }) {
                            Icon(Icons.Default.Checklist, contentDescription = "Multi-select Download")
                        }
                        IconButton(onClick = {
                            pendingZipPaths = emptyList()
                            saveZipLauncher.launch("${projectName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}-project.zip")
                        }) {
                            Icon(Icons.Default.Archive, contentDescription = "Download Project ZIP")
                        }
                        IconButton(onClick = {
                            watcher.requestImmediateResync()
                            refreshTick++
                        }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                        }
                    }
                },
            )
        },
    ) { pad ->
        val filteredNodes = treeNodes
        val filesTabContext = LocalContext.current
        var deliverables by remember(workspaceDir.canonicalPath) { mutableStateOf<List<File>>(emptyList()) }
        LaunchedEffect(workspaceDir.canonicalPath, refreshTick) {
            deliverables = withContext(Dispatchers.IO) {
                val found = mutableListOf<File>()
                val overviewPlan = File(workspaceDir, ".orqen/plan/overview.md")
                if (overviewPlan.isFile) found += overviewPlan
                val verifReport = File(workspaceDir, ".orqen/reports/verification_report.md")
                if (verifReport.isFile) found += verifReport
                val apkRoot = File(workspaceDir, "app/build/outputs/apk")
                if (apkRoot.isDirectory) {
                    apkRoot.walkTopDown()
                        .maxDepth(4)
                        .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) && it.length() > 0L }
                        .take(3)
                        .forEach { found += it }
                }
                val downloadsDir = File(filesTabContext.filesDir, "downloads")
                if (downloadsDir.isDirectory) {
                    downloadsDir.listFiles()
                        ?.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) && it.length() > 0L }
                        ?.sortedByDescending { it.lastModified() }
                        ?.take(2)
                        ?.forEach { found += it }
                }
                workspaceDir.listFiles()
                    ?.filter { it.isFile && it.extension.lowercase() in setOf("apk", "zip") && it.length() > 0L }
                    ?.take(3)
                    ?.forEach { found += it }
                found.distinctBy { it.canonicalPath }
            }
        }
        Column(Modifier.fillMaxSize().padding(pad)) {
            WorkspaceSyncStatusBar(
                watcherMode = watcherMode,
                lastSyncTimestampMs = lastSyncTimestampMs,
                gitStatus = gitStatusSnapshot,
                gitPushRunning = gitPushRunning,
                onManualRefresh = {
                    watcher.requestImmediateResync()
                    refreshTick++
                },
                onOpenGitStatus = {
                    selectedDiffRelPath = null
                    selectedDiffText = ""
                    showGitStatusDialog = true
                    coroutineScope.launch {
                        gitStatusSnapshot = withContext(Dispatchers.IO) {
                            LocalGitStatusReader.inspect(workspaceDir)
                        }
                    }
                },
            )
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search workspace files…", fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = if (searchQuery.isNotBlank()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                        }
                    }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
            if (deliverables.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val safeDeliverableArtifactUrl = apkDeliveryState?.artifactDownloadUrl
                        ?.takeIf { com.jarves.mh.multiagent.engine.ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it) }
                    if (safeDeliverableArtifactUrl != null) {
                        AssistChip(
                            onClick = { onOpenArtifactUrl(safeDeliverableArtifactUrl) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.OpenInBrowser,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = OrqenSemanticColors.Success,
                                )
                            },
                            label = { Text(APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH, fontSize = 11.sp) },
                        )
                    }
                    deliverables.forEach { del ->
                        val rel = WorkspaceFileTreeLoader.resolveRelativePath(workspaceDir, del)
                        val isApk = del.extension.equals("apk", ignoreCase = true)
                        if (isApk) {
                            AssistChip(
                                onClick = {
                                    pendingDownloadSingleRelPath = null
                                    pendingDownloadSingleAbsPath = del.absolutePath
                                    saveSingleFileLauncher.launch(del.name)
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = PocketOrange,
                                    )
                                },
                                label = { Text("บันทึก ${del.name}", fontSize = 11.sp) },
                            )
                        } else {
                            AssistChip(
                                onClick = {
                                    pendingDownloadSingleRelPath = rel
                                    saveSingleFileLauncher.launch(del.name)
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = PocketOrange,
                                    )
                                },
                                label = { Text(del.name, fontSize = 11.sp) },
                            )
                        }
                    }
                }
            }
            if (filteredNodes.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(42.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            text = if (searchQuery.isNotBlank()) "No files match '$searchQuery'" else stringResource(R.string.team_files_empty),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                    }
                }
            } else {
                LaunchedEffect(highlightedFilePath, filteredNodes) {
                    val target = highlightedFilePath ?: return@LaunchedEffect
                    val idx = filteredNodes.indexOfFirst { it.relPath == target }
                    if (idx >= 0) {
                        filesListState.animateScrollToItem(idx)
                    }
                }
                LazyColumn(
                    state = filesListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(filteredNodes, key = { it.relPath }) { node ->
                        val isExpanded = node.isDirectory && node.relPath in expandedSet
                        val isHighlighted = !node.isDirectory && node.relPath == highlightedFilePath
                        val isChecked = node.relPath in selectedRelPaths
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = when {
                                isChecked -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                isHighlighted -> PocketOrange.copy(alpha = 0.22f)
                                isExpanded -> MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                else -> Color.Transparent
                            },
                            border = if (isHighlighted) BorderStroke(1.5.dp, PocketOrange) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (selectionMode) {
                                        selectedRelPaths = if (isChecked) selectedRelPaths - node.relPath else selectedRelPaths + node.relPath
                                    } else if (node.isDirectory) {
                                        expandedDirs = if (isExpanded) {
                                            expandedDirs.filterNot { it == node.relPath || it.startsWith("${node.relPath}/") }
                                        } else {
                                            expandedDirs + node.relPath
                                        }
                                    } else {
                                        highlightedFilePath = node.relPath
                                        editorState = null
                                        selectedFile = node.file
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = (node.depth * 18 + 6).dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (selectionMode) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            selectedRelPaths = if (checked) selectedRelPaths + node.relPath else selectedRelPaths - node.relPath
                                        },
                                        modifier = Modifier.size(32.dp),
                                    )
                                } else if (node.isDirectory) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = if (isExpanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(2.dp))
                                } else {
                                    Spacer(Modifier.width(6.dp))
                                }
                                FileTypeIcon(
                                    fileName = node.name,
                                    isDirectory = node.isDirectory,
                                    isExpanded = isExpanded,
                                    size = 17.dp,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                    val relTime = formatRelativeUpdatedTime(node.lastModifiedMs, nowMs)
                                    val freshnessColor = fileFreshnessColor(node.lastModifiedMs, nowMs)
                                    val isFresh = WorkspaceFileTreeLoader.isRecentlyModified(node.lastModifiedMs, nowMs)
                                    val gitModifiedCount = remember(node.relPath, node.isDirectory, gitStatusSnapshot.changes) {
                                        if (node.isDirectory) {
                                            WorkspaceFileTreeLoader.countModifiedDescendants(node.relPath, gitStatusSnapshot.changes)
                                        } else {
                                            0
                                        }
                                    }
                                    val showFolderModifiedBadge = node.isDirectory && (gitModifiedCount > 0 || isFresh)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = node.name,
                                            fontSize = 13.sp,
                                            fontWeight = if (node.isDirectory) FontWeight.Bold else FontWeight.Medium,
                                            color = if (node.isDirectory) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (showFolderModifiedBadge) {
                                            val badgeColor = if (gitModifiedCount > 0) PocketOrange else freshnessColor
                                            val isThai = Locale.getDefault().language.equals("th", ignoreCase = true)
                                            val badgeLabel = when {
                                                gitModifiedCount > 0 && isThai -> "แก้ล่าสุด · $gitModifiedCount"
                                                gitModifiedCount > 0 -> "Modified · $gitModifiedCount"
                                                isThai -> "แก้ล่าสุด"
                                                else -> "Updated"
                                            }
                                            Surface(
                                                shape = OrqenShapes.IconTiny,
                                                color = badgeColor.copy(alpha = 0.14f),
                                                border = BorderStroke(0.75.dp, badgeColor.copy(alpha = 0.45f)),
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    fontSize = 9.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = badgeColor,
                                                    maxLines = 1,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    val sizePrefix = if (node.isDirectory) "${node.childCount} items" else "${node.sizeBytes} bytes"
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = "$sizePrefix ·",
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        if (relTime.isNotBlank()) {
                                            Box(
                                                modifier = Modifier
                                                    .size(5.dp)
                                                    .clip(OrqenShapes.StatusIndicator)
                                                    .background(freshnessColor),
                                            )
                                            Text(
                                                text = relTime,
                                                fontSize = 10.sp,
                                                fontWeight = if (isFresh) FontWeight.SemiBold else FontWeight.Medium,
                                                color = freshnessColor,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                                if (!selectionMode) {
                                    var rowMenuExpanded by remember(node.relPath) { mutableStateOf(false) }
                                    Box {
                                        IconButton(
                                            onClick = { rowMenuExpanded = true },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.MoreVert,
                                                contentDescription = "File options",
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = rowMenuExpanded,
                                            onDismissRequest = { rowMenuExpanded = false },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("Open") },
                                                leadingIcon = { Icon(if (node.isDirectory) Icons.Default.FolderOpen else Icons.Default.OpenInNew, null, modifier = Modifier.size(18.dp)) },
                                                onClick = {
                                                    rowMenuExpanded = false
                                                    if (node.isDirectory) {
                                                        if (!isExpanded) expandedDirs = expandedDirs + node.relPath
                                                    } else {
                                                        highlightedFilePath = node.relPath
                                                        editorState = null
                                                        selectedFile = node.file
                                                    }
                                                },
                                            )
                                            if (node.isDirectory) {
                                                DropdownMenuItem(
                                                    text = { Text("Download folder as ZIP") },
                                                    leadingIcon = { Icon(Icons.Default.Archive, null, modifier = Modifier.size(18.dp)) },
                                                    onClick = {
                                                        rowMenuExpanded = false
                                                        pendingZipPaths = listOf(node.relPath)
                                                        saveZipLauncher.launch("${node.name}.zip")
                                                    },
                                                )
                                            } else {
                                                DropdownMenuItem(
                                                    text = { Text("Preview") },
                                                    leadingIcon = { Icon(Icons.Default.Visibility, null, modifier = Modifier.size(18.dp)) },
                                                    onClick = {
                                                        rowMenuExpanded = false
                                                        highlightedFilePath = node.relPath
                                                        editorState = null
                                                        selectedFile = node.file
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("Download") },
                                                    leadingIcon = { Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp)) },
                                                    onClick = {
                                                        rowMenuExpanded = false
                                                        pendingDownloadSingleRelPath = node.relPath
                                                        saveSingleFileLauncher.launch(node.name)
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("Share") },
                                                    leadingIcon = { Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp)) },
                                                    onClick = {
                                                        rowMenuExpanded = false
                                                        onShareFile(node.relPath)
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("Copy path") },
                                                leadingIcon = { Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(18.dp)) },
                                                onClick = {
                                                    rowMenuExpanded = false
                                                    clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(node.relPath))
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Rename") },
                                                leadingIcon = { Icon(Icons.Default.Edit, null, modifier = Modifier.size(18.dp)) },
                                                onClick = {
                                                    rowMenuExpanded = false
                                                    renameEntryInput = node.name
                                                    pendingRenameRelPath = node.relPath
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                                leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) },
                                                onClick = {
                                                    rowMenuExpanded = false
                                                    pendingDeleteRelPath = node.relPath
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (hasMoreNodes && searchQuery.isBlank()) {
                        item(key = "__load_more_files__") {
                            OutlinedButton(
                                onClick = { visibleLimit += WorkspaceFileTreeLoader.DEFAULT_PAGE_SIZE },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Load more (${totalEntryCount - filteredNodes.size} remaining)",
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeamTerminalTab(
    projectName: String,
    projectSlug: String,
    output: String,
    isRunning: Boolean,
    collaborationEvents: List<com.jarves.mh.multiagent.model.PrioritizedCollaborationEvent> = emptyList(),
    onRunCommand: (String) -> Unit,
    onClear: () -> Unit,
    onClearLogs: () -> Unit = {},
    onBack: () -> Unit,
) {
    var cmdInput by remember { mutableStateOf("") }
    var selectedSubTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Terminal, 1 = Log
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = if (selectedSubTab == 0) "$projectName · ${stringResource(R.string.tab_terminal)}" else "$projectName · Log",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (selectedSubTab == 0) "/workspace/$projectSlug" else "${collaborationEvents.size} Real-time collaboration events",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { if (selectedSubTab == 0) onClear() else onClearLogs() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .imePadding(),
        ) {
            // 2-Tab Sub-Switcher: Terminal | Log
            TabRow(
                selectedTabIndex = selectedSubTab,
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { selectedSubTab = 0 },
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.tab_terminal), fontWeight = FontWeight.SemiBold)
                        }
                    },
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { selectedSubTab = 1 },
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Default.DynamicFeed, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text("Log (${collaborationEvents.size})", fontWeight = FontWeight.SemiBold)
                        }
                    },
                )
            }

            if (selectedSubTab == 0) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = OrqenObsidian,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    ) {
                        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                            Text(
                                text = output.ifBlank { "$ /workspace/$projectSlug ready…" },
                                color = Color(0xFFE6EDF3),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                    if (isRunning) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = cmdInput,
                            onValueChange = { cmdInput = it },
                            placeholder = { Text("ls -la, npm run dev, python3 -m http.server 8080…", fontSize = 12.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        )
                        IconButton(
                            onClick = {
                                if (cmdInput.isNotBlank() && !isRunning) {
                                    onRunCommand(cmdInput.trim())
                                    cmdInput = ""
                                }
                            },
                            enabled = cmdInput.isNotBlank() && !isRunning,
                            modifier = Modifier
                                .clip(OrqenShapes.IconMedium)
                                .background(PocketOrange, OrqenShapes.IconMedium),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Run", tint = Color.White)
                        }
                    }
                }
            } else {
                ActivityFeedContent(
                    events = collaborationEvents,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeamDualPreviewTab(
    projectName: String,
    workspaceDir: File,
    onRunInTerminal: (String) -> Unit,
    onBack: () -> Unit,
) {
    var previewSubTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Web Preview, 1 = App Preview
    var webUrlInput by rememberSaveable { mutableStateOf("") }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var workspaceFingerprint by remember { mutableLongStateOf(0L) }
    var liveReloadEnabled by rememberSaveable { mutableStateOf(true) }
    var lastSyncedTime by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var selectedScreenPath by rememberSaveable { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleActive by remember { mutableStateOf(true) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isLifecycleActive = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> isLifecycleActive = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Real-time WatchService file watcher with full-workspace signature fallback (paused when backgrounded)
    if (liveReloadEnabled && isLifecycleActive) {
        val previewScope = rememberCoroutineScope()
        val previewWatcher = remember(workspaceDir.canonicalPath) { LocalWorkspaceFileWatcher(workspaceDir) }
        DisposableEffect(previewWatcher) {
            previewWatcher.start(previewScope)
            onDispose {
                previewWatcher.close()
            }
        }
        LaunchedEffect(previewWatcher) {
            val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            workspaceFingerprint = withContext(Dispatchers.IO) {
                WorkspaceFileTreeLoader.computeFullWorkspaceSignature(workspaceDir)
            }
            previewWatcher.events.collect {
                val nextFp = withContext(Dispatchers.IO) {
                    WorkspaceFileTreeLoader.computeFullWorkspaceSignature(workspaceDir)
                }
                if (nextFp != workspaceFingerprint) {
                    workspaceFingerprint = nextFp
                    lastSyncedTime = timeFmt.format(Date())
                    reloadNonce++
                    val url = webUrlInput.trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        webViewRef?.reload()
                    }
                }
            }
        }
    }

    val livePulse = rememberInfiniteTransition(label = "livePreviewPulse")
    val liveDotAlpha by livePulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "liveDotAlpha",
    )

    // Move ALL Preview filesystem scans off the Main UI Thread to eliminate ANR on fast tab switches!
    var indexHtmlFile by remember(workspaceDir) { mutableStateOf<File?>(null) }
    var detectedAppScreens by remember(workspaceDir) { mutableStateOf<List<String>>(emptyList()) }
    var builtApkFile by remember(workspaceDir) { mutableStateOf<File?>(null) }

    LaunchedEffect(workspaceDir, reloadNonce, workspaceFingerprint) {
        val (foundHtml, foundScreens, foundApk) = withContext(Dispatchers.IO) {
            val html = listOf(
                File(workspaceDir, "index.html"),
                File(workspaceDir, "public/index.html"),
                File(workspaceDir, "dist/index.html"),
                File(workspaceDir, "build/index.html"),
                File(workspaceDir, "web/index.html"),
                File(workspaceDir, "src/index.html"),
            ).firstOrNull { it.isFile }
                ?: workspaceDir.walkTopDown()
                    .maxDepth(4)
                    .onEnter { dir -> dir.name !in setOf(".git", "node_modules", ".gradle", "build") }
                    .firstOrNull { it.isFile && it.extension.equals("html", ignoreCase = true) }

            val screens = workspaceDir.walkTopDown()
                .maxDepth(7)
                .onEnter { dir -> dir.name !in setOf(".git", "node_modules", ".gradle", "build") }
                .filter {
                    it.isFile &&
                        (it.name.endsWith("Screen.kt") ||
                            it.name.endsWith("Activity.kt") ||
                            it.name.endsWith("App.kt") ||
                            (it.path.contains("/res/layout/") && it.name.endsWith(".xml")))
                }
                .map { it.relativeTo(workspaceDir).path }
                .take(40)
                .toList()

            val apkRoot = File(workspaceDir, "app/build/outputs/apk")
            val apk = if (apkRoot.isDirectory) {
                apkRoot.walkTopDown().maxDepth(4).firstOrNull { it.isFile && it.name.endsWith(".apk") }
            } else {
                workspaceDir.walkTopDown()
                    .maxDepth(5)
                    .onEnter { dir -> dir.name !in setOf(".git", "node_modules", ".gradle") }
                    .firstOrNull { it.isFile && it.name.endsWith(".apk") }
            }
            Triple(html, screens, apk)
        }
        indexHtmlFile = foundHtml
        detectedAppScreens = foundScreens
        builtApkFile = foundApk
    }

    // Automatic local HTTP server hosting for Web Projects (started/stopped safely off main thread!)
    val webServeRoot = remember(indexHtmlFile, workspaceDir) {
        indexHtmlFile?.parentFile ?: workspaceDir
    }
    var localHostedUrl by remember(webServeRoot) { mutableStateOf("") }
    LaunchedEffect(webServeRoot, indexHtmlFile != null) {
        if (indexHtmlFile == null) {
            localHostedUrl = ""
            return@LaunchedEffect
        }
        val server = com.jarves.mh.runtime.LocalWorkspaceWebServer(webServeRoot)
        try {
            localHostedUrl = withContext(Dispatchers.IO) { runCatching { server.start() }.getOrDefault("") }
            kotlinx.coroutines.awaitCancellation()
        } finally {
            localHostedUrl = ""
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                runCatching { server.close() }
            }
        }
    }

    val preloadedPreviewHtml by produceState<String?>(
        initialValue = null,
        key1 = indexHtmlFile?.absolutePath,
        key2 = indexHtmlFile?.lastModified(),
        key3 = reloadNonce,
    ) {
        val htmlFile = indexHtmlFile
        value = if (htmlFile == null || !htmlFile.isFile) {
            null
        } else {
            withContext(Dispatchers.IO) {
                val baseDirUrl = "file://${htmlFile.parentFile?.absolutePath ?: ""}/"
                val rawHtml = runCatching {
                    htmlFile.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buf = CharArray(UiDisplaySafety.DEFAULT_MAX_PREVIEW_HTML_BYTES)
                        val read = reader.read(buf)
                        if (read > 0) String(buf, 0, read) else ""
                    }
                }.getOrDefault("")
                UiDisplaySafety.prepareWebPreviewHtml(
                    rawHtml = rawHtml,
                    baseDirUrl = baseDirUrl,
                    maxChars = UiDisplaySafety.DEFAULT_MAX_PREVIEW_HTML_BYTES,
                )
            }
        }
    }

    LaunchedEffect(detectedAppScreens) {
        if (detectedAppScreens.isNotEmpty() && (selectedScreenPath == null || selectedScreenPath !in detectedAppScreens)) {
            selectedScreenPath = detectedAppScreens.first()
        } else if (detectedAppScreens.isEmpty()) {
            selectedScreenPath = null
        }
    }

    val parsedWidgets by produceState<List<ParsedUiWidget>>(
        initialValue = emptyList(),
        key1 = workspaceDir,
        key2 = selectedScreenPath,
        key3 = reloadNonce,
    ) {
        val rel = selectedScreenPath
        value = if (rel == null) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                val file = File(workspaceDir, rel)
                if (!file.isFile) emptyList() else parseAppScreenWidgets(file)
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text("$projectName · ${stringResource(R.string.tab_preview)}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) },
                actions = {
                    IconButton(onClick = {
                        reloadNonce++
                        lastSyncedTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                        val url = webUrlInput.trim()
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            webViewRef?.reload()
                        }
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            // Dual-Mode Switcher: Web Preview vs App Preview
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        0 to stringResource(R.string.team_preview_web_tab),
                        1 to stringResource(R.string.team_preview_app_tab),
                    ).forEach { (idx, label) ->
                        val selected = previewSubTab == idx
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = if (selected) PocketOrange.copy(alpha = 0.16f) else Color.Transparent,
                            modifier = Modifier.weight(1f).clickable { previewSubTab = idx },
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) PocketOrange else MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    }
                }
            }

            // Real-Time Live Hot-Reload Status Bar
            Surface(
                color = if (liveReloadEnabled) OrqenSemanticColors.Success.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    1.dp,
                    if (liveReloadEnabled) OrqenSemanticColors.Success.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(OrqenShapes.StatusIndicator)
                            .background(
                                if (liveReloadEnabled) OrqenSemanticColors.Success.copy(alpha = liveDotAlpha)
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            ),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (liveReloadEnabled) stringResource(R.string.team_preview_live_on) else stringResource(R.string.team_preview_live_paused),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (liveReloadEnabled) OrqenSemanticColors.Success else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (lastSyncedTime != null) {
                                stringResource(R.string.team_preview_last_synced, lastSyncedTime!!)
                            } else {
                                stringResource(R.string.team_preview_watching_files)
                            },
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FilterChip(
                        selected = liveReloadEnabled,
                        onClick = { liveReloadEnabled = !liveReloadEnabled },
                        label = {
                            Text(
                                text = if (liveReloadEnabled) stringResource(R.string.team_preview_live_toggle_pause) else stringResource(R.string.team_preview_live_toggle_resume),
                                fontSize = 11.sp,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (liveReloadEnabled) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        modifier = Modifier.height(28.dp),
                    )
                }
            }

            if (previewSubTab == 0) {
                // WEB PREVIEW (Real-time auto-reloading WebView)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = webUrlInput,
                        onValueChange = { webUrlInput = it },
                        placeholder = {
                            Text(
                                text = when {
                                    localHostedUrl.isNotBlank() -> "Local Host: $localHostedUrl"
                                    indexHtmlFile != null -> "Auto: ${indexHtmlFile?.name.orEmpty()} (or http://127.0.0.1:3000)"
                                    else -> "http://127.0.0.1:3000"
                                },
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    )
                    FilledTonalIconButton(onClick = {
                        reloadNonce++
                        lastSyncedTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reload")
                    }
                }
                if (webUrlInput.isBlank() && indexHtmlFile == null) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(24.dp)) {
                            Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(44.dp), tint = PocketOrange)
                            Text(stringResource(R.string.team_preview_web_empty), textAlign = TextAlign.Center, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val targetUrl = webUrlInput.trim().ifBlank { localHostedUrl }
                    val renderKey = "web|$reloadNonce|$workspaceFingerprint|$targetUrl|${indexHtmlFile?.absolutePath}|${indexHtmlFile?.lastModified()}|${preloadedPreviewHtml?.hashCode()}"
                    AndroidView(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        factory = { ctx ->
                            createOrqenPreviewWebView(ctx).also { webViewRef = it }
                        },
                        update = { webView ->
                            webViewRef = webView
                            // Track renderKey on the WebView instance itself (tag) so switching Web -> App -> Web NEVER leaves a blank white screen!
                            if (webView.tag != renderKey) {
                                webView.tag = renderKey
                                loadOrqenWebPreview(webView, targetUrl, indexHtmlFile, preloadedPreviewHtml)
                            }
                        },
                        onRelease = { view ->
                            if (webViewRef === view) webViewRef = null
                            destroyOrqenPreviewWebView(view)
                        },
                    )
                }
            } else {
                // APP PREVIEW (Real-time Interactive Phone-Frame Preview: Live WebApp Mobile View OR Android Native UI + APK)
                val targetUrl = webUrlInput.trim()
                val hasWebPreviewSource = targetUrl.startsWith("http://") || targetUrl.startsWith("https://") || indexHtmlFile != null
                val hasNativeScreens = detectedAppScreens.isNotEmpty()
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (hasWebPreviewSource && !hasNativeScreens) {
                        item {
                            // Real Interactive Mobile Phone-Frame Live Preview (shows real fonts, real CSS/JS, live 600ms hot-reload!)
                            val phoneRenderKey = "phone|$reloadNonce|$workspaceFingerprint|$targetUrl|${indexHtmlFile?.absolutePath}|${indexHtmlFile?.lastModified()}|${preloadedPreviewHtml?.hashCode()}"
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Surface(
                                    shape = RoundedCornerShape(30.dp),
                                    color = OrqenObsidian,
                                    border = BorderStroke(2.5.dp, PocketOrange.copy(alpha = 0.65f)),
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .widthIn(max = 360.dp)
                                        .fillMaxWidth()
                                        .height(580.dp),
                                ) {
                                    Column(Modifier.fillMaxSize()) {
                                        // Realistic Phone Status Bar & Notch
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(OrqenSurface)
                                                .padding(horizontal = 16.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFFEAF4F4),
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .width(64.dp)
                                                    .height(10.dp)
                                                    .clip(RoundedCornerShape(5.dp))
                                                    .background(Color(0xFF161F29)),
                                            )
                                            Text(
                                                text = "LIVE",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = PocketOrange,
                                            )
                                        }
                                        AndroidView(
                                            modifier = Modifier.weight(1f).fillMaxWidth(),
                                            factory = { ctx -> createOrqenPreviewWebView(ctx) },
                                            update = { webView ->
                                                if (webView.tag != phoneRenderKey) {
                                                    webView.tag = phoneRenderKey
                                                    loadOrqenWebPreview(webView, targetUrl, indexHtmlFile, preloadedPreviewHtml)
                                                }
                                            },
                                            onRelease = { view -> destroyOrqenPreviewWebView(view) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        // Phone-Frame Live App Preview Card
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                // Phone Header & Build Status
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(Icons.Default.PhoneAndroid, contentDescription = null, tint = PocketOrange)
                                    Column(Modifier.weight(1f)) {
                                        Text(stringResource(R.string.team_preview_app_title), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        val apkSnapshot = builtApkFile
                                        Text(
                                            text = if (apkSnapshot != null) "APK Ready: ${apkSnapshot.name}" else stringResource(R.string.team_preview_app_screens_count, detectedAppScreens.size),
                                            fontSize = 11.sp,
                                            color = if (apkSnapshot != null) OrqenSemanticColors.Success else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                // Live Phone-Frame Wireframe Surface (auto-updates when AI edits Kotlin/XML UI)
                                if (selectedScreenPath != null) {
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            // Simulated Phone Top Notch + Screen Title
                                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                Box(
                                                    Modifier
                                                        .width(64.dp)
                                                        .height(6.dp)
                                                        .clip(RoundedCornerShape(3.dp))
                                                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)),
                                                )
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(
                                                    text = stringResource(R.string.team_preview_app_live_wireframe),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = PocketOrange,
                                                )
                                                Text(
                                                    text = "· ${selectedScreenPath!!.substringAfterLast('/')}",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                                            if (parsedWidgets.isEmpty()) {
                                                Text(
                                                    text = stringResource(R.string.team_preview_app_no_elements),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    textAlign = TextAlign.Center,
                                                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                                )
                                            } else {
                                                parsedWidgets.take(14).forEach { widget ->
                                                    when (widget.kind) {
                                                        ParsedWidgetKind.TOP_BAR -> {
                                                            Surface(
                                                                shape = RoundedCornerShape(8.dp),
                                                                color = PocketOrange.copy(alpha = 0.14f),
                                                                modifier = Modifier.fillMaxWidth(),
                                                            ) {
                                                                Text(
                                                                    text = widget.label,
                                                                    fontSize = 13.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = MaterialTheme.colorScheme.onSurface,
                                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                                )
                                                            }
                                                        }
                                                        ParsedWidgetKind.INPUT -> {
                                                            Surface(
                                                                shape = RoundedCornerShape(8.dp),
                                                                color = MaterialTheme.colorScheme.surface,
                                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                                modifier = Modifier.fillMaxWidth(),
                                                            ) {
                                                                Text(
                                                                    text = widget.label,
                                                                    fontSize = 11.sp,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                                )
                                                            }
                                                        }
                                                        ParsedWidgetKind.BUTTON -> {
                                                            Surface(
                                                                shape = RoundedCornerShape(8.dp),
                                                                color = PocketOrange,
                                                                modifier = Modifier.fillMaxWidth(),
                                                            ) {
                                                                Text(
                                                                    text = widget.label,
                                                                    fontSize = 12.sp,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = Color.White,
                                                                    textAlign = TextAlign.Center,
                                                                    modifier = Modifier.padding(vertical = 7.dp),
                                                                )
                                                            }
                                                        }
                                                        ParsedWidgetKind.CARD -> {
                                                            Surface(
                                                                shape = RoundedCornerShape(10.dp),
                                                                color = MaterialTheme.colorScheme.surface,
                                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                                                modifier = Modifier.fillMaxWidth(),
                                                            ) {
                                                                Text(
                                                                    text = widget.label,
                                                                    fontSize = 12.sp,
                                                                    modifier = Modifier.padding(10.dp),
                                                                )
                                                            }
                                                        }
                                                        ParsedWidgetKind.TEXT -> {
                                                            Text(
                                                                text = widget.label,
                                                                fontSize = 12.sp,
                                                                color = MaterialTheme.colorScheme.onSurface,
                                                                modifier = Modifier.padding(horizontal = 4.dp),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Quick Screen Switcher Chips
                                if (detectedAppScreens.size > 1) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        detectedAppScreens.take(10).forEach { path ->
                                            val name = path.substringAfterLast('/')
                                            FilterChip(
                                                selected = selectedScreenPath == path,
                                                onClick = { selectedScreenPath = path },
                                                label = { Text(name, fontSize = 11.sp) },
                                            )
                                        }
                                    }
                                }

                                Button(
                                    onClick = {
                                        onRunInTerminal(
                                            "[ -x /root/.gradle/init.d/pocketdev-arm64-ndk-shim.sh ] && /root/.gradle/init.d/pocketdev-arm64-ndk-shim.sh; " +
                                                "TASK=assembleDebug; " +
                                                "grep -qE 'productFlavors' app/build.gradle.kts app/build.gradle 2>/dev/null && grep -qE '\"online\"|'\''online'\''' app/build.gradle.kts app/build.gradle 2>/dev/null && TASK=assembleOnlineDebug; " +
                                                "timeout 15m gradle -Dorg.gradle.jvmargs= --no-daemon --max-workers=2 " +
                                                "--init-script /root/.gradle/init.d/pocketdev-android.gradle " +
                                                "-Pandroid.aapt2FromMavenOverride=/root/android-sdk/build-tools/35.0.0/aapt2 " +
                                                "\$TASK --console=plain --stacktrace && " +
                                                "( [ -f app/build/outputs/apk/online/debug/app-online-debug.apk ] && mkdir -p app/build/outputs/apk/debug && cp -f app/build/outputs/apk/online/debug/app-online-debug.apk app/build/outputs/apk/debug/app-debug.apk || true )",
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.team_preview_build_apk_btn), fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (detectedAppScreens.isEmpty()) {
                        item {
                            Text(
                                text = stringResource(R.string.team_preview_app_empty),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                            )
                        }
                    } else {
                        items(detectedAppScreens, key = { it }) { screenPath ->
                            val isSelected = selectedScreenPath == screenPath
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) PocketOrange.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                border = if (isSelected) BorderStroke(1.dp, PocketOrange.copy(alpha = 0.5f)) else null,
                                modifier = Modifier.fillMaxWidth().clickable { selectedScreenPath = screenPath },
                            ) {
                                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Smartphone, contentDescription = null, tint = PocketOrange, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = screenPath,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) PocketOrange else MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
private fun createOrqenPreviewWebView(ctx: android.content.Context): WebView {
    return WebView(ctx).apply {
        // Use standard browser WHITE canvas so pages without explicit CSS background remain 100% readable!
        setBackgroundColor(android.graphics.Color.WHITE)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.allowFileAccessFromFileURLs = true
        settings.allowUniversalAccessFromFileURLs = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        webChromeClient = android.webkit.WebChromeClient()
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
        }
    }
}

private fun destroyOrqenPreviewWebView(webView: WebView) {
    runCatching {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
    }
}

private fun loadOrqenWebPreview(
    webView: WebView,
    targetUrl: String,
    indexHtmlFile: File?,
    preloadedHtml: String? = null,
) {
    webView.clearCache(true)
    if (targetUrl.startsWith("http://") || targetUrl.startsWith("https://")) {
        webView.loadUrl(targetUrl)
    } else if (indexHtmlFile != null && indexHtmlFile.isFile && preloadedHtml != null) {
        val baseDirUrl = "file://${indexHtmlFile.parentFile?.absolutePath ?: ""}/"
        webView.loadDataWithBaseURL(
            baseDirUrl,
            preloadedHtml,
            "text/html",
            "UTF-8",
            null,
        )
    }
}

private enum class ParsedWidgetKind { TOP_BAR, TEXT, BUTTON, INPUT, CARD }

private data class ParsedUiWidget(
    val kind: ParsedWidgetKind,
    val label: String,
)

private fun parseAppScreenWidgets(file: File): List<ParsedUiWidget> {
    val content = runCatching { file.readText().take(80_000) }.getOrDefault("")
    if (content.isBlank()) return emptyList()
    val result = mutableListOf<ParsedUiWidget>()

    if (file.name.endsWith(".xml", ignoreCase = true)) {
        val tagRegex = Regex("<([A-Za-z0-9_.]+)[^>]*android:text=\"([^\"]+)\"")
        tagRegex.findAll(content).forEach { m ->
            val tag = m.groupValues[1].substringAfterLast('.')
            val text = m.groupValues[2]
            val kind = when {
                tag.contains("Button", ignoreCase = true) -> ParsedWidgetKind.BUTTON
                tag.contains("EditText", ignoreCase = true) -> ParsedWidgetKind.INPUT
                tag.contains("Toolbar", ignoreCase = true) -> ParsedWidgetKind.TOP_BAR
                else -> ParsedWidgetKind.TEXT
            }
            result += ParsedUiWidget(kind, text)
        }
        return result
    }

    // Jetpack Compose / Kotlin UI quick live parser
    val lines = content.lines()
    val quotedRegex = Regex("\"([^\"]{1,80})\"")
    var pendingKind: ParsedWidgetKind? = null
    for (rawLine in lines) {
        val line = rawLine.trim()
        if (line.startsWith("//") || line.startsWith("import ") || line.startsWith("package ")) continue

        when {
            line.contains("TopAppBar(") -> pendingKind = ParsedWidgetKind.TOP_BAR
            line.contains("OutlinedTextField(") || line.contains("TextField(") -> pendingKind = ParsedWidgetKind.INPUT
            line.contains("Button(") || line.contains("FilledTonalButton(") || line.contains("OutlinedButton(") -> pendingKind = ParsedWidgetKind.BUTTON
            line.contains("Card(") || line.contains("ElevatedCard(") -> pendingKind = ParsedWidgetKind.CARD
        }

        val quoteMatch = quotedRegex.find(line)
        if (quoteMatch != null) {
            val text = quoteMatch.groupValues[1].trim()
            if (text.isNotEmpty() && !text.startsWith("http") && !text.contains("contentDescription")) {
                val kind = when {
                    line.contains("Text(") && pendingKind != null -> {
                        val k = pendingKind
                        pendingKind = null
                        k
                    }
                    line.contains("Text(") -> ParsedWidgetKind.TEXT
                    pendingKind == ParsedWidgetKind.INPUT -> {
                        pendingKind = null
                        ParsedWidgetKind.INPUT
                    }
                    pendingKind == ParsedWidgetKind.TOP_BAR -> {
                        pendingKind = null
                        ParsedWidgetKind.TOP_BAR
                    }
                    pendingKind == ParsedWidgetKind.BUTTON -> {
                        pendingKind = null
                        ParsedWidgetKind.BUTTON
                    }
                    else -> null
                }
                if (kind != null) {
                    result += ParsedUiWidget(kind, text)
                }
            }
        }
        if (result.size >= 20) break
    }
    return result
}

private fun formatRelativeUpdatedTime(lastModifiedMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (lastModifiedMs <= 0L) return ""
    val diffMs = (nowMs - lastModifiedMs).coerceAtLeast(0L)
    val seconds = diffMs / 1_000L
    val minutes = seconds / 60L
    val hours = minutes / 60L
    val days = hours / 24L
    val isThai = Locale.getDefault().language.equals("th", ignoreCase = true)
    return if (isThai) {
        when {
            seconds < 60L -> "อัปเดตเมื่อสักครู่"
            minutes < 60L -> "อัปเดตเมื่อ $minutes นาทีที่แล้ว"
            hours < 24L -> "อัปเดตเมื่อ $hours ชม.ที่แล้ว"
            else -> "อัปเดตเมื่อ $days วันที่แล้ว"
        }
    } else {
        when {
            seconds < 60L -> "Updated just now"
            minutes < 60L -> "Updated ${minutes}m ago"
            hours < 24L -> "Updated ${hours}h ago"
            else -> "Updated ${days}d ago"
        }
    }
}

/**
 * Smooth freshness color gradient based on how recently a file or folder was modified:
 * - 0..5 min   : Emerald Green (#10B981) -> Lime (#84CC16)
 * - 5..30 min  : Lime (#84CC16)          -> Amber (#F59E0B)
 * - 30..120 min: Amber (#F59E0B)         -> Orange (#F97316)
 * - 2..24 hr   : Orange (#F97316)        -> Coral Red (#EF4444)
 * - > 24 hr    : Crimson Red (#DC2626)
 */
private fun fileFreshnessColor(lastModifiedMs: Long, nowMs: Long = System.currentTimeMillis()): Color {
    val emerald = Color(0xFF10B981)
    val lime = Color(0xFF84CC16)
    val amber = Color(0xFFF59E0B)
    val orange = Color(0xFFF97316)
    val coralRed = Color(0xFFEF4444)
    val crimsonRed = Color(0xFFDC2626)

    if (lastModifiedMs <= 0L) return crimsonRed
    val elapsedMinutes = ((nowMs - lastModifiedMs).coerceAtLeast(0L) / 60_000f)
    return when {
        elapsedMinutes <= 5f -> androidx.compose.ui.graphics.lerp(emerald, lime, (elapsedMinutes / 5f).coerceIn(0f, 1f))
        elapsedMinutes <= 30f -> androidx.compose.ui.graphics.lerp(lime, amber, ((elapsedMinutes - 5f) / 25f).coerceIn(0f, 1f))
        elapsedMinutes <= 120f -> androidx.compose.ui.graphics.lerp(amber, orange, ((elapsedMinutes - 30f) / 90f).coerceIn(0f, 1f))
        elapsedMinutes <= 1440f -> androidx.compose.ui.graphics.lerp(orange, coralRed, ((elapsedMinutes - 120f) / 1320f).coerceIn(0f, 1f))
        else -> crimsonRed
    }
}
