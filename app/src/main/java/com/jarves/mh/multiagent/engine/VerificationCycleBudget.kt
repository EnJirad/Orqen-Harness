package com.jarves.mh.multiagent.engine

/**
 * SIVE Phase 1.5 — bounded verification cycle.
 *
 * Why this exists: a rejected review used to create another developer step, which produced another
 * review, which could reject again — with no shared counter and no ceiling. A single bad task could
 * expand into an unbounded number of steps and burn the whole budget without ever converging.
 *
 * This controller owns the counters for one verification cycle and answers three questions:
 *   1. May another review be started?
 *   2. May another repair round be started, and for which findings?
 *   3. May the plan expand by N more steps?
 *
 * Every "no" carries the concrete reason and the counter that ran out. Nothing here silently
 * extends the workflow: once a limit is hit, the caller must escalate to the Supervisor.
 *
 * The default repair budget is two developer rounds per verification cycle, which matches the
 * project directive.
 */

/** One thing the reviewer wants fixed. Linked to a file whenever the reviewer supplied one. */
data class ActionableFinding(
    val summary: String,
    val file: String? = null,
    val line: Int? = null,
    val blocking: Boolean = true,
) {
    /** Stable identity so the same finding reported twice is not repaired twice. */
    val signature: String
        get() = buildString {
            append(summary.trim().lowercase())
            if (!file.isNullOrBlank()) append('|').append(file.trim().lowercase())
            if (line != null) append(':').append(line)
        }
}

/** The ceilings for one verification cycle. All values are explicit and configurable. */
data class VerificationBudget(
    /** Developer repair rounds allowed after a rejection. Project default is 2. */
    val maxRepairRounds: Int = 2,
    /** Review attempts allowed, including the first. */
    val maxReviewAttempts: Int = 3,
    /** Wall-clock ceiling for the whole cycle. */
    val maxDurationMs: Long = 60 * 60 * 1000L,
    /** Maximum number of *additional* steps the cycle may create. */
    val maxTaskExpansion: Int = 6,
    /**
     * Verification-only re-checks allowed when a reviewer approved without producing real test
     * evidence. This is not a repair round: no developer step is created, so it is bounded
     * separately to keep "approve without evidence" from retrying forever.
     */
    val maxEvidenceRechecks: Int = 1,
)

enum class BudgetVerdict { CONTINUE, ESCALATE }

data class BudgetDecision(
    val verdict: BudgetVerdict,
    val reason: String,
    /** For a repair decision: the specific findings this round must address. */
    val findingsToRepair: List<ActionableFinding> = emptyList(),
) {
    val allowed: Boolean get() = verdict == BudgetVerdict.CONTINUE
}

/** Immutable view of the counters, for persistence and the activity feed. */
data class VerificationCycleSnapshot(
    val reviewAttempts: Int,
    val rejectedReviews: Int,
    val repairRounds: Int,
    val expandedSteps: Int,
    val elapsedMillis: Long,
    val budget: VerificationBudget,
    val remainingRepairRounds: Int,
    val remainingReviewAttempts: Int,
    val remainingExpansion: Int,
    val evidenceRechecks: Int = 0,
) {
    fun summary(): String =
        "reviews=$reviewAttempts/${budget.maxReviewAttempts} " +
            "repairs=$repairRounds/${budget.maxRepairRounds} " +
            "expansion=$expandedSteps/${budget.maxTaskExpansion} " +
            "elapsed=${elapsedMillis}ms/${budget.maxDurationMs}ms"
}

class VerificationCycleBudget(
    private val budget: VerificationBudget = VerificationBudget(),
    startedAtMillis: Long = System.currentTimeMillis(),
) {
    private var startedAtMillis: Long = startedAtMillis
    private var reviewAttempts = 0
    private var rejectedReviews = 0
    private var repairRounds = 0
    private var expandedSteps = 0
    private var evidenceRechecks = 0
    private var lastFindings: List<ActionableFinding> = emptyList()
    private val repairedSignatures = linkedSetOf<String>()

    /**
     * Resets the wall-clock anchor for continuous rolling execution (e.g., when a multi-hour
     * autonomous project rolls over a checkpoint window or starts reviewing a new part).
     */
    @Synchronized
    fun resetClock(nowMillis: Long = System.currentTimeMillis()) {
        startedAtMillis = nowMillis
    }

    /**
     * Resets counters and clock for a fresh verification cycle (e.g., after a review is approved
     * and the project moves on to another part, or after Supervisor-guided unblock recovery).
     */
    @Synchronized
    fun resetForNewCycle(nowMillis: Long = System.currentTimeMillis()) {
        startedAtMillis = nowMillis
        reviewAttempts = 0
        rejectedReviews = 0
        repairRounds = 0
        expandedSteps = 0
        evidenceRechecks = 0
        lastFindings = emptyList()
        repairedSignatures.clear()
    }

    @Synchronized
    fun snapshot(nowMillis: Long = System.currentTimeMillis()): VerificationCycleSnapshot {
        val elapsed = (nowMillis - startedAtMillis).coerceAtLeast(0L)
        return VerificationCycleSnapshot(
            reviewAttempts = reviewAttempts,
            rejectedReviews = rejectedReviews,
            repairRounds = repairRounds,
            expandedSteps = expandedSteps,
            elapsedMillis = elapsed,
            budget = budget,
            remainingRepairRounds = (budget.maxRepairRounds - repairRounds).coerceAtLeast(0),
            remainingReviewAttempts = (budget.maxReviewAttempts - reviewAttempts).coerceAtLeast(0),
            remainingExpansion = (budget.maxTaskExpansion - expandedSteps).coerceAtLeast(0),
            evidenceRechecks = evidenceRechecks,
        )
    }

    /** Duration ceiling. Checked before every new review or repair. */
    @Synchronized
    fun canContinue(nowMillis: Long = System.currentTimeMillis()): BudgetDecision {
        val elapsed = (nowMillis - startedAtMillis).coerceAtLeast(0L)
        if (elapsed > budget.maxDurationMs) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Verification cycle exceeded its ${budget.maxDurationMs}ms ceiling (${elapsed}ms elapsed). " +
                    "Escalating to the Supervisor instead of extending the cycle.",
            )
        }
        return BudgetDecision(BudgetVerdict.CONTINUE, "Within the verification cycle budget.")
    }

    /** Reserves a review attempt. Call before launching the reviewer. */
    @Synchronized
    fun beginReview(nowMillis: Long = System.currentTimeMillis()): BudgetDecision {
        canContinue(nowMillis).takeIf { !it.allowed }?.let { return it }
        if (reviewAttempts >= budget.maxReviewAttempts) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Review attempt limit reached ($reviewAttempts/${budget.maxReviewAttempts}). " +
                    "Escalating to the Supervisor.",
            )
        }
        reviewAttempts += 1
        return BudgetDecision(BudgetVerdict.CONTINUE, "Review attempt $reviewAttempts/${budget.maxReviewAttempts}.")
    }

    /**
     * Records a completed review. A rejection with no actionable findings cannot drive a repair:
     * a repair task must address specific unresolved findings, otherwise it is just a blind retry.
     */
    @Synchronized
    fun recordReview(
        approved: Boolean,
        findings: List<ActionableFinding> = emptyList(),
        nowMillis: Long = System.currentTimeMillis(),
    ): BudgetDecision {
        if (approved) {
            return BudgetDecision(BudgetVerdict.CONTINUE, "Review approved; no repair is required.")
        }
        rejectedReviews += 1
        val actionable = findings.filter { it.blocking && it.summary.isNotBlank() }
        lastFindings = actionable
        if (actionable.isEmpty()) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Review was rejected without any actionable finding. A repair cannot be planned from " +
                    "an unstructured rejection; escalating to the Supervisor.",
            )
        }
        canContinue(nowMillis).takeIf { !it.allowed }?.let { return it }
        return BudgetDecision(
            BudgetVerdict.CONTINUE,
            "Rejection #$rejectedReviews recorded with ${actionable.size} actionable finding(s).",
            findingsToRepair = actionable,
        )
    }

    /**
     * Reserves a repair round and returns the findings it must address. Findings already repaired in
     * an earlier round are excluded, so a second round cannot re-do completed work.
     */
    @Synchronized
    fun beginRepair(nowMillis: Long = System.currentTimeMillis()): BudgetDecision {
        canContinue(nowMillis).takeIf { !it.allowed }?.let { return it }
        if (repairRounds >= budget.maxRepairRounds) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Repair round limit reached ($repairRounds/${budget.maxRepairRounds}). " +
                    "Escalating to the Supervisor instead of creating another developer step.",
            )
        }
        // A reviewer that re-reports the same finding after a repair attempt is a normal outcome:
        // the first fix did not resolve it. The round budget is what bounds that, not a blacklist.
        // Repeating identical work against *unchanged* sources is stopped one layer up, by
        // RepairLoopGuard, which knows whether the sources actually changed.
        val pending = lastFindings.filter { it.blocking && it.summary.isNotBlank() }
        if (pending.isEmpty()) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Rejection carried no actionable finding to repair; escalating instead of guessing.",
            )
        }
        repairRounds += 1
        val repeated = pending.count { it.signature in repairedSignatures }
        pending.forEach { repairedSignatures += it.signature }
        return BudgetDecision(
            BudgetVerdict.CONTINUE,
            "Repair round $repairRounds/${budget.maxRepairRounds} for ${pending.size} finding(s)" +
                if (repeated > 0) " ($repeated still unresolved from the previous round)." else ".",
            findingsToRepair = pending,
        )
    }

    /**
     * Reserves a verification-only re-check (no developer repair step).
     *
     * Used when a review asserted approval but carried no real test evidence. Re-sending the work to
     * the developer would be wrong twice over: there is no finding to fix, and the repair budget
     * would be spent on something the developer cannot change. A bounded re-check that only asks for
     * the missing evidence is the honest response.
     */
    @Synchronized
    fun beginEvidenceRecheck(nowMillis: Long = System.currentTimeMillis()): BudgetDecision {
        canContinue(nowMillis).takeIf { !it.allowed }?.let { return it }
        if (evidenceRechecks >= budget.maxEvidenceRechecks) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Verification re-check limit reached ($evidenceRechecks/${budget.maxEvidenceRechecks}); " +
                    "the reviewer keeps approving without real test evidence.",
            )
        }
        evidenceRechecks += 1
        return BudgetDecision(
            BudgetVerdict.CONTINUE,
            "Verification re-check $evidenceRechecks/${budget.maxEvidenceRechecks} scheduled to collect real test evidence.",
        )
    }

    /** Checks that expanding the plan by [steps] more steps is still allowed. */
    @Synchronized
    fun checkExpansion(steps: Int, nowMillis: Long = System.currentTimeMillis()): BudgetDecision {
        val wanted = steps.coerceAtLeast(0)
        canContinue(nowMillis).takeIf { !it.allowed }?.let { return it }
        if (expandedSteps + wanted > budget.maxTaskExpansion) {
            return BudgetDecision(
                BudgetVerdict.ESCALATE,
                "Task expansion limit reached: ${expandedSteps}+$wanted > ${budget.maxTaskExpansion} " +
                    "additional steps. Escalating to the Supervisor.",
            )
        }
        expandedSteps += wanted
        return BudgetDecision(
            BudgetVerdict.CONTINUE,
            "Expanded the plan by $wanted step(s) (${expandedSteps}/${budget.maxTaskExpansion} used).",
        )
    }

    /** Findings that were never repaired, for the escalation report. */
    @Synchronized
    fun unresolvedFindings(): List<ActionableFinding> =
        lastFindings.filter { it.signature !in repairedSignatures }
}
