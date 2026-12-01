package com.jarves.mh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "model stops after 'let me check'" fix.
 *
 * When [ChatContinuationPolicy.promisesOnly] is true ORQEN runs another turn by itself so the Owner
 * gets the answer without prompting again; everything else must be treated as a finished answer.
 */
class ChatContinuationPolicyTest {

    @Test
    fun thaiPromiseToCheckIsContinued() {
        assertTrue(ChatContinuationPolicy.promisesOnly("เดี๋ยวผมเช็คหลักฐานจริงใน workspace ให้ก่อนครับ"))
        assertTrue(ChatContinuationPolicy.promisesOnly("กำลังตรวจสอบอยู่ครับ"))
        assertTrue(ChatContinuationPolicy.promisesOnly("รอสักครู่ กำลังหาข้อมูลให้นะครับ"))
    }

    @Test
    fun englishPromiseToCheckIsContinued() {
        assertTrue(ChatContinuationPolicy.promisesOnly("Let me check the workspace before answering."))
        assertTrue(ChatContinuationPolicy.promisesOnly("One moment, I'll investigate the build logs."))
    }

    @Test
    fun replyThatAsksTheOwnerAQuestionIsComplete() {
        assertFalse(
            ChatContinuationPolicy.promisesOnly(
                "เดี๋ยวผมเช็คให้ครับ แต่ขอถามก่อนว่าให้รันบนเครื่องไหน?",
            ),
        )
        assertFalse(ChatContinuationPolicy.promisesOnly("Let me check — which branch should I use?"))
    }

    @Test
    fun replyThatAlreadyGivesFindingsIsComplete() {
        assertFalse(
            ChatContinuationPolicy.promisesOnly(
                "เดี๋ยวผมสรุปให้ครับ ปัญหาคือ partial download เสีย checksum ขั้นตอนที่ 1 คือลบ .part",
            ),
        )
        assertFalse(
            ChatContinuationPolicy.promisesOnly(
                "Let me explain: the build failed because submodules are empty. Next step: run submodule update.",
            ),
        )
    }

    @Test
    fun ordinaryAnswersAreNotContinued() {
        assertFalse(ChatContinuationPolicy.promisesOnly("สร้างโปรเจกต์ใหม่เรียบร้อยแล้วครับ"))
        assertFalse(ChatContinuationPolicy.promisesOnly("The APK is 71 MB and includes libproot.so."))
        assertFalse(ChatContinuationPolicy.promisesOnly(""))
        assertFalse(ChatContinuationPolicy.promisesOnly("   "))
    }

    @Test
    fun veryLongRepliesAreTreatedAsSubstantive() {
        val long = "เดี๋ยวผมเช็คให้ " + "รายละเอียด ".repeat(200)
        assertFalse(ChatContinuationPolicy.promisesOnly(long))
    }

    @Test
    fun continuationBudgetIsBounded() {
        assertEquals(2, ChatContinuationPolicy.MAX_CONTINUATIONS)
    }
}
