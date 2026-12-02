package com.jarves.mh.ui.intelligence

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jarves.mh.R
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigMode
import com.jarves.mh.multiagent.intelligence.AdaptiveConfigurationHistoryEntity
import com.jarves.mh.multiagent.intelligence.AdaptiveTaskPreset
import com.jarves.mh.multiagent.intelligence.CrossProjectApprovalMode
import com.jarves.mh.multiagent.intelligence.CrossProjectReviewDecision
import com.jarves.mh.multiagent.intelligence.DeveloperIntelligenceCoordinator
import com.jarves.mh.multiagent.intelligence.DeveloperPreferenceEntity
import com.jarves.mh.multiagent.intelligence.ExperienceCategory
import com.jarves.mh.multiagent.intelligence.ExperienceMemoryEntity
import com.jarves.mh.multiagent.intelligence.KnowledgeReviewEntity
import com.jarves.mh.multiagent.intelligence.KnowledgeStatus
import com.jarves.mh.multiagent.intelligence.LearningEventEntity
import com.jarves.mh.multiagent.intelligence.LearningMode
import com.jarves.mh.multiagent.intelligence.PreferenceCategory
import com.jarves.mh.multiagent.intelligence.ProjectKnowledgePolicyEntity
import com.jarves.mh.ui.theme.OrqenErrorSoft
import com.jarves.mh.ui.theme.OrqenSuccessSoft
import com.jarves.mh.ui.theme.OrqenWarningSoft
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperIntelligenceScreen(
    coordinator: DeveloperIntelligenceCoordinator,
    activeProjectId: String? = null,
    knownProjectIds: List<String> = emptyList(),
    onBack: () -> Unit,
) {
    val vm: DeveloperIntelligenceViewModel = viewModel(
        key = "developer-intelligence-${activeProjectId ?: "global"}",
        factory = DeveloperIntelligenceViewModel.factory(
            coordinator = coordinator,
            activeProjectId = activeProjectId,
            knownProjectIds = knownProjectIds,
        ),
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showAddPreferenceDialog by remember { mutableStateOf(false) }
    var editingPreference by remember { mutableStateOf<DeveloperPreferenceEntity?>(null) }
    var selectedExperienceDetail by remember { mutableStateOf<ExperienceMemoryEntity?>(null) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var projectPendingClear by remember { mutableStateOf<String?>(null) }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.di_back),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.di_title),
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.di_subtitle),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { vm.refresh() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.di_refresh),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Status / Error banner
            val bannerText = state.errorMessage ?: state.statusMessage
            val isError = state.errorMessage != null
            if (!bannerText.isNullOrBlank()) {
                Surface(
                    color = if (isError) OrqenErrorSoft.copy(alpha = 0.16f) else OrqenSuccessSoft.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bannerText,
                            fontSize = 12.sp,
                            color = if (isError) OrqenErrorSoft else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { vm.clearFeedback() },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.di_close), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Navigation Tabs
            val tabs = IntelligenceTab.entries
            ScrollableTabRow(
                selectedTabIndex = tabs.indexOf(state.selectedTab),
                containerColor = MaterialTheme.colorScheme.background,
                edgePadding = 12.dp,
            ) {
                tabs.forEach { tab ->
                    val (labelRes, icon) = when (tab) {
                        IntelligenceTab.DASHBOARD -> R.string.di_tab_dashboard to Icons.Default.Person
                        IntelligenceTab.EXPERIENCES -> R.string.di_tab_experiences to Icons.Default.Memory
                        IntelligenceTab.CROSS_PROJECT -> R.string.di_tab_cross_project to Icons.Default.FactCheck
                        IntelligenceTab.ADVISOR -> R.string.di_tab_advisor to Icons.Default.Tune
                        IntelligenceTab.CONTROLS -> R.string.di_tab_controls to Icons.Default.Shield
                    }
                    Tab(
                        selected = state.selectedTab == tab,
                        onClick = { vm.selectTab(tab) },
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    text = stringResource(labelRes),
                                    fontSize = 13.sp,
                                    fontWeight = if (state.selectedTab == tab) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        },
                    )
                }
            }

            // Active Tab Content
            when (state.selectedTab) {
                IntelligenceTab.DASHBOARD -> DeveloperProfileDashboardSection(
                    state = state,
                    onAddPreference = { showAddPreferenceDialog = true },
                    onEditPreference = { editingPreference = it },
                    onConfirmPreference = vm::confirmPreference,
                    onDeletePreference = vm::deletePreference,
                )
                IntelligenceTab.EXPERIENCES -> ExperienceMemoryBrowserSection(
                    state = state,
                    onSearchChange = vm::updateSearchQuery,
                    onCategorySelect = vm::selectCategoryFilter,
                    onStatusSelect = vm::selectStatusFilter,
                    onOpenDetail = { selectedExperienceDetail = it },
                    onExportJson = vm::exportKnowledgeJson,
                )
                IntelligenceTab.CROSS_PROJECT -> CrossProjectQueueSection(
                    state = state,
                    onApprove = { vm.approveForCrossProject(it) },
                    onReject = { vm.rejectCrossProjectCandidate(it) },
                )
                IntelligenceTab.ADVISOR -> AdaptiveAdvisorSettingsSection(
                    state = state,
                    onSelectPreset = vm::selectAdaptivePreset,
                    onSetMode = vm::setAdaptiveMode,
                    onSetMaxCost = vm::setMaxTaskCostUsd,
                    onApplyOrSave = { vm.applyOrSaveAdaptiveConfig() },
                    onRollback = vm::rollbackAdaptiveConfig,
                )
                IntelligenceTab.CONTROLS -> PrivacyAndControlsSection(
                    state = state,
                    onUpdateGlobalPolicy = vm::updateGlobalPolicy,
                    onUpdateProjectPolicy = vm::updateProjectPolicy,
                    onExportAll = vm::exportKnowledgeJson,
                    onRequestClearProject = { projectPendingClear = it },
                    onRequestDeleteAll = { showDeleteAllConfirm = true },
                )
            }
        }
    }

    // Add Preference Dialog
    if (showAddPreferenceDialog) {
        PreferenceEditorDialog(
            existing = null,
            onDismiss = { showAddPreferenceDialog = false },
            onSave = { category, key, value, notes ->
                vm.addOrUpdatePreference(category, key, value, notes)
                showAddPreferenceDialog = false
            },
        )
    }

    // Edit Preference Dialog
    editingPreference?.let { pref ->
        PreferenceEditorDialog(
            existing = pref,
            onDismiss = { editingPreference = null },
            onSave = { _, _, value, notes ->
                vm.editPreference(pref.preferenceId, value, notes)
                editingPreference = null
            },
        )
    }

    // Experience Detail Dialog
    selectedExperienceDetail?.let { exp ->
        ExperienceDetailDialog(
            experience = exp,
            onDismiss = { selectedExperienceDetail = null },
            onRevoke = {
                vm.revokeExperience(exp.experienceId)
                selectedExperienceDetail = null
            },
            onDelete = {
                vm.deleteExperience(exp.experienceId)
                selectedExperienceDetail = null
            },
        )
    }

    // Exported JSON Preview Dialog
    state.exportedJson?.let { json ->
        val copiedMsg = stringResource(R.string.di_copied_toast)
        AlertDialog(
            onDismissRequest = { vm.dismissExportPreview() },
            title = { Text(stringResource(R.string.di_export_dialog_title), fontWeight = FontWeight.Bold) },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                ) {
                    Text(
                        text = json,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("orqen_developer_knowledge", json))
                        Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.di_copy_json))
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissExportPreview() }) {
                    Text(stringResource(R.string.di_close))
                }
            },
        )
    }

    // Clear Project Experiences Confirmation
    projectPendingClear?.let { projId ->
        AlertDialog(
            onDismissRequest = { projectPendingClear = null },
            title = { Text(stringResource(R.string.di_controls_clear_project_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.di_controls_clear_project_desc, projId)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearProjectExperiences(projId)
                        projectPendingClear = null
                    },
                ) {
                    Text(stringResource(R.string.di_pref_delete), color = OrqenErrorSoft)
                }
            },
            dismissButton = {
                TextButton(onClick = { projectPendingClear = null }) {
                    Text(stringResource(R.string.di_close))
                }
            },
        )
    }

    // Delete All Developer Memories Confirmation
    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text(stringResource(R.string.di_controls_delete_all_title), fontWeight = FontWeight.Bold) },
            text = { Text(stringResource(R.string.di_controls_delete_all_desc)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteAllDeveloperMemories()
                        showDeleteAllConfirm = false
                    },
                ) {
                    Text(stringResource(R.string.di_pref_delete), color = OrqenErrorSoft)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) {
                    Text(stringResource(R.string.di_close))
                }
            },
        )
    }
}

// ==================== TAB 1: DASHBOARD & DEVELOPER PROFILE ====================

@Composable
private fun DeveloperProfileDashboardSection(
    state: DeveloperIntelligenceUiState,
    onAddPreference: () -> Unit,
    onEditPreference: (DeveloperPreferenceEntity) -> Unit,
    onConfirmPreference: (String) -> Unit,
    onDeletePreference: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Profile Status Summary Card
        item {
            IntelligenceCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.di_profile_status_title),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                        val updatedText = if (state.profileSnapshot.lastUpdatedAtMs > 0L) {
                            stringResource(R.string.di_last_updated, formatTimestamp(state.profileSnapshot.lastUpdatedAtMs))
                        } else {
                            stringResource(R.string.di_never_updated)
                        }
                        Text(updatedText, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(
                        label = if (state.globalPolicy.learningEnabled && state.globalPolicy.learningMode != LearningMode.DISABLED) {
                            stringResource(R.string.di_profile_active, state.globalPolicy.learningMode.name)
                        } else {
                            stringResource(R.string.di_profile_paused)
                        },
                        accent = if (state.globalPolicy.learningEnabled) OrqenSuccessSoft else OrqenWarningSoft,
                    )
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile(
                        label = stringResource(R.string.di_stat_confirmed),
                        value = state.profileSnapshot.confirmedPreferences.size.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = stringResource(R.string.di_stat_candidates),
                        value = state.profileSnapshot.candidatePreferences.size.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = stringResource(R.string.di_stat_experiences),
                        value = state.experiences.size.toString(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = stringResource(R.string.di_stat_storage),
                        value = formatBytes(state.estimatedStorageBytes),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Confirmed Preferences Header + Add CTA
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.di_confirmed_preferences),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onAddPreference,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.di_add_preference), fontSize = 12.sp)
                }
            }
        }

        if (state.profileSnapshot.confirmedPreferences.isEmpty() && state.profileSnapshot.candidatePreferences.isEmpty()) {
            item {
                EmptyStateCard(stringResource(R.string.di_pref_empty))
            }
        } else {
            items(state.profileSnapshot.confirmedPreferences, key = { it.preferenceId }) { pref ->
                PreferenceItemCard(
                    pref = pref,
                    isCandidate = false,
                    onConfirm = {},
                    onEdit = { onEditPreference(pref) },
                    onDelete = { onDeletePreference(pref.preferenceId) },
                )
            }
        }

        // Pending Preference Candidates
        if (state.profileSnapshot.candidatePreferences.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.di_pending_candidates),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(state.profileSnapshot.candidatePreferences, key = { it.preferenceId }) { pref ->
                PreferenceItemCard(
                    pref = pref,
                    isCandidate = true,
                    onConfirm = { onConfirmPreference(pref.preferenceId) },
                    onEdit = { onEditPreference(pref) },
                    onDelete = { onDeletePreference(pref.preferenceId) },
                )
            }
        }

        // Learning Activity Timeline
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.di_learning_activity_title),
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
        }

        if (state.learningEvents.isEmpty()) {
            item {
                EmptyStateCard(stringResource(R.string.di_learning_activity_empty))
            }
        } else {
            items(state.learningEvents.take(25), key = { it.eventId }) { event ->
                LearningEventRow(event)
            }
        }
    }
}

@Composable
private fun PreferenceItemCard(
    pref: DeveloperPreferenceEntity,
    isCandidate: Boolean,
    onConfirm: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    IntelligenceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                label = formatEnumLabel(pref.category.name),
                accent = if (isCandidate) OrqenWarningSoft else OrqenSuccessSoft,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = pref.key,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.di_pref_confidence, (pref.confidenceScore * 100).toInt(), pref.evidenceCount),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(text = pref.value, fontSize = 13.sp)
        if (pref.notes.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(text = pref.notes, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isCandidate) {
                OutlinedButton(
                    onClick = onConfirm,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.di_pref_confirm), fontSize = 12.sp)
                }
            }
            TextButton(onClick = onEdit, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.di_pref_edit), fontSize = 12.sp)
            }
            TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                Icon(Icons.Default.Delete, contentDescription = null, tint = OrqenErrorSoft, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.di_pref_delete), fontSize = 12.sp, color = OrqenErrorSoft)
            }
        }
    }
}

@Composable
private fun LearningEventRow(event: LearningEventEntity) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = formatEnumLabel(event.eventType.name),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatTimestamp(event.timestampMs),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(text = event.summary, fontSize = 12.sp)
            if (event.details.isNotBlank()) {
                Text(
                    text = event.details,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ==================== TAB 2: EXPERIENCE MEMORY BROWSER ====================

@Composable
private fun ExperienceMemoryBrowserSection(
    state: DeveloperIntelligenceUiState,
    onSearchChange: (String) -> Unit,
    onCategorySelect: (ExperienceCategory?) -> Unit,
    onStatusSelect: (KnowledgeStatus?) -> Unit,
    onOpenDetail: (ExperienceMemoryEntity) -> Unit,
    onExportJson: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Search & Export Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text(stringResource(R.string.di_search_experiences_hint), fontSize = 12.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onExportJson,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                ) {
                    Icon(Icons.Default.Download, contentDescription = stringResource(R.string.di_exp_export_json), modifier = Modifier.size(18.dp))
                }
            }
        }

        // Category Filter Chips
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.selectedCategory == null,
                    onClick = { onCategorySelect(null) },
                    label = { Text(stringResource(R.string.di_filter_all), fontSize = 12.sp) },
                )
                ExperienceCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = state.selectedCategory == cat,
                        onClick = { onCategorySelect(if (state.selectedCategory == cat) null else cat) },
                        label = { Text(formatEnumLabel(cat.name), fontSize = 12.sp) },
                    )
                }
            }
        }

        // Status Filter Chips
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = state.selectedStatus == null,
                    onClick = { onStatusSelect(null) },
                    label = { Text(stringResource(R.string.di_filter_all), fontSize = 11.sp) },
                )
                KnowledgeStatus.entries.forEach { status ->
                    FilterChip(
                        selected = state.selectedStatus == status,
                        onClick = { onStatusSelect(if (state.selectedStatus == status) null else status) },
                        label = { Text(formatEnumLabel(status.name), fontSize = 11.sp) },
                    )
                }
            }
        }

        val filtered = state.filteredExperiences
        if (filtered.isEmpty()) {
            item { EmptyStateCard(stringResource(R.string.di_exp_empty)) }
        } else {
            items(filtered, key = { it.experienceId }) { exp ->
                ExperienceSummaryCard(exp = exp, onClick = { onOpenDetail(exp) })
            }
        }
    }
}

@Composable
private fun ExperienceSummaryCard(
    exp: ExperienceMemoryEntity,
    onClick: () -> Unit,
) {
    val statusColor = when (exp.status) {
        KnowledgeStatus.APPROVED_CROSS_PROJECT -> OrqenSuccessSoft
        KnowledgeStatus.VERIFIED -> MaterialTheme.colorScheme.primary
        KnowledgeStatus.CANDIDATE -> OrqenWarningSoft
        KnowledgeStatus.REJECTED, KnowledgeStatus.REVOKED -> OrqenErrorSoft
        KnowledgeStatus.SUPERSEDED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(label = formatEnumLabel(exp.category.name), accent = MaterialTheme.colorScheme.secondary)
                StatusPill(label = formatEnumLabel(exp.status.name), accent = statusColor)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${(exp.confidenceScore * 100).toInt()}%",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(text = exp.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = exp.problemDescription,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.di_exp_source_project, exp.sourceProjectId),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.di_exp_reuse_stats, exp.reuseCount, exp.successfulReuseCount, exp.failedReuseCount),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ==================== TAB 3: CROSS-PROJECT APPROVAL QUEUE ====================

@Composable
private fun CrossProjectQueueSection(
    state: DeveloperIntelligenceUiState,
    onApprove: (String) -> Unit,
    onReject: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.di_queue_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    stringResource(R.string.di_queue_subtitle),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.pendingCrossProjectQueue.isEmpty()) {
            item { EmptyStateCard(stringResource(R.string.di_queue_empty)) }
        } else {
            items(state.pendingCrossProjectQueue, key = { it.experienceId }) { exp ->
                IntelligenceCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(label = formatEnumLabel(exp.category.name), accent = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = stringResource(R.string.di_exp_source_project, exp.sourceProjectId),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(text = exp.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (exp.rootCause.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = exp.rootCause, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (exp.solution.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(text = exp.solution, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.di_exp_evidence, exp.verificationEvidenceRefs.count { it.passed }),
                        fontSize = 11.sp,
                        color = OrqenSuccessSoft,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onApprove(exp.experienceId) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.di_action_approve), fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { onReject(exp.experienceId) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, tint = OrqenErrorSoft, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.di_action_reject), fontSize = 12.sp, color = OrqenErrorSoft)
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = stringResource(R.string.di_review_history_title),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        if (state.knowledgeReviews.isEmpty()) {
            item { EmptyStateCard(stringResource(R.string.di_review_history_empty)) }
        } else {
            items(state.knowledgeReviews, key = { it.reviewId }) { review ->
                KnowledgeReviewCard(review)
            }
        }
    }
}

@Composable
private fun KnowledgeReviewCard(review: KnowledgeReviewEntity) {
    val accent = when (review.decision) {
        CrossProjectReviewDecision.APPROVED, CrossProjectReviewDecision.APPROVED_WITH_ADAPTATION -> OrqenSuccessSoft
        CrossProjectReviewDecision.REQUIRES_HUMAN_REVIEW, CrossProjectReviewDecision.INSUFFICIENT_EVIDENCE -> OrqenWarningSoft
        CrossProjectReviewDecision.REJECTED, CrossProjectReviewDecision.INCOMPATIBLE_ENVIRONMENT -> OrqenErrorSoft
    }
    IntelligenceCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(label = formatEnumLabel(review.decision.name), accent = accent)
            Text(
                text = stringResource(R.string.di_compatibility_score, (review.compatibilityScore * 100).toInt()),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(text = formatTimestamp(review.reviewedAtMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${review.sourceProjectId} -> ${review.targetProjectId}",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (review.rationale.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(text = review.rationale, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ==================== TAB 4: AI PERFORMANCE ADVISOR SETTINGS ====================

@Composable
private fun AdaptiveAdvisorSettingsSection(
    state: DeveloperIntelligenceUiState,
    onSelectPreset: (AdaptiveTaskPreset) -> Unit,
    onSetMode: (AdaptiveConfigMode) -> Unit,
    onSetMaxCost: (Double) -> Unit,
    onApplyOrSave: () -> Unit,
    onRollback: (String, String) -> Unit,
) {
    var costDraft by remember(state.maxTaskCostUsd) { mutableStateOf("%.2f".format(Locale.US, state.maxTaskCostUsd)) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            IntelligenceCard {
                Text(stringResource(R.string.di_advisor_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.di_advisor_subtitle),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))

                // Mode selection
                Text(stringResource(R.string.di_advisor_mode), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.adaptiveMode == AdaptiveConfigMode.AUTO,
                        onClick = { onSetMode(AdaptiveConfigMode.AUTO) },
                        label = { Text(stringResource(R.string.di_advisor_mode_auto), fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = state.adaptiveMode == AdaptiveConfigMode.MANUAL,
                        onClick = { onSetMode(AdaptiveConfigMode.MANUAL) },
                        label = { Text(stringResource(R.string.di_advisor_mode_manual), fontSize = 12.sp) },
                    )
                }

                Spacer(Modifier.height(12.dp))

                // Task Preset chips (all 8 presets)
                Text(stringResource(R.string.di_advisor_preset), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AdaptiveTaskPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.selectedPreset == preset,
                            onClick = { onSelectPreset(preset) },
                            label = { Text(formatEnumLabel(preset.name), fontSize = 12.sp) },
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                // Max cost ceiling
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = costDraft,
                        onValueChange = {
                            costDraft = it
                            it.toDoubleOrNull()?.let(onSetMaxCost)
                        },
                        label = { Text(stringResource(R.string.di_advisor_cost_ceiling), fontSize = 12.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Live Recommendation Preview Card
        state.recommendation?.let { rec ->
            item {
                IntelligenceCard {
                    Text(stringResource(R.string.di_advisor_rec_title), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_temp),
                            value = "%.2f".format(Locale.US, rec.recommendedTemperature),
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_tokens),
                            value = rec.recommendedMaxOutputTokens.toString(),
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_agents),
                            value = "${rec.recommendedAgentCount} / ${rec.recommendedParallelism}x",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_verification),
                            value = rec.verificationDepth,
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_context),
                            value = "${rec.recommendedContextBudgetChars / 1000}k",
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = stringResource(R.string.di_advisor_metric_memory),
                            value = rec.recommendedMemoryRetrievalLimit.toString(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (rec.rationale.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        rec.rationale.forEach { reason ->
                            Text(
                                text = "- $reason",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onApplyOrSave,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (state.adaptiveMode == AdaptiveConfigMode.AUTO) {
                                stringResource(R.string.di_advisor_apply)
                            } else {
                                stringResource(R.string.di_advisor_save_preview)
                            },
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // Configuration History & Rollback
        item {
            Text(
                text = stringResource(R.string.di_advisor_history_title),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (state.configHistory.isEmpty()) {
            item { EmptyStateCard(stringResource(R.string.di_advisor_history_empty)) }
        } else {
            items(state.configHistory, key = { it.historyId }) { entry ->
                AdaptiveHistoryCard(
                    entry = entry,
                    onRollback = { onRollback(entry.projectId, entry.historyId) },
                )
            }
        }
    }
}

@Composable
private fun AdaptiveHistoryCard(
    entry: AdaptiveConfigurationHistoryEntity,
    onRollback: () -> Unit,
) {
    val badgeText = when {
        entry.rolledBack -> stringResource(R.string.di_advisor_rolled_back_badge)
        entry.applied -> stringResource(R.string.di_advisor_applied_badge)
        else -> stringResource(R.string.di_advisor_preview_badge)
    }
    val badgeColor = when {
        entry.rolledBack -> OrqenWarningSoft
        entry.applied -> OrqenSuccessSoft
        else -> MaterialTheme.colorScheme.secondary
    }
    IntelligenceCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(label = badgeText, accent = badgeColor)
            Text(
                text = formatEnumLabel(entry.preset.name),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            Text(text = formatTimestamp(entry.timestampMs), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(6.dp))
        Text(text = entry.reason, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (entry.applied && !entry.rolledBack) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRollback,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.Undo, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.di_advisor_rollback), fontSize = 12.sp)
            }
        }
    }
}

// ==================== TAB 5: PRIVACY & DATA CONTROLS ====================

@Composable
private fun PrivacyAndControlsSection(
    state: DeveloperIntelligenceUiState,
    onUpdateGlobalPolicy: (
        learningEnabled: Boolean,
        learningMode: LearningMode,
        crossProjectApprovalMode: CrossProjectApprovalMode,
        allowCrossProjectExport: Boolean,
        allowCrossProjectImport: Boolean,
        maxExperiencesRetained: Int,
        retentionDays: Int,
    ) -> Unit,
    onUpdateProjectPolicy: (String, Boolean, Boolean, Boolean) -> Unit,
    onExportAll: () -> Unit,
    onRequestClearProject: (String) -> Unit,
    onRequestDeleteAll: () -> Unit,
) {
    val policy = state.globalPolicy
    var maxExpDraft by remember(policy.maxExperiencesRetained) { mutableStateOf(policy.maxExperiencesRetained.toString()) }
    var retentionDaysDraft by remember(policy.retentionDays) { mutableStateOf(policy.retentionDays.toString()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Master Learning & Sharing Policy
        item {
            IntelligenceCard {
                Text(stringResource(R.string.di_controls_learning_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))

                PolicySwitchRow(
                    title = stringResource(R.string.di_controls_enable_learning),
                    subtitle = stringResource(R.string.di_controls_enable_learning_desc),
                    checked = policy.learningEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateGlobalPolicy(
                            enabled,
                            policy.learningMode,
                            policy.crossProjectApprovalMode,
                            policy.allowCrossProjectExport,
                            policy.allowCrossProjectImport,
                            policy.maxExperiencesRetained,
                            policy.retentionDays,
                        )
                    },
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                Text(stringResource(R.string.di_controls_learning_mode), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LearningMode.entries.forEach { mode ->
                        FilterChip(
                            selected = policy.learningMode == mode,
                            onClick = {
                                onUpdateGlobalPolicy(
                                    policy.learningEnabled,
                                    mode,
                                    policy.crossProjectApprovalMode,
                                    policy.allowCrossProjectExport,
                                    policy.allowCrossProjectImport,
                                    policy.maxExperiencesRetained,
                                    policy.retentionDays,
                                )
                            },
                            label = { Text(formatEnumLabel(mode.name), fontSize = 12.sp) },
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Text(stringResource(R.string.di_controls_approval_mode), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CrossProjectApprovalMode.entries.forEach { mode ->
                        FilterChip(
                            selected = policy.crossProjectApprovalMode == mode,
                            onClick = {
                                onUpdateGlobalPolicy(
                                    policy.learningEnabled,
                                    policy.learningMode,
                                    mode,
                                    policy.allowCrossProjectExport,
                                    policy.allowCrossProjectImport,
                                    policy.maxExperiencesRetained,
                                    policy.retentionDays,
                                )
                            },
                            label = { Text(formatEnumLabel(mode.name), fontSize = 12.sp) },
                        )
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                PolicySwitchRow(
                    title = stringResource(R.string.di_controls_global_export),
                    subtitle = null,
                    checked = policy.allowCrossProjectExport,
                    onCheckedChange = { allow ->
                        onUpdateGlobalPolicy(
                            policy.learningEnabled,
                            policy.learningMode,
                            policy.crossProjectApprovalMode,
                            allow,
                            policy.allowCrossProjectImport,
                            policy.maxExperiencesRetained,
                            policy.retentionDays,
                        )
                    },
                )
                PolicySwitchRow(
                    title = stringResource(R.string.di_controls_global_import),
                    subtitle = null,
                    checked = policy.allowCrossProjectImport,
                    onCheckedChange = { allow ->
                        onUpdateGlobalPolicy(
                            policy.learningEnabled,
                            policy.learningMode,
                            policy.crossProjectApprovalMode,
                            policy.allowCrossProjectExport,
                            allow,
                            policy.maxExperiencesRetained,
                            policy.retentionDays,
                        )
                    },
                )
            }
        }

        // Memory Retention Settings
        item {
            IntelligenceCard {
                Text(stringResource(R.string.di_controls_retention_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxExpDraft,
                        onValueChange = { maxExpDraft = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.di_controls_max_experiences), fontSize = 11.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = retentionDaysDraft,
                        onValueChange = { retentionDaysDraft = it.filter(Char::isDigit) },
                        label = { Text(stringResource(R.string.di_controls_retention_days), fontSize = 11.sp) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onUpdateGlobalPolicy(
                            policy.learningEnabled,
                            policy.learningMode,
                            policy.crossProjectApprovalMode,
                            policy.allowCrossProjectExport,
                            policy.allowCrossProjectImport,
                            maxExpDraft.toIntOrNull() ?: policy.maxExperiencesRetained,
                            retentionDaysDraft.toIntOrNull() ?: policy.retentionDays,
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.di_controls_save_policy))
                }
            }
        }

        // Per-Project Sharing Policies
        item {
            Text(stringResource(R.string.di_controls_project_policies), fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }

        if (state.availableProjectIds.isEmpty()) {
            item { EmptyStateCard(stringResource(R.string.di_controls_no_projects)) }
        } else {
            items(state.availableProjectIds, key = { it }) { projectId ->
                val projPolicy = state.projectPolicies.firstOrNull { it.projectId == projectId }
                    ?: policy.copy(projectId = projectId)
                IntelligenceCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(projectId, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onRequestClearProject(projectId) }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = OrqenErrorSoft, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.di_controls_clear_project), fontSize = 11.sp, color = OrqenErrorSoft)
                        }
                    }
                    PolicySwitchRow(
                        title = stringResource(R.string.di_controls_enable_learning),
                        subtitle = null,
                        checked = projPolicy.learningEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateProjectPolicy(projectId, enabled, projPolicy.allowCrossProjectExport, projPolicy.allowCrossProjectImport)
                        },
                    )
                    PolicySwitchRow(
                        title = stringResource(R.string.di_controls_global_export),
                        subtitle = null,
                        checked = projPolicy.allowCrossProjectExport,
                        onCheckedChange = { allowExport ->
                            onUpdateProjectPolicy(projectId, projPolicy.learningEnabled, allowExport, projPolicy.allowCrossProjectImport)
                        },
                    )
                    PolicySwitchRow(
                        title = stringResource(R.string.di_controls_global_import),
                        subtitle = null,
                        checked = projPolicy.allowCrossProjectImport,
                        onCheckedChange = { allowImport ->
                            onUpdateProjectPolicy(projectId, projPolicy.learningEnabled, projPolicy.allowCrossProjectExport, allowImport)
                        },
                    )
                }
            }
        }

        // Data Ownership & Cleanup
        item {
            IntelligenceCard {
                Text(stringResource(R.string.di_controls_data_title), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onExportAll,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.di_controls_export_all))
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onRequestDeleteAll,
                    colors = ButtonDefaults.buttonColors(containerColor = OrqenErrorSoft),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.di_controls_delete_all))
                }
            }
        }
    }
}

// ==================== DIALOGS & SHARED COMPONENTS ====================

@Composable
private fun PreferenceEditorDialog(
    existing: DeveloperPreferenceEntity?,
    onDismiss: () -> Unit,
    onSave: (PreferenceCategory, String, String, String) -> Unit,
) {
    var category by remember { mutableStateOf(existing?.category ?: PreferenceCategory.DEVELOPMENT_STYLE) }
    var key by remember { mutableStateOf(existing?.key ?: "") }
    var value by remember { mutableStateOf(existing?.value ?: "") }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existing == null) stringResource(R.string.di_add_preference) else stringResource(R.string.di_edit_preference),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (existing == null) {
                    Text(stringResource(R.string.di_pref_category), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PreferenceCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = category == cat,
                                onClick = { category = cat },
                                label = { Text(formatEnumLabel(cat.name), fontSize = 11.sp) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text(stringResource(R.string.di_pref_key), fontSize = 12.sp) },
                        placeholder = { Text(stringResource(R.string.di_pref_key_hint), fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("${formatEnumLabel(existing.category.name)} · ${existing.key}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(stringResource(R.string.di_pref_value), fontSize = 12.sp) },
                    placeholder = { Text(stringResource(R.string.di_pref_value_hint), fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text(stringResource(R.string.di_pref_notes), fontSize = 12.sp) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(category, key, value, notes) },
                enabled = value.isNotBlank() && (existing != null || key.isNotBlank()),
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.di_close))
            }
        },
    )
}

@Composable
private fun ExperienceDetailDialog(
    experience: ExperienceMemoryEntity,
    onDismiss: () -> Unit,
    onRevoke: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(experience.title, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusPill(label = formatEnumLabel(experience.category.name), accent = MaterialTheme.colorScheme.secondary)
                    StatusPill(label = formatEnumLabel(experience.status.name), accent = MaterialTheme.colorScheme.primary)
                }
                DetailBlock(stringResource(R.string.di_exp_problem), experience.problemDescription)
                if (experience.errorSymptoms.isNotBlank()) {
                    DetailBlock(stringResource(R.string.di_exp_symptoms), experience.errorSymptoms)
                }
                if (experience.rootCause.isNotBlank()) {
                    DetailBlock(stringResource(R.string.di_exp_root_cause), experience.rootCause)
                }
                if (experience.solution.isNotBlank()) {
                    DetailBlock(stringResource(R.string.di_exp_solution), experience.solution)
                }
                if (experience.failedAttemptDetails.isNotBlank()) {
                    DetailBlock(stringResource(R.string.di_exp_failed_attempt), experience.failedAttemptDetails)
                }
                if (experience.verificationEvidenceRefs.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.di_exp_evidence, experience.verificationEvidenceRefs.size),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                    )
                    experience.verificationEvidenceRefs.forEach { ev ->
                        Text(
                            text = "[${ev.evidenceType}] ${if (ev.passed) "PASS" else "FAIL"}: ${ev.summary}",
                            fontSize = 11.sp,
                            color = if (ev.passed) OrqenSuccessSoft else OrqenErrorSoft,
                        )
                    }
                }
                if (experience.incompatibleEnvironments.isNotEmpty()) {
                    DetailBlock(
                        stringResource(R.string.di_exp_incompatible_envs),
                        experience.incompatibleEnvironments.joinToString("\n"),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onRevoke) {
                    Icon(Icons.Default.Block, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.di_exp_revoke))
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = null, tint = OrqenErrorSoft, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.di_pref_delete), color = OrqenErrorSoft)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.di_close))
            }
        },
    )
}

@Composable
private fun DetailBlock(label: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = label, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text(text = body, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun IntelligenceCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            content()
        }
    }
}

@Composable
private fun EmptyStateCard(message: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = value, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(text = label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StatusPill(label: String, accent: Color) {
    Box(
        modifier = Modifier
            .background(accent.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(text = label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = accent, maxLines = 1)
    }
}

@Composable
private fun PolicySwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatEnumLabel(raw: String): String = raw
    .lowercase(Locale.US)
    .split('_')
    .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase(Locale.US) } }

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return "-"
    return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ms))
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "%.1f MB".format(Locale.US, bytes / 1_048_576.0)
    bytes >= 1_024L -> "%.1f KB".format(Locale.US, bytes / 1_024.0)
    else -> "$bytes B"
}
