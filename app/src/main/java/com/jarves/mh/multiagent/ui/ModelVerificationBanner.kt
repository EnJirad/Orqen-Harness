package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.multiagent.model.ModelVerificationPhase
import com.jarves.mh.multiagent.model.ModelVerificationState

/**
 * Full-width status banner displayed inside [AgentDetailScreen] during and after an instant
 * model-switch verification (Checking -> Ready & Resumed / Unusable).
 */
@Composable
fun ModelVerificationStatusBanner(
    state: ModelVerificationState,
    modifier: Modifier = Modifier,
) {
    if (state.phase == ModelVerificationPhase.IDLE) return

    val accentColor = when (state.phase) {
        ModelVerificationPhase.CHECKING -> OrqenSemanticColors.Warning
        ModelVerificationPhase.READY -> OrqenSemanticColors.Success
        ModelVerificationPhase.UNUSABLE -> OrqenSemanticColors.Error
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
        }
    }
}

/**
 * Compact pill rendered on [AgentCard] and [AgentLiveLogCard] whenever a model-switch probe is
 * active or recently completed for that agent slot.
 */
@Composable
fun ModelVerificationStatusChip(
    state: ModelVerificationState,
    modifier: Modifier = Modifier,
) {
    if (state.phase == ModelVerificationPhase.IDLE) return

    val accentColor = when (state.phase) {
        ModelVerificationPhase.CHECKING -> OrqenSemanticColors.Warning
        ModelVerificationPhase.READY -> OrqenSemanticColors.Success
        ModelVerificationPhase.UNUSABLE -> OrqenSemanticColors.Error
        ModelVerificationPhase.IDLE -> return
    }
    val label = remember(state) { UiDisplaySafety.formatModelVerificationBadgeLabel(state) }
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
            )
        }
    }
}
