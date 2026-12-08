package com.jarves.mh.multiagent.ui

import com.jarves.mh.multiagent.engine.ApkDeliveryManager
import com.jarves.mh.multiagent.git.GitHubCliGitAuth
import com.jarves.mh.multiagent.git.GitPushAuthOutcome
import com.jarves.mh.multiagent.git.GitPushDiagnostics
import com.jarves.mh.multiagent.git.GitPushPromptState
import com.jarves.mh.ui.GitHubAuthStatus
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun authPromptDialogHonorsEffectivePushUrlOverFetchUrlForManualAndAutoPush() {
        // Case 1: Effective pushurl is GitLab (even if fetch URL was GitHub) -> never show GitHub connect dialog.
        val gitlabPushTarget = GitHubCliGitAuth.classifyEffectivePushUrls("https://gitlab.com/team/app.git\n")
        val gitlabLog = "fatal: could not read Username for 'https://gitlab.com': terminal prompts disabled"
        val (gitlabClassification, gitlabUrl) = GitHubCliGitAuth.resolveFailureClassification(gitlabPushTarget, gitlabLog)
        val gitlabDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(gitlabLog, remoteUrl = gitlabUrl)
        val gitlabManualPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = gitlabClassification,
            diagnosis = gitlabDiagnosis,
            localCommitSha = "aaa1111",
        )
        assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, gitlabManualPrompt.outcome)
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(gitlabManualPrompt))

        // Case 2: Effective pushurl is GitHub HTTPS (even if fetch URL was SSH/GitLab) -> manual prompts, Auto-Push does not.
        val githubPushTarget = GitHubCliGitAuth.classifyEffectivePushUrls("https://github.com/EnJirad/Orqen-Harness.git\n")
        val ghLog = GitPushDiagnostics.MARKER_GITHUB_AUTH_REQUIRED
        val (ghClassification, ghUrl) = GitHubCliGitAuth.resolveFailureClassification(githubPushTarget, ghLog)
        val ghDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(ghLog, remoteUrl = ghUrl)
        val ghManualPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = ghClassification,
            diagnosis = ghDiagnosis,
            localCommitSha = "bbb2222",
        )
        val ghAutoPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = true,
            remoteClassification = ghClassification,
            diagnosis = ghDiagnosis,
            localCommitSha = "bbb2222",
        )
        assertTrue(GitPushUiStateResolver.shouldShowAuthPromptDialog(ghManualPrompt))
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(ghAutoPrompt))
        assertTrue(ghAutoPrompt.localCommitPreserved)

        // Case 3: Mixed GitHub + GitLab pushurls failing on GitLab -> never show GitHub connect dialog.
        val mixedTarget = GitHubCliGitAuth.classifyEffectivePushUrls(
            "https://github.com/EnJirad/Orqen-Harness.git\nhttps://gitlab.com/team/mirror.git\n",
        )
        val (mixedClassification, mixedUrl) = GitHubCliGitAuth.resolveFailureClassification(mixedTarget, gitlabLog)
        val mixedDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(gitlabLog, remoteUrl = mixedUrl)
        val mixedPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = mixedClassification,
            diagnosis = mixedDiagnosis,
            localCommitSha = "ccc3333",
        )
        assertEquals(GitPushAuthOutcome.NON_GITHUB_AUTH_FAILED, mixedPrompt.outcome)
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(mixedPrompt))
    }

    @Test
    fun apkDeliveryWorkspaceDetectionPrefersOriginPushUrlOverFetchUrl() {
        val root = Files.createTempDirectory("orqen-apk-pushurl-test").toFile()
        try {
            // 1. Fetch is GitLab, pushurl is GitHub -> detects GitHub push target.
            val wsGhPush = File(root, "ws-gh-push").apply { File(this, ".git").mkdirs() }
            File(wsGhPush, ".git/config").writeText(
                """
                [core]
                    repositoryformatversion = 0
                [remote "origin"]
                    url = https://gitlab.com/team/app.git
                    pushurl = https://github.com/EnJirad/PushTarget.git
                """.trimIndent() + "\n",
            )
            val ghCoords = ApkDeliveryManager.detectGitHubRepoFromWorkspace(wsGhPush)
            assertEquals("EnJirad", ghCoords?.owner)
            assertEquals("PushTarget", ghCoords?.repo)

            // 2. Fetch is GitHub, pushurl is GitLab -> returns null (does not poll fetch repo).
            val wsNonGhPush = File(root, "ws-nongh-push").apply { File(this, ".git").mkdirs() }
            File(wsNonGhPush, ".git/config").writeText(
                """
                [core]
                    repositoryformatversion = 0
                [remote "origin"]
                    url = https://github.com/EnJirad/FetchOnly.git
                    pushurl = https://gitlab.com/team/app.git
                """.trimIndent() + "\n",
            )
            assertNull(ApkDeliveryManager.detectGitHubRepoFromWorkspace(wsNonGhPush))

            // 3. Standard GitHub origin with no pushurl -> detects GitHub repo.
            val wsStandard = File(root, "ws-standard").apply { File(this, ".git").mkdirs() }
            File(wsStandard, ".git/config").writeText(
                """
                [remote "origin"]
                    url = https://github.com/EnJirad/Orqen-Harness.git
                """.trimIndent() + "\n",
            )
            val stdCoords = ApkDeliveryManager.detectGitHubRepoFromWorkspace(wsStandard)
            assertEquals("EnJirad", stdCoords?.owner)
            assertEquals("Orqen-Harness", stdCoords?.repo)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun nonFastForwardRecoveryFailureOnSplitPushUrlPreservesLocalCommitWithoutFalseGitHubPrompt() {
        // Split remote: fetch URL is GitHub, effective pushurl is GitLab; recovery fails on non-fast-forward.
        val gitlabPushTarget = GitHubCliGitAuth.classifyEffectivePushUrls("https://gitlab.com/team/fork.git\n")
        val nffLog = """
            ORQEN_PUSH_URL=https://gitlab.com/team/fork.git
            ORQEN_LOCAL_COMMIT_SHA=9a8b7c6
            To https://gitlab.com/team/fork.git
             ! [rejected]        main -> main (fetch first)
            error: failed to push some refs to 'https://gitlab.com/team/fork.git'
            ORQEN_PUSH_FAILED=rebase-conflict
        """.trimIndent()
        val (classification, diagUrl) = GitHubCliGitAuth.resolveFailureClassification(gitlabPushTarget, nffLog)
        val diagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(nffLog, remoteUrl = diagUrl)
        val manualPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = classification,
            diagnosis = diagnosis,
            localCommitSha = "9a8b7c6",
            localCommitPreserved = true,
        )
        assertFalse("Rebase conflict on non-GitHub pushurl must never show GitHub connect dialog", GitPushUiStateResolver.shouldShowAuthPromptDialog(manualPrompt))
        assertTrue(manualPrompt.localCommitPreserved)
        assertEquals("9a8b7c6", manualPrompt.localCommitSha)

        // Ambiguous multi-pushurl non-fast-forward refusal preserves local commits and never prompts GitHub connect.
        val multiTarget = GitHubCliGitAuth.classifyEffectivePushUrls(
            "https://github.com/EnJirad/ForkA.git\nhttps://github.com/EnJirad/ForkB.git\n",
        )
        val ambiguousLog = """
            To https://github.com/EnJirad/ForkA.git
             ! [rejected]        main -> main (fetch first)
            To https://github.com/EnJirad/ForkB.git
             ! [rejected]        main -> main (fetch first)
        """.trimIndent()
        assertNull(
            GitHubCliGitAuth.resolveRejectingPushEndpoint(
                rawEffectivePushUrls = "https://github.com/EnJirad/ForkA.git\nhttps://github.com/EnJirad/ForkB.git\n",
                rawOutput = ambiguousLog,
            ),
        )
        val (multiClassification, multiDiagUrl) = GitHubCliGitAuth.resolveFailureClassification(multiTarget, ambiguousLog)
        val multiDiagnosis = GitPushDiagnostics.diagnoseWithScriptMarkers(ambiguousLog, remoteUrl = multiDiagUrl)
        val multiPrompt = GitHubCliGitAuth.resolvePushPromptState(
            isAutoPush = false,
            remoteClassification = multiClassification,
            diagnosis = multiDiagnosis,
            localCommitSha = "7d6e5f4",
            localCommitPreserved = true,
        )
        assertFalse(GitPushUiStateResolver.shouldShowAuthPromptDialog(multiPrompt))
        assertTrue(multiPrompt.localCommitPreserved)
    }
}
