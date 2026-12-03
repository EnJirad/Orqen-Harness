package com.jarves.mh.multiagent.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Lifecycle phase of the post-push GitHub Actions APK build and local download pipeline.
 */
enum class ApkDeliveryPhase {
    IDLE,
    WAITING_FOR_BUILD,
    BUILDING,
    DOWNLOADING,
    READY_TO_INSTALL,
    FAILED,
}

/**
 * Presentation model for rendering live post-push APK build & download progress in chat.
 */
data class ApkDeliveryUiState(
    val phase: ApkDeliveryPhase = ApkDeliveryPhase.IDLE,
    val workflowName: String = "android-build",
    val artifactName: String = "orqen-online-debug-apk",
    val runId: String? = null,
    val commitSha: String? = null,
    val localApkPath: String? = null,
    val fileSizeBytes: Long = 0L,
    val downloadProgress: Float? = null,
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
            ApkDeliveryPhase.IDLE -> "พร้อมรอการบิ้ว APK"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "กำลังรอ GitHub Actions เริ่มบิ้ว APK"
            ApkDeliveryPhase.BUILDING -> "กำลังบิ้ว APK บน GitHub Actions"
            ApkDeliveryPhase.DOWNLOADING -> "กำลังดาวน์โหลด APK ลงเครื่อง"
            ApkDeliveryPhase.READY_TO_INSTALL -> "APK พร้อมติดตั้งแล้ว"
            ApkDeliveryPhase.FAILED -> "บิ้วหรือดาวน์โหลด APK ไม่สำเร็จ"
        }
    } else {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "Ready for APK build"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "Waiting for GitHub Actions APK build"
            ApkDeliveryPhase.BUILDING -> "Building APK on GitHub Actions"
            ApkDeliveryPhase.DOWNLOADING -> "Downloading APK to device"
            ApkDeliveryPhase.READY_TO_INSTALL -> "APK ready to install"
            ApkDeliveryPhase.FAILED -> "APK build or download failed"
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
            ApkDeliveryPhase.DOWNLOADING -> "กำลังโหลด"
            ApkDeliveryPhase.READY_TO_INSTALL -> "พร้อมติดตั้ง"
            ApkDeliveryPhase.FAILED -> "ล้มเหลว"
        }
    } else {
        when (phase) {
            ApkDeliveryPhase.IDLE -> "Idle"
            ApkDeliveryPhase.WAITING_FOR_BUILD -> "Queued"
            ApkDeliveryPhase.BUILDING -> "Building"
            ApkDeliveryPhase.DOWNLOADING -> "Downloading"
            ApkDeliveryPhase.READY_TO_INSTALL -> "Ready"
            ApkDeliveryPhase.FAILED -> "Failed"
        }
    }
}

fun formatApkFileSizeMb(bytes: Long): String {
    if (bytes <= 0L) return "APK"
    return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

/**
 * Resolves a [FileProvider] content URI for an APK stored in app-private downloads or workspaces
 * using the manifest authority `${context.packageName}.files` (`res/xml/file_paths.xml`).
 */
fun resolveApkFileProviderUri(context: Context, apkFile: File): Uri {
    return FileProvider.getUriForFile(context, "${context.packageName}.files", apkFile)
}

/**
 * Interactive chat card showing post-push GitHub Actions build wait, download progress,
 * and 1-tap Install / Save actions once the APK arrives on local storage (`filesDir/downloads/`).
 */
@Composable
fun ApkDeliveryStatusCard(
    state: ApkDeliveryUiState,
    onInstallApk: ((String) -> Unit)? = null,
    onDownloadApk: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (state.phase == ApkDeliveryPhase.IDLE) return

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
        ApkDeliveryPhase.DOWNLOADING -> {
            accentColor = MaterialTheme.colorScheme.primary
            leadingIcon = Icons.Default.CloudDownload
        }
        ApkDeliveryPhase.READY_TO_INSTALL -> {
            accentColor = OrqenSemanticColors.Success
            leadingIcon = Icons.Default.Android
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

    val apkPath = state.localApkPath?.takeIf { it.isNotBlank() }
    val apkFile = remember(apkPath) { apkPath?.let { File(it) } }
    val resolvedSizeBytes by produceState(initialValue = state.fileSizeBytes, key1 = apkPath, key2 = state.fileSizeBytes) {
        value = if (state.fileSizeBytes > 0L) {
            state.fileSizeBytes
        } else if (apkFile != null) {
            withContext(Dispatchers.IO) { runCatching { apkFile.length() }.getOrDefault(0L) }
        } else {
            0L
        }
    }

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
                // Rounded-rectangle icon frame (never circular)
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(OrqenShapes.IconMedium)
                        .background(accentColor.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (state.phase == ApkDeliveryPhase.WAITING_FOR_BUILD ||
                        state.phase == ApkDeliveryPhase.BUILDING ||
                        state.phase == ApkDeliveryPhase.DOWNLOADING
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
                        ApkDeliveryPhase.READY_TO_INSTALL -> {
                            val name = apkFile?.name ?: "${state.artifactName}.apk"
                            val sizeLabel = formatApkFileSizeMb(resolvedSizeBytes)
                            "$name · $sizeLabel"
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
                        fontFamily = if (state.phase == ApkDeliveryPhase.READY_TO_INSTALL) FontFamily.Monospace else FontFamily.Default,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (onDismiss != null && (state.phase == ApkDeliveryPhase.READY_TO_INSTALL || state.phase == ApkDeliveryPhase.FAILED)) {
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

            if (state.phase == ApkDeliveryPhase.WAITING_FOR_BUILD ||
                state.phase == ApkDeliveryPhase.BUILDING ||
                state.phase == ApkDeliveryPhase.DOWNLOADING
            ) {
                val progress = state.downloadProgress
                if (progress != null && progress in 0f..1f) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = accentColor,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = accentColor,
                    )
                }
            }

            if (state.phase == ApkDeliveryPhase.READY_TO_INSTALL && apkPath != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onInstallApk != null) {
                        Button(
                            onClick = { onInstallApk(apkPath) },
                            colors = ButtonDefaults.buttonColors(containerColor = OrqenSemanticColors.Success),
                            shape = OrqenShapes.IconMedium,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Android, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                            Spacer(Modifier.width(6.dp))
                            Text("ติดตั้ง APK", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                        }
                    }
                    if (onDownloadApk != null) {
                        OutlinedButton(
                            onClick = { onDownloadApk(apkPath) },
                            shape = OrqenShapes.IconMedium,
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text("บันทึกไฟล์", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                        }
                    }
                }
            } else if (state.phase == ApkDeliveryPhase.FAILED && onRetry != null) {
                OutlinedButton(
                    onClick = onRetry,
                    shape = OrqenShapes.IconMedium,
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = accentColor)
                    Spacer(Modifier.width(6.dp))
                    Text("ตรวจสอบและดาวน์โหลดใหม่", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accentColor)
                }
            }
        }
    }
}
