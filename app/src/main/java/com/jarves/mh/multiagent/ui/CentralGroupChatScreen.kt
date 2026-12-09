package com.jarves.mh.multiagent.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.jarves.mh.multiagent.model.ActivityType
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.multiagent.chat.GroupChatMessage
import com.jarves.mh.multiagent.chat.GroupMessageType
import com.jarves.mh.multiagent.chat.ProjectChatSession
import com.jarves.mh.multiagent.git.GitPushPromptState
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.model.AgentState
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState
import com.jarves.mh.ui.GitHubAuthStatus
import com.jarves.mh.ui.theme.OrqenMint
import java.text.SimpleDateFormat
import java.util.*
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay

enum class TeamBannerHealth {
    RUNNING,
    WARNING,
    DISCONNECTED,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CentralGroupChatScreen(
    teamName: String,
    messages: List<GroupChatMessage>,
    agents: List<AgentState> = emptyList(),
    agentLiveLogs: Map<AgentSlot, List<String>> = emptyMap(),
    isTeamRunning: Boolean = false,
    teamBannerHealth: TeamBannerHealth = TeamBannerHealth.RUNNING,
    teamBannerMessage: String? = null,
    teamBannerDetail: String? = null,
    modelVerificationStates: Map<String, ModelVerificationState> = emptyMap(),
    onRetestAgentModel: ((AgentSlot) -> Unit)? = null,
    ownerName: String = "",
    typingAgentName: String? = null,
    typingAgentSlot: AgentSlot? = null,
    typingAgents: Map<AgentSlot, String> = emptyMap(),
    streamingAgentName: String? = null,
    streamingAgentSlot: AgentSlot? = null,
    streamingText: String = "",
    awaitingStartConfirmation: Boolean = false,
    pendingDirectivesCount: Int = 0,
    listState: LazyListState = rememberLazyListState(),
    initialScrollDone: Boolean = false,
    onInitialScrollDone: () -> Unit = {},
    onClearChat: (() -> Unit)? = null,
    chatSessions: List<ProjectChatSession> = emptyList(),
    activeChatId: String? = null,
    isHistoryLoading: Boolean = false,
    onNewChat: (() -> Unit)? = null,
    onSelectChat: ((String) -> Unit)? = null,
    hasGitRemote: Boolean = false,
    gitPushRunning: Boolean = false,
    githubAuthStatus: GitHubAuthStatus = GitHubAuthStatus.DISCONNECTED,
    githubLogin: String? = null,
    githubUserCode: String? = null,
    githubMessage: String? = null,
    gitPushAuthPrompt: GitPushPromptState = GitPushPromptState(),
    onConnectGitHubForPush: (() -> Unit)? = null,
    onGenerateNewGitHubCode: (() -> Unit)? = null,
    onDismissGitPushAuthPrompt: (() -> Unit)? = null,
    parallelSwarmEnabled: Boolean = true,
    onToggleParallelSwarm: ((Boolean) -> Unit)? = null,
    onPushToGit: ((gitUrl: String?) -> Unit)? = null,
    onInstallApk: ((String) -> Unit)? = null,
    onDownloadApk: ((String) -> Unit)? = null,
    apkDeliveryState: ApkDeliveryUiState? = null,
    onRetryApkDelivery: (() -> Unit)? = null,
    onDismissApkDelivery: (() -> Unit)? = null,
    onOpenPreview: (() -> Unit)? = null,
    onOpenFile: ((String) -> Unit)? = null,
    draftConversationKey: String = "",
    initialDraftText: String = "",
    onDraftTextChanged: (String) -> Unit = {},
    onStartImplementation: (() -> Unit)? = null,
    onCancelThinkingAgent: (AgentSlot) -> Unit = {},
    showBackButton: Boolean = true,
    onSendMessageWithImages: ((text: String, type: GroupMessageType, targetSlot: AgentSlot?, imageUris: List<Uri>) -> Unit)? = null,
    onSendMessage: (text: String, type: GroupMessageType, targetSlot: AgentSlot?) -> Unit,
    onOpenLiveVoice: (() -> Unit)? = null,
    onOpenLiveLogs: (() -> Unit)? = null,
    onBack: () -> Unit,
    onExitProject: (() -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var inputValue by remember(draftConversationKey) {
        mutableStateOf(
            androidx.compose.ui.text.input.TextFieldValue(
                text = initialDraftText,
                selection = androidx.compose.ui.text.TextRange(initialDraftText.length),
            ),
        )
    }
    var userEditedDraft by remember(draftConversationKey) { mutableStateOf(false) }
    LaunchedEffect(draftConversationKey, initialDraftText) {
        if (!userEditedDraft && inputValue.text.isEmpty() && initialDraftText.isNotEmpty()) {
            inputValue = androidx.compose.ui.text.input.TextFieldValue(
                text = initialDraftText,
                selection = androidx.compose.ui.text.TextRange(initialDraftText.length),
            )
        }
    }
    var selectedType by remember(draftConversationKey) { mutableStateOf(GroupMessageType.NORMAL) }
    var targetSlot by remember(draftConversationKey) { mutableStateOf<AgentSlot?>(null) }
    var selectedImageUris by remember(draftConversationKey) { mutableStateOf<List<Uri>>(emptyList()) }

    // Phase 9: Debounced autosave + immediate lifecycle flush (ON_PAUSE/ON_STOP + onDispose)!
    // Scoped strictly to `draftConversationKey` so switching chats or starting a New Chat flushes
    // the outgoing conversation's own draft and never overwrites it with the incoming chat's draft.
    val conversationDraftTextRef = remember(draftConversationKey) { mutableStateOf(initialDraftText) }
    conversationDraftTextRef.value = inputValue.text
    val conversationDraftEditedRef = remember(draftConversationKey) { mutableStateOf(false) }
    conversationDraftEditedRef.value = userEditedDraft
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(draftConversationKey, inputValue.text, userEditedDraft) {
        if (!userEditedDraft) return@LaunchedEffect
        delay(220L)
        onDraftTextChanged(inputValue.text)
    }
    DisposableEffect(draftConversationKey, lifecycleOwner) {
        val saveDraftForConversation = onDraftTextChanged
        val draftRefForConversation = conversationDraftTextRef
        val editedRefForConversation = conversationDraftEditedRef
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if ((event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE ||
                    event == androidx.lifecycle.Lifecycle.Event.ON_STOP) &&
                editedRefForConversation.value
            ) {
                saveDraftForConversation(draftRefForConversation.value)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (editedRefForConversation.value) {
                saveDraftForConversation(draftRefForConversation.value)
            }
        }
    }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showChatHistorySheet by remember(draftConversationKey) { mutableStateOf(false) }
    var showUploadSheet by remember { mutableStateOf(false) }
    var uploadTabIndex by remember { mutableIntStateOf(0) }
    var showGitPushDialog by remember { mutableStateOf(false) }
    var gitPushUrlInput by remember { mutableStateOf("") }
    var showGitHubConnectProgressDialog by remember { mutableStateOf(false) }
    var pendingUserSendScroll by remember(draftConversationKey) { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = (selectedImageUris + uris).distinct().take(3)
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = (selectedImageUris + uris).distinct().take(3)
        }
    }
    val genericFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = (selectedImageUris + uris).distinct().take(3)
        }
    }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val agentMentionIdentities = remember(agents) {
        ChatRenderPerformance.agentMentionIdentities(agents)
    }
    val formattedMessageCache = remember { FormattedMessageCache() }
    var visibleMessageLimit by remember(draftConversationKey) {
        mutableIntStateOf(ChatRenderPerformance.INITIAL_VISIBLE_MESSAGES)
    }
    val chatWindow = remember(messages, visibleMessageLimit) {
        ChatRenderPerformance.computeChatMessageWindow(
            messages = messages,
            requestedVisibleCount = visibleMessageLimit,
        )
    }
    val visibleMessages = chatWindow.visibleMessages

    val effectiveTypingAgents = remember(typingAgents, typingAgentSlot, typingAgentName) {
        if (typingAgents.isNotEmpty()) {
            typingAgents
        } else if (typingAgentSlot != null && !typingAgentName.isNullOrBlank()) {
            mapOf(typingAgentSlot to typingAgentName)
        } else {
            emptyMap()
        }
    }
    val workingAgents = remember(agents, effectiveTypingAgents) {
        agents.filter { it.isWorking && !effectiveTypingAgents.containsKey(it.config.slot) }
    }
    val hasStreaming = !streamingAgentName.isNullOrBlank() && streamingText.isNotBlank()
    val visibleThinkingAgents = remember(effectiveTypingAgents, hasStreaming, streamingAgentSlot) {
        effectiveTypingAgents.entries.filter { (slot, _) ->
            !(hasStreaming && slot == streamingAgentSlot)
        }
    }
    val elapsedTracker = remember(draftConversationKey) { AgentElapsedSessionTracker() }
    val activeSlotStartHints = remember(workingAgents, effectiveTypingAgents, hasStreaming, streamingAgentSlot, agents) {
        buildMap<AgentSlot, Long> {
            workingAgents.forEach { put(it.config.slot, it.activityState.startedAtElapsedMs) }
            effectiveTypingAgents.keys.forEach { slot ->
                val agentStart = agents.firstOrNull { it.config.slot == slot }?.activityState?.startedAtElapsedMs ?: 0L
                putIfAbsent(slot, agentStart)
            }
            if (hasStreaming && streamingAgentSlot != null) {
                val agentStart = agents.firstOrNull { it.config.slot == streamingAgentSlot }?.activityState?.startedAtElapsedMs ?: 0L
                putIfAbsent(streamingAgentSlot, agentStart)
            }
        }
    }
    val sessionStartsBySlot = remember(elapsedTracker, activeSlotStartHints) {
        elapsedTracker.syncActiveAgents(
            activeSlotsWithReportedStartMs = activeSlotStartHints,
            nowElapsedMs = android.os.SystemClock.elapsedRealtime(),
        )
    }
    val loadMoreHeaderCount = if (chatWindow.canLoadMore) 1 else 0
    val totalItems = loadMoreHeaderCount + visibleMessages.size + workingAgents.size + (if (hasStreaming) 1 else 0) + visibleThinkingAgents.size
    var prevTotalCount by remember(draftConversationKey) { mutableIntStateOf(totalItems) }

    val followDistancePx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val isPinnedToBottom by remember(listState, followDistancePx) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            !listState.isScrollInProgress && (!listState.canScrollForward || (last != null &&
                isChatTailNear(info.totalItemsCount, last.index, last.offset + last.size,
                    info.viewportEndOffset, followDistancePx)))
        }
    }

    // Smart Auto-Scroll & Push-Up:
    // - First visit to this project's chat: jump INSTANTLY to bottom once history is ready
    // - New message or new streaming line arrives: push chat up smoothly ONLY if user is pinned near bottom or just sent a message
    // - User can freely scroll up at any time to read earlier messages without being yanked back!
    LaunchedEffect(totalItems, isHistoryLoading) {
        if (totalItems == 0) {
            prevTotalCount = 0
            return@LaunchedEffect
        }
        if (isHistoryLoading && messages.isEmpty()) {
            return@LaunchedEffect
        }
        if (!initialScrollDone) {
            listState.scrollToItem(totalItems - 1)
            onInitialScrollDone()
            prevTotalCount = totalItems
            return@LaunchedEffect
        }
        if (totalItems > prevTotalCount && (pendingUserSendScroll || isPinnedToBottom)) {
            listState.scrollToItem(totalItems - 1)
            pendingUserSendScroll = false
        }
        prevTotalCount = totalItems
    }

    val streamLength by rememberUpdatedState(streamingText.length)
    val followStreaming by rememberUpdatedState(isPinnedToBottom || pendingUserSendScroll)
    LaunchedEffect(hasStreaming, listState) {
        if (hasStreaming) {
            snapshotFlow { streamLength }.collect {
                delay(80)
                val tail = listState.layoutInfo.totalItemsCount - 1
                if (tail >= 0 && followStreaming) listState.scrollToItem(tail, scrollOffset = 10_000)
            }
        }
    }

    // Push chat up whenever keyboard opens so messages stay visible above the input bar!
    var prevImeBottom by remember { mutableIntStateOf(0) }
    LaunchedEffect(imeBottom) {
        if (imeBottom > prevImeBottom && totalItems > 0) {
            if (isPinnedToBottom) {
                listState.scrollToItem(totalItems - 1, scrollOffset = 10_000)
            }
        }
        prevImeBottom = imeBottom
    }

    if (showChatHistorySheet && (onSelectChat != null || onNewChat != null)) {
        ModalBottomSheet(
            onDismissRequest = { showChatHistorySheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.project_chat_history_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = stringResource(R.string.project_chat_history_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (onNewChat != null) {
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                showChatHistorySheet = false
                                onNewChat()
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddComment,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.project_chat_new_btn),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                val selectableSessions = if (onSelectChat != null) chatSessions else emptyList()
                if (selectableSessions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.project_chat_history_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
                val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(selectableSessions, key = { it.chatId }) { session ->
                        val isActive = session.chatId == activeChatId
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            border = BorderStroke(
                                width = if (isActive) 1.2.dp else 0.8.dp,
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showChatHistorySheet = false
                                    onSelectChat?.invoke(session.chatId)
                                },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Forum,
                                        contentDescription = null,
                                        tint = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = session.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isActive) {
                                        Surface(
                                            shape = OrqenShapes.Badge,
                                            color = MaterialTheme.colorScheme.primary,
                                        ) {
                                            Text(
                                                text = stringResource(R.string.project_chat_active_badge),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = session.lastMessagePreview.ifBlank {
                                        stringResource(R.string.project_chat_empty_preview)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(R.string.project_chat_messages_count_fmt, session.messageCount),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = timeFmt.format(Date(session.updatedAtMillis)),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm && onClearChat != null) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.chat_clear_confirm_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.chat_clear_confirm_desc), fontSize = 13.sp) },
            confirmButton = {
                // Confirm button on the LEFT, Cancel button on the RIGHT
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            showClearConfirm = false
                            onClearChat()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.chat_clear_confirm_btn), color = Color.White)
                    }
                    OutlinedButton(
                        onClick = { showClearConfirm = false },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            },
        )
    }

    if (showGitPushDialog && onPushToGit != null) {
        GitRemotePushDialog(
            gitUrlInput = gitPushUrlInput,
            onGitUrlChange = { gitPushUrlInput = it },
            gitPushRunning = gitPushRunning,
            githubAuthStatus = githubAuthStatus,
            githubLogin = githubLogin,
            githubUserCode = githubUserCode,
            githubMessage = githubMessage,
            onConnectGitHub = onConnectGitHubForPush,
            onGenerateNewGitHubCode = onGenerateNewGitHubCode,
            onConfirmPush = { cleanUrl ->
                showGitPushDialog = false
                onPushToGit(cleanUrl)
            },
            onDismiss = { showGitPushDialog = false },
        )
    }

    if (onConnectGitHubForPush != null && onDismissGitPushAuthPrompt != null) {
        GitPushAuthPromptDialog(
            prompt = gitPushAuthPrompt,
            onConnectGitHub = {
                showGitHubConnectProgressDialog = true
                onConnectGitHubForPush()
            },
            onDismiss = onDismissGitPushAuthPrompt,
        )
    }

    if (showGitHubConnectProgressDialog && onConnectGitHubForPush != null) {
        GitHubPushConnectProgressDialog(
            githubAuthStatus = githubAuthStatus,
            githubLogin = githubLogin,
            githubUserCode = githubUserCode,
            githubMessage = githubMessage,
            canRetryPush = onPushToGit != null && (hasGitRemote || gitPushUrlInput.isNotBlank()),
            gitPushRunning = gitPushRunning,
            onRetryLogin = onConnectGitHubForPush,
            onGenerateNewCode = { onGenerateNewGitHubCode?.invoke() },
            onPushNow = {
                val urlToPush = gitPushUrlInput.trim().takeIf { !hasGitRemote && it.isNotBlank() }
                onPushToGit?.invoke(urlToPush)
            },
            onDismiss = { showGitHubConnectProgressDialog = false },
        )
    }

    var chatActionsOpen by remember(draftConversationKey) { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    val activeTitle = remember(chatSessions, activeChatId) {
                        chatSessions.firstOrNull { it.chatId == activeChatId }?.title?.trim().orEmpty()
                    }
                    Column {
                        Text(
                            text = activeTitle.ifBlank { stringResource(R.string.team_group_chat) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(teamName, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    if (showBackButton) {
                        IconButton(onClick = onExitProject ?: onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to projects")
                        }
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { chatActionsOpen = true }) {
                            Icon(Icons.Default.GridView, contentDescription = stringResource(R.string.orqen_chat_actions))
                        }
                        DropdownMenu(expanded = chatActionsOpen, onDismissRequest = { chatActionsOpen = false }) {
                            if (onSelectChat != null || onNewChat != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.project_chat_history_btn)) },
                                    leadingIcon = { Icon(Icons.Default.Forum, contentDescription = null) },
                                    onClick = { chatActionsOpen = false; showChatHistorySheet = true },
                                )
                            }
                            if (onOpenLiveVoice != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.live_voice)) },
                                    leadingIcon = { Icon(Icons.Default.Mic, contentDescription = null) },
                                    onClick = { chatActionsOpen = false; onOpenLiveVoice() },
                                )
                            }
                            if (onOpenLiveLogs != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.orqen_chat_live_logs)) },
                                    leadingIcon = { Icon(Icons.Default.Terminal, contentDescription = null) },
                                    onClick = { chatActionsOpen = false; onOpenLiveLogs() },
                                )
                            }
                            if (onPushToGit != null) {
                                DropdownMenuItem(
                                    enabled = !gitPushRunning,
                                    text = { Text(stringResource(R.string.orqen_chat_push)) },
                                    leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null) },
                                    onClick = {
                                        chatActionsOpen = false
                                        if (hasGitRemote) onPushToGit(null) else showGitPushDialog = true
                                    },
                                )
                            }
                            if (onClearChat != null && messages.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.chat_clear_all)) },
                                    leadingIcon = { Icon(Icons.Default.DeleteSweep, contentDescription = null) },
                                    onClick = { chatActionsOpen = false; showClearConfirm = true },
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .background(MaterialTheme.colorScheme.background),
        ) {
            // Unified Expandable AI Team Status Bar (replaces floating pill! Tap down-arrow to inspect every agent & what they're doing)
            val showBanner = teamBannerHealth != TeamBannerHealth.RUNNING ||
                awaitingStartConfirmation || pendingDirectivesCount > 0
            if (showBanner) {
                var bannerExpanded by remember { mutableStateOf(false) }
                val activeWorkingAgents = remember(agents, typingAgentSlot) {
                    agents.filter { it.isWorking && it.config.slot != typingAgentSlot }
                }
                val isAnyTyping = remember(typingAgentSlot, agents) {
                    typingAgentSlot != null && agents.any { it.config.slot == typingAgentSlot }
                }
                val leadWorking = activeWorkingAgents.firstOrNull()
                val leadActivityLabel = leadWorking?.let { stringResource(it.activityState.activity.labelRes) }
                val resolvedBanner = remember(
                    agents,
                    isTeamRunning,
                    teamBannerHealth,
                    teamBannerMessage,
                    teamBannerDetail,
                    activeWorkingAgents.size,
                    leadWorking?.config?.name,
                    leadActivityLabel,
                    isAnyTyping,
                    typingAgentName,
                    hasStreaming,
                    awaitingStartConfirmation,
                    pendingDirectivesCount,
                    modelVerificationStates,
                ) {
                    ModelHealthUiResolver.resolveChatBannerState(
                        agents = agents,
                        isTeamRunning = isTeamRunning,
                        teamBannerHealth = teamBannerHealth,
                        teamBannerMessage = teamBannerMessage,
                        teamBannerDetail = teamBannerDetail,
                        activeWorkingCount = activeWorkingAgents.size,
                        leadWorkingName = leadWorking?.config?.name,
                        leadWorkingActivityLabel = leadActivityLabel,
                        isAnyTyping = isAnyTyping,
                        typingAgentName = typingAgentName,
                        hasStreaming = hasStreaming,
                        awaitingStartConfirmation = awaitingStartConfirmation,
                        pendingDirectivesCount = pendingDirectivesCount,
                        verificationStates = modelVerificationStates,
                    )
                }
                val (bannerBg, bannerFg) = when (resolvedBanner.kind) {
                    ChatBannerVisualKind.CONNECTED_RECOVERED_GREEN,
                    ChatBannerVisualKind.ACTIVE_WORKING_GREEN,
                    -> OrqenSemanticColors.ConnectedGreen.copy(alpha = 0.14f) to OrqenSemanticColors.ConnectedGreen
                    ChatBannerVisualKind.TESTING_MODEL_AMBER,
                    ChatBannerVisualKind.WARNING_AMBER,
                    -> OrqenSemanticColors.TestingAmber.copy(alpha = 0.15f) to OrqenSemanticColors.TestingAmber
                    ChatBannerVisualKind.ERROR_RED ->
                        OrqenSemanticColors.AlertRed.copy(alpha = 0.14f) to OrqenSemanticColors.AlertRed
                    ChatBannerVisualKind.AWAITING_CONFIRM_PRIMARY ->
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) to MaterialTheme.colorScheme.primary
                    ChatBannerVisualKind.IDLE_NEUTRAL ->
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                val bannerText = resolvedBanner.headline
                Surface(
                    color = bannerBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clickable { bannerExpanded = !bannerExpanded },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when {
                                resolvedBanner.kind == ChatBannerVisualKind.TESTING_MODEL_AMBER -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.8.dp,
                                        color = bannerFg,
                                    )
                                }
                                resolvedBanner.kind == ChatBannerVisualKind.CONNECTED_RECOVERED_GREEN -> {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = bannerText,
                                        tint = bannerFg,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                isAnyTyping && activeWorkingAgents.isEmpty() -> {
                                    ThinkingPulseSpark(color = bannerFg, size = 14.dp)
                                }
                                activeWorkingAgents.isNotEmpty() -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 1.8.dp,
                                        color = bannerFg,
                                    )
                                }
                                else -> {
                                    Box(Modifier.size(8.dp).clip(OrqenShapes.StatusIndicator).background(bannerFg))
                                }
                            }
                            Text(
                                text = bannerText,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = bannerFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (resolvedBanner.slotsNeedingTest.isNotEmpty() && onRetestAgentModel != null) {
                                ModelRetestActionButton(
                                    isTesting = false,
                                    onClick = {
                                        resolvedBanner.slotsNeedingTest.forEach { slot ->
                                            onRetestAgentModel(slot)
                                        }
                                    },
                                    compact = true,
                                )
                            }
                            Icon(
                                imageVector = if (bannerExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = "Toggle AI Status",
                                tint = bannerFg,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        AnimatedVisibility(visible = bannerExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                HorizontalDivider(color = bannerFg.copy(alpha = 0.22f))
                                agents.forEach { agent ->
                                    val slot = agent.config.slot
                                    val accent = agentAccentColor(slot)
                                    val vState = modelVerificationStates[slot.id] ?: ModelVerificationState()
                                    val isTypingThis = effectiveTypingAgents.containsKey(slot)
                                    val isWorkingThis = agent.isWorking && !isTypingThis
                                    val act = agent.activityState.activity
                                    val statusLabel = if (vState.phase == ModelVerificationPhase.READY && !isWorkingThis && !isTypingThis) {
                                        stringResource(R.string.model_connected_green_badge)
                                    } else {
                                        com.jarves.mh.skills.PlayfulAgentStatus.format(
                                            activity = act,
                                            isWorking = isWorkingThis,
                                            isTyping = isTypingThis,
                                            isEnabled = agent.config.isEnabled,
                                            slot = slot,
                                        )
                                    }
                                    val currentTaskDesc = agent.activityState.currentTask.ifBlank { agent.activityState.lastAction }
                                        .takeIf { it.isNotBlank() && !it.equals("Idle", ignoreCase = true) }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        when {
                                            vState.phase == ModelVerificationPhase.CHECKING -> CircularProgressIndicator(
                                                modifier = Modifier.size(11.dp),
                                                strokeWidth = 1.6.dp,
                                                color = OrqenSemanticColors.TestingAmber,
                                            )
                                            vState.phase == ModelVerificationPhase.READY -> Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = OrqenSemanticColors.ConnectedGreen,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            isTypingThis -> ThinkingPulseSpark(color = accent, size = 13.dp)
                                            isWorkingThis -> CircularProgressIndicator(
                                                modifier = Modifier.size(11.dp),
                                                strokeWidth = 1.6.dp,
                                                color = accent,
                                            )
                                            else -> Icon(
                                                imageVector = AgentIconCatalog.iconFor(agent.config),
                                                contentDescription = null,
                                                tint = if (!agent.config.isEnabled || act == ActivityType.PAUSED) Color(0xFFA88F5E) else accent,
                                                modifier = Modifier.size(13.dp),
                                            )
                                        }
                                        Text(
                                            text = agent.config.name,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = accent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "· $statusLabel" + if (currentTaskDesc != null) " — $currentTaskDesc" else "",
                                            fontSize = 11.sp,
                                            color = if (vState.phase == ModelVerificationPhase.READY) {
                                                OrqenSemanticColors.ConnectedGreen
                                            } else {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (vState.phase == ModelVerificationPhase.READY) {
                                            OrqenStatusBadge(
                                                label = stringResource(R.string.model_connected_green_badge),
                                                color = OrqenSemanticColors.ConnectedGreen,
                                            )
                                        } else if (vState.phase == ModelVerificationPhase.CHECKING) {
                                            Text(
                                                text = stringResource(R.string.model_testing_short),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = OrqenSemanticColors.TestingAmber,
                                            )
                                        } else if ((act == ActivityType.ERROR || act == ActivityType.PAUSED || agent.isPaused || vState.phase == ModelVerificationPhase.UNUSABLE) && onRetestAgentModel != null) {
                                            ModelRetestActionButton(
                                                isTesting = false,
                                                onClick = { onRetestAgentModel(slot) },
                                                compact = true,
                                            )
                                        }
                                    }
                                }
                                if (onToggleParallelSwarm != null) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onToggleParallelSwarm(!parallelSwarmEnabled) },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Groups,
                                                contentDescription = null,
                                                tint = if (parallelSwarmEnabled) OrqenSemanticColors.Success else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            Text(
                                                text = "Parallel Swarm: ${if (parallelSwarmEnabled) "เปิด (ทำพร้อมกันทุกตัว)" else "ปิด (ทำตามลำดับ)"}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(OrqenShapes.StatusIndicator)
                                                    .background(
                                                        if (parallelSwarmEnabled) OrqenSemanticColors.Success
                                                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                                    ),
                                            )
                                        }
                                    }
                                }
                                if (resolvedBanner.showIssueDetail && resolvedBanner.issueDetailText.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                text = resolvedBanner.issueDetailText,
                                                fontSize = 10.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Chat message list + inline live working bubbles right inside the chat stream
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (messages.isEmpty() && isHistoryLoading) {
                    item(key = "chat-history-loading") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = stringResource(R.string.project_chat_history_loading),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else if (messages.isEmpty() && workingAgents.isEmpty() && !hasStreaming && typingAgentName.isNullOrBlank()) {
                    item(key = "chat-welcome-guide") {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "พร้อมช่วยคุณแล้ว · $teamName",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "• โหมด คุยปรึกษา (Chat): ถาม-ตอบ วางแผน และตรวจวิเคราะห์โค้ด (ยังไม่แก้ไฟล์)\n• โหมด สั่งงาน (Task): ทีม AI ลงมือเขียนโค้ด ทดสอบ และบิ้ว APK ให้ครบจบ\n• พิมพ์ @ชื่อเอเจนต์ เพื่อคุยข้ามสายงานหรือโอนหน้าที่ได้ทันที",
                                    fontSize = 12.5.sp,
                                    lineHeight = 19.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    AssistChip(
                                        onClick = {
                                            pendingUserSendScroll = true
                                            onSendMessage("ช่วยวิเคราะห์โปรเจกต์และวางแผนการทำงานให้หน่อยครับ", GroupMessageType.NORMAL, null)
                                        },
                                        label = { Text("วางแผนโปรเจกต์", fontSize = 11.5.sp) },
                                        leadingIcon = { Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(15.dp)) },
                                    )
                                    AssistChip(
                                        onClick = {
                                            pendingUserSendScroll = true
                                            onSendMessage("ช่วยตรวจสอบโครงสร้างไฟล์ที่มีอยู่ตอนนี้ให้หน่อยครับ", GroupMessageType.NORMAL, null)
                                        },
                                        label = { Text("ตรวจไฟล์ในโปรเจกต์", fontSize = 11.5.sp) },
                                        leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(15.dp)) },
                                    )
                                }
                            }
                        }
                    }
                }
                if (chatWindow.canLoadMore) {
                    item(key = "chat-load-older-messages") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            OutlinedButton(
                                onClick = { visibleMessageLimit = chatWindow.nextVisibleCount },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.project_chat_load_older_fmt, chatWindow.hiddenCount),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
                items(visibleMessages, key = { it.id }) { msg ->
                    val senderIcon = remember(msg.senderSlot, agents) {
                        msg.senderSlot?.let { slot ->
                            agents.firstOrNull { it.config.slot == slot }?.let { AgentIconCatalog.iconFor(it.config) }
                        }
                    }
                    GroupChatBubble(
                        message = msg,
                        agents = agents,
                        agentMentionIdentities = agentMentionIdentities,
                        formattedMessageCache = formattedMessageCache,
                        senderIcon = senderIcon,
                        onOpenFile = onOpenFile,
                        onInstallApk = onInstallApk,
                        onDownloadApk = onDownloadApk,
                        onOpenPreview = onOpenPreview,
                        onSendAsTask = { taskPrompt ->
                            pendingUserSendScroll = true
                            onSendMessage(taskPrompt, GroupMessageType.TASK_ASSIGNMENT, null)
                        },
                    )
                }
                items(workingAgents, key = { "live-${it.config.slot.id}" }) { agent ->
                    LiveAgentWorkingBubble(
                        agent = agent,
                        logs = agentLiveLogs[agent.config.slot].orEmpty(),
                        sessionStartElapsedMs = sessionStartsBySlot[agent.config.slot]
                            ?: agent.activityState.startedAtElapsedMs,
                    )
                }
                if (hasStreaming) {
                    item(key = "streaming-live-bubble") {
                        val streamAgent = streamingAgentSlot?.let { slot -> agents.firstOrNull { it.config.slot == slot } }
                        AiStreamingBubble(
                            agentName = streamingAgentName!!,
                            agentSlot = streamingAgentSlot,
                            agentIcon = streamAgent?.let { AgentIconCatalog.iconFor(it.config) },
                            text = streamingText,
                            onStop = {
                                val target = streamingAgentSlot
                                    ?: visibleThinkingAgents.firstOrNull()?.key
                                    ?: AgentSlot.AGENT_1
                                onCancelThinkingAgent(target)
                            },
                        )
                    }
                }
                items(visibleThinkingAgents, key = { "typing-${it.key.id}" }) { (thinkSlot, thinkName) ->
                    val thinkAgent = agents.firstOrNull { it.config.slot == thinkSlot }
                    AiTypingWaveBubble(
                        agentName = thinkName,
                        agentSlot = thinkSlot,
                        agentIcon = thinkAgent?.let { AgentIconCatalog.iconFor(it.config) },
                        sessionStartElapsedMs = sessionStartsBySlot[thinkSlot] ?: 0L,
                        onCancel = { onCancelThinkingAgent(thinkSlot) },
                    )
                }
            }

            // Live post-push GitHub Actions APK Build & Download Delivery Card
            if (apkDeliveryState != null && apkDeliveryState.phase != ApkDeliveryPhase.IDLE) {
                ApkDeliveryStatusCard(
                    state = apkDeliveryState,
                    onInstallApk = onInstallApk,
                    onDownloadApk = onDownloadApk,
                    onRetry = onRetryApkDelivery,
                    onDismiss = onDismissApkDelivery,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            val activityAgent = workingAgents.firstOrNull()
            if (hasStreaming || visibleThinkingAgents.isNotEmpty() || activityAgent != null || isTeamRunning) {
                val label = when {
                    hasStreaming -> stringResource(R.string.orqen_chat_replying, streamingAgentName.orEmpty())
                    visibleThinkingAgents.isNotEmpty() -> {
                        val thinking = visibleThinkingAgents.first()
                        val lastLog = agentLiveLogs[thinking.key]?.lastOrNull().orEmpty()
                        val tool = lastLog.substringAfter("TOOL_STARTED:", "").substringBefore(':').trim().lowercase()
                        when (tool) {
                            "read_file", "read", "view_file" -> stringResource(R.string.orqen_chat_reading, thinking.value)
                            "search_files", "search", "grep" -> stringResource(R.string.orqen_chat_searching, thinking.value)
                            "run_command", "bash" -> stringResource(R.string.orqen_chat_command, thinking.value)
                            else -> stringResource(R.string.orqen_chat_thinking, thinking.value)
                        }
                    }
                    activityAgent != null -> "${activityAgent.config.name} · ${stringResource(activityAgent.activityState.activity.labelRes)}"
                    else -> stringResource(R.string.orqen_chat_team_working)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        if (activityAgent != null && !hasStreaming && visibleThinkingAgents.isEmpty())
                            ActivityVisuals.iconFor(activityAgent.activityState.activity) else Icons.Default.AutoAwesome,
                        contentDescription = null, modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    // Clean, Beginner-Friendly Mode Selector: Chat (Consult) vs Task (Build) + More menu
                    var moreModeMenuOpen by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TypeSelectorChip("คุยปรึกษา", GroupMessageType.NORMAL, selectedType) { selectedType = it }
                        TypeSelectorChip("สั่งทำงาน", GroupMessageType.TASK_ASSIGNMENT, selectedType) { selectedType = it }
                        Box {
                            val extraSelected = selectedType == GroupMessageType.BUG_REPORT || selectedType == GroupMessageType.REVIEW_REQUEST
                            val extraLabel = when (selectedType) {
                                GroupMessageType.BUG_REPORT -> "แจ้งบั๊ก"
                                GroupMessageType.REVIEW_REQUEST -> "รีวิว"
                                else -> "อื่นๆ ▾"
                            }
                            Surface(
                                onClick = { moreModeMenuOpen = true },
                                shape = RoundedCornerShape(10.dp),
                                color = if (extraSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                border = if (extraSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)) else null,
                            ) {
                                Text(
                                    text = extraLabel,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (extraSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (extraSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = moreModeMenuOpen,
                                onDismissRequest = { moreModeMenuOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("แจ้งบั๊ก (Bug Report)") },
                                    leadingIcon = { Icon(Icons.Default.BugReport, null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        selectedType = GroupMessageType.BUG_REPORT
                                        moreModeMenuOpen = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("ขอรีวิวโค้ด (Review)") },
                                    leadingIcon = { Icon(Icons.Default.RateReview, null, modifier = Modifier.size(18.dp)) },
                                    onClick = {
                                        selectedType = GroupMessageType.REVIEW_REQUEST
                                        moreModeMenuOpen = false
                                    },
                                )
                                if (onStartImplementation != null && !isTeamRunning && messages.isNotEmpty() && selectedType == GroupMessageType.NORMAL) {
                                    DropdownMenuItem(
                                        text = { Text("เริ่มทำงานจากแชท") },
                                        leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                                        onClick = { moreModeMenuOpen = false; onStartImplementation() },
                                    )
                                }
                            }
                        }
                        if (agents.any { it.config.isEnabled }) {
                            var agentPickerOpen by remember(draftConversationKey) { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { agentPickerOpen = true }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Default.AlternateEmail,
                                        contentDescription = stringResource(R.string.orqen_chat_pick_agent),
                                        modifier = Modifier.size(18.dp),
                                        tint = if (targetSlot == null) MaterialTheme.colorScheme.onSurfaceVariant
                                            else MaterialTheme.colorScheme.primary)
                                }
                                DropdownMenu(expanded = agentPickerOpen, onDismissRequest = { agentPickerOpen = false }) {
                                    agents.filter { it.config.isEnabled }.forEach { agent ->
                                        val name = agent.config.name
                                        DropdownMenuItem(
                                            text = { Text(name) },
                                            leadingIcon = {
                                                if (targetSlot == agent.config.slot) {
                                                    Icon(Icons.Default.Check, contentDescription = null)
                                                } else {
                                                    Icon(AgentIconCatalog.iconFor(agent.config), contentDescription = null)
                                                }
                                            },
                                            onClick = {
                                                agentPickerOpen = false
                                                val previousName = agents.firstOrNull { it.config.slot == targetSlot }?.config?.name
                                                val previous = if (previousName != null && previousName != name) {
                                                    inputValue.text.removePrefix("@$previousName ")
                                                } else inputValue.text
                                                targetSlot = agent.config.slot
                                                val prefix = "@$name "
                                                val existing = previous.indexOf(prefix)
                                                userEditedDraft = true
                                                inputValue = if (existing < 0) {
                                                    androidx.compose.ui.text.input.TextFieldValue(
                                                        text = prefix + previous,
                                                        selection = androidx.compose.ui.text.TextRange(prefix.length),
                                                    )
                                                } else inputValue.copy(
                                                    text = previous,
                                                    selection = androidx.compose.ui.text.TextRange(existing + prefix.length),
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }

                    }

                    Spacer(Modifier.height(8.dp))

                    // Attached image thumbnails preview before sending
                    if (selectedImageUris.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(selectedImageUris, key = { it.toString() }) { uri ->
                                val thumb by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                                    initialValue = null,
                                    key1 = uri,
                                ) {
                                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                        runCatching {
                                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                            context.contentResolver.openInputStream(uri)?.use { stream ->
                                                BitmapFactory.decodeStream(stream, null, bounds)
                                            }
                                            val sample = UiDisplaySafety.computeThumbnailSampleSize(
                                                bounds.outWidth,
                                                bounds.outHeight,
                                                256,
                                            )
                                            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                                            context.contentResolver.openInputStream(uri)?.use { stream ->
                                                BitmapFactory.decodeStream(stream, null, opts)?.asImageBitmap()
                                            }
                                        }.getOrNull()
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, OrqenMint.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                ) {
                                    val thumbBitmap = thumb
                                    if (thumbBitmap != null) {
                                        Image(
                                            bitmap = thumbBitmap,
                                            contentDescription = "Attached image",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(Icons.Default.Image, null, tint = OrqenMint, modifier = Modifier.align(Alignment.Center))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(2.dp)
                                            .size(18.dp)
                                            .clip(OrqenShapes.IconTiny)
                                            .background(Color.Black.copy(alpha = 0.7f))
                                            .clickable { selectedImageUris = selectedImageUris.filterNot { it == uri } },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove", tint = Color.White, modifier = Modifier.size(12.dp))
                                    }
                                }
                            }
                        }
                    }

                    // 2-Tab Upload Picker Dialog (Tab 0: Photos & Videos | Tab 1: Files)
                    if (showUploadSheet) {
                        AlertDialog(
                            onDismissRequest = { showUploadSheet = false },
                            icon = { Icon(Icons.Default.AttachFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            title = { Text("อัปโหลดให้ทีม AI ดู", fontWeight = FontWeight.SemiBold) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TabRow(selectedTabIndex = uploadTabIndex) {
                                        Tab(
                                            selected = uploadTabIndex == 0,
                                            onClick = { uploadTabIndex = 0 },
                                            text = { Text("รูปและวิดีโอ", fontSize = 12.5.sp) },
                                            icon = { Icon(Icons.Default.PermMedia, null, modifier = Modifier.size(18.dp)) },
                                        )
                                        Tab(
                                            selected = uploadTabIndex == 1,
                                            onClick = { uploadTabIndex = 1 },
                                            text = { Text("ไฟล์เอกสาร/โค้ด", fontSize = 12.5.sp) },
                                            icon = { Icon(Icons.Default.InsertDriveFile, null, modifier = Modifier.size(18.dp)) },
                                        )
                                    }
                                    if (uploadTabIndex == 0) {
                                        Text(
                                            text = "เลือกรูปภาพหน้าจอหรือคลิปวิดีโอเพื่อให้ทีม AI วิเคราะห์และออกแบบตามได้ทันที",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                            Button(
                                                onClick = {
                                                    showUploadSheet = false
                                                    imagePicker.launch("image/*")
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp),
                                            ) {
                                                Icon(Icons.Default.Image, null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("เลือกรูปภาพ", fontSize = 12.sp)
                                            }
                                            FilledTonalButton(
                                                onClick = {
                                                    showUploadSheet = false
                                                    videoPicker.launch("video/*")
                                                },
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp),
                                            ) {
                                                Icon(Icons.Default.Videocam, null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("เลือกวิดีโอ", fontSize = 12.sp)
                                            }
                                        }
                                    } else {
                                        Text(
                                            text = "เลือกไฟล์โค้ด, JSON, PDF, TXT หรือเอกสารจากเครื่องเพื่อให้ AI อ่าน",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Button(
                                            onClick = {
                                                showUploadSheet = false
                                                genericFilePicker.launch("*/*")
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("เลือกไฟล์จากเครื่อง", fontSize = 12.5.sp)
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showUploadSheet = false }) { Text("ปิด") }
                            },
                        )
                    }

                    val mentionVisualTransformation = remember(agentMentionIdentities) {
                        androidx.compose.ui.text.input.VisualTransformation { text ->
                            val highlighted = buildAnnotatedString {
                                append(text.text)
                                val rawStr = text.text
                                val lowerStr = rawStr.lowercase()
                                val sortedAgents = agentMentionIdentities.sortedByDescending { it.name.length }
                                sortedAgents.forEach { ag ->
                                    val color = agentAccentColor(ag.slot)
                                    val tokens = listOf("@${ag.name}", "@${ag.slot.defaultName}", "@${ag.slot.id}")
                                        .distinct()
                                    tokens.forEach { tok ->
                                        val lowerTok = tok.lowercase()
                                        var idx = lowerStr.indexOf(lowerTok)
                                        while (idx >= 0) {
                                            addStyle(
                                                SpanStyle(
                                                    color = color,
                                                    fontWeight = FontWeight.Bold,
                                                    background = color.copy(alpha = 0.14f),
                                                ),
                                                idx,
                                                idx + tok.length,
                                            )
                                            idx = lowerStr.indexOf(lowerTok, startIndex = idx + tok.length)
                                        }
                                    }
                                }
                            }
                            androidx.compose.ui.text.input.TransformedText(
                                highlighted,
                                androidx.compose.ui.text.input.OffsetMapping.Identity,
                            )
                        }
                    }

                    val canSend = inputValue.text.isNotBlank() || selectedImageUris.isNotEmpty()
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(0.9.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Top section: capped-height text input so long drafts stay compact above the keyboard
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 38.dp, max = CHAT_INPUT_MAX_HEIGHT_DP.dp)
                                    .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp),
                            ) {
                                if (inputValue.text.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.chat_send_to_team),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                BasicTextField(
                                    value = inputValue,
                                    onValueChange = {
                                        userEditedDraft = true
                                        inputValue = it
                                    },
                                    maxLines = CHAT_INPUT_MAX_LINES,
                                    visualTransformation = mentionVisualTransformation,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                        lineHeight = 20.sp,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            // Crisp thin divider separating the text input area from the action button bar
                            HorizontalDivider(
                                thickness = 0.8.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                                modifier = Modifier.padding(horizontal = 10.dp),
                            )

                            // Bottom section inside the same frame: upload (left) & stop/send (right), never overlapping typed text
                            val isAiReplyingNow = hasStreaming || visibleThinkingAgents.isNotEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                IconButton(
                                    onClick = { showUploadSheet = true },
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(OrqenShapes.IconMedium)
                                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                                        .border(
                                            width = 0.8.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                            shape = OrqenShapes.IconMedium,
                                        ),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AttachFile,
                                        contentDescription = "Upload Media or Files",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(19.dp),
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (isAiReplyingNow) {
                                        IconButton(
                                            onClick = {
                                                val activeSlots = buildSet {
                                                    streamingAgentSlot?.let { add(it) }
                                                    visibleThinkingAgents.forEach { add(it.key) }
                                                }
                                                if (activeSlots.isEmpty()) {
                                                    onCancelThinkingAgent(AgentSlot.AGENT_1)
                                                } else {
                                                    activeSlots.forEach { onCancelThinkingAgent(it) }
                                                }
                                            },
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(OrqenShapes.IconMedium)
                                                .background(MaterialTheme.colorScheme.errorContainer)
                                                .border(
                                                    width = 1.dp,
                                                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                                                    shape = OrqenShapes.IconMedium,
                                                ),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Stop,
                                                contentDescription = "หยุดการตอบของ AI",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(19.dp),
                                            )
                                        }
                                    }

                                    if (!isAiReplyingNow || canSend) {
                                        IconButton(
                                            onClick = {
                                                if (canSend) {
                                                    pendingUserSendScroll = true
                                                    val finalPrompt = inputValue.text.ifBlank { "ช่วยวิเคราะห์รูปภาพ/ไฟล์ที่แนบมาและออกแบบ/สร้างตามนี้" }
                                                    val sendOk = runCatching {
                                                        if (selectedImageUris.isNotEmpty() && onSendMessageWithImages != null) {
                                                            onSendMessageWithImages(finalPrompt, selectedType, targetSlot, selectedImageUris)
                                                        } else {
                                                            onSendMessage(finalPrompt, selectedType, targetSlot)
                                                        }
                                                        true
                                                    }.getOrDefault(false)
                                                    if (sendOk) {
                                                        userEditedDraft = true
                                                        inputValue = androidx.compose.ui.text.input.TextFieldValue("")
                                                        onDraftTextChanged("")
                                                        selectedImageUris = emptyList()
                                                        selectedType = GroupMessageType.NORMAL
                                                        targetSlot = null
                                                    }
                                                }
                                            },
                                            enabled = canSend,
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(OrqenShapes.IconMedium)
                                                .background(
                                                    if (canSend) MaterialTheme.colorScheme.primary
                                                    else MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                                )
                                                .border(
                                                    width = if (canSend) 0.dp else 0.8.dp,
                                                    color = if (canSend) Color.Transparent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                                    shape = OrqenShapes.IconMedium,
                                                ),
                                        ) {
                                            Icon(
                                                Icons.Default.ArrowUpward,
                                                contentDescription = "Send",
                                                tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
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
    }
}

@Composable
internal fun BouncingWaveDots(
    color: Color,
    dotSize: Dp = 6.dp,
    bounceHeight: Float = -5.5f,
    modifier: Modifier = Modifier,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "bouncingWaveDots")
    val dotOffsets = listOf(0, 160, 320).map { delayMs ->
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = bounceHeight,
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 900
                    0f at delayMs
                    bounceHeight at (delayMs + 200).coerceAtMost(850)
                    0f at (delayMs + 420).coerceAtMost(890)
                },
                repeatMode = RepeatMode.Restart,
            ),
            label = "dotOffset$delayMs",
        )
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier,
    ) {
        dotOffsets.forEach { offsetState ->
            Box(
                modifier = Modifier
                    .offset(y = offsetState.value.dp)
                    .size(dotSize)
                    .clip(OrqenShapes.StatusIndicator)
                    .background(color),
            )
        }
    }
}

/**
 * Distinct high-contrast color per AI agent slot so Owner can tell at a glance
 * which AI agent is speaking, typing, or working in Group Chat.
 */
internal fun agentAccentColor(slot: AgentSlot?): Color = when (slot) {
    // Real hues, not four shades of grey: the old palette made every agent look identical.
    AgentSlot.AGENT_1 -> Color(0xFF7C9CFF) // Indigo - Supervisor
    AgentSlot.AGENT_2 -> Color(0xFFF0A868) // Amber - Builder
    AgentSlot.AGENT_3 -> Color(0xFF5DD6A0) // Mint - Reviewer
    AgentSlot.AGENT_4 -> Color(0xFFC08BFF) // Violet - Researcher
    null -> OrqenMint
}

/**
 * Sleek pulsing sparkle indicator used while AI is thinking/preparing its reply
 * (replaces bouncing wave dots for a cleaner, calmer visual).
 */
@Composable
internal fun ThinkingPulseSpark(
    color: Color,
    size: Dp = 15.dp,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "thinkingSpark")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkAlpha",
    )
    Icon(
        imageVector = Icons.Default.AutoAwesome,
        contentDescription = "Thinking",
        tint = color.copy(alpha = alpha),
        modifier = Modifier.size(size),
    )
}

internal fun isChatTailNear(count: Int, visibleIndex: Int, itemEnd: Int, viewportEnd: Int, tolerance: Int): Boolean =
    count > 0 && visibleIndex == count - 1 && itemEnd - viewportEnd <= tolerance

internal const val CHAT_AUTO_COLLAPSE_MAX_CHARS = 420
internal const val CHAT_AUTO_COLLAPSE_MAX_LINES = 8
internal const val CHAT_COLLAPSED_PREVIEW_LINES = 6
internal const val CHAT_COLLAPSED_PREVIEW_CHARS = 380
internal const val CHAT_INPUT_MAX_LINES = 4
internal const val CHAT_INPUT_MAX_HEIGHT_DP = 92

/**
 * Tracks monotonic work-session start timestamps per agent slot so an active agent's
 * elapsed timer keeps counting continuously across activity/tool transitions instead of
 * resetting to 0s every time backend activity telemetry updates `startedAtElapsedMs`.
 */
internal class AgentElapsedSessionTracker {
    private val sessionStartBySlot = linkedMapOf<AgentSlot, Long>()

    fun syncActiveAgents(
        activeSlotsWithReportedStartMs: Map<AgentSlot, Long>,
        nowElapsedMs: Long,
    ): Map<AgentSlot, Long> {
        val activeSlots = activeSlotsWithReportedStartMs.keys
        val iterator = sessionStartBySlot.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key !in activeSlots) {
                iterator.remove()
            }
        }
        activeSlotsWithReportedStartMs.forEach { (slot, reportedStartMs) ->
            val validReported = if (reportedStartMs in 1L..nowElapsedMs) reportedStartMs else nowElapsedMs
            val existing = sessionStartBySlot[slot]
            if (existing == null) {
                sessionStartBySlot[slot] = validReported
            } else if (validReported < existing) {
                // Only ever move start timestamp earlier (e.g. if user opened chat mid-run), never forward!
                sessionStartBySlot[slot] = validReported
            }
        }
        return sessionStartBySlot.toMap()
    }

    fun elapsedSecondsFor(slot: AgentSlot, nowElapsedMs: Long): Int {
        val startMs = sessionStartBySlot[slot] ?: return 0
        return computeElapsedSeconds(startMs, nowElapsedMs)
    }
}

internal fun computeElapsedSeconds(startElapsedMs: Long, nowElapsedMs: Long): Int {
    if (startElapsedMs <= 0L) return 0
    return ((nowElapsedMs - startElapsedMs) / 1000L).toInt().coerceAtLeast(0)
}

/**
 * Returns true when a chat message is long enough that it should automatically start collapsed
 * in the group chat to keep the conversation scannable and compact.
 */
internal fun shouldAutoCollapseChatMessage(text: String): Boolean {
    if (text.length > CHAT_AUTO_COLLAPSE_MAX_CHARS) return true
    var lineBreaks = 0
    for (ch in text) {
        if (ch == '\n') {
            lineBreaks++
            if (lineBreaks >= CHAT_AUTO_COLLAPSE_MAX_LINES - 1) return true
        }
    }
    return false
}

internal fun compactPreviewText(
    text: String,
    maxLines: Int = CHAT_COLLAPSED_PREVIEW_LINES,
    maxChars: Int = CHAT_COLLAPSED_PREVIEW_CHARS,
): String {
    val lines = text.lines()
    val slicedByLines = if (lines.size > maxLines) lines.take(maxLines).joinToString("\n") else text
    val sliced = if (slicedByLines.length > maxChars) slicedByLines.take(maxChars).trimEnd() else slicedByLines.trimEnd()
    return if (sliced.length < text.trimEnd().length) "$sliced…" else text
}

internal fun formatHarnessElapsedSeconds(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return if (safe < 60) "${safe}s" else "${safe / 60}m ${safe % 60}s"
}

/**
 * Draws a crisp vertical accent stripe on the left edge of an AI message container
 * instead of tinting the entire message block with color.
 */
private fun Modifier.leftAccentStripe(
    color: Color,
    width: Dp = 3.5.dp,
    verticalInset: Dp = 4.dp,
): Modifier = drawBehind {
    val strokePx = width.toPx()
    val insetPx = verticalInset.toPx()
    val barHeight = (size.height - insetPx * 2f).coerceAtLeast(strokePx)
    drawRoundRect(
        color = color,
        topLeft = Offset(0f, insetPx),
        size = Size(strokePx, barHeight),
        cornerRadius = CornerRadius(strokePx / 2f, strokePx / 2f),
    )
}

/**
 * AndroidHarness-style sweeping shimmer text used while an agent is actively thinking or running tools.
 */
@Composable
internal fun HarnessShimmerText(
    text: String,
    running: Boolean,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelLarge,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    if (!running) {
        Text(
            text = text,
            style = style,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "HarnessShimmer")
    val x by transition.animateFloat(
        initialValue = -180f,
        targetValue = 650f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "HarnessShimmerOffset",
    )
    Text(
        text = text,
        style = style.copy(
            brush = Brush.linearGradient(
                colors = listOf(scheme.onSurfaceVariant, scheme.onSurface, scheme.onSurfaceVariant),
                start = Offset(x, 0f),
                end = Offset(x + 160f, 0f),
            ),
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * AndroidHarness-style live activity glyph with subtle hop & blink animation.
 */
@Composable
private fun HarnessActivityGlyph(
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    tint: Color,
    live: Boolean,
    size: Dp = 15.dp,
) {
    val transition = rememberInfiniteTransition(label = "HarnessGlyph")
    val hopY by if (live) {
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = 2600
                    0f at 150
                    -2f at 420
                    0f at 700
                },
            ),
            label = "HarnessGlyphHop",
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val alpha by if (live) {
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = 2600
                    1f at 1050
                    0.35f at 1250
                    1f at 1480
                },
            ),
            label = "HarnessGlyphAlpha",
        )
    } else {
        remember { mutableFloatStateOf(0.85f) }
    }
    val glyphModifier = Modifier
        .size(size)
        .graphicsLayer {
            translationY = hopY
            this.alpha = alpha
        }
    if (icon != null) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = glyphModifier,
        )
    } else {
        Icon(
            imageVector = Icons.Default.AutoAwesome,
            contentDescription = null,
            tint = tint,
            modifier = glyphModifier,
        )
    }
}

/** AndroidHarness-style blinking cursor shown at the end of streaming assistant responses. */
@Composable
private fun HarnessBlinkingCursor(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "HarnessCursor")
    val alpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse),
        label = "HarnessCursorAlpha",
    )
    Box(
        modifier = modifier
            .width(2.dp)
            .height(14.dp)
            .clip(RoundedCornerShape(1.dp))
            .background(color.copy(alpha = alpha)),
    )
}

@Composable
private fun AiStreamingBubble(
    agentName: String,
    agentSlot: AgentSlot? = null,
    agentIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    text: String,
    onStop: (() -> Unit)? = null,
) {
    val accent = agentAccentColor(agentSlot)
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .leftAccentStripe(accent)
            .padding(start = 12.dp, top = 2.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            HarnessActivityGlyph(icon = agentIcon, tint = accent, live = true, size = 14.dp)
            Text(
                text = agentName,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
            HarnessShimmerText(
                text = "กำลังเขียนคำตอบ…",
                running = true,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.weight(1f),
            )
            if (onStop != null) {
                Surface(
                    shape = OrqenShapes.IconSmall,
                    color = scheme.error.copy(alpha = 0.14f),
                    border = BorderStroke(0.9.dp, scheme.error.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(OrqenShapes.IconSmall)
                        .clickable(role = Role.Button, onClick = onStop),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = "หยุด",
                            tint = scheme.error,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "หยุด",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.error,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SelectionContainer(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = scheme.onSurface,
                    ),
                )
            }
            HarnessBlinkingCursor(color = accent, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

@Composable
private fun AiTypingWaveBubble(
    agentName: String,
    agentSlot: AgentSlot? = null,
    agentIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    sessionStartElapsedMs: Long = 0L,
    onCancel: (() -> Unit)? = null,
) {
    val accent = agentAccentColor(agentSlot)
    val scheme = MaterialTheme.colorScheme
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
    val effectiveStartMs = remember(agentSlot, agentName, sessionStartElapsedMs) {
        if (sessionStartElapsedMs > 0L) sessionStartElapsedMs else android.os.SystemClock.elapsedRealtime()
    }
    var elapsedSec by remember(effectiveStartMs) {
        mutableIntStateOf(computeElapsedSeconds(effectiveStartMs, android.os.SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(effectiveStartMs, isLifecycleActive) {
        while (isLifecycleActive) {
            elapsedSec = computeElapsedSeconds(effectiveStartMs, android.os.SystemClock.elapsedRealtime())
            delay(1_000L)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .leftAccentStripe(accent)
            .padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HarnessActivityGlyph(icon = agentIcon, tint = accent, live = true, size = 15.dp)
            Text(
                text = agentName,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent,
            )
            HarnessShimmerText(
                text = "กำลังคิด…",
                running = true,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = formatHarnessElapsedSeconds(elapsedSec),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
            )
            Spacer(Modifier.weight(1f))
            if (onCancel != null) {
                Surface(
                    shape = OrqenShapes.IconSmall,
                    color = scheme.error.copy(alpha = 0.14f),
                    border = BorderStroke(0.9.dp, scheme.error.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .heightIn(min = 28.dp)
                        .clip(OrqenShapes.IconSmall)
                        .clickable(role = Role.Button, onClick = onCancel),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = "หยุด",
                            tint = scheme.error,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "หยุด",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = scheme.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveAgentWorkingBubble(
    agent: AgentState,
    logs: List<String>,
    sessionStartElapsedMs: Long = 0L,
) {
    var expanded by rememberSaveable(agent.config.slot.id) { mutableStateOf(false) }
    val act = agent.activityState.activity
    val agentColor = agentAccentColor(agent.config.slot)
    val actIcon = ActivityVisuals.iconFor(act)
    val scheme = MaterialTheme.colorScheme
    val shortStatus = stringResource(act.labelRes)
        .removePrefix("กำลัง")
        .trim()
        .ifBlank { stringResource(act.labelRes) }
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
    // Use continuous work-session start timestamp (never reset when activity/tool updates bump startedAtElapsedMs)
    val effectiveStartMs = remember(agent.config.slot, sessionStartElapsedMs) {
        when {
            sessionStartElapsedMs > 0L -> sessionStartElapsedMs
            agent.activityState.startedAtElapsedMs > 0L -> agent.activityState.startedAtElapsedMs
            else -> android.os.SystemClock.elapsedRealtime()
        }
    }
    var elapsedSec by remember(effectiveStartMs) {
        mutableIntStateOf(computeElapsedSeconds(effectiveStartMs, android.os.SystemClock.elapsedRealtime()))
    }
    LaunchedEffect(effectiveStartMs, isLifecycleActive) {
        while (isLifecycleActive) {
            elapsedSec = computeElapsedSeconds(effectiveStartMs, android.os.SystemClock.elapsedRealtime())
            delay(1_000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .leftAccentStripe(agentColor)
            .padding(start = 12.dp, top = 3.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        // Reliable 44dp+ touch-target collapsible live activity header row
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = if (expanded) scheme.surfaceContainerLow else Color.Transparent,
            border = if (expanded) BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = 0.45f)) else null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) { expanded = !expanded },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HarnessActivityGlyph(icon = actIcon, tint = agentColor, live = true, size = 15.dp)
                Text(
                    text = agent.config.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = agentColor,
                )
                HarnessShimmerText(
                    text = shortStatus,
                    running = true,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatHarnessElapsedSeconds(elapsedSec),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "ย่อการทำงาน" else "ดูการทำงาน",
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        // Bounded scrollable activity drawer with dedicated bottom collapse bar
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(100)) + expandVertically(tween(120)),
            exit = fadeOut(tween(80)) + shrinkVertically(tween(100)),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = scheme.surfaceContainerLow,
                border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (logs.isEmpty()) {
                            Text(
                                text = agent.activityState.lastAction.ifBlank { shortStatus },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = scheme.onSurfaceVariant,
                            )
                        } else {
                            logs.takeLast(10).forEach { logLine ->
                                Text(
                                    text = "• $logLine",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { expanded = false }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "ย่อ",
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "ย่อรายละเอียด",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun GroupChatBubble(
    message: GroupChatMessage,
    agents: List<AgentState> = emptyList(),
    agentMentionIdentities: List<AgentMentionIdentity> = remember(agents) {
        ChatRenderPerformance.agentMentionIdentities(agents)
    },
    formattedMessageCache: FormattedMessageCache? = null,
    senderIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onOpenFile: ((String) -> Unit)? = null,
    onInstallApk: ((String) -> Unit)? = null,
    onDownloadApk: ((String) -> Unit)? = null,
    onOpenPreview: (() -> Unit)? = null,
    onSendAsTask: ((String) -> Unit)? = null,
) {
    val isUser = message.isUser
    val scheme = MaterialTheme.colorScheme
    val alignment = if (isUser) Alignment.End else Alignment.Start
    val agentColor = if (isUser) OrqenMint else agentAccentColor(message.senderSlot)
    val clipboard = LocalClipboardManager.current
    var copied by remember(message.id) { mutableStateOf(false) }
    var detailsExpanded by rememberSaveable(message.id, "details") { mutableStateOf(false) }
    val isLongMessage = remember(message.id, message.text) {
        shouldAutoCollapseChatMessage(message.text)
    }
    var messageExpanded by rememberSaveable(message.id, "expanded") { mutableStateOf(false) }
    val visibleRawText = remember(message.id, message.text, isLongMessage, messageExpanded) {
        if (isLongMessage && !messageExpanded) compactPreviewText(message.text) else message.text
    }
    val mentionedFiles = remember(message.id, message.text, message.relatedFilePath, message.workDetails) {
        extractMentionedFiles(message)
    }
    val formattedTime = remember(message.id, message.timestamp) {
        ChatRenderPerformance.formatChatTimeHHmm(message.timestamp)
    }
    val safeWorkDetails = remember(message.id, message.workDetails) {
        UiDisplaySafety.boundLogWindow(message.workDetails, maxLines = 40, maxCharsPerLine = 600)
    }
    val omittedWorkDetailsCount = (message.workDetails.size - safeWorkDetails.size).coerceAtLeast(0)
    val formattedText = remember(message.id, visibleRawText, isUser, agentColor, agentMentionIdentities) {
        val compute = {
            buildOrqenFormattedMessage(
                raw = UiDisplaySafety.sanitizeForDisplay(
                    ChatRenderPerformance.boundDisplayTextForFormatting(visibleRawText),
                ),
                mintColor = agentColor,
                isUser = isUser,
                mentionIdentities = agentMentionIdentities,
            )
        }
        if (formattedMessageCache != null) {
            formattedMessageCache.getOrPut(
                FormattedMessageCache.CacheKey(
                    messageId = message.id,
                    textLength = visibleRawText.length,
                    textHash = visibleRawText.hashCode(),
                    isUser = isUser,
                    accentColorArgb = agentColor.value.toLong(),
                    mentionIdentities = agentMentionIdentities,
                ),
                compute,
            )
        } else {
            compute()
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500L)
            copied = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment,
    ) {
        // Compact metadata row (agent identity, time, message type, copy button)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = if (isUser) 4.dp else 0.dp),
        ) {
            if (!isUser) {
                if (senderIcon != null) {
                    Icon(
                        imageVector = senderIcon,
                        contentDescription = null,
                        tint = agentColor,
                        modifier = Modifier.size(14.dp),
                    )
                } else {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_orqen_mark),
                        contentDescription = null,
                        tint = agentColor,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            Text(
                text = message.senderName,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isUser) scheme.onSurfaceVariant else agentColor,
            )
            Text(
                text = formattedTime,
                fontSize = 10.sp,
                color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
            )
            if (message.messageType != GroupMessageType.NORMAL) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = getMessageTypeColor(message.messageType).copy(alpha = 0.14f),
                ) {
                    Text(
                        text = message.messageType.name,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = getMessageTypeColor(message.messageType),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            // Subtle copy button
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable {
                        val fullCopy = buildString {
                            append(UiDisplaySafety.sanitizeForDisplay(message.text))
                            if (safeWorkDetails.isNotEmpty()) {
                                append("\n\n---\n")
                                append(safeWorkDetails.joinToString("\n"))
                            }
                        }
                        clipboard.setText(AnnotatedString(fullCopy))
                        copied = true
                    }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.chat_copy_message),
                    tint = if (copied) OrqenMint else scheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(12.dp),
                )
                if (copied) {
                    Text(
                        text = stringResource(R.string.chat_copied_badge),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = OrqenMint,
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Message body:
        // - User: AndroidHarness neutral gray asymmetric bubble (RoundedCornerShape(18, 18, 5, 18))
        // - AI: Clean neutral surface with ONLY a 3.5dp left accent stripe for agent identity (no full color block)
        val contentModifier = if (isUser) {
            Modifier
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp))
                .background(scheme.surfaceContainerHigh)
                .border(1.dp, scheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(18.dp, 18.dp, 5.dp, 18.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        } else {
            Modifier
                .fillMaxWidth()
                .leftAccentStripe(agentColor)
                .padding(start = 12.dp, top = 2.dp, bottom = 2.dp)
        }

        Column(
            modifier = contentModifier,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Reliable collapsible thinking/activity disclosure (44dp+ touch target, bounded scrollable drawer, top & bottom collapse)
            if (!isUser && (safeWorkDetails.isNotEmpty() || !message.workStatus.isNullOrBlank())) {
                val hasExpandableDetails = safeWorkDetails.isNotEmpty()
                Column(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (detailsExpanded && hasExpandableDetails) scheme.surfaceContainerLow else scheme.surfaceContainerLowest,
                        border = BorderStroke(
                            width = 0.8.dp,
                            color = scheme.outlineVariant.copy(alpha = if (detailsExpanded && hasExpandableDetails) 0.55f else 0.35f),
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (hasExpandableDetails) {
                                    Modifier.clickable(role = Role.Button) { detailsExpanded = !detailsExpanded }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            HarnessActivityGlyph(icon = Icons.Default.AutoAwesome, tint = scheme.onSurfaceVariant, live = false, size = 15.dp)
                            Text(
                                text = message.workStatus?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.chat_work_details_expand, message.workDetails.size),
                                style = MaterialTheme.typography.labelMedium,
                                color = scheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (hasExpandableDetails) {
                                Icon(
                                    imageVector = if (detailsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (detailsExpanded) "ย่อรายละเอียด" else "ดูรายละเอียด",
                                    tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = detailsExpanded && hasExpandableDetails,
                        enter = fadeIn(tween(100)) + expandVertically(tween(120)),
                        exit = fadeOut(tween(80)) + shrinkVertically(tween(100)),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = scheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 260.dp)
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (omittedWorkDetailsCount > 0) {
                                        Text(
                                            text = "… $omittedWorkDetailsCount older entries omitted",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        )
                                    }
                                    safeWorkDetails.forEach { step ->
                                        Text(
                                            text = "• $step",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = scheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.35f))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) { detailsExpanded = false }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.KeyboardArrowUp,
                                        contentDescription = "ย่อรายละเอียด",
                                        tint = scheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "ย่อรายละเอียด",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Attached image thumbnails inside the chat message
            if (message.imagePaths.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(message.imagePaths, key = { it }) { imgPath ->
                        val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                            initialValue = null,
                            key1 = imgPath,
                        ) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                    BitmapFactory.decodeFile(imgPath, bounds)
                                    val sample = UiDisplaySafety.computeThumbnailSampleSize(
                                        bounds.outWidth,
                                        bounds.outHeight,
                                        384,
                                    )
                                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                                    BitmapFactory.decodeFile(imgPath, opts)?.asImageBitmap()
                                }.getOrNull()
                            }
                        }
                        if (bmp != null) {
                            Image(
                                bitmap = bmp!!,
                                contentDescription = "Uploaded reference image",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, scheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp)),
                            )
                        }
                    }
                }
            }

            val isCompletionReport = !isUser && message.messageType == GroupMessageType.COMPLETION_REPORT
            if (isCompletionReport) {
                val parsedSummary = remember(message.id, message.text, mentionedFiles) {
                    parseCompletionSummary(message.text, extraPaths = mentionedFiles)
                }
                TaskCompletionSummaryCard(
                    summary = parsedSummary,
                    onOpenFile = onOpenFile,
                )
            } else {
                SelectionContainer {
                    Text(
                        text = formattedText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            color = scheme.onSurface,
                        ),
                    )
                }

                if (isLongMessage) {
                    IconButton(
                        onClick = { messageExpanded = !messageExpanded },
                        modifier = Modifier.align(Alignment.End).size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (messageExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                            contentDescription = stringResource(
                                if (messageExpanded) R.string.project_chat_collapse_message
                                else R.string.project_chat_expand_message,
                            ),
                            tint = if (isUser) scheme.onSurfaceVariant else agentColor,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // 1-tap "Send as Task" button when user sends a build/edit instruction in Chat mode
            if (!isUser && !message.suggestedTaskPrompt.isNullOrBlank() && onSendAsTask != null) {
                Button(
                    onClick = { onSendAsTask(message.suggestedTaskPrompt) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.chat_send_as_task_btn),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Direct Installable APK Card right inside Group Chat!
            val apkPath = message.apkFilePath?.takeIf { it.isNotBlank() }
            if (apkPath != null && onInstallApk != null) {
                val apkFile = remember(apkPath) { java.io.File(apkPath) }
                val apkSizeMb by produceState(initialValue = "APK", key1 = apkPath) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val bytes = runCatching { apkFile.length() }.getOrDefault(0L)
                        if (bytes > 0L) String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0)) else "APK"
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFF6B8F78).copy(alpha = 0.14f),
                    border = BorderStroke(1.2.dp, Color(0xFF6B8F78).copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(OrqenShapes.IconMedium)
                                    .background(Color(0xFF6B8F78).copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Android,
                                    contentDescription = "APK",
                                    tint = Color(0xFF6B8F78),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = apkFile.name,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "$apkSizeMb · พร้อมติดตั้งลงเครื่องทันที",
                                    fontSize = 10.5.sp,
                                    color = Color(0xFF6B8F78),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onInstallApk(apkPath) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6B8F78)),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Android, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                                Spacer(Modifier.width(5.dp))
                                Text("ติดตั้งทันที", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                            }
                            if (onDownloadApk != null) {
                                Button(
                                    onClick = { onDownloadApk(apkPath) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3A3A3A)),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                                    Spacer(Modifier.width(5.dp))
                                    Text("ดาวน์โหลด", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Direct Web Preview Card right inside Group Chat when a Web project finishes!
            if (message.workDetails.any { it == "PREVIEW_READY" } && onOpenPreview != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrqenMint.copy(alpha = 0.14f),
                    border = BorderStroke(1.2.dp, OrqenMint.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Button(
                        onClick = onOpenPreview,
                        colors = ButtonDefaults.buttonColors(containerColor = OrqenMint),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.Black)
                        Spacer(Modifier.width(6.dp))
                        Text("เปิดดู Preview เว็บไซต์", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.Black)
                    }
                }
            }

            // Clickable Mint-Cyan File Chips — tap any file to jump straight to that file in Files tab!
            if (mentionedFiles.isNotEmpty() && onOpenFile != null) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(mentionedFiles, key = { it }) { filePath ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = OrqenMint.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, OrqenMint.copy(alpha = 0.45f)),
                            modifier = Modifier.clickable { onOpenFile(filePath) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                com.jarves.mh.ui.FileTypeIcon(
                                    fileName = filePath,
                                    isDirectory = false,
                                    size = 13.dp,
                                    showBadge = false,
                                )
                                Text(
                                    text = filePath,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    color = OrqenMint,
                                    maxLines = 1,
                                )
                                Icon(
                                    imageVector = Icons.Default.OpenInNew,
                                    contentDescription = null,
                                    tint = OrqenMint.copy(alpha = 0.8f),
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun extractMentionedFiles(message: GroupChatMessage): List<String> =
    ChatRenderPerformance.extractMentionedFilesBounded(message)

internal fun stripMarkdownAndLinksForHumans(raw: String): Pair<String, Map<String, String>> {
    // Track display path -> real relative path so tapping ANY highlighted path opens the exact file!
    val fileTargetMap = linkedMapOf<String, String>()

    // 1. Replace markdown file links like [ReviewProtocol.kt](file:///workspace/<id>/app/src/.../ReviewProtocol.kt)
    //    or bare (file:///workspace/...) with clean relative folder/folder/file paths!
    var text = ChatFormattingRegexes.MD_FILE_LINK.replace(raw) { match ->
        val fullMatch = match.value
        val pathPart = fullMatch.substringAfter("file:///").substringBefore(")").substringBefore("#")
        val cleanRel = pathPart.removePrefix("workspace/").substringAfter("/", pathPart).trimStart('/')
        val display = cleanRel.ifBlank { match.groupValues[1].trim() }
        if (display.isNotBlank() && fileTargetMap.size < ChatRenderPerformance.MAX_FILE_LINK_SPANS) {
            fileTargetMap[display] = cleanRel.ifBlank { display }
        }
        display
    }
    text = ChatFormattingRegexes.BARE_FILE_URI.replace(text) { match ->
        val rawPath = match.groupValues[1].substringBefore("#")
        val cleanRel = rawPath.removePrefix("workspace/").substringAfter("/", rawPath).trimStart('/')
        val display = cleanRel.ifBlank { rawPath.substringAfterLast('/').trim() }
        if (display.isNotBlank() && fileTargetMap.size < ChatRenderPerformance.MAX_FILE_LINK_SPANS) {
            fileTargetMap[display] = cleanRel.ifBlank { display }
        }
        display
    }

    // 2. Preserve relative folder/folder/file paths intact so the Owner always sees exact file locations
    if (fileTargetMap.size < ChatRenderPerformance.MAX_FILE_LINK_SPANS) {
        for (match in ChatFormattingRegexes.REL_PATH.findAll(text)) {
            val full = match.groupValues[1]
            fileTargetMap.putIfAbsent(full, full)
            if (fileTargetMap.size >= ChatRenderPerformance.MAX_FILE_LINK_SPANS) break
        }
    }

    // 3. Remove distracting raw markdown symbols (###, ##, #, ***, **, backticks, horizontal rules ---)
    val cleanedLines = text.lines().map { line ->
        val trimmed = line.trim()
        when {
            trimmed == "---" || trimmed == "***" || trimmed == "___" -> ""
            trimmed.startsWith("#") -> trimmed.trimStart('#').trim()
            else -> line
        }
    }
    val cleaned = cleanedLines.joinToString("\n")
        .replace("***", "")
        .replace("**", "")
        .replace("`", "")
        .replace(ChatFormattingRegexes.MULTI_NEWLINE, "\n\n")
        .trim()

    return cleaned to fileTargetMap
}

private fun buildOrqenFormattedMessage(
    raw: String,
    mintColor: Color,
    isUser: Boolean,
    mentionIdentities: List<AgentMentionIdentity> = emptyList(),
): AnnotatedString = buildAnnotatedString {
    val (cleaned, fileTargets) = if (isUser) {
        raw.replace("**", "").replace("`", "") to emptyMap()
    } else {
        stripMarkdownAndLinksForHumans(raw)
    }
    append(cleaned)

    // Highlight headings (lines that originally started with #) & bold spans (**...**) cleanly without raw symbols
    var searchStart = 0
    var boldCount = 0
    if (raw.contains("**")) {
        for (match in ChatFormattingRegexes.BOLD_SPAN.findAll(raw)) {
            if (boldCount >= ChatRenderPerformance.MAX_BOLD_SPANS) break
            val inner = match.groupValues[1].replace("`", "").trim()
            if (inner.isNotBlank()) {
                val idx = cleaned.indexOf(inner, startIndex = searchStart)
                if (idx >= 0) {
                    addStyle(
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            color = if (isUser) Color.Unspecified else mintColor,
                        ),
                        idx,
                        idx + inner.length,
                    )
                    searchStart = idx + inner.length
                    boldCount++
                }
            }
        }
    }
    if (raw.contains('#')) {
        var headingCount = 0
        for (headingLine in raw.lines()) {
            if (headingCount >= 24) break
            val trimmedHeading = headingLine.trim()
            if (!trimmedHeading.startsWith("#")) continue
            val cleanHeading = trimmedHeading.trimStart('#').trim().replace("**", "").replace("`", "")
            if (cleanHeading.isNotBlank()) {
                val idx = cleaned.indexOf(cleanHeading)
                if (idx >= 0) {
                    addStyle(
                        SpanStyle(
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.5.sp,
                            color = if (isUser) Color.Unspecified else mintColor,
                        ),
                        idx,
                        idx + cleanHeading.length,
                    )
                    headingCount++
                }
            }
        }
    }

    // Highlight & make filenames clickable to open directly in the file viewer (bounded for smooth layout)
    var fileSpanCount = 0
    if (cleaned.contains('.')) {
        for (match in ChatFormattingRegexes.FILE_PATH.findAll(cleaned)) {
            if (fileSpanCount >= ChatRenderPerformance.MAX_FILE_LINK_SPANS) break
            val token = match.value
            val targetPath = fileTargets[token] ?: token
            addStyle(
                SpanStyle(
                    color = mintColor,
                    fontWeight = FontWeight.SemiBold,
                    background = mintColor.copy(alpha = 0.12f),
                    textDecoration = TextDecoration.Underline,
                ),
                match.range.first,
                match.range.last + 1,
            )
            addStringAnnotation(
                tag = "FILE_LINK",
                annotation = targetPath,
                start = match.range.first,
                end = match.range.last + 1,
            )
            fileSpanCount++
        }
    }
    // Also annotate any mapped basenames from markdown links (bounded)
    for ((displayBase, targetPath) in fileTargets) {
        if (fileSpanCount >= ChatRenderPerformance.MAX_FILE_LINK_SPANS) break
        var idx = cleaned.indexOf(displayBase)
        while (idx >= 0 && fileSpanCount < ChatRenderPerformance.MAX_FILE_LINK_SPANS) {
            addStyle(
                SpanStyle(
                    color = mintColor,
                    fontWeight = FontWeight.SemiBold,
                    background = mintColor.copy(alpha = 0.12f),
                    textDecoration = TextDecoration.Underline,
                ),
                idx,
                idx + displayBase.length,
            )
            addStringAnnotation(
                tag = "FILE_LINK",
                annotation = targetPath,
                start = idx,
                end = idx + displayBase.length,
            )
            fileSpanCount++
            idx = cleaned.indexOf(displayBase, startIndex = idx + displayBase.length)
        }
    }

    // Highlight @mentions with EACH mentioned agent's own distinct accent color (fast-path skip when no '@')
    if (cleaned.contains('@')) {
        var mentionCount = 0
        val lowerCleaned = cleaned.lowercase()
        for (match in ChatFormattingRegexes.MENTION_TOKEN.findAll(cleaned)) {
            if (mentionCount >= ChatRenderPerformance.MAX_MENTION_SPANS) break
            val matchedText = match.value.lowercase()
            val matchedAgent = mentionIdentities.firstOrNull { ag ->
                val nameTok = "@${ag.name.lowercase()}"
                val defaultTok = "@${ag.slot.defaultName.lowercase()}"
                val idTok = "@${ag.slot.id.lowercase()}"
                matchedText == nameTok || matchedText == defaultTok || matchedText == idTok
            }
            val color = matchedAgent?.let { agentAccentColor(it.slot) } ?: mintColor
            addStyle(
                SpanStyle(
                    color = color,
                    fontWeight = FontWeight.ExtraBold,
                    background = color.copy(alpha = 0.14f),
                ),
                match.range.first,
                match.range.last + 1,
            )
            mentionCount++
        }
        // Also match multi-word custom agent names (e.g. "@Agent 01", "@QA Engineer")
        for (ag in mentionIdentities) {
            if (mentionCount >= ChatRenderPerformance.MAX_MENTION_SPANS) break
            val token = "@${ag.name}".lowercase()
            val color = agentAccentColor(ag.slot)
            var idx = lowerCleaned.indexOf(token)
            while (idx >= 0 && mentionCount < ChatRenderPerformance.MAX_MENTION_SPANS) {
                addStyle(
                    SpanStyle(
                        color = color,
                        fontWeight = FontWeight.ExtraBold,
                        background = color.copy(alpha = 0.14f),
                    ),
                    idx,
                    idx + token.length,
                )
                mentionCount++
                idx = lowerCleaned.indexOf(token, startIndex = idx + token.length)
            }
        }
    }

    // Highlight key status markers (PASS:, FAIL:, completion summary heading)
    val keyMarkers = listOf("PASS:", "FAIL:", "รายงานสรุปงานเสร็จสิ้นถึง")
    keyMarkers.forEach { marker ->
        val idx = cleaned.indexOf(marker)
        if (idx >= 0) {
            val color = when {
                marker.startsWith("FAIL") -> Color(0xFFF87171)
                else -> mintColor
            }
            addStyle(
                SpanStyle(fontWeight = FontWeight.ExtraBold, color = color),
                idx,
                idx + marker.length,
            )
        }
    }
}

@Composable
fun TypeSelectorChip(
    label: String,
    type: GroupMessageType,
    selected: GroupMessageType,
    onSelect: (GroupMessageType) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (type == selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.clickable { onSelect(type) },
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = if (type == selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

fun getMessageTypeColor(type: GroupMessageType): Color = when (type) {
    GroupMessageType.TASK_ASSIGNMENT -> Color(0xFF8C8C8C)
    GroupMessageType.PROGRESS_UPDATE -> Color(0xFF7F8F84)
    GroupMessageType.COMPLETION_REPORT -> Color(0xFF6B8F78)
    GroupMessageType.BUG_REPORT -> Color(0xFFB56666)
    GroupMessageType.REVIEW_REQUEST -> Color(0xFFA88F5E)
    GroupMessageType.APPROVAL -> Color(0xFF8A8A8A)
    GroupMessageType.SYSTEM -> Color(0xFF707070)
    GroupMessageType.NORMAL -> Color(0xFF7A7A7A)
}
