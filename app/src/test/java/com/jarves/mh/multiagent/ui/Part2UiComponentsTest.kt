package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.jarves.mh.multiagent.engine.ApkDeliveryState
import com.jarves.mh.multiagent.engine.ApkDeliveryStatus
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Part2UiComponentsTest {

    @Test
    fun followTailRequiresTheActualEndOfALongItemToBeNear() {
        assertFalse(isChatTailNear(2, 0, 500, 500, 48))
        assertFalse(isChatTailNear(1, 0, 3500, 500, 48))
        assertTrue(isChatTailNear(2, 1, 548, 500, 48))
        assertFalse(isChatTailNear(2, 1, 549, 500, 48))
    }

    @Test
    fun apkDeliveryPhaseLabelsAreNonBlankAndEmojiFreeInThaiAndEnglish() {
        val locales = listOf(Locale.ENGLISH, Locale("th", "TH"))
        for (locale in locales) {
            for (phase in ApkDeliveryPhase.entries) {
                val title = formatApkDeliveryPhaseTitle(phase, locale)
                val badge = formatApkDeliveryStatusBadge(phase, locale)
                assertTrue("Title must not be blank for $phase ($locale)", title.isNotBlank())
                assertTrue("Badge must not be blank for $phase ($locale)", badge.isNotBlank())
                for (text in listOf(title, badge)) {
                    val hasEmoji = text.codePoints().anyMatch { cp ->
                        cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF
                    }
                    assertFalse("APK delivery label must not contain emojis: $text", hasEmoji)
                }
            }
        }
    }

    @Test
    fun apkFileSizeFormatterHandlesZeroAndMegabytes() {
        assertEquals("APK", formatApkFileSizeMb(0L))
        assertEquals("APK", formatApkFileSizeMb(-5L))
        assertEquals("12.5 MB", formatApkFileSizeMb((12.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun parseCompletionSummaryExtractsCategorizedTopicsAndFullRelativePaths() {
        val report = """
            # สรุปงานทั้งหมดที่ดำเนินการเสร็จสมบูรณ์

            ## 1. ระบบรอ Build และดาวน์โหลด APK
            - เพิ่มการ์ดสถานะรอบิ้วและปุ่มติดตั้งใน `app/src/main/java/com/jarves/mh/multiagent/ui/ApkDeliveryUiCard.kt`
            - ลงทะเบียน downloads path ใน `app/src/main/res/xml/file_paths.xml`

            ## 2. ปรับปรุง UI กรอบสี่เหลี่ยมขอบมนและสถานะโฟลเดอร์
            - อัปเดต recursive timestamp ใน `app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceFileTreeState.kt`
            - ปรับปุ่มส่งแชทและอัปโหลดไฟล์ใน `app/src/main/java/com/jarves/mh/multiagent/ui/CentralGroupChatScreen.kt`
        """.trimIndent()

        val parsed = parseCompletionSummary(report)
        assertEquals("สรุปงานทั้งหมดที่ดำเนินการเสร็จสมบูรณ์", parsed.headline)
        assertEquals(2, parsed.topics.size)
        assertEquals("1. ระบบรอ Build และดาวน์โหลด APK", parsed.topics[0].heading)
        assertEquals(2, parsed.topics[0].bullets.size)
        assertEquals("2. ปรับปรุง UI กรอบสี่เหลี่ยมขอบมนและสถานะโฟลเดอร์", parsed.topics[1].heading)
        assertEquals(
            listOf(
                "app/src/main/java/com/jarves/mh/multiagent/ui/ApkDeliveryUiCard.kt",
                "app/src/main/res/xml/file_paths.xml",
                "app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceFileTreeState.kt",
                "app/src/main/java/com/jarves/mh/multiagent/ui/CentralGroupChatScreen.kt",
            ),
            parsed.modifiedFilePaths,
        )
    }

    @Test
    fun stripMarkdownAndLinksForHumansPreservesFolderFolderFilePaths() {
        val raw = """
            แก้ไขไฟล์หลักเรียบร้อยแล้ว:
            - `app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt`
            - [WorkspaceFileTreeState.kt](file:///workspace/proj1/app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceFileTreeState.kt)
        """.trimIndent()

        val (cleaned, targetMap) = stripMarkdownAndLinksForHumans(raw)
        assertTrue(
            "Relative folder/folder/file path must be preserved in display text",
            cleaned.contains("app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt"),
        )
        assertTrue(
            "Markdown file:// link must render as clean relative folder/folder/file path",
            cleaned.contains("app/src/main/java/com/jarves/mh/multiagent/ui/workspace/WorkspaceFileTreeState.kt"),
        )
        assertEquals(
            "app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt",
            targetMap["app/src/main/java/com/jarves/mh/multiagent/engine/ReviewProtocol.kt"],
        )
    }

    @Test
    fun orqenShapesUseRoundedRectanglesNotCircles() {
        val shapes = listOf(
            OrqenShapes.StatusIndicator,
            OrqenShapes.IconTiny,
            OrqenShapes.IconSmall,
            OrqenShapes.IconMedium,
            OrqenShapes.IconLarge,
            OrqenShapes.IconHero,
            OrqenShapes.Badge,
            OrqenShapes.Chip,
        )
        shapes.forEach { shape ->
            assertTrue("Expected RoundedCornerShape", shape is RoundedCornerShape)
            assertNotEquals("Icon/badge shape must not be CircleShape", CircleShape, shape)
        }
    }

    @Test
    fun apkDeliveryCardActionsShowSingleBrowserButtonWhenArtifactReadyAndNeverInstallOrDownloadProgress() {
        val validUrl = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48404651523/artifacts/16336551024"
        val runUrl = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48404651523#artifacts"

        val readyActions = resolveApkDeliveryCardActions(
            ApkDeliveryUiState(
                phase = ApkDeliveryPhase.ARTIFACT_READY,
                repoSlug = "EnJirad/Orqen-Harness",
                artifactName = "orqen-online-debug-apk",
                artifactId = 16336551024L,
                runId = "48404651523",
                commitSha = "dee9c95c6ad8",
                artifactDownloadUrl = validUrl,
                workflowRunUrl = runUrl,
                fileSizeBytes = 23_049_486L,
            ),
            hasRetryHandler = true,
        )
        assertTrue(readyActions.showOpenArtifactButton)
        assertEquals(APK_DOWNLOAD_PAGE_BUTTON_LABEL_TH, readyActions.primaryButtonLabel)
        assertEquals(validUrl, readyActions.primaryTargetUrl)
        assertFalse("Must never show in-app APK install button", readyActions.showInstallApkButton)
        assertFalse("Must never show in-app download progress", readyActions.showDownloadProgress)
        assertFalse(readyActions.showRetryButton)
        assertFalse(readyActions.showOpenActionsButton)

        // Every non-ready phase must also never show install button or download progress.
        for (phase in ApkDeliveryPhase.entries) {
            val actions = resolveApkDeliveryCardActions(
                ApkDeliveryUiState(
                    phase = phase,
                    artifactDownloadUrl = validUrl,
                    workflowRunUrl = runUrl,
                ),
                hasRetryHandler = true,
            )
            assertFalse("No install button allowed in phase $phase", actions.showInstallApkButton)
            assertFalse("No download progress allowed in phase $phase", actions.showDownloadProgress)
            if (phase != ApkDeliveryPhase.ARTIFACT_READY) {
                assertFalse("Only ARTIFACT_READY may show open-artifact CTA ($phase)", actions.showOpenArtifactButton)
            }
            if (phase == ApkDeliveryPhase.FAILED) {
                assertTrue(actions.showRetryButton)
                assertTrue(actions.showOpenActionsButton)
                assertEquals(runUrl, actions.actionsRunUrl)
            }
        }
    }

    @Test
    fun apkDeliveryCardActionsFailClosedOnUnsafeOrTokenLeakingUrls() {
        val secretToken = "ghp_superSecretTokenValue123456"
        val unsafeUrls = listOf(
            "https://evil.example.com/EnJirad/Orqen-Harness/actions/runs/123/artifacts/456",
            "https://api.github.com/repos/EnJirad/Orqen-Harness/actions/artifacts/456/zip",
            "https://github.com/EnJirad/Orqen-Harness/actions/runs/123/artifacts/456?token=$secretToken",
            "https://user:$secretToken@github.com/EnJirad/Orqen-Harness/actions/runs/123/artifacts/456",
            "http://github.com/EnJirad/Orqen-Harness/actions/runs/123/artifacts/456",
        )
        for (unsafe in unsafeUrls) {
            val actions = resolveApkDeliveryCardActions(
                ApkDeliveryUiState(
                    phase = ApkDeliveryPhase.ARTIFACT_READY,
                    artifactDownloadUrl = unsafe,
                    workflowRunUrl = unsafe,
                ),
                secretTokenForRedactionCheck = secretToken,
            )
            assertFalse("Must fail closed for unsafe URL: $unsafe", actions.showOpenArtifactButton)
            assertNull("Unsafe artifact URL must be dropped: $unsafe", actions.primaryTargetUrl)
            assertNull("Unsafe run URL must be dropped: $unsafe", actions.actionsRunUrl)
        }
    }

    @Test
    fun extractSafeGitHubArtifactUrlParsesChatMessagesAndRejectsNonArtifactOrTokenUrls() {
        val expected = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48404651523/artifacts/16336551024"
        val chatMsg = "บิ้ว APK บน GitHub Actions เสร็จสมบูรณ์แล้ว กดปุ่ม 'เปิดหน้าดาวน์โหลด APK' หรือเปิดลิงก์: $expected."
        assertEquals(expected, extractSafeGitHubArtifactUrl(chatMsg))

        val hashArtifacts = "https://github.com/EnJirad/Orqen-Harness/actions/runs/48404651523#artifacts"
        assertEquals(hashArtifacts, extractSafeGitHubArtifactUrl("Open: $hashArtifacts"))

        assertNull(extractSafeGitHubArtifactUrl("https://api.github.com/repos/EnJirad/Orqen-Harness/actions/artifacts/16336551024/zip"))
        assertNull(extractSafeGitHubArtifactUrl("https://evil.com/EnJirad/Orqen-Harness/actions/runs/12/artifacts/34"))
        assertNull(extractSafeGitHubArtifactUrl("Plain message without artifact URL"))
    }

    @Test
    fun apkDeliveryBridgeMapsAllEngineStatusesAndPreservesBrowserArtifactMetadata() {
        val url = "https://github.com/EnJirad/Orqen-Harness/actions/runs/999/artifacts/777"
        val runUrl = "https://github.com/EnJirad/Orqen-Harness/actions/runs/999#artifacts"
        val mapped = ApkDeliveryState(
            status = ApkDeliveryStatus.ARTIFACT_READY,
            repoSlug = "EnJirad/Orqen-Harness",
            workflowName = "android-build",
            artifactName = "orqen-online-debug-apk",
            artifactId = 777L,
            runId = "999",
            commitSha = "abcdef1234567890",
            artifactDownloadUrl = url,
            workflowRunUrl = runUrl,
            fileSizeBytes = 18_874_368L,
            requiresBrowserLoginNote = true,
            statusDetail = "พร้อมเปิดหน้าดาวน์โหลด APK",
        ).toUiState()

        assertEquals(ApkDeliveryPhase.ARTIFACT_READY, mapped.phase)
        assertEquals("EnJirad/Orqen-Harness", mapped.repoSlug)
        assertEquals(777L, mapped.artifactId)
        assertEquals("999", mapped.runId)
        assertEquals("abcdef1234567890", mapped.commitSha)
        assertEquals(url, mapped.artifactDownloadUrl)
        assertEquals(runUrl, mapped.workflowRunUrl)
        assertEquals(18_874_368L, mapped.fileSizeBytes)
        assertTrue(mapped.requiresBrowserLoginNote)

        val expectedPhases = mapOf(
            ApkDeliveryStatus.IDLE to ApkDeliveryPhase.IDLE,
            ApkDeliveryStatus.WAITING_FOR_BUILD to ApkDeliveryPhase.WAITING_FOR_BUILD,
            ApkDeliveryStatus.BUILDING to ApkDeliveryPhase.BUILDING,
            ApkDeliveryStatus.RESOLVING_ARTIFACT to ApkDeliveryPhase.RESOLVING_ARTIFACT,
            ApkDeliveryStatus.ARTIFACT_READY to ApkDeliveryPhase.ARTIFACT_READY,
            ApkDeliveryStatus.FAILED to ApkDeliveryPhase.FAILED,
        )
        for ((engineStatus, expectedPhase) in expectedPhases) {
            assertEquals(expectedPhase, ApkDeliveryState(status = engineStatus).toUiState().phase)
        }
    }
}
