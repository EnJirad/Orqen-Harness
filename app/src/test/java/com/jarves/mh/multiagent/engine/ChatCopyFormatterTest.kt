package com.jarves.mh.multiagent.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for Part 1 (Core Logic & Domain Models) of the "copy any part of the chat"
 * request:
 *
 *  - `plainText` turns a rendered markdown bubble into clean clipboard text while keeping fenced
 *    code blocks and snake_case identifiers intact.
 *  - `buildMessageCopy` / `buildSelectionCopy` produce the exact strings the UI hands to
 *    `ClipboardManager`, for whole messages and for arbitrary partial selections.
 *  - `hasPlanDumpReply` / `stripPlanDumpReply` keep the internal 6-step plan dump out of the
 *    Owner-facing reply.
 */
class ChatCopyFormatterTest {

    private val agentMessage = ChatCopyFormatter.ChatCopyMessage(
        speaker = "SPV",
        role = ChatCopyFormatter.SpeakerRole.AGENT,
        markdown = """
            **สรุปงานแล้ว** ดูรายละเอียดใน [คู่มือ](https://example.com/doc)

            ## ขั้นตอน
            - รัน `./gradlew test` ก่อน push
              * ตรวจ log ของ CI

            ```kotlin
            fun main() {
                println("read_file kept")
            }
            ```
        """.trimIndent(),
        timestampMillis = 3_600_000L,
    )

    // ==================== plainText ====================

    @Test
    fun `plainText strips markdown emphasis headings and link syntax but keeps the words`() {
        val out = ChatCopyFormatter.plainText(agentMessage.markdown)

        assertTrue("bold markers must be gone:\n$out", !out.contains("**"))
        assertTrue("heading marker must be gone:\n$out", !out.contains("##"))
        assertTrue("สรุปงานแล้ว missing:\n$out", out.contains("สรุปงานแล้ว"))
        assertTrue("link text missing:\n$out", out.contains("คู่มือ"))
        assertTrue("link url must stay readable:\n$out", out.contains("(https://example.com/doc)"))
    }

    @Test
    fun `plainText keeps fenced code bodies verbatim and drops the fence lines`() {
        val out = ChatCopyFormatter.plainText(agentMessage.markdown)

        assertFalse("fence markers must not leak into the clipboard:\n$out", out.contains("```"))
        assertTrue("code body missing:\n$out", out.contains("println(\"read_file kept\")"))
        assertTrue(
            "code indentation must be preserved:\n$out",
            out.contains("    println(\"read_file kept\")"),
        )
    }

    @Test
    fun `plainText keeps snake_case identifiers inside and outside inline code`() {
        val out = ChatCopyFormatter.plainText("เรียก **read_file** แล้วใช้ `git_revision` ต่อ my__var")

        assertTrue(out, out.contains("read_file"))
        assertTrue(out, out.contains("git_revision"))
        assertTrue("snake case outside code must survive: $out", out.contains("my__var"))
    }

    @Test
    fun `plainText normalizes bullets and block quotes for a clean clipboard paste`() {
        val out = ChatCopyFormatter.plainText(
            """
            > หมายเหตุสำคัญ
            * ข้อแรก
            + ข้อสอง
            ---
            ท้ายสุด
            """.trimIndent(),
        )

        assertEquals("หมายเหตุสำคัญ\n- ข้อแรก\n- ข้อสอง\nท้ายสุด", out)
    }

    @Test
    fun `plainText collapses vertical whitespace and returns empty for blank input`() {
        val out = ChatCopyFormatter.plainText("บรรทัดหนึ่ง\n\n\n\nบรรทัดสอง   \n")

        assertEquals("บรรทัดหนึ่ง\n\nบรรทัดสอง", out)
        assertEquals("", ChatCopyFormatter.plainText("   \n\n "))
    }

    // ==================== whole-message copy ====================

    @Test
    fun `buildMessageCopy prefixes the speaker and keeps the cleaned body`() {
        val copy = ChatCopyFormatter.buildMessageCopy(agentMessage)

        assertTrue(copy, copy.startsWith("SPV\n"))
        assertTrue(copy.contains("สรุปงานแล้ว"))
        assertFalse(copy.contains("**"))
    }

    @Test
    fun `buildMessageCopy honours speaker and timestamp options`() {
        val bodyOnly = ChatCopyFormatter.buildMessageCopy(
            agentMessage,
            ChatCopyFormatter.CopyOptions(includeSpeaker = false),
        )
        assertFalse("no speaker header expected:\n$bodyOnly", bodyOnly.startsWith("SPV"))

        val withStamp = ChatCopyFormatter.buildMessageCopy(
            agentMessage,
            ChatCopyFormatter.CopyOptions(includeSpeaker = true, includeTimestamp = true),
        )
        assertTrue("timestamp header expected:\n$withStamp", withStamp.startsWith("SPV · 01:00\n"))
    }

    @Test
    fun `buildMessageCopy falls back to the role label and skips empty messages`() {
        val unnamed = ChatCopyFormatter.buildMessageCopy(
            ChatCopyFormatter.ChatCopyMessage(
                speaker = "   ",
                role = ChatCopyFormatter.SpeakerRole.OWNER,
                markdown = "ช่วยแก้บั๊กนี้",
            ),
        )
        assertEquals("Owner\nช่วยแก้บั๊กนี้", unnamed)

        val empty = ChatCopyFormatter.buildMessageCopy(
            ChatCopyFormatter.ChatCopyMessage(speaker = "SPV", markdown = "   "),
        )
        assertEquals("", empty)
    }

    // ==================== partial selection copy ====================

    @Test
    fun `buildSelectionCopy keeps the exact selected words and trims surrounding noise`() {
        val selection = "   ส่วนที่เลือก กลางประโยค   \n  บรรทัดสองของส่วนที่เลือก  "

        val copy = ChatCopyFormatter.buildSelectionCopy(selection)

        assertEquals("ส่วนที่เลือก กลางประโยค\n  บรรทัดสองของส่วนที่เลือก", copy)
    }

    @Test
    fun `buildSelectionCopy keeps code indentation and collapses blank runs inside the selection`() {
        val selection = "fun a() {\n\n\n    return 1\n}\n\n"

        val copy = ChatCopyFormatter.buildSelectionCopy(selection)

        assertEquals("fun a() {\n\n    return 1\n}", copy)
    }

    @Test
    fun `buildSelectionCopy adds the speaker context when the source message is known`() {
        val copy = ChatCopyFormatter.buildSelectionCopy(
            selection = "เฉพาะส่วนนี้",
            source = agentMessage,
        )

        assertEquals("SPV\nเฉพาะส่วนนี้", copy)
    }

    // ==================== plan-dump guard ====================

    private val planDump = """
        วางแผนงานเสร็จแล้ว (6 ขั้นตอน):
        • #1 Part 1: Core Logic & Domain Models → Dev
        • #2 Part 1 Review & QA: Core Logic & Domain Models → SPV
        • #3 Part 2: UI Components & Screens → Specialist
    """.trimIndent()

    @Test
    fun `hasPlanDumpReply detects the raw six step dump the Owner rejected`() {
        assertTrue(ChatCopyFormatter.hasPlanDumpReply(planDump))
        assertTrue(
            ChatCopyFormatter.hasPlanDumpReply(
                "Plan is ready:\n1. Part 1: Core Logic & Domain Models",
            ),
        )
        assertFalse(
            ChatCopyFormatter.hasPlanDumpReply("ผมแก้ให้คัดลอกข้อความในแชทได้แล้ว กดค้างที่ข้อความเพื่อเลือก"),
        )
    }

    @Test
    fun `stripPlanDumpReply removes only boilerplate and keeps the real answer`() {
        val reply = planDump + "\n\nเริ่มทำ Part 1 ให้เลยนะครับ"

        val stripped = ChatCopyFormatter.stripPlanDumpReply(reply)

        assertEquals("เริ่มทำ Part 1 ให้เลยนะครับ", stripped)
        assertEquals("", ChatCopyFormatter.stripPlanDumpReply(planDump))
        assertEquals(
            "ข้อความปกติไม่ถูกตัด",
            ChatCopyFormatter.stripPlanDumpReply("ข้อความปกติไม่ถูกตัด"),
        )
    }
}
