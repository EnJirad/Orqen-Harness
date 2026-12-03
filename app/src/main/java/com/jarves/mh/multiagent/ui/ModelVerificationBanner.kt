package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState

/**
 * Full-width status banner displayed inside [AgentDetailScreen] during and after an instant
 * model-switch verification or manual model re-test (Checking -> Model Connected / Unusable).
 */
@Composable
fun ModelVerificationStatusBanner(
    state: ModelVerificationState,
    modifier: Modifier = Modifier,
    onRetestModel: (() -> Unit)? = null,
) {
    if (state.phase == ModelVerificationPhase.IDLE) return

    val accentColor = when (state.phase) {
        ModelVerificationPhase.CHECKING -> OrqenSemanticColors.TestingAmber
        ModelVerificationPhase.READY -> OrqenSemanticColors.ConnectedGreen
        ModelVerificationPhase.UNUSABLE -> OrqenSemanticColors.AlertRed
        ModelVerificationPhase.IDLE -> return
    }
    val headline = when (state.phase) {
        ModelVerificationPhase.CHECKING -> stringResource(R.string.model_verify_checking_label)
        ModelVerificationPhase.READY -> stringResource(R.string.model_verify_ready_label)
        ModelVerificationPhase.UNUSABLE -> stringResource(R.string.model_verify_unusable_label)
        ModelVerificationPhase.IDLE -> ""
    }
    val detailText = remember(state.phase, state.modelId, state.message) {
        val safeMsg = UiDisplaySafety.sanitizeForDisplay(state.message).trim()
        val safeModel = UiDisplaySafety.sanitizeForDisplay(state.modelId).trim()
        when {
            safeMsg.isNotBlank() -> safeMsg
            safeModel.isNotBlank() -> safeModel
            else -> ""
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = accentColor.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (state.phase) {
                ModelVerificationPhase.CHECKING -> CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = accentColor,
                )
                ModelVerificationPhase.READY -> Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = headline,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
                ModelVerificationPhase.UNUSABLE -> Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = headline,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
                ModelVerificationPhase.IDLE -> Unit
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = headline,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detailText.isNotBlank()) {
                    Text(
                        text = detailText,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.phase == ModelVerificationPhase.UNUSABLE && onRetestModel != null) {
                FilledTonalButton(
                    onClick = onRetestModel,
                    shape = OrqenShapes.IconSmall,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = accentColor.copy(alpha = 0.16f),
                        contentColor = accentColor,
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.model_retest_btn),
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.model_retest_btn),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Compact pill rendered on [AgentCard], [AgentLiveLogCard], and [ManagerWorkspaceScreen] whenever a
 * model-switch or re-test probe is active or recently completed for that agent slot.
 */
@Composable
fun ModelVerificationStatusChip(
    state: ModelVerificationState,
    modifier: Modifier = Modifier,
    onRetestModel: (() -> Unit)? = null,
) {
    if (state.phase == ModelVerificationPhase.IDLE) return

    val accentColor = when (state.phase) {
        ModelVerificationPhase.CHECKING -> OrqenSemanticColors.TestingAmber
        ModelVerificationPhase.READY -> OrqenSemanticColors.ConnectedGreen
        ModelVerificationPhase.UNUSABLE -> OrqenSemanticColors.AlertRed
        ModelVerificationPhase.IDLE -> return
    }
    val connectedBadgeLabel = stringResource(R.string.model_connected_green_badge)
    val label = remember(state, connectedBadgeLabel) {
        if (state.phase == ModelVerificationPhase.READY) {
            val safeModel = UiDisplaySafety.sanitizeForDisplay(state.modelId).trim()
            if (safeModel.isNotBlank()) "$connectedBadgeLabel · $safeModel" else connectedBadgeLabel
        } else {
            UiDisplaySafety.formatModelVerificationBadgeLabel(state)
        }
    }
    if (label.isBlank()) return

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = accentColor.copy(alpha = 0.12f),
        border = BorderStroke(0.8.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (state.phase) {
                ModelVerificationPhase.CHECKING -> CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.8.dp,
                    color = accentColor,
                )
                ModelVerificationPhase.READY -> Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = label,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp),
                )
                ModelVerificationPhase.UNUSABLE -> Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = label,
                    tint = accentColor,
                    modifier = Modifier.size(14.dp),
                )
                ModelVerificationPhase.IDLE -> Unit
            }
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = accentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (state.phase == ModelVerificationPhase.UNUSABLE && onRetestModel != null) {
                Surface(
                    shape = OrqenShapes.IconTiny,
                    color = accentColor.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .clip(OrqenShapes.IconTiny)
                        .clickable(role = Role.Button, onClick = onRetestModel),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.model_retest_btn),
                            tint = accentColor,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = stringResource(R.string.model_retest_btn),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable emoji-free action button for testing and immediately reconnecting a model when an
 * error, timeout, pause, or disconnection occurs.
 */
@Composable
fun ModelRetestActionButton(
    isTesting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val accent = if (isTesting) OrqenSemanticColors.TestingAmber else OrqenSemanticColors.ConnectedGreen
    val label = stringResource(if (isTesting) R.string.model_testing_short else R.string.model_test_btn)
    Surface(
        shape = OrqenShapes.IconSmall,
        color = accent.copy(alpha = 0.13f),
        border = BorderStroke(0.85.dp, accent.copy(alpha = 0.5f)),
        modifier = modifier
            .heightIn(min = if (compact) 26.dp else 32.dp)
            .clip(OrqenShapes.IconSmall)
            .clickable(enabled = !isTesting, role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 8.dp else 10.dp,
                vertical = if (compact) 4.dp else 6.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (isTesting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(if (compact) 11.dp else 13.dp),
                    strokeWidth = 1.8.dp,
                    color = accent,
                )
            } else {
                Icon(
                    imageVector = Icons.Default.NetworkCheck,
                    contentDescription = label,
                    tint = accent,
                    modifier = Modifier.size(if (compact) 13.dp else 15.dp),
                )
            }
            Text(
                text = label,
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
