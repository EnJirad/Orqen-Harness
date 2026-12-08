package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jarves.mh.R
import com.jarves.mh.multiagent.git.GitHubCliGitAuth
import com.jarves.mh.multiagent.git.GitPushAuthOutcome
import com.jarves.mh.multiagent.git.GitPushPromptState
import com.jarves.mh.multiagent.git.GitRemoteClassification
import com.jarves.mh.ui.GitHubAuthStatus
import com.jarves.mh.ui.theme.OrqenMint
import com.jarves.mh.ui.theme.PocketOrange

data class GitPushDialogAuthState(
    val isConnectedAccountReady: Boolean = false,
    val isLoginInProgress: Boolean = false,
    val isNonGitHubRemote: Boolean = false,
    val showConnectGitHubButton: Boolean = false,
    val statusTitle: String = "",
    val statusDescription: String = "",
    val connectedLogin: String? = null,
)

data class AutoPushAccountUiState(
    val isConnectedAccountReady: Boolean = false,
    val showConnectGitHubButton: Boolean = false,
    val subtitle: String = "",
    val accountNotice: String = "",
    val connectedLogin: String? = null,
)

/**
 * Pure UI state resolver for GitHub CLI-backed manual Push and Auto-Push flows.
 *
 * Guarantees:
 * - Never asks for or accepts a Personal Access Token (PAT).
 * - Uses the connected GitHub account when available.
 * - Offers the "เชื่อมต่อ GitHub" action only for GitHub HTTPS targets (never for non-GitHub remotes).
 * - Never opens a login prompt dialog automatically for Auto-Push or permission-denied errors.
 */
object GitPushUiStateResolver {

    fun resolveManualPushDialogState(
        remoteUrlInput: String,
        githubAuthStatus: GitHubAuthStatus,
        githubLogin: String?,
    ): GitPushDialogAuthState {
        val cleanLogin = githubLogin?.trim()?.takeIf { it.isNotBlank() }
        val trimmedUrl = remoteUrlInput.trim()
        val classification = if (trimmedUrl.isBlank()) {
            null
        } else {
            GitHubCliGitAuth.classifyRemote(trimmedUrl)
        }

        if (classification is GitRemoteClassification.NonGitHub) {
            return GitPushDialogAuthState(
                isConnectedAccountReady = false,
                isLoginInProgress = false,
                isNonGitHubRemote = true,
                showConnectGitHubButton = false,
                statusTitle = "Remote นอก GitHub HTTPS",
                statusDescription = "ระบบจะไม่ส่งข้อมูลยืนยันตัวตนของบัญชี GitHub ไปยัง Remote ที่ไม่ใช่ GitHub HTTPS",
                connectedLogin = cleanLogin,
            )
        }

        return when (githubAuthStatus) {
            GitHubAuthStatus.CONNECTED -> if (cleanLogin != null) {
                GitPushDialogAuthState(
                    isConnectedAccountReady = true,
                    isLoginInProgress = false,
                    isNonGitHubRemote = false,
                    showConnectGitHubButton = false,
                    statusTitle = "เชื่อมต่อ GitHub แล้ว (@$cleanLogin)",
                    statusDescription = "Push จะใช้สิทธิ์จากบัญชี GitHub ที่เชื่อมต่อในแอปโดยตรง ไม่ต้องกรอก PAT",
                    connectedLogin = cleanLogin,
                )
            } else {
                GitPushDialogAuthState(
                    isConnectedAccountReady = false,
                    isLoginInProgress = false,
                    isNonGitHubRemote = false,
                    showConnectGitHubButton = true,
                    statusTitle = "ยังไม่ได้เชื่อมต่อบัญชี GitHub",
                    statusDescription = "เชื่อมต่อบัญชี GitHub เพื่อใช้สิทธิ์ล็อกอินในการ Push โดยไม่ต้องสร้างหรือกรอก PAT",
                    connectedLogin = null,
                )
            }

            GitHubAuthStatus.STARTING, GitHubAuthStatus.AWAITING_USER -> GitPushDialogAuthState(
                isConnectedAccountReady = false,
                isLoginInProgress = true,
                isNonGitHubRemote = false,
                showConnectGitHubButton = false,
                statusTitle = "กำลังเชื่อมต่อบัญชี GitHub",
                statusDescription = "กรอกรหัสยืนยันบนหน้าเว็บ GitHub ให้เสร็จ แล้วกดบันทึก & Push ได้ทันทีโดยไม่ต้องใช้ PAT",
                connectedLogin = null,
            )

            GitHubAuthStatus.DISCONNECTED, GitHubAuthStatus.ERROR -> GitPushDialogAuthState(
                isConnectedAccountReady = false,
                isLoginInProgress = false,
                isNonGitHubRemote = false,
                showConnectGitHubButton = true,
                statusTitle = "ยังไม่ได้เชื่อมต่อบัญชี GitHub",
                statusDescription = "กดเชื่อมต่อ GitHub เพื่อใช้บัญชีที่ล็อกอินในแอปสำหรับการ Push แทนการกรอก PAT",
                connectedLogin = null,
            )
        }
    }

    fun resolveAutoPushCardState(
        autoPushEnabled: Boolean,
        githubAuthStatus: GitHubAuthStatus,
        githubLogin: String?,
    ): AutoPushAccountUiState {
        val cleanLogin = githubLogin?.trim()?.takeIf { it.isNotBlank() }
        val connected = githubAuthStatus == GitHubAuthStatus.CONNECTED && cleanLogin != null
        val subtitle = if (autoPushEnabled) {
            "เปิดใช้งาน — ระบบจะ commit และ push อัตโนมัติหลังงานผ่านการตรวจสอบ"
        } else {
            "ปิดใช้งาน — กดปุ่ม Push ที่มุมขวาบนแชทเอง"
        }

        return if (connected) {
            AutoPushAccountUiState(
                isConnectedAccountReady = true,
                showConnectGitHubButton = false,
                subtitle = subtitle,
                accountNotice = "ใช้บัญชี GitHub @$cleanLogin ที่เชื่อมต่อไว้ (ไม่ต้องใช้ PAT)",
                connectedLogin = cleanLogin,
            )
        } else {
            val inProgress = githubAuthStatus == GitHubAuthStatus.STARTING ||
                githubAuthStatus == GitHubAuthStatus.AWAITING_USER
            AutoPushAccountUiState(
                isConnectedAccountReady = false,
                showConnectGitHubButton = !inProgress,
                subtitle = subtitle,
                accountNotice = when {
                    inProgress -> "กำลังเชื่อมต่อบัญชี GitHub — เมื่อเชื่อมต่อเสร็จทั้ง Push และ Auto-Push จะใช้บัญชีนั้นทันที"
                    autoPushEnabled -> "ยังไม่ได้เชื่อมต่อ GitHub — Auto-Push จะเก็บ commit ไว้ในเครื่องและไม่เปิดหน้าล็อกอินเอง"
                    else -> "เชื่อมต่อบัญชี GitHub เพื่อให้ทั้ง Push และ Auto-Push ทำงานได้โดยไม่ต้องใช้ PAT"
                },
                connectedLogin = null,
            )
        }
    }

    fun shouldShowAuthPromptDialog(prompt: GitPushPromptState): Boolean {
        if (!prompt.visible) return false
        if (prompt.isAutoPush) return false
        if (prompt.outcome != GitPushAuthOutcome.GITHUB_CONNECT_REQUIRED) return false
        return prompt.showConnectGitHubAction
    }
}

/**
 * Dialog for configuring a project's Git Remote URL and pushing via the app's connected GitHub
 * account (GitHub CLI credential helper). Never asks for a Personal Access Token (PAT).
 */
@Composable
fun GitRemotePushDialog(
    gitUrlInput: String,
    onGitUrlChange: (String) -> Unit,
    gitPushRunning: Boolean,
    githubAuthStatus: GitHubAuthStatus,
    githubLogin: String?,
    githubUserCode: String?,
    githubMessage: String?,
    onConnectGitHub: (() -> Unit)?,
    onGenerateNewGitHubCode: (() -> Unit)?,
    onConfirmPush: (cleanUrl: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val authUi = GitPushUiStateResolver.resolveManualPushDialogState(
        remoteUrlInput = gitUrlInput,
        githubAuthStatus = githubAuthStatus,
        githubLogin = githubLogin,
    )

    AlertDialog(
        onDismissRequest = { if (!gitPushRunning) onDismiss() },
        icon = { Icon(Icons.Default.CloudUpload, contentDescription = null, tint = OrqenMint) },
        title = { Text("เชื่อมต่อและ Push ขึ้น Git", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "ระบุ URL ของ Git Repository เพื่อบันทึกและ Push โค้ด โดยใช้บัญชี GitHub ที่เชื่อมต่อในแอปแทนการกรอก PAT",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = gitUrlInput,
                    onValueChange = onGitUrlChange,
                    label = { Text("Git Repository URL") },
                    placeholder = { Text("https://github.com/user/repo.git", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                val cardColor = when {
                    authUi.isConnectedAccountReady -> OrqenSemanticColors.ConnectedGreen.copy(alpha = 0.12f)
                    authUi.isNonGitHubRemote -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                    else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                }
                val borderColor = when {
                    authUi.isConnectedAccountReady -> OrqenSemanticColors.ConnectedGreen.copy(alpha = 0.45f)
                    authUi.isNonGitHubRemote -> MaterialTheme.colorScheme.outlineVariant
                    else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cardColor,
                    border = BorderStroke(1.dp, borderColor),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    authUi.isConnectedAccountReady -> Icons.Default.VerifiedUser
                                    authUi.isNonGitHubRemote -> Icons.Default.Info
                                    else -> Icons.Default.Link
                                },
                                contentDescription = null,
                                tint = when {
                                    authUi.isConnectedAccountReady -> OrqenSemanticColors.ConnectedGreen
                                    authUi.isNonGitHubRemote -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = authUi.statusTitle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = authUi.statusDescription,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (authUi.isLoginInProgress) {
                            when (githubAuthStatus) {
                                GitHubAuthStatus.STARTING -> Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Text(
                                        text = githubMessage ?: stringResource(R.string.ws_github_starting),
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                GitHubAuthStatus.AWAITING_USER -> Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                githubUserCode?.let { clipboard.setText(AnnotatedString(it)) }
                                            },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                    ) {
                                        Text(
                                            text = githubUserCode.orEmpty(),
                                            modifier = Modifier.padding(10.dp),
                                            textAlign = TextAlign.Center,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 18.sp,
                                            letterSpacing = 2.sp,
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.ws_github_tap_code),
                                        fontSize = 10.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (onGenerateNewGitHubCode != null) {
                                        OutlinedButton(
                                            onClick = onGenerateNewGitHubCode,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.ws_github_new_code), fontSize = 12.sp)
                                        }
                                    }
                                }

                                else -> Unit
                            }
                        } else if (authUi.showConnectGitHubButton && onConnectGitHub != null) {
                            FilledTonalButton(
                                onClick = onConnectGitHub,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.projects_connect_github), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        val cleanUrl = GitHubCliGitAuth.stripCredentials(gitUrlInput.trim())
                        if (cleanUrl.isNotBlank()) {
                            onConfirmPush(cleanUrl)
                        }
                    },
                    enabled = gitUrlInput.isNotBlank() && !gitPushRunning,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("บันทึก & Push")
                }
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !gitPushRunning,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        },
    )
}

/**
 * Shown when a manual Push fails because GitHub CLI is not connected or its session is invalid.
 * Offers the existing GitHub login flow ("เชื่อมต่อ GitHub") instead of asking for a PAT.
 */
@Composable
fun GitPushAuthPromptDialog(
    prompt: GitPushPromptState,
    onConnectGitHub: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!GitPushUiStateResolver.shouldShowAuthPromptDialog(prompt)) return

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Link, contentDescription = null, tint = PocketOrange) },
        title = {
            Text(
                text = prompt.title.ifBlank { "ต้องเชื่อมต่อบัญชี GitHub ก่อน Push" },
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (prompt.message.isNotBlank()) {
                    Text(
                        text = prompt.message,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (prompt.remedy.isNotBlank()) {
                    Text(
                        text = prompt.remedy,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (prompt.localCommitPreserved) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = OrqenSemanticColors.ConnectedGreen.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, OrqenSemanticColors.ConnectedGreen.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = OrqenSemanticColors.ConnectedGreen,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (prompt.localCommitSha.isNotBlank()) {
                                    "เก็บ commit ไว้ในเครื่องแล้ว (${prompt.localCommitSha})"
                                } else {
                                    "เก็บ commit ไว้ในเครื่องเรียบร้อยแล้ว"
                                },
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onConnectGitHub,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.projects_connect_github))
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        },
    )
}

/**
 * Interactive GitHub OAuth device-code progress modal shown when the user explicitly clicks
 * "เชื่อมต่อ GitHub" from a Push / Auto-Push surface.
 */
@Composable
fun GitHubPushConnectProgressDialog(
    githubAuthStatus: GitHubAuthStatus,
    githubLogin: String?,
    githubUserCode: String?,
    githubMessage: String?,
    canRetryPush: Boolean,
    gitPushRunning: Boolean,
    onRetryLogin: () -> Unit,
    onGenerateNewCode: () -> Unit,
    onPushNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = { if (githubAuthStatus != GitHubAuthStatus.STARTING) onDismiss() },
        icon = {
            Icon(
                imageVector = when (githubAuthStatus) {
                    GitHubAuthStatus.CONNECTED -> Icons.Default.VerifiedUser
                    GitHubAuthStatus.ERROR -> Icons.Default.ErrorOutline
                    else -> Icons.Default.Link
                },
                contentDescription = null,
                tint = when (githubAuthStatus) {
                    GitHubAuthStatus.CONNECTED -> OrqenSemanticColors.ConnectedGreen
                    GitHubAuthStatus.ERROR -> MaterialTheme.colorScheme.error
                    else -> PocketOrange
                },
            )
        },
        title = {
            Text(
                text = githubLogin?.let { stringResource(R.string.projects_github_account, it) }
                    ?: stringResource(R.string.projects_connect_github),
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            when (githubAuthStatus) {
                GitHubAuthStatus.DISCONNECTED, GitHubAuthStatus.ERROR -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = githubMessage ?: stringResource(R.string.ws_github_signin_desc),
                        color = if (githubAuthStatus == GitHubAuthStatus.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 13.sp,
                    )
                    Button(onClick = onRetryLogin, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.projects_connect_github))
                    }
                }

                GitHubAuthStatus.STARTING -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(githubMessage ?: stringResource(R.string.ws_github_starting), fontSize = 13.sp)
                }

                GitHubAuthStatus.AWAITING_USER -> Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.ws_github_enter_code),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { githubUserCode?.let { clipboard.setText(AnnotatedString(it)) } },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = githubUserCode.orEmpty(),
                            modifier = Modifier.padding(16.dp),
                            textAlign = TextAlign.Center,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 22.sp,
                            letterSpacing = 2.sp,
                        )
                    }
                    Text(
                        text = stringResource(R.string.ws_github_tap_code),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onGenerateNewCode,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.ws_github_new_code))
                    }
                }

                GitHubAuthStatus.CONNECTED -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = githubLogin?.let {
                            "เชื่อมต่อบัญชี GitHub @$it เรียบร้อยแล้ว ทั้ง Push และ Auto-Push จะใช้บัญชีนี้โดยไม่ต้องใช้ PAT"
                        } ?: "เชื่อมต่อบัญชี GitHub เรียบร้อยแล้ว",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        },
        confirmButton = {
            if (githubAuthStatus == GitHubAuthStatus.CONNECTED && canRetryPush) {
                Button(
                    onClick = {
                        onDismiss()
                        onPushNow()
                    },
                    enabled = !gitPushRunning,
                ) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Push ทันที")
                }
            } else if (githubAuthStatus == GitHubAuthStatus.CONNECTED) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
            }
        },
        dismissButton = {
            if (githubAuthStatus != GitHubAuthStatus.STARTING) {
                TextButton(onClick = onDismiss) {
                    Text(
                        if (githubAuthStatus == GitHubAuthStatus.CONNECTED) {
                            stringResource(R.string.action_close)
                        } else {
                            stringResource(R.string.action_cancel)
                        },
                    )
                }
            }
        },
    )
}
