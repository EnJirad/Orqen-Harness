package com.jarves.mh.ui

import com.jarves.mh.skills.AutoSkillProjectAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the pure-Kotlin helpers behind three Owner requests:
 *  1. Tool-usage chatter must not leak into conversational replies (it belongs in the tool strip).
 *  2. Skills can be installed from GitHub Markdown (front-matter parsing must be robust).
 *  3. Code viewer language detection must produce a correct badge for every common file type.
 */
class ChatTextSanitizerAndViewerTest {

    // ── 1. Tool chatter stripping ──────────────────────────────────────────────

    @Test
    fun `strips english tool narration lines from replies`() {
        val reply = """
            I inspected the project and everything looks healthy.

            Tool: read_file
            Used tool write_file
            Running run_command…
        """.trimIndent()
        val cleaned = ChatTextSanitizer.stripToolChatter(reply)
        assertEquals("I inspected the project and everything looks healthy.", cleaned)
        assertFalse(cleaned.contains("Tool:"))
        assertFalse(cleaned.contains("run_command"))
    }

    @Test
    fun `strips thai tool narration lines from replies`() {
        val reply = """
            ตรวจสอบโปรเจกต์เรียบร้อยแล้วครับ

            ใช้เครื่องมือ read_file เพื่ออ่านไฟล์
            เรียกใช้เครื่องมือ run_command
        """.trimIndent()
        val cleaned = ChatTextSanitizer.stripToolChatter(reply)
        assertEquals("ตรวจสอบโปรเจกต์เรียบร้อยแล้วครับ", cleaned)
    }

    @Test
    fun `strips mid-sentence tool chatter while keeping the useful sentences`() {
        val reply = "ผมกำลังใช้เครื่องมือ read_file อ่านโค้ดอยู่ครับ โปรเจกต์นี้ใช้ Jetpack Compose และไม่มีปัญหาเรื่องหน่วยความจำ"
        val cleaned = ChatTextSanitizer.stripToolChatter(reply)
        assertFalse("Mid-sentence tool narration must be removed", cleaned.contains("read_file"))
        assertTrue("The real answer must survive", cleaned.contains("Jetpack Compose"))
        assertFalse("No stray whitespace noise", cleaned.contains("  "))
    }

    @Test
    fun `keeps ordinary replies untouched`() {
        val reply = "ระบบพร้อมใช้งานครับ วันนี้มี 3 โปรเจกต์ที่ต้องดูแล"
        assertEquals(reply, ChatTextSanitizer.stripToolChatter(reply))
    }

    @Test
    fun `never returns an empty bubble when a reply is only tool chatter`() {
        val reply = "Tool: read_file\nUsed tool write_file"
        val cleaned = ChatTextSanitizer.stripToolChatter(reply)
        assertTrue("Fallback keeps the original instead of an empty message", cleaned.isNotBlank())
    }

    @Test
    fun `strips corrupted nullnullnull stream artifacts while keeping single null in code`() {
        val pureGarbage = "null".repeat(60)
        assertEquals("", ChatTextSanitizer.stripCorruptedNullRuns(pureGarbage))
        assertEquals("", ChatTextSanitizer.stripToolChatter(pureGarbage))
        assertEquals("", ChatTextSanitizer.stripRawToolMarkers("  null  "))

        val mixed = "nullnullnullnull Updated AgentDetailScreen cleanly.\nval fallback: String? = null"
        val cleaned = ChatTextSanitizer.stripToolChatter(mixed)
        assertFalse("Repeated null run must be removed", cleaned.contains("nullnull"))
        assertTrue("Real prose must survive", cleaned.contains("Updated AgentDetailScreen cleanly."))
        assertTrue("Legitimate single null in Kotlin must survive", cleaned.contains("val fallback: String? = null"))
    }

    // ── 2. GitHub skill installation parsing ──────────────────────────────────

    @Test
    fun `parses a github SKILL md with yaml front matter`() {
        val markdown = """
            ---
            name: Compose Performance Auditor
            description: Finds recomposition and allocation hot spots in Compose UI.
            tags: [compose, performance, android]
            ---

            # Compose Performance Auditor

            When editing Compose screens:
            - Hoist unstable lambdas out of recomposition scopes.
        """.trimIndent()
        val skill = AutoSkillProjectAnalyzer.parseMarkdownSkill(markdown, fallbackName = "SKILL.md")
        assertEquals("Compose Performance Auditor", skill.name)
        assertEquals("Finds recomposition and allocation hot spots in Compose UI.", skill.description)
        assertTrue(skill.tags.contains("compose"))
        assertTrue(skill.instructions.contains("Hoist unstable lambdas"))
        assertFalse("Remote skills must not be flagged as built-in", skill.isBuiltIn)
        assertTrue(skill.id.startsWith("custom-"))
    }

    @Test
    fun `falls back to filename and first body line when front matter is missing`() {
        val markdown = """
            # Release Checklist

            Verify versionCode bumps and changelog entries before shipping.
        """.trimIndent()
        val skill = AutoSkillProjectAnalyzer.parseMarkdownSkill(markdown, fallbackName = "release-checklist.md")
        assertEquals("release-checklist", skill.name)
        assertTrue(skill.description.contains("Verify versionCode bumps"))
        assertTrue(skill.tags.contains("release"))
    }

    // ── 3. Viewer language detection ──────────────────────────────────────────

    @Test
    fun `detects language badge for every common file type`() {
        val expected = mapOf(
            "Main.kt" to "KOTLIN",
            "App.java" to "JAVA",
            "build.gradle" to "GRADLE",
            "script.py" to "PYTHON",
            "index.ts" to "TYPESCRIPT",
            "app.js" to "JAVASCRIPT",
            "layout.xml" to "XML",
            "config.json" to "JSON",
            "SKILL.md" to "MARKDOWN",
            "run.sh" to "SHELL",
            "schema.sql" to "SQL",
            "main.rs" to "RUST",
        )
        expected.forEach { (fileName, badge) ->
            assertEquals("Badge for $fileName", badge, com.jarves.mh.multiagent.ui.detectFileLanguageBadge(fileName))
        }
        assertEquals("TEXT", com.jarves.mh.multiagent.ui.detectFileLanguageBadge("LICENSE"))
    }

    @Test
    fun `markdown files are recognised for the formatted document view`() {
        assertTrue(com.jarves.mh.multiagent.ui.isMarkdownFileName("README.md"))
        assertTrue(com.jarves.mh.multiagent.ui.isMarkdownFileName("notes.MARKDOWN"))
        assertFalse(com.jarves.mh.multiagent.ui.isMarkdownFileName("MainActivity.kt"))
    }
}
