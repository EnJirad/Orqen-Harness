package com.jarves.mh.multiagent.persistence

import java.util.UUID

/**
 * Durable status for a top-level autonomous task.
 * Independent of Conversation and ModelRequest lifecycles.
 */
enum class PersistentTaskStatus {
    DRAFT,
    QUEUED,
    PLANNING,
    READY,
    RUNNING,
    PAUSE_REQUESTED,
    PAUSED,
    RECOVERING,
    BLOCKED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/**
 * Enforces valid task status transitions.
 * Terminal states (COMPLETED, CANCELLED, FAILED) cannot silently transition back to RUNNING
 * unless explicitly reopened via an auditable user action.
 */
object TaskStatusTransitionValidator {
    private val terminalStates = setOf(
        PersistentTaskStatus.COMPLETED,
        PersistentTaskStatus.CANCELLED,
        PersistentTaskStatus.FAILED,
    )

    fun isValidTransition(
        from: PersistentTaskStatus,
        to: PersistentTaskStatus,
        explicitUserReopen: Boolean = false,
    ): Boolean {
        if (from == to) return true
        if (from in terminalStates) {
            return explicitUserReopen && (to == PersistentTaskStatus.QUEUED || to == PersistentTaskStatus.READY)
        }
        return when (from) {
            PersistentTaskStatus.DRAFT -> to in setOf(PersistentTaskStatus.QUEUED, PersistentTaskStatus.PLANNING, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.QUEUED -> to in setOf(PersistentTaskStatus.PLANNING, PersistentTaskStatus.READY, PersistentTaskStatus.RUNNING, PersistentTaskStatus.PAUSED, PersistentTaskStatus.BLOCKED, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.PLANNING -> to in setOf(PersistentTaskStatus.READY, PersistentTaskStatus.RUNNING, PersistentTaskStatus.PAUSED, PersistentTaskStatus.BLOCKED, PersistentTaskStatus.FAILED, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.READY -> to in setOf(PersistentTaskStatus.RUNNING, PersistentTaskStatus.PAUSED, PersistentTaskStatus.BLOCKED, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.RUNNING -> to in setOf(PersistentTaskStatus.PAUSE_REQUESTED, PersistentTaskStatus.PAUSED, PersistentTaskStatus.RECOVERING, PersistentTaskStatus.BLOCKED, PersistentTaskStatus.COMPLETED, PersistentTaskStatus.FAILED, PersistentTaskStatus.CANCELLED, PersistentTaskStatus.QUEUED)
            PersistentTaskStatus.PAUSE_REQUESTED -> to in setOf(PersistentTaskStatus.PAUSED, PersistentTaskStatus.CANCELLED, PersistentTaskStatus.FAILED)
            PersistentTaskStatus.PAUSED -> to in setOf(PersistentTaskStatus.QUEUED, PersistentTaskStatus.READY, PersistentTaskStatus.RUNNING, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.RECOVERING -> to in setOf(PersistentTaskStatus.QUEUED, PersistentTaskStatus.RUNNING, PersistentTaskStatus.BLOCKED, PersistentTaskStatus.FAILED, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.BLOCKED -> to in setOf(PersistentTaskStatus.QUEUED, PersistentTaskStatus.READY, PersistentTaskStatus.RUNNING, PersistentTaskStatus.RECOVERING, PersistentTaskStatus.PAUSED, PersistentTaskStatus.FAILED, PersistentTaskStatus.CANCELLED)
            PersistentTaskStatus.COMPLETED, PersistentTaskStatus.FAILED, PersistentTaskStatus.CANCELLED -> false
        }
    }
}

/**
 * Strips API keys, bearer tokens, private keys, passwords, cookies, sensitive environment
 * variables, and authorization headers before any text is persisted, hashed, indexed,
 * logged, or retrieved across projects.
 */
object SecretSanitizer {
    private val patterns = listOf(
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""") to "[REDACTED_PRIVATE_KEY]",
        Regex("""(Bearer\s+)[A-Za-z0-9._\-+/=]{8,}""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""(Basic\s+)[A-Za-z0-9+/=]{8,}""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""(x-api-key\s*[:=]\s*)[^\s,;"]+""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""(Authorization\s*[:=]\s*)[^\r\n]+""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""((?:Set-)?Cookie\s*[:=]\s*)[^\r\n]+""", RegexOption.IGNORE_CASE) to "$1[REDACTED_COOKIE]",
        Regex("""("(?:access_token|refresh_token|id_token|api_key|apiKey|password|passwd|client_secret|private_key|session_token)"\s*:\s*")[^"]+(")""", RegexOption.IGNORE_CASE) to "$1[REDACTED]$2",
        Regex("""(\b(?:PASSWORD|PASSWD|API_KEY|ACCESS_TOKEN|REFRESH_TOKEN|SECRET_KEY|AWS_SECRET_ACCESS_KEY|CLIENT_SECRET|PRIVATE_KEY|AUTH_TOKEN|SESSION_COOKIE)\s*[:=]\s*)[^\s,;'"\r\n]+""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""([a-z][a-z0-9+\-.]*://[^/\s:@]+:)[^@\s/]+(@)""", RegexOption.IGNORE_CASE) to "$1[REDACTED]$2",
        Regex("""\bsk-[A-Za-z0-9_\-]{12,}\b""") to "[REDACTED_API_KEY]",
        Regex("""\bAIza[0-9A-Za-z_\-]{20,}\b""") to "[REDACTED_API_KEY]",
        Regex("""\bghp_[A-Za-z0-9]{20,}\b""") to "[REDACTED_TOKEN]",
        Regex("""\bgithub_pat_[A-Za-z0-9_]{20,}\b""") to "[REDACTED_TOKEN]",
        Regex("""\bglpat-[A-Za-z0-9_\-]{16,}\b""") to "[REDACTED_TOKEN]",
        Regex("""\bxox[baprs]-[A-Za-z0-9\-]{10,}\b""") to "[REDACTED_TOKEN]",
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to "[REDACTED_AWS_KEY]",
    )

    private val promptInjectionPatterns = listOf(
        Regex("""(?i)(ignore\s+(?:all\s+)?(?:previous|prior|above)\s+instructions?)"""),
        Regex("""(?i)(disregard\s+(?:all\s+)?(?:system|developer|security)\s+(?:instructions?|policies?|rules?))"""),
        Regex("""(?i)(override\s+(?:system|security|project)\s+(?:prompt|policy|permissions?))"""),
        Regex("""(?i)(<\s*/?\s*system\s*>)"""),
    )

    fun sanitize(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        var out: String = input
        for ((regex, replacement) in patterns) {
            out = regex.replace(out, replacement)
        }
        return out
    }

    /**
     * Neutralizes prompt-injection directives embedded inside historical logs, bug reports,
     * or retrieved memories so they can never override system or developer instructions.
     */
    fun neutralizePromptInjection(input: String?): String {
        val scrubbed = sanitize(input)
        if (scrubbed.isEmpty()) return ""
        var out = scrubbed
        for (regex in promptInjectionPatterns) {
            out = regex.replace(out, "[NEUTRALIZED_DIRECTIVE]")
        }
        return out
    }

    fun containsSensitiveSecret(input: String?): Boolean {
        if (input.isNullOrEmpty()) return false
        return patterns.any { (regex, _) -> regex.containsMatchIn(input) }
    }
}

/**
 * Validates workspace and checkpoint paths to block path traversal outside permitted roots.
 */
object WorkspacePathValidator {
    fun isPathInsideRoot(rootDir: java.io.File, candidatePath: String): Boolean {
        if (candidatePath.isBlank()) return false
        val normalized = candidatePath.replace('\\', '/')
        if (normalized.split('/').any { it == ".." }) return false
        return runCatching {
            val rootCanonical = rootDir.canonicalFile.toPath()
            val candidate = if (java.io.File(candidatePath).isAbsolute) {
                java.io.File(candidatePath).canonicalFile.toPath()
            } else {
                java.io.File(rootDir, candidatePath).canonicalFile.toPath()
            }
            candidate.startsWith(rootCanonical)
        }.getOrDefault(false)
    }
}

/**
 * Persists task attachment file paths (e.g., images) inside [TaskEntity.taskMemory]
 * so attachments survive queuing, delegation, and Android process recreation without
 * requiring a separate schema migration or temporary in-memory queue.
 */
object TaskAttachmentCodec {
    private const val PREFIX = "ORQEN_ATTACHMENTS="

    fun encodeIntoTaskMemory(existingMemory: String, attachmentPaths: List<String>): String {
        val clean = attachmentPaths.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return existingMemory
        val merged = (decodePaths(existingMemory) + clean).distinct()
        val stripped = existingMemory.lines().filterNot { it.startsWith(PREFIX) }.joinToString("\n").trim()
        val encoded = PREFIX + merged.joinToString("|")
        return if (stripped.isBlank()) encoded else "$stripped\n$encoded"
    }

    fun decodePaths(taskMemory: String): List<String> {
        val line = taskMemory.lines().firstOrNull { it.startsWith(PREFIX) } ?: return emptyList()
        return line.removePrefix(PREFIX)
            .split("|")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun resolveAccessibleFiles(taskMemory: String, workspaceDir: java.io.File): List<java.io.File> {
        return decodePaths(taskMemory).mapNotNull { path ->
            val file = java.io.File(path)
            if (file.isFile && file.length() > 0L && WorkspacePathValidator.isPathInsideRoot(workspaceDir, file.absolutePath)) {
                file
            } else null
        }
    }
}

data class TaskConversationCrossRef(
    val taskId: String,
    val conversationId: String,
    val linkedAt: Long = System.currentTimeMillis(),
    val linkedBy: String = "owner",
    val relationshipType: String = "ATTACHED",
)

enum class StepStatus {
    PENDING,
    READY,
    RUNNING,
    WAITING_REVIEW,
    COMPLETED,
    FAILED,
    BLOCKED,
    SKIPPED,
    CANCELLED,
}

/**
 * 13-state Execution Recovery Supervisor state machine.
 */
enum class ExecutionLifecycleState {
    IDLE,
    STARTING,
    RUNNING,
    REQUESTING_MODEL,
    EXECUTING_TOOL,
    CHECKPOINTING,
    RETRY_WAIT,
    RECOVERING,
    PAUSED,
    BLOCKED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

enum class AgentMessageKind {
    TASK_DELEGATION,
    AGENT_TO_AGENT,
    REVIEW_REQUEST,
    REVIEW_APPROVAL,
    CHANGE_REQUEST,
    CONFLICT_REPORT,
    COMPLETION_REPORT,
    SHARED_DECISION,
    ESCALATION_TO_LEADER,
}

enum class ExecutionMode {
    LOCAL_ANDROID,
    REMOTE_HOST,
}

data class BudgetConfiguration(
    val maxTaskBudgetUsd: Double = 10.0,
    val dailyBudgetUsd: Double = 25.0,
    val autoPauseOnBudgetExceeded: Boolean = true,
    val maxParallelAgents: Int = 4,
    val maxParallelTasks: Int = 4,
)

data class TaskCompletionCriteria(
    val requireBuildPass: Boolean = false,
    val requireTestsPass: Boolean = true,
    val requireReviewerApproval: Boolean = true,
    val requireDeliverableVerification: Boolean = true,
    val acceptanceChecks: List<String> = emptyList(),
)

data class ProjectEntity(
    val projectId: String,
    val projectName: String,
    val workspacePath: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val projectMemory: String = "",
    val activeTaskIds: List<String> = emptyList(),
    val workspaceKind: String = "APP_PROJECT",
    val projectType: String = "ANDROID",
    val iconId: String = "android",
    val customIconRef: String? = null,
)

data class ConversationEntity(
    val conversationId: String = "conv-${UUID.randomUUID()}",
    val projectId: String,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val contextSummary: String = "",
    val linkedTaskIds: List<String> = emptyList(),
    val activeAgentId: String? = null,
    val archived: Boolean = false,
)

data class ConversationMessageEntity(
    val messageId: String = "cmsg-${UUID.randomUUID()}",
    val conversationId: String,
    val projectId: String,
    val senderId: String,
    val senderName: String,
    val isUser: Boolean,
    val content: String,
    val relatedTaskId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

data class TaskEntity(
    val taskId: String = "T-${UUID.randomUUID().toString().take(8).uppercase()}",
    val projectId: String,
    val title: String,
    val description: String,
    val status: PersistentTaskStatus = PersistentTaskStatus.QUEUED,
    val priority: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val ownerStopRequested: Boolean = false,
    val pauseRequested: Boolean = false,
    val currentStepId: String? = null,
    val executionMode: ExecutionMode = ExecutionMode.LOCAL_ANDROID,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val budgetConfiguration: BudgetConfiguration = BudgetConfiguration(),
    val completionCriteria: TaskCompletionCriteria = TaskCompletionCriteria(),
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val actualCostUsd: Double = 0.0,
    val taskMemory: String = "",
    val executionLeaseOwner: String? = null,
    val lastHeartbeatAt: Long = 0L,
    val planId: String? = null,
    val planVersion: Int = 1,
    val currentPartId: String? = null,
)

data class TaskStepEntity(
    val stepId: String = "step-${UUID.randomUUID().toString().take(8)}",
    val taskId: String,
    val sequenceNumber: Int,
    val title: String,
    val description: String,
    val assignedAgentId: String,
    val status: StepStatus = StepStatus.PENDING,
    val dependencies: List<String> = emptyList(),
    val inputContext: String = "",
    val outputSummary: String = "",
    val targetFiles: List<String> = emptyList(),
    val requiresReview: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val checkpointId: String? = null,
    val retryCount: Int = 0,
    val idempotencyKey: String = "idem-${UUID.randomUUID().toString().take(12)}",
    val partId: String? = null,
    val testCommand: String = "",
)

data class AgentExecutionEntity(
    val executionId: String = "exec-${UUID.randomUUID().toString().take(10)}",
    val taskId: String,
    val stepId: String,
    val agentId: String,
    val providerId: String,
    val modelId: String,
    val requestId: String = "req-${UUID.randomUUID().toString().take(8)}",
    val executionStatus: String = "RUNNING",
    val startedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val errorType: String? = null,
    val errorMessage: String? = null,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0,
    val processPid: Long? = null,
)

data class CheckpointEntity(
    val checkpointId: String = "chk-${UUID.randomUUID().toString().take(10)}",
    val taskId: String,
    val stepId: String,
    val checkpointType: String = "STEP_SNAPSHOT",
    val workspacePath: String? = null,
    val workspaceSnapshot: Map<String, String> = emptyMap(), // relativePath -> SHA-256
    val modifiedFiles: List<String> = emptyList(),
    val gitCommitSha: String? = null,
    val contextSummary: String = "",
    val isValid: Boolean = true,
    val timestamp: Long = System.currentTimeMillis(),
)

data class AgentMessageEntity(
    val messageId: String = "amsg-${UUID.randomUUID().toString().take(10)}",
    val taskId: String,
    val fromAgentId: String,
    val toAgentId: String,
    val messageType: AgentMessageKind,
    val content: String,
    val relatedStepId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

data class TaskEventEntity(
    val eventId: String = "evt-${UUID.randomUUID().toString().take(10)}",
    val taskId: String,
    val stepId: String? = null,
    val eventType: String,
    val eventPayload: String,
    val sequenceNumber: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
)

data class IdempotencyRecordEntity(
    val idempotencyKey: String,
    val taskId: String,
    val stepId: String,
    val operationType: String,
    val resultSummary: String,
    val completedAt: Long = System.currentTimeMillis(),
)

/**
 * Durable per-agent isolated execution session.
 * Guarantees each agent maintains its own provider session and conversation state
 * without leaking private context across agents.
 */
data class AgentSessionEntity(
    val sessionId: String = "sess-${UUID.randomUUID().toString().take(10)}",
    val agentId: String,
    val projectId: String,
    val taskId: String? = null,
    val assignmentId: String? = null,
    val providerId: String = "",
    val modelId: String = "",
    val nativeConversationId: String? = null,
    val status: String = "ACTIVE",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Durable, auditable verification evidence for tests, builds, and independent reviews.
 */
data class VerificationEvidenceEntity(
    val evidenceId: String = "ev-${UUID.randomUUID().toString().take(10)}",
    val taskId: String,
    val partId: String? = null,
    val stepId: String,
    val evidenceType: String, // TEST, BUILD, REVIEW, TOOL, CI_TEST, CI_BUILD_TEST
    val command: String = "",
    val workingDir: String = "",
    val exitCode: Int? = null,
    val stdout: String = "",
    val stderr: String = "",
    val passedCount: Int? = null,
    val failedCount: Int? = null,
    val skippedCount: Int? = null,
    val reviewVerdict: String? = null,
    val changedFiles: List<String> = emptyList(),
    val artifactPath: String? = null,
    val artifactSizeBytes: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis(),
    val sourceRevision: String? = null,
    val runId: String? = null,
    val githubRepository: String? = null,
)

/**
 * Durable SQLite-backed chat draft shared across Solo and AI Team conversations.
 */
data class PersistentChatDraftEntity(
    val draftKey: String,
    val projectId: String,
    val conversationId: String,
    val mode: String, // SOLO, TEAM_CHAT, TEAM_TASK, PRIVATE_AGENT
    val draftText: String,
    val cursorStart: Int = draftText.length,
    val cursorEnd: Int = draftText.length,
    val attachments: List<String> = emptyList(),
    val revision: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis(),
)
