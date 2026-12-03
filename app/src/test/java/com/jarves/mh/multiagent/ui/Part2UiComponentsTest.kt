package com.jarves.mh.multiagent.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
}
