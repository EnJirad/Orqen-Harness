package com.jarves.mh.multiagent.chat

import com.jarves.mh.multiagent.model.AgentState

/**
 * Pure-Kotlin AI context & prompt assembler scoped strictly to `(projectId, chatId)`.
 *
 * Guarantees:
 * - A new chat retains all project-level configuration (workspace files, team status, app settings,
 *   agent persona, and owner name) while carrying ZERO messages from any prior chat in the project.
 * - Subsequent turns in the same chat only include recent messages from that exact `(projectId, chatId)`.
 * - Each `(projectId, chatId, agentId)` receives a unique isolated AI `sessionId` so backend context
 *   managers and tool loops never cross-contaminate between chats.
 */
object ProjectChatContextAssembler {

    fun buildIsolatedAiSessionId(
        projectId: String,
        chatId: String,
        agentId: String,
    ): String = ProjectChatSessionKey(projectId, chatId).toAiSessionId(agentId)

    /**
     * Builds the recent discussion block strictly from [chatMessages] belonging to a single `(projectId, chatId)`.
     * Excludes [excludeMessageId] (such as the user message currently being answered) so the first turn
     * in a new chat produces an empty string and never injects stale history.
     */
    fun buildRecentDiscussionContext(
        chatMessages: List<GroupChatMessage>,
        ownerName: String,
        excludeMessageId: String? = null,
        maxMessages: Int = 8,
        maxCharsPerMessage: Int = 280,
    ): String {
        val eligible = if (excludeMessageId.isNullOrBlank()) {
            chatMessages
        } else {
            chatMessages.filterNot { it.id == excludeMessageId }
        }
        if (eligible.isEmpty()) return ""
        return eligible
            .takeLast(maxMessages.coerceAtLeast(0))
            .joinToString("\n") { m ->
                val who = if (m.senderSlot == null) ownerName else m.senderName
                "- $who: ${m.text.trim().take(maxCharsPerMessage)}"
            }
    }

    /**
     * Assembles the full Chat Mode consultation prompt for a single `(projectId, chatId)` turn.
     */
    fun buildChatConsultationPrompt(
        projectId: String,
        chatId: String,
        responder: AgentState,
        enabledAgents: List<AgentState>,
        ownerName: String,
        userMessage: String,
        chatMessages: List<GroupChatMessage>,
        currentUserMessageId: String? = null,
        isBusyWorker: Boolean = false,
        relayContextFromAgent: String? = null,
        settingsContext: String = "",
        workspaceFilesSummary: String = "",
        continuationAttempt: Int = 0,
        continuationHint: String? = null,
    ): String {
        val teamStatusSummary = enabledAgents.joinToString("\n") { a ->
            "- ${a.config.name} (${a.config.role.title}): ${if (a.isWorking) "กำลังทำงาน (${a.activityState.lastAction})" else "พักรออยู่"}"
        }
        val recentDiscussion = buildRecentDiscussionContext(
            chatMessages = chatMessages,
            ownerName = ownerName,
            excludeMessageId = currentUserMessageId,
        )
        return buildString {
            appendLine("You are ${responder.config.name} (${responder.config.role.title}) on this AI Team.")
            appendLine("INTERACTION MODE: CHAT_CONSULTATION (full read-only inspection & diagnostics).")
            appendLine("PROJECT CHAT SCOPE: project=$projectId | chat=$chatId")
            appendLine("You CAN use ALL inspection and diagnostic tools (list_dir, read_file, search_files, run_command for read-only checks/tests/diagnostics) to thoroughly inspect the project and answer the Owner accurately.")
            appendLine("The ONLY restriction in Chat Mode is that you MUST NOT create, edit, or delete source files; code modifications begin when the Owner switches to Task Mode or clicks Start.")
            appendLine("Owner's name (address the user as): $ownerName")
            appendLine("Your employee personality & tone: ${responder.config.effectivePersonality()}")
            appendLine("STRICT RULES IN CHAT MODE:")
            appendLine("- DO NOT create tasks, DO NOT delegate work, DO NOT modify/create/delete any files, and DO NOT claim you started building.")
            appendLine("- NEVER use emojis in your replies. Keep formatting clean and professional.")
            appendLine("- Explain in clear, plain, easy-to-understand language. When mentioning files, refer to them by short filename only (e.g. `MainActivity.kt` instead of long nested paths like `app/src/main/java/.../MainActivity.kt`) unless the Owner explicitly asks for full paths.")
            appendLine("- Act as an intelligent technical partner: understand the Owner's idea, ask useful clarifying questions, analyze requirements, suggest architecture, compare options, and help refine a complete specification.")
            if (recentDiscussion.isNotBlank()) {
                appendLine("- Remember and build upon the recent conversation context below.")
            } else {
                appendLine("- This is a fresh chat session in this project; treat this as a clean conversation without assuming prior chat messages.")
            }
            if (isBusyWorker) {
                appendLine("NOTE: You are currently working on an active background task (${responder.activityState.lastAction}). Answer $ownerName clearly and concisely while your active work continues uninterrupted.")
            }
            if (!relayContextFromAgent.isNullOrBlank()) {
                appendLine("NOTE: A teammate just responded to $ownerName and looped you in for your perspective:")
                appendLine(relayContextFromAgent.take(500))
                appendLine("Give your direct, concise technical input as ${responder.config.name} (${responder.config.role.title}) so both $ownerName and your teammate see your answer.")
            }
            if (recentDiscussion.isNotBlank()) {
                appendLine("Recent discussion context:")
                appendLine(recentDiscussion)
            }
            appendLine("Current team status:")
            appendLine(teamStatusSummary)
            if (settingsContext.isNotBlank()) {
                appendLine(settingsContext)
            }
            appendLine("Current workspace files:")
            appendLine(workspaceFilesSummary)
            appendLine()
            if (!continuationHint.isNullOrBlank()) {
                appendLine("YOUR PREVIOUS MESSAGE ($continuationAttempt) WAS INCOMPLETE:")
                appendLine("\"${continuationHint.take(500)}\"")
                appendLine("You only promised to check and then stopped, so $ownerName still has no answer.")
                appendLine("Now deliver the ACTUAL answer from what you already inspected: what is happening, why it is happening, and what you will do next. Do NOT promise to go check again.")
                appendLine()
            }
            appendLine("$ownerName said: \"$userMessage\"")
            appendLine("Reply naturally in the same language as $ownerName, addressing them as $ownerName, clearly helping refine their idea or answering their question concisely.")
        }
    }
}
