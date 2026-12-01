package com.jarves.mh.ui

/**
 * Decides whether a chat reply must be continued by the app itself.
 *
 * The failure this guards against: the model answers with "let me check…" and then simply stops.
 * The Owner is left without an answer and has to ask again. When [promisesOnly] is true the caller
 * runs another turn (bounded by [MAX_CONTINUATIONS]) that asks for the actual answer, and keeps the
 * typing indicator up so the conversation does not look idle.
 *
 * The check is deliberately conservative: a reply that asks the Owner a question, or already lists
 * concrete findings/next steps, counts as complete and is never continued.
 */
object ChatContinuationPolicy {

    /** How many extra turns one chat turn may run itself before it gives up quietly. */
    const val MAX_CONTINUATIONS = 2

    /** Replies longer than this are treated as substantive even if they contain a promise marker. */
    private const val MAX_PROMISE_ONLY_LENGTH = 700

    private val PROMISE_MARKERS = listOf(
        // Thai
        "เดี๋ยว", "รอสักครู่", "รอแป๊บ", "กำลังตรวจสอบ", "กำลังหาข้อมูล", "จะกลับมาบอก",
        "ไปตรวจสอบ", "จะไปดู", "ขอตรวจสอบ", "ตรวจสอบให้ก่อน", "ขอเวลา",
        // English
        "let me check", "let me look", "let me investigate", "i'll check", "i will check",
        "one moment", "give me a moment", "i'll get back", "i will get back",
    )

    private val COMPLETION_MARKERS = listOf("next step", "ขั้นตอนที่")

    /**
     * True when [reply] merely announces that the model will go and look something up.
     *
     * @param reply the assistant text of the current turn.
     */
    fun promisesOnly(reply: String): Boolean {
        val text = reply.trim()
        if (text.isEmpty() || text.length > MAX_PROMISE_ONLY_LENGTH) return false
        val lower = text.lowercase()
        if (PROMISE_MARKERS.none { lower.contains(it) }) return false
        // Asking the Owner something is a legitimate stopping point.
        if (text.contains("?")) return false
        return COMPLETION_MARKERS.none { lower.contains(it) }
    }
}
