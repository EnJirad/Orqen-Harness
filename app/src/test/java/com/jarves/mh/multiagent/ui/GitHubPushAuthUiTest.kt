package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.git.GitHubCliGitAuth
import com.jarves.mh.multiagent.git.GitPushAuthOutcome
import com.jarves.mh.multiagent.git.GitPushDiagnostics
import com.jarves.mh.multiagent.git.GitPushPromptState
import com.jarves.mh.ui.GitHubAuthStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPushAuthUiTest {

    @Test
    fun manualPushDialogUsesConnectedGitHubAccountWithoutPat() {
        val state = GitPushUiStateResolver.resolveManualPushDialogState(
            remoteUrlInput = "https://github.com/EnJirad/Orqen-Harness.git",
            githubAuthStatus = GitHubAuthStatus.CONNECTED,
            githubLogin = "EnJirad",
        )

        assertTrue(state.isConnectedAccountReady)
        assertFalse(state.isLoginInProgress)
        assertFalse(state.isNonGitHubRemote)
        assertFalse(state.showConnectGitHubButton)
        assertEquals("EnJirad", state.connectedLogin)
        assertTrue(state.statusTitle.contains("@EnJirad"))
        assertTrue(state.statusDescription.contains("ไม่ต้องกรอก PAT"))
    }

    @Test
    fun manualPushDialogShowsConnectGitHubActionWhenDisconnected() {
        val state = GitPushUiStateResolver.resolveManualPushDialogState(
            remoteUrlInput = "https://github.com/EnJirad/Orqen-Harness.git",
            githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
            githubLogin = null,
        )

        assertFalse(state.isConnectedAccountReady)
        assertFalse(state.isLoginInProgress)
        assertFalse(state.isNonGitHubRemote)
        assertTrue(state.showConnectGitHubButton)
        assertTrue(state.statusDescription.contains("เชื่อมต่อ GitHub"))
    }

    @Test
    fun manualPushDialogShowsInlineProgressWhileGitHubLoginIsRunning() {
        for (status in listOf(GitHubAuthStatus.STARTING, GitHubAuthStatus.AWAITING_USER)) {
            val state = GitPushUiStateResolver.resolveManualPushDialogState(
                remoteUrlInput = "https://github.com/EnJirad/Orqen-Harness.git",
                githubAuthStatus = status,
                githubLogin = null,
            )

            assertFalse(state.isConnectedAccountReady)
            assertTrue("Expected login in progress for $status", state.isLoginInProgress)
            assertFalse(state.showConnectGitHubButton)
        }
    }

    @Test
    fun manualPushDialogNeverPromptsGitHubConnectForNonGitHubRemotes() {
        val nonGitHubRemotes = listOf(
            "https://gitlab.com/team/project.git",
            "git@github.com:EnJirad/Orqen-Harness.git",
            "http://github.com/EnJirad/Orqen-Harness.git",
            "/tmp/local-bare.git",
        )
        for (remote in nonGitHubRemotes) {
            val state = GitPushUiStateResolver.resolveManualPushDialogState(
                remoteUrlInput = remote,
                githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
                githubLogin = null,
            )

            assertTrue("Expected non-GitHub classification for $remote", state.isNonGitHubRemote)
            assertFalse("Must not offer GitHub connect for $remote", state.showConnectGitHubButton)
            assertFalse(state.isConnectedAccountReady)
        }
    }

    @Test
    fun autoPushCardReflectsConnectedAccountWithoutPat() {
        val state = GitPushUiStateResolver.resolveAutoPushCardState(
            autoPushEnabled = true,
            githubAuthStatus = GitHubAuthStatus.CONNECTED,
            githubLogin = "EnJirad",
        )

        assertTrue(state.isConnectedAccountReady)
        assertFalse(state.showConnectGitHubButton)
        assertEquals("EnJirad", state.connectedLogin)
        assertTrue(state.accountNotice.contains("@EnJirad"))
        assertTrue(state.accountNotice.contains("ไม่ต้องใช้ PAT"))
    }

    @Test
    fun autoPushCardExplainsLocalCommitPreservationAndOffersManualConnectWhenDisconnected() {
        val state = GitPushUiStateResolver.resolveAutoPushCardState(
            autoPushEnabled = true,
            githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
            githubLogin = null,
        )

        assertFalse(state.isConnectedAccountReady)
        assertTrue(state.showConnectGitHubButton)
        assertTrue(state.accountNotice.contains("เก็บ commit ไว้ในเครื่อง"))
        assertTrue(state.accountNotice.contains("ไม่เปิดหน้าล็อกอินเอง"))
    }

    @Test
    fun authPromptDialogShowsOnlyForManualPushGitHubAuthFailures() {
        val remote = GitHubCliGitAuth.classifyRemote("https://github.com/EnJirad/Orqen-Harness.git")
        val missingCredsDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(
            rawOutput = "fatal: could not read Username for 'https://github.com': terminal prompts disabled",
            remoteUrl = "https://github.com/EnJirad/Orqen-Harness.git",
        )

        val manualPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = remote,
            diagnosis = missingCredsDiagnosis,
            localCommitSha = "abc1234",
            localCommitPreserved = true,
        )
        assertTrue(GitPushUiStateResolver.shouldShowAuthPromptDialog(manualPrompt))

        val autoPushPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = true,
            remoteClassification = remote,
            diagnosis = missingCredsDiagnosis,
            localCommitSha = "abc1234",
            localCommitPreserved = true,
        )
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(autoPushPrompt))

        // Even if a caller mistakenly sets visible=true on an auto-push prompt, UI guard still blocks it.
        assertFalse(
            GitPushUiStateResolver.shouldShowAuthPromptDialog(
                manualPrompt.copy(isAutoPush = true, visible = true, showConnectGitHubAction = true),
            ),
        )
    }

    @Test
    fun authPromptDialogNeverShowsForPermissionDeniedOrNonGitHubRemotes() {
        val githubRemote = GitHubCliGitAuth.classifyRemote("https://github.com/EnJirad/Orqen-Harness.git")
        val permissionDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(
            rawOutput = "remote: Permission to EnJirad/Orqen-Harness.git denied to other-user.\nfatal: unable to access 'https://github.com/EnJirad/Orqen-Harness.git/': The requested URL returned error: 403",
            remoteUrl = "https://github.com/EnJirad/Orqen-Harness.git",
        )
        val permissionPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = githubRemote,
            diagnosis = permissionDiagnosis,
            localCommitSha = "def5678",
        )
        assertEquals(GitPushAuthOutcome.PERMISSION_DENIED, permissionPrompt.outcome)
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(permissionPrompt))

        val gitlabRemote = GitHubCliGitAuth.classifyRemote("https://gitlab.com/org/repo.git")
        val gitlabDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(
            rawOutput = "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled",
            remoteUrl = "https://gitlab.com/org/repo.git",
        )
        val gitlabPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = gitlabRemote,
            diagnosis = gitlabDiagnosis,
            localCommitSha = "1234567",
        )
        assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, gitlabPrompt.outcome)
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(gitlabPrompt))

        assertFalse(
            GitPushUiStateResolver.shouldShowAuthPromptDialog(
                GitPushPromptState(
                    visible = true,
                    outcome = GitPushAuthOutcome.PERMISSION_DENIED,
                    showConnectGitHubAction = true,
                ),
            ),
        )
    }

    @Test
    fun allPushAuthUiStringsAreEmojiFree() {
        val samples = buildList {
            for (status in GitHubAuthStatus.entries) {
                val manual = GitPushUiStateResolver.resolveManualPushDialogState(
                    remoteUrlInput = "https://github.com/EnJirad/Orqen-Harness.git",
                    githubAuthStatus = status,
                    githubLogin = if (status == GitHubAuthStatus.CONNECTED) "EnJirad" else null,
                )
                add(manual.statusTitle)
                add(manual.statusDescription)
                for (autoEnabled in listOf(false, true)) {
                    val auto = GitPushUiStateResolver.resolveAutoPushCardState(
                        autoPushEnabled = autoEnabled,
                        githubAuthStatus = status,
                        githubLogin = if (status == GitHubAuthStatus.CONNECTED) "EnJirad" else null,
                    )
                    add(auto.subtitle)
                    add(auto.accountNotice)
                }
            }
            val nonGitHub = GitPushUiStateResolver.resolveManualPushDialogState(
                remoteUrlInput = "https://gitlab.com/team/repo.git",
                githubAuthStatus = GitHubAuthStatus.DISCONNECTED,
                githubLogin = null,
            )
            add(nonGitHub.statusTitle)
            add(nonGitHub.statusDescription)
        }

        for (text in samples) {
            assertTrue("Expected non-blank UI copy", text.isNotBlank())
            val hasEmoji = text.codePoints().anyMatch { cp ->
                cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
            }
            assertFalse("UI copy must not contain emojis: $text", hasEmoji)
        }
    }
}
