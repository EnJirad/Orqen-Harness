package com.jarves.mh.multiagent.ui.office

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsOff
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HomeWork
import androidx.compose.material.icons.filled.MeetingRoom
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.multiagent.model.AgentSlot
import com.jarves.mh.multiagent.office.ExecutiveReport
import com.jarves.mh.multiagent.office.OfficeCameraMode
import com.jarves.mh.multiagent.office.OfficeCharacter
import com.jarves.mh.multiagent.office.OfficeEvent
import com.jarves.mh.multiagent.office.OfficeInteraction
import com.jarves.mh.multiagent.office.OfficeRoom
import com.jarves.mh.multiagent.office.OfficeRoomType
import com.jarves.mh.multiagent.office.OfficeWorldSnapshot
import com.jarves.mh.multiagent.supervisor.SupervisorUiSnapshot
import com.jarves.mh.multiagent.tasks.TeamTask
import com.jarves.mh.multiagent.ui.OrqenStatusBadge
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Top HUD bar with 2D/3D camera mode switch, zoom/reset controls, Executive Reports trigger,
 * active camera-follow pill, and runtime disconnect alert.
 */
@Composable
fun OfficeTopControlBar(
    snapshot: OfficeWorldSnapshot,
    cameraMode: OfficeCameraMode,
    unacknowledgedReportCount: Int,
    followedAgentName: String?,
    onSwitchCameraMode: (OfficeCameraMode) -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onResetCamera: () -> Unit,
    onOpenReports: () -> Unit,
    onStopFollowing: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 2D / 3D Mode Switcher
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, OfficePixelArtPalette.HudBorder),
            ) {
                Row(
                    modifier = Modifier.padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    CameraModeChip(
                        label = stringResource(R.string.office_camera_2d),
                        icon = Icons.Default.GridView,
                        selected = cameraMode == OfficeCameraMode.ISOMETRIC_2D,
                        onClick = { onSwitchCameraMode(OfficeCameraMode.ISOMETRIC_2D) },
                    )
                    CameraModeChip(
                        label = stringResource(R.string.office_camera_3d),
                        icon = Icons.Default.ViewInAr,
                        selected = cameraMode == OfficeCameraMode.INTERACTIVE_3D,
                        onClick = { onSwitchCameraMode(OfficeCameraMode.INTERACTIVE_3D) },
                    )
                }
            }

            // Camera Zoom / Reset / Executive Reports
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OfficeHudIconButton(
                    icon = Icons.Default.Remove,
                    contentDescription = stringResource(R.string.office_camera_zoom_out),
                    onClick = onZoomOut,
                )
                OfficeHudIconButton(
                    icon = Icons.Default.Add,
                    contentDescription = stringResource(R.string.office_camera_zoom_in),
                    onClick = onZoomIn,
                )
                OfficeHudIconButton(
                    icon = Icons.Default.CenterFocusStrong,
                    contentDescription = stringResource(R.string.office_camera_reset),
                    onClick = onResetCamera,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.92f),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (unacknowledgedReportCount > 0) {
                            Color(0xFFF59E0B)
                        } else {
                            OfficePixelArtPalette.HudBorder
                        },
                    ),
                    modifier = Modifier
                        .size(36.dp)
                        .clickable(onClick = onOpenReports),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (unacknowledgedReportCount > 0) {
                            BadgedBox(
                                badge = {
                                    Badge(
                                        containerColor = Color(0xFFF59E0B),
                                        contentColor = Color(0xFF1F1A17),
                                    ) {
                                        Text(
                                            text = unacknowledgedReportCount.coerceAtMost(99).toString(),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.NotificationsActive,
                                    contentDescription = stringResource(R.string.office_reports_title),
                                    tint = Color(0xFFFBBF24),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.NotificationsNone,
                                contentDescription = stringResource(R.string.office_reports_title),
                                tint = OfficePixelArtPalette.HudTextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        // Camera hint + active follow / disconnect status pills
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.78f),
                border = BorderStroke(0.75.dp, OfficePixelArtPalette.HudBorder.copy(alpha = 0.7f)),
            ) {
                Text(
                    text = if (cameraMode == OfficeCameraMode.ISOMETRIC_2D) {
                        stringResource(R.string.office_hint_2d)
                    } else {
                        stringResource(R.string.office_hint_3d)
                    },
                    color = OfficePixelArtPalette.HudTextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            if (followedAgentName != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF0C4A6E).copy(alpha = 0.9f),
                    border = BorderStroke(0.9.dp, Color(0xFF38BDF8)),
                    modifier = Modifier.clickable(onClick = onStopFollowing),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.GpsOff,
                            contentDescription = stringResource(R.string.office_stop_following),
                            tint = Color(0xFFBAE6FD),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = stringResource(R.string.office_following_fmt, followedAgentName),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (!snapshot.isRuntimeConnected) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF451A1A).copy(alpha = 0.92f),
                border = BorderStroke(1.dp, Color(0xFFF87171)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudOff,
                        contentDescription = null,
                        tint = Color(0xFFFCA5A5),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.office_disconnected_banner),
                        color = Color(0xFFFEE2E2),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraModeChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) Color(0xFFD97706) else Color.Transparent,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color(0xFF1F1A17) else OfficePixelArtPalette.HudTextSecondary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                color = if (selected) Color(0xFF1F1A17) else OfficePixelArtPalette.HudTextPrimary,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OfficeHudIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, OfficePixelArtPalette.HudBorder),
        modifier = Modifier
            .size(36.dp)
            .clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = OfficePixelArtPalette.HudTextPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * Horizontal bottom room navigator bar showing real occupancy per room.
 */
@Composable
fun OfficeRoomNavigatorBar(
    rooms: List<OfficeRoom>,
    characters: List<OfficeCharacter>,
    selectedRoomId: String?,
    onSelectRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(rooms, key = { it.id }) { room ->
            val selected = room.id == selectedRoomId
            val accent = Color(room.accentColorArgb)
            val count = characters.count { it.currentRoomId == room.id }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = OfficePixelArtPalette.HudSurface.copy(alpha = if (selected) 0.96f else 0.85f),
                border = BorderStroke(
                    width = if (selected) 1.3.dp else 0.8.dp,
                    color = if (selected) accent else OfficePixelArtPalette.HudBorder,
                ),
                modifier = Modifier.clickable { onSelectRoom(room.id) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent),
                    )
                    Text(
                        text = room.name,
                        color = OfficePixelArtPalette.HudTextPrimary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                    )
                    if (count > 0) {
                        Surface(
                            shape = CircleShape,
                            color = accent.copy(alpha = 0.22f),
                        ) {
                            Text(
                                text = count.toString(),
                                color = accent,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive Agent Detail Sheet displaying real synchronized runtime details,
 * strictly non-fabricated progress (only when non-null), recent events, and full actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfficeAgentDetailPanel(
    character: OfficeCharacter,
    rooms: List<OfficeRoom>,
    activeInteraction: OfficeInteraction?,
    recentEvents: List<OfficeEvent>,
    isFollowing: Boolean,
    onClose: () -> Unit,
    onOpenChat: () -> Unit,
    onOpenTaskDetails: () -> Unit,
    onOpenProfile: (AgentSlot) -> Unit,
    onFocusCamera: () -> Unit,
    onToggleFollow: () -> Unit,
    onReturnToDesk: () -> Unit,
    onAssignRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showRoomPicker by remember(character.agentId) { mutableStateOf(false) }
    val statusColor = OfficePixelArtPalette.statusColor(character.status)
    val roomName = rooms.firstOrNull { it.id == character.currentRoomId }?.name
        ?: character.currentRoomId.orEmpty().ifBlank { "Corridor" }
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.97f),
        border = BorderStroke(1.2.dp, statusColor.copy(alpha = 0.7f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .heightIn(max = 390.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header with 2D Pixel-Art Portrait
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PixelArtAgentPortrait(
                    appearance = character.appearance,
                    status = character.status,
                    sizeDp = 44.dp,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = character.displayName,
                        color = OfficePixelArtPalette.HudTextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = character.roleTitle,
                        color = statusColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OrqenStatusBadge(
                    label = OfficePixelArtPalette.statusLabel(character.status),
                    color = statusColor,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = OfficePixelArtPalette.HudTextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Room, Desk & Activity facts
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OfficeKeyValue(
                    label = stringResource(R.string.office_label_room),
                    value = roomName,
                    modifier = Modifier.weight(1f),
                )
                OfficeKeyValue(
                    label = stringResource(R.string.office_label_desk),
                    value = character.assignedDeskId ?: "-",
                    modifier = Modifier.weight(1f),
                )
            }

            OfficeKeyValue(
                label = stringResource(R.string.office_label_activity),
                value = buildString {
                    append(character.currentActivity.ifBlank { OfficePixelArtPalette.statusLabel(character.status) })
                    append(" · ")
                    append(OfficePixelArtPalette.animationLabel(character.animationState))
                },
            )

            OfficeKeyValue(
                label = stringResource(R.string.office_label_task),
                value = character.currentTask.ifBlank { stringResource(R.string.office_no_active_task) },
            )

            // Real task progress ONLY when provided by runtime
            val realProgress = character.taskProgress
            if (realProgress != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.office_label_progress),
                            color = OfficePixelArtPalette.HudTextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${(realProgress * 100f).roundToInt()}%",
                            color = statusColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { realProgress },
                        color = statusColor,
                        trackColor = OfficePixelArtPalette.HudSurfaceAlt,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                }
            }

            if (activeInteraction != null) {
                OfficeKeyValue(
                    label = stringResource(R.string.office_label_interaction),
                    value = "${activeInteraction.type.name.replace('_', ' ')}: ${activeInteraction.message}",
                )
            }

            if (recentEvents.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.office_label_recent_events),
                        color = OfficePixelArtPalette.HudTextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    recentEvents.take(4).forEach { ev ->
                        Text(
                            text = "${timeFmt.format(Date(ev.timestampMs))} · ${ev.summary}",
                            color = OfficePixelArtPalette.HudTextPrimary,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HorizontalDivider(color = OfficePixelArtPalette.HudBorder.copy(alpha = 0.6f))

            // Interactive Actions
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OfficeActionChip(
                    label = stringResource(R.string.office_action_chat),
                    icon = Icons.Default.Forum,
                    onClick = onOpenChat,
                )
                OfficeActionChip(
                    label = stringResource(R.string.office_action_tasks),
                    icon = Icons.Default.Assignment,
                    onClick = onOpenTaskDetails,
                )
                character.agentSlot?.let { slot ->
                    OfficeActionChip(
                        label = stringResource(R.string.office_action_profile),
                        icon = Icons.Default.Tune,
                        onClick = { onOpenProfile(slot) },
                    )
                }
                OfficeActionChip(
                    label = stringResource(R.string.office_action_focus),
                    icon = Icons.Default.MyLocation,
                    onClick = onFocusCamera,
                )
                OfficeActionChip(
                    label = if (isFollowing) {
                        stringResource(R.string.office_stop_following)
                    } else {
                        stringResource(R.string.office_action_follow)
                    },
                    icon = if (isFollowing) Icons.Default.GpsOff else Icons.Default.GpsFixed,
                    highlighted = isFollowing,
                    onClick = onToggleFollow,
                )
                OfficeActionChip(
                    label = stringResource(R.string.office_action_return_desk),
                    icon = Icons.Default.HomeWork,
                    onClick = onReturnToDesk,
                )
                OfficeActionChip(
                    label = stringResource(R.string.office_action_move_room),
                    icon = Icons.Default.MeetingRoom,
                    highlighted = showRoomPicker,
                    onClick = { showRoomPicker = !showRoomPicker },
                )
            }

            AnimatedVisibility(visible = showRoomPicker) {
                val assignableRooms = remember(rooms) {
                    rooms.filter { it.maxWorkstations > 0 && it.type != OfficeRoomType.EXECUTIVE_OFFICE }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    assignableRooms.forEach { room ->
                        FilterChip(
                            selected = room.id == character.currentRoomId,
                            onClick = {
                                showRoomPicker = false
                                onAssignRoom(room.id)
                            },
                            label = { Text(room.name, fontSize = 11.sp) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfficeKeyValue(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            color = OfficePixelArtPalette.HudTextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            color = OfficePixelArtPalette.HudTextPrimary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OfficeActionChip(
    label: String,
    icon: ImageVector,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) Color(0xFFF59E0B) else OfficePixelArtPalette.HudBorder,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (highlighted) Color(0xFFD97706).copy(alpha = 0.22f) else OfficePixelArtPalette.HudSurfaceAlt,
            contentColor = OfficePixelArtPalette.HudTextPrimary,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (highlighted) Color(0xFFFBBF24) else OfficePixelArtPalette.HudTextPrimary,
        )
        Spacer(Modifier.width(5.dp))
        Text(text = label, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * Dialog displaying real assigned TeamTasks for the selected Agent.
 */
@Composable
fun OfficeTaskDetailsDialog(
    character: OfficeCharacter,
    tasks: List<TeamTask>,
    activeSnapshot: SupervisorUiSnapshot?,
    onDismiss: () -> Unit,
) {
    val agentTasks = remember(character.agentSlot, tasks) {
        character.agentSlot?.let { slot -> tasks.filter { it.assignedSlot == slot } }.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.office_task_dialog_title_fmt, character.displayName),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 340.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (activeSnapshot != null && activeSnapshot.activeAgentId == character.agentId) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = activeSnapshot.activeStepTitle ?: activeSnapshot.statusDetail,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.5.sp,
                            )
                            if (activeSnapshot.totalSteps > 0) {
                                Text(
                                    text = "${activeSnapshot.completedSteps}/${activeSnapshot.totalSteps} steps",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (agentTasks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.office_task_dialog_empty),
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    agentTasks.forEach { task ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = task.title,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    OrqenStatusBadge(
                                        label = task.status.name,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                if (task.description.isNotBlank()) {
                                    Text(
                                        text = task.description,
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (task.filesInvolved.isNotEmpty()) {
                                    Text(
                                        text = task.filesInvolved.joinToString(", "),
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

/**
 * Executive Office Reports dialog where the Owner inspects and acknowledges real Agent reports.
 */
@Composable
fun OfficeExecutiveReportsDialog(
    reports: List<ExecutiveReport>,
    onAcknowledge: (String) -> Unit,
    onFocusAgent: (String) -> Unit,
    onOpenChat: () -> Unit,
    onDismiss: () -> Unit,
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.office_reports_title),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
        },
        text = {
            if (reports.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsNone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                    Text(
                        text = stringResource(R.string.office_reports_empty_title),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = stringResource(R.string.office_reports_empty_desc),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(reports, key = { it.id }) { report ->
                        val badgeColor = OfficePixelArtPalette.reportTypeBadgeColor(report.type)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (report.isAcknowledged) 0.7.dp else 1.2.dp,
                                color = if (report.isAcknowledged) {
                                    MaterialTheme.colorScheme.outlineVariant
                                } else {
                                    badgeColor.copy(alpha = 0.75f)
                                },
                            ),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = OfficePixelArtPalette.reportTypeIcon(report.type),
                                        contentDescription = null,
                                        tint = badgeColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "${report.agentName} · ${OfficePixelArtPalette.reportTypeLabel(report.type)}",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = timeFmt.format(Date(report.createdAtMs)),
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = report.summary,
                                    fontSize = 12.sp,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (!report.isAcknowledged) {
                                        Button(
                                            onClick = { onAcknowledge(report.id) },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            shape = RoundedCornerShape(8.dp),
                                        ) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.office_report_acknowledge), fontSize = 11.sp)
                                        }
                                    } else {
                                        OrqenStatusBadge(
                                            label = stringResource(R.string.office_report_acknowledged),
                                            color = Color(0xFF22C55E),
                                        )
                                    }
                                    TextButton(onClick = {
                                        onDismiss()
                                        onFocusAgent(report.agentId)
                                    }) {
                                        Text(stringResource(R.string.office_action_focus), fontSize = 11.sp)
                                    }
                                    TextButton(onClick = {
                                        onDismiss()
                                        onOpenChat()
                                    }) {
                                        Text(stringResource(R.string.office_action_chat), fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}

/**
 * Non-blocking helper banner shown when zero real AI Agents are registered.
 */
@Composable
fun OfficeEmptyAgentsOverlay(
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = OfficePixelArtPalette.HudSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, OfficePixelArtPalette.HudBorder),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Apartment,
                contentDescription = null,
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(22.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.office_empty_agents_title),
                    color = OfficePixelArtPalette.HudTextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                )
                Text(
                    text = stringResource(R.string.office_empty_agents_desc),
                    color = OfficePixelArtPalette.HudTextSecondary,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/**
 * Animated wrapper for the bottom Agent detail panel.
 */
@Composable
fun AnimatedOfficeAgentDetailContainer(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically { it / 2 } + fadeIn(),
        exit = slideOutVertically { it / 2 } + fadeOut(),
        modifier = modifier,
    ) {
        content()
    }
}
