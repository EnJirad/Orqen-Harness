package com.jarves.mh.multiagent.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.multiagent.engine.ApkDeliveryManager
import java.util.Locale

/**
 * Lifecycle phase of the post-push GitHub Actions CI & browser-based APK artifact delivery flow.
 * No in-app ZIP download progress or local APK installation phase exists.
 */
enum class ApkDeliveryPhase {
    IDLE,
    WAITING_FOR_BUILD,
    BUILDING,
    RESOLVING_ARTIFACT,
    ARTIFACT_READY,
    FAILED,
}

/**
 * Presentation model for rendering GitHub Actions CI build status and the token-free
 * GitHub Artifact browser download link in chat.
 */
data class ApkDeliveryUiState(
    val phase: ApkDeliveryPhase = ApkDeliveryPhase.IDLE,
    val repoSlug: String? = null,
    val workflowName: String = "android-build",
    val artifactName: String = "orqen-online-debug-apk",
    val artifactId: Long? = null,
    val runId: String? = null,
    val commitSha: String? = null,
    val artifactDownloadUrl: String? = null,
    val workflowRunUrl: String? = null,
    val fileSizeBytes: Long = 0L,
    val requiresBrowserLoginNote: Boolean = true,
    val statusDetail: String? = null,
    val errorMessage: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Emoji-free Thai/English phase title for the APK delivery status card.
 */
fun formatApkDeliveryPhaseTitle(
    phase: ApkDeliveryPhase,
    locale: Locale = Locale.getDefault(),
): String {
    val isThai = locale.language.equals("th", ignoreCase = true)
    return if (isThai) {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "พร้อมตรวจสอบการบิ้ว APK"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "กำลังรอ GitHub Actions เริ่มบิ้ว APK"
            ApkDeliveryPhase.BUILDING -> "กำลังบิ้ว APK บน GitHub Actions"
            ApkDeliveryPhase.RESOLVING_ARTIFACT -> "กำลังตรวจสอบลิงก์ APK Artifact"
            ApkDeliveryPhase.ARTIFACT_READY -> "ลิงก์ดาวน์โหลด APK พร้อมแล้ว"
            ApkDeliveryPhase.FAILED -> "บิ้วหรือตรวจสอบ APK Artifact ไม่สำเร็จ"
        }
    } else {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "Ready for APK build"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "Waiting for GitHub Actions APK build"
            ApkDeliveryPhase.BUILDING -> "Building APK on GitHub Actions"
            ApkDeliveryPhase.RESOLVING_ARTIFACT -> "Resolving GitHub Artifact link"
            ApkDeliveryPhase.ARTIFACT_READY -> "APK download page ready"
            ApkDeliveryPhase.FAILED -> "APK build or artifact lookup failed"
        }
    }
}

fun formatApkDeliveryStatusBadge(
    phase: ApkDeliveryPhase,
    locale: Locale = Locale.getDefault(),
): String {
    val isThai = locale.language.equals("th", ignoreCase = true)
    return if (isThai) {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "พร้อม"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "รอบิ้ว"
            ApkDeliveryPhase.BUILDING -> "กำลังบิ้ว"
            ApkDeliveryPhase.RESOLVING_ARTIFACT -> "กำลังตรวจลิงก์"
            ApkDeliveryPhase.ARTIFACT_READY -> "พร้อมดาวน์โหลด"
            ApkDeliveryPhase.FAILED -> "ล้มเหลว"
        }
    } else {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "Idle"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "Queued"
            ApkDeliveryPhase.BUILDING -> "Building"
            ApkDeliveryPhase.RESOLVING_ARTIFACT -> "Resolving"
            ApkDeliveryPhase.ARTIFACT_READY -> "Ready"
            ApkDeliveryPhase.FAILED -> "Failed"
        }
    }
}

fun formatApkFileSizeMb(bytes: Long): String {
    if (bytes <= 0L) return "APK"
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

const val APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH = "เปิดหน้าดาวน์โหลด APK"
const val APK_DOWNLOAD_PAGE_BUTTON_LABEL_EN = "Open APK download page"

private val SAFE_GITHUB_ARTIFACT_URL_REGEX = Regex(
    """https://github\.com/[A-Za-z0-9._-]+/[A-Za-z0-9._-]+/actions/runs/\d+(?:/artifacts/\d+|#artifacts)""",
)

/**
 * Pure presentation contract describing which actions [ApkDeliveryStatusCard] renders.
 * Enforces the product invariants deterministically:
 * - Never shows an in-app APK install button.
 * - Never shows an in-app ZIP/APK download progress bar.
 * - Fails closed on unsafe or token-leaking URLs.
 */
data class ApkDeliveryCardActionModel(
    val showOpenArtifactButton: Boolean,
    val primaryButtonLabel: String?,
    val primaryTargetUrl: String?,
    val showInstallApkButton: Boolean = false,
    val showDownloadProgress: Boolean = false,
    val showRetryButton: Boolean = false,
    val showOpenActionsButton: Boolean = false,
    val actionsRunUrl: String? = null,
)

fun resolveApkDeliveryCardActions(
    state: ApkDeliveryUiState,
    hasRetryHandler: Boolean = false,
    secretTokenForRedactionCheck: String? = null,
): ApkDeliveryCardActionModel {
    val safeArtifactUrl = state.artifactDownloadUrl
        ?.takeIf { ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it, secretTokenForRedactionCheck) }
    val safeRunUrl = state.workflowRunUrl
        ?.takeIf { ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it, secretTokenForRedactionCheck) }

    return when (state.phase) {
        ApkDeliveryPhase.ARTIFACT_READY -> ApkDeliveryCardActionModel(
            showOpenArtifactButton = safeArtifactUrl != null,
            primaryButtonLabel = if (safeArtifactUrl != null) APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH else null,
            primaryTargetUrl = safeArtifactUrl,
            showInstallApkButton = false,
            showDownloadProgress = false,
            showRetryButton = false,
            showOpenActionsButton = false,
            actionsRunUrl = safeRunUrl,
        )
        ApkDeliveryPhase.FAILED -> ApkDeliveryCardActionModel(
            showOpenArtifactButton = false,
            primaryButtonLabel = null,
            primaryTargetUrl = null,
            showInstallApkButton = false,
            showDownloadProgress = false,
            showRetryButton = hasRetryHandler,
            showOpenActionsButton = safeRunUrl != null,
            actionsRunUrl = safeRunUrl,
        )
        ApkDeliveryPhase.IDLE,
        ApkDeliveryPhase.WAITING_FOR_BUILD,
        ApkDeliveryPhase.BUILDING,
        ApkDeliveryPhase.RESOLVING_ARTIFACT,
        -> ApkDeliveryCardActionModel(
            showOpenArtifactButton = false,
            primaryButtonLabel = null,
            primaryTargetUrl = null,
            showInstallApkButton = false,
            showDownloadProgress = false,
            showRetryButton = false,
            showOpenActionsButton = false,
            actionsRunUrl = safeRunUrl,
        )
    }
}

/**
 * Extracts a validated, token-free GitHub Actions Artifact browser URL from chat message text.
 * Rejects API download endpoints, non-GitHub hosts, or URLs containing embedded credentials.
 */
fun extractSafeGitHubArtifactUrl(
    text: String?,
    secretTokenForRedactionCheck: String? = null,
): String? {
    if (text.isNullOrBlank()) return null
    val match = SAFE_GITHUB_ARTIFACT_URL_REGEX.find(text) ?: return null
    val candidate = match.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
    return candidate.takeIf { ApkDeliveryManager.isSafeTokenFreeGitHubUrl(it, secretTokenForRedactionCheck) }
}

/**
 * Opens a validated, token-free GitHub Artifact page in the device's external browser so GitHub
 * handles authentication/login natively without exposing any token in the URL.
 */
fun openGitHubArtifactInBrowser(
    context: Context,
    url: String,
    secretTokenForRedactionCheck: String? = null,
): Boolean {
    if (!ApkDeliveryManager.isSafeTokenFreeGitHubUrl(url, secretTokenForRedactionCheck)) return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}

/**
 * Interactive chat card showing post-push GitHub Actions CI build status and a single
 * "เปิดหน้าดาวน์โหลด APK" browser CTA once a Commit-SHA-matched Artifact link is ready.
 *
 * Intentionally displays NO in-app APK install button and NO in-app download progress bar.
 */
@Composable
fun ApkDeliveryStatusCard(
    state: ApkDeliveryUiState,
    onOpenArtifactUrl: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (state.phase == ApkDeliveryPhase.IDLE) return

    val uriHandler = LocalUriHandler.current
    val actions = resolveApkDeliveryCardActions(state = state, hasRetryHandler = onRetry != null)
    val accentColor: Color
    val leadingIcon: ImageVector
    when (state.phase) {
        ApkDeliveryPhase.WAITING_FOR_BUILD -> {
            accentColor = OrqenSemanticColors.Warning
            leadingIcon = Icons.Default.HourglassTop
        }
        ApkDeliveryPhase.BUILDING -> {
            accentColor = MaterialTheme.colorScheme.primary
            leadingIcon = Icons.Default.CloudSync
        }
        ApkDeliveryPhase.RESOLVING_ARTIFACT -> {
            accentColor = MaterialTheme.colorScheme.primary
            leadingIcon = Icons.Default.Link
        }
        ApkDeliveryPhase.ARTIFACT_READY -> {
            accentColor = OrqenSemanticColors.Success
            leadingIcon = Icons.Default.OpenInBrowser
        }
        ApkDeliveryPhase.FAILED -> {
            accentColor = OrqenSemanticColors.Error
            leadingIcon = Icons.Default.ErrorOutline
        }
        ApkDeliveryPhase.IDLE -> {
            accentColor = OrqenSemanticColors.Neutral
            leadingIcon = Icons.Default.Android
        }
    }

    val safeArtifactUrl = actions.primaryTargetUrl
    val safeRunUrl = actions.actionsRunUrl

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accentColor.copy(alpha = 0.11f),
        border = BorderStroke(1.1.dp, accentColor.copy(alpha = 0.48f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(OrqenShapes.IconMedium)
                        .background(accentColor.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.phase == ApkDeliveryPhase.WAITING_FOR_BUILD ||
                        state.phase == ApkDeliveryPhase.BUILDING ||
                        state.phase == ApkDeliveryPhase.RESOLVING_ARTIFACT
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = accentColor,
                        )
                    } else {
                        Icon(
                            imageVector = leadingIcon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = formatApkDeliveryPhaseTitle(state.phase),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            shape = OrqenShapes.IconSmall,
                            color = accentColor.copy(alpha = 0.18f),
                        ) {
                            Text(
                                text = formatApkDeliveryStatusBadge(state.phase),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }

                    val subtitle = when (state.phase) {
                        ApkDeliveryPhase.ARTIFACT_READY -> {
                            buildString {
                                append(state.artifactName)
                                if (state.fileSizeBytes > 0L) {
                                    append(" · ")
                                    append(formatApkFileSizeMb(state.fileSizeBytes))
                                }
                                state.runId?.takeIf { it.isNotBlank() }?.let { append(" · #$it") }
                                state.commitSha?.takeIf { it.isNotBlank() }?.let { append(" · ${it.take(7)}") }
                            }
                        }
                        ApkDeliveryPhase.FAILED -> {
                            UiDisplaySafety.sanitizeForDisplay(
                                state.errorMessage?.takeIf { it.isNotBlank() }
                                    ?: state.statusDetail?.takeIf { it.isNotBlank() }
                                    ?: "ตรวจสอบบันทึก GitHub Actions แล้วลองใหม่อีกครั้ง",
                            )
                        }
                        else -> {
                            buildString {
                                append(state.statusDetail?.takeIf { it.isNotBlank() } ?: "${state.workflowName} · ${state.artifactName}")
                                state.runId?.takeIf { it.isNotBlank() }?.let { append(" · #$it") }
                                state.commitSha?.takeIf { it.isNotBlank() }?.let { append(" · ${it.take(7)}") }
                            }
                        }
                    }
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        fontFamily = if (state.phase == ApkDeliveryPhase.ARTIFACT_READY) FontFamily.Monospace else FontFamily.Default,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (onDismiss != null && (state.phase == ApkDeliveryPhase.ARTIFACT_READY || state.phase == ApkDeliveryPhase.FAILED)) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(OrqenShapes.IconSmall),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "ปิดการ์ด",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            if (actions.showOpenArtifactButton && safeArtifactUrl != null) {
                Button(
                    onClick = {
                        if (onOpenArtifactUrl != null) {
                            onOpenArtifactUrl(safeArtifactUrl)
                        } else {
                            runCatching { uriHandler.openUri(safeArtifactUrl) }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = OrqenSemanticColors.Success),
                    shape = OrqenShapes.IconMedium,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInBrowser,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = Color.White,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = actions.primaryButtonLabel ?: APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                    )
                }
                if (state.requiresBrowserLoginNote) {
                    Text(
                        text = "เปิดหน้า GitHub Artifact ผ่านเบราว์เซอร์ (หากเป็น Repo ส่วนตัว GitHub อาจให้ลงชื่อเข้าใช้ก่อนดาวน์โหลด)",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else if (state.phase == ApkDeliveryPhase.FAILED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (actions.showRetryButton && onRetry != null) {
                        OutlinedButton(
                            onClick = onRetry,
                            shape = OrqenShapes.IconMedium,
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = accentColor)
                            Spacer(Modifier.width(6.dp))
                            Text("ตรวจสอบอีกครั้ง", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accentColor, maxLines = 1)
                        }
                    }
                    if (actions.showOpenActionsButton && safeRunUrl != null) {
                        OutlinedButton(
                            onClick = {
                                if (onOpenArtifactUrl != null) {
                                    onOpenArtifactUrl(safeRunUrl)
                                } else {
                                    runCatching { uriHandler.openUri(safeRunUrl) }
                                }
                            },
                            shape = OrqenShapes.IconMedium,
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp), tint = accentColor)
                            Spacer(Modifier.width(6.dp))
                            Text("เปิดหน้า Actions", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accentColor, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
