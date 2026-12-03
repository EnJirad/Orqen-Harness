package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.TaskEntity
import com.jarves.mh.runtime.CoreAgentPolicy
import com.jarves.mh.runtime.WorkspaceToolExecutor
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Measured evidence for the lean-execution audit.
 *
 * This test does not assert an arbitrary token number. It builds the *real* production artefacts
 * that every Task-Mode model request is assembled from — the compiled plan, its persisted Part
 * specification, the persisted step row, and [TaskContextBuilder] — and prints their exact sizes
 * with a `BENCH|` prefix so a CI run records before/after numbers from the same harness.
 *
 * What it measures:
 *  1. how many steps one user request fans out into (single-agent-first check),
 *  2. the per-step context a worker actually receives,
 *  3. how many times the Part specification is repeated inside that context,
 *  4. whether the real step instructions survive the context cap,
 *  5. the static per-request cost (system instruction + tool schemas).
 */
class LeanExecutionContextBenchmarkTest {

    private val simpleObjective = "Fix the null pointer crash in the settings screen when the user taps Save"
    private val complexObjective =
        "Build a full Android notes app with a Room database, full-text search, tags, and PDF export"

    private fun workspace(): File {
        val ws = File.createTempFile("lean-bench", "").let { f ->
            f.delete()
            File(f.parentFile, "lean-bench-${System.nanoTime()}").apply { mkdirs() }
        }
        // A minimal but realistic project skeleton so workspace inspection is not degenerate.
        File(ws, "app/src/main/java/com/example/notes").mkdirs()
        File(ws, "app/src/test/java/com/example/notes").mkdirs()
        File(ws, "app/build.gradle.kts").writeText("// android app module\n")
        File(ws, "settings.gradle.kts").writeText("// settings\n")
        listOf("MainActivity.kt", "NotesRepository.kt", "NoteDao.kt", "NoteEntity.kt", "NotesViewModel.kt")
            .forEach { File(ws, "app/src/main/java/com/example/notes/$it").writeText("// $it\n") }
        File(ws, "app/src/test/java/com/example/notes/NotesRepositoryTest.kt").writeText("// test\n")
        return ws
    }

    private fun workspaceAndPlan(objective: String, forceParallel: Boolean): Pair<File, MultiPartExecutionPlan> {
        val ws = workspace()
        val plan = MultiPartPlanManager.createPlan(
            projectId = "proj-lean",
            taskId = "T-LEAN",
            projectName = "LeanNotes",
            objective = objective,
            workspaceDir = ws,
            isAndroidProject = true,
            coderAgentIds = listOf("agent-02", "agent-03", "agent-04"),
            forceParallelAllAgents = forceParallel,
        )
        MultiPartPlanManager.persistPlan(ws, plan)
        return ws to (MultiPartPlanManager.loadPlan(ws) ?: plan)
    }

    /** Compiles the plan into the steps the runtime actually executes. */
    private fun stepsOf(ws: File, plan: MultiPartExecutionPlan): Int {
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(
            projectId = "proj-lean",
            projectName = "LeanNotes",
            workspacePath = ws.absolutePath,
            projectType = "ANDROID",
        )
        store.upsertProject(project)
        val taskPlan = DynamicTeamPlanCompiler().planFromMultiPart(project, plan, ws)
        return taskPlan.steps.size
    }

    private fun persistTask(ws: File, plan: MultiPartExecutionPlan): Pair<InMemoryOrqenTaskStore, TaskEntity> {
        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(
            projectId = "proj-lean",
            projectName = "LeanNotes",
            workspacePath = ws.absolutePath,
            projectType = "ANDROID",
        )
        store.upsertProject(project)
        val compiler = DynamicTeamPlanCompiler()
        val taskPlan = compiler.planFromMultiPart(project, plan, ws)
        val task = compiler.persistPlan(store = store, projectId = project.projectId, plan = taskPlan, planId = plan.planId)
        return store to task
    }

    private fun bench(key: String, value: Any) {
        println("BENCH|$key=$value")
    }

    // -----------------------------------------------------------------------------------------
    // 1. Fan-out: how many model-executed steps one request becomes
    // -----------------------------------------------------------------------------------------

    @Test
    fun `measure step fan out for simple and complex objectives`() {
        val (simpleWs, simpleForced) = workspaceAndPlan(simpleObjective, forceParallel = true)
        val (_, simpleNormal) = workspaceAndPlan(simpleObjective, forceParallel = false)
        val (complexWs, complexForced) = workspaceAndPlan(complexObjective, forceParallel = true)

        bench("simple_parts_forced_parallel", simpleForced.parts.size)
        bench("simple_parts_normal", simpleNormal.parts.size)
        bench("complex_parts_forced_parallel", complexForced.parts.size)

        // Real compiled step count — the number of model-executed steps one user request becomes.
        bench("simple_steps_forced_parallel", stepsOf(simpleWs, simpleForced))
        bench("complex_steps_forced_parallel", stepsOf(complexWs, complexForced))

        bench("simple_steps_normal", stepsOf(simpleWs, simpleNormal))
        assertTrue("A plan must contain at least one part", simpleForced.parts.isNotEmpty())
        assertTrue("A plan must contain at least one part", complexForced.parts.isNotEmpty())
    }

    // -----------------------------------------------------------------------------------------
    // 2. Per-step context: what a worker is actually sent
    // -----------------------------------------------------------------------------------------

    @Test
    fun `measure per step context size duplication and tail survival`() {
        val ws = workspace()
        val plan = MultiPartPlanManager.createPlan(
            projectId = "proj-lean",
            taskId = "T-LEAN",
            projectName = "LeanNotes",
            objective = complexObjective,
            workspaceDir = ws,
            isAndroidProject = true,
            coderAgentIds = listOf("agent-02", "agent-03", "agent-04"),
            forceParallelAllAgents = true,
        )
        MultiPartPlanManager.persistPlan(ws, plan)
        val loaded = MultiPartPlanManager.loadPlan(ws) ?: plan
        val (store, task) = persistTask(ws, loaded)
        val project = store.getProject("proj-lean")!!
        val steps = store.listStepsForTask(task.taskId)
        val impl = steps.first { !it.requiresReview }
        val review = steps.first { it.requiresReview }

        val implContext = TaskContextBuilder.buildStepContext(project, task, impl, steps, latestCheckpoint = null)
        val reviewContext = TaskContextBuilder.buildStepContext(
            project,
            task,
            review,
            steps,
            latestCheckpoint = null,
        )

        val part = loaded.parts.first()
        val specText = MultiPartPlanManager.readPartSpecification(ws, part)
        // Count how many times a distinctive spec line appears inside the assembled context.
        val marker = specText.lineSequence().map { it.trim() }.firstOrNull { it.length in 20..80 }.orEmpty()
        val markerCount = if (marker.isBlank()) -1 else implContext.windowed(marker.length)
            .count { it == marker }

        bench("impl_context_chars", implContext.length)
        bench("impl_context_tokens_est", implContext.length / 4)
        bench("review_context_chars", reviewContext.length)
        bench("part_spec_chars", specText.length)
        bench("spec_marker_repetitions", markerCount)
        bench("impl_has_current_step_header", implContext.contains("## Current Step"))
        bench("impl_has_instructions_line", implContext.contains("Instructions:"))
        bench("impl_has_target_files_line", implContext.contains("Target Files:"))
        bench("impl_has_expected_output_line", implContext.contains("Expected Output:"))
        bench("impl_context_truncated_at_cap", implContext.length >= 16_000)

        // Whatever the cap, the step's own instructions and its target files are the minimum an
        // agent cannot work without. Record whether they survived, even if the assertion is soft.
        assertTrue("Context must never be empty", implContext.isNotBlank())
        assertTrue("Plan must contain both impl and review steps", steps.any { it.requiresReview })
    }

    // -----------------------------------------------------------------------------------------
    // 3. Static per-request cost: system instruction + tool schemas
    // -----------------------------------------------------------------------------------------

    @Test
    fun `measure static per request cost`() {
        val protocol = CoreAgentPolicy.antigravityExecutionProtocol(githubOnlyCi = false)
        val toolInstructionsNative = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = true)
        val toolInstructionsText = WorkspaceToolExecutor.toolPromptInstructions(nativeTools = false)
        val toolInstructionsReview = WorkspaceToolExecutor.toolPromptInstructions(
            nativeTools = true,
            readOnly = true,
        )
        val allSpecs = WorkspaceToolExecutor.toolSpecs(allowShell = true, webEnabled = true, mcpEnabled = true)
        val specsText = allSpecs.joinToString("\n") { "${it.name}|${it.description}|${it.parameters}" }
        val reviewSpecs = WorkspaceToolExecutor.toolSpecs(readOnly = true, allowShell = true)

        val staticChars = protocol.length + toolInstructionsNative.length + specsText.length

        bench("protocol_chars", protocol.length)
        bench("tool_instructions_native_chars", toolInstructionsNative.length)
        bench("tool_instructions_text_chars", toolInstructionsText.length)
        bench("tool_instructions_readonly_chars", toolInstructionsReview.length)
        bench("tool_specs_count", allSpecs.size)
        bench("tool_specs_chars", specsText.length)
        bench("review_tool_specs_count", reviewSpecs.size)
        bench("static_request_chars", staticChars)
        bench("static_request_tokens_est", staticChars / 4)

        assertTrue("Protocol must exist", protocol.isNotBlank())
        assertTrue("Native tool instructions must mention the schemas", toolInstructionsNative.isNotBlank())
    }

    // -----------------------------------------------------------------------------------------
    // 4. Repeated repository scan cost
    // -----------------------------------------------------------------------------------------

    @Test
    fun `measure workspace scan cost used by repeated prompts`() {
        val ws = workspace()
        val inspection = com.jarves.mh.runtime.SharedWorkspaceExecutionService(ws, "proj-lean")
            .inspectWorkspaceSummary()
        val listing = ws.walkTopDown().maxDepth(4).filter { it.isFile }.map { it.relativeTo(ws).path }
            .take(60).toList()
        bench("scan_source_files", inspection.sourceFiles.size)
        bench("scan_top_level_entries", inspection.topLevelEntries.size)
        bench("scan_listing_chars", listing.joinToString("\n").length)
        assertTrue("Workspace inspection must see the project files", inspection.sourceFiles.isNotEmpty())
    }
}
