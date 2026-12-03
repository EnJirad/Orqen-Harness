package com.jarves.mh.multiagent.engine

import com.jarves.mh.multiagent.persistence.InMemoryOrqenTaskStore
import com.jarves.mh.multiagent.persistence.ProjectEntity
import com.jarves.mh.multiagent.persistence.TaskStepEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression coverage for lean, non-duplicated task context.
 *
 * The defect these tests lock down: the same Part specification used to be injected three times
 * (inside the step description, again as `current_scope`, again as the specification section) and
 * the final `.take(maxChars)` could then cut the real step instructions off the end of the request.
 * An agent that never receives its instructions is not "cheaper" — it is broken.
 */
class LeanContextAssemblyTest {

    private class Fixture(
        val ws: File,
        val store: InMemoryOrqenTaskStore,
        val project: ProjectEntity,
        val task: com.jarves.mh.multiagent.persistence.TaskEntity,
        val steps: List<TaskStepEntity>,
    )

    private fun fixture(objective: String, parallel: Boolean): Fixture {
        val ws = File.createTempFile("lean-ctx", "").let { f ->
            f.delete()
            File(f.parentFile, "lean-ctx-${System.nanoTime()}").apply { mkdirs() }
        }
        File(ws, "app/src/main/java/com/example").mkdirs()
        File(ws, "app/build.gradle.kts").writeText("// app\n")
        File(ws, "app/src/main/java/com/example/Main.kt").writeText("// main\n")

        val plan = MultiPartPlanManager.createPlan(
            projectId = "proj-ctx",
            taskId = "T-CTX",
            projectName = "CtxApp",
            objective = objective,
            workspaceDir = ws,
            isAndroidProject = true,
            coderAgentIds = listOf("agent-02", "agent-03", "agent-04"),
            forceParallelAllAgents = parallel,
        )
        MultiPartPlanManager.persistPlan(ws, plan)
        val loaded = MultiPartPlanManager.loadPlan(ws) ?: plan

        val store = InMemoryOrqenTaskStore()
        val project = ProjectEntity(
            projectId = "proj-ctx",
            projectName = "CtxApp",
            workspacePath = ws.absolutePath,
            projectType = "ANDROID",
        )
        store.upsertProject(project)
        val compiler = DynamicTeamPlanCompiler()
        val taskPlan = compiler.planFromMultiPart(project, loaded, ws)
        val task = compiler.persistPlan(store = store, projectId = project.projectId, plan = taskPlan, planId = loaded.planId)
        return Fixture(ws, store, project, task, store.listStepsForTask(task.taskId))
    }

    private fun markerOf(spec: String): String =
        spec.lineSequence().map(String::trim).firstOrNull { it.length in 24..120 }.orEmpty()

    @Test
    fun `part specification is injected exactly once`() {
        val f = fixture(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
            parallel = true,
        )
        val impl = f.steps.first { !it.requiresReview }
        val plan = MultiPartPlanManager.loadPlan(f.ws)!!
        val part = plan.parts.first()
        val spec = MultiPartPlanManager.readPartSpecification(f.ws, part)
        val marker = markerOf(spec)
        assertTrue("fixture must have a spec marker", marker.isNotBlank())

        val context = TaskContextBuilder.buildStepContext(f.project, f.task, impl, f.steps, null)
        val occurrences = context.windowed(marker.length).count { it == marker }
        assertEquals("the Part specification must appear exactly once, found $occurrences", 1, occurrences)
        assertTrue("the agent must still be told where the authoritative spec lives", context.contains(part.specRelativePath))
    }

    @Test
    fun `step instructions and target files always survive the budget`() {
        val f = fixture(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
            parallel = true,
        )
        val impl = f.steps.first { !it.requiresReview }
        val full = TaskContextBuilder.buildStepContext(f.project, f.task, impl, f.steps, null)
        // A deliberately tight budget: the optional material cannot fit, the task itself must.
        val tight = TaskContextBuilder.buildStepContext(
            f.project,
            f.task,
            impl,
            f.steps,
            latestCheckpoint = null,
            maxChars = 3_000,
        )
        assertTrue("instructions must never be cut", tight.contains("Instructions:"))
        assertTrue("the step title must survive", tight.contains(impl.title))
        assertTrue("essential content may exceed a soft budget rather than be lost", tight.length <= full.length + 200)
        assertTrue(tight.contains("## Current Step"))
    }

    @Test
    fun `elided sections say what was omitted and how to retrieve it`() {
        val f = fixture(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
            parallel = true,
        )
        val impl = f.steps.first { !it.requiresReview }
        val tight = TaskContextBuilder.buildStepContext(
            f.project,
            f.task,
            impl,
            f.steps,
            latestCheckpoint = null,
            maxChars = 2_500,
        )
        assertTrue(
            "optional material that does not fit must be announced, not silently dropped",
            tight.contains("chars elided") && tight.contains("omitted for this request"),
        )
    }

    @Test
    fun `context is scoped to the agent, task and project`() {
        val a = fixture("Fix the null pointer crash on Save", parallel = false)
        val b = fixture("Fix the null pointer crash on Save", parallel = false)
        val stepA = a.steps.first()
        val contextA = TaskContextBuilder.buildStepContext(a.project, a.task, stepA, a.steps, null)

        // A task from another project must be rejected outright, not silently blended.
        val foreignTask = b.task.copy(projectId = a.project.projectId + "-other")
        val rejected = runCatching {
            TaskContextBuilder.buildStepContext(a.project, foreignTask, stepA, a.steps, null)
        }
        assertTrue("cross-project context must be refused", rejected.isFailure)
        assertTrue(contextA.contains(a.task.taskId))
        assertFalse(contextA.contains(b.task.taskId))
    }

    @Test
    fun `simple task stays a single part and a single implementation step`() {
        val f = fixture("Fix typo in README", parallel = true)
        assertEquals("a trivial request must not be split", 1, MultiPartPlanManager.loadPlan(f.ws)!!.parts.size)
        assertFalse(
            "a team that opted out of independent review must not pay for a reviewer on a trivial fix",
            f.steps.any { it.requiresReview },
        )
    }

    @Test
    fun `complex task keeps independent review`() {
        val f = fixture(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
            parallel = false,
        )
        assertTrue("complex work must keep a reviewer", f.steps.any { it.requiresReview })
    }

    @Test
    fun `previous completed work is handed off with files and evidence`() {
        val f = fixture(
            "Build backend API with database, authentication, sync, dashboard and unit tests",
            parallel = false,
        )
        val impl = f.steps.first { !it.requiresReview }
        val completed = impl.copy(
            status = com.jarves.mh.multiagent.persistence.StepStatus.COMPLETED,
            outputSummary = "Implemented the domain model and verified it passes.",
            targetFiles = listOf("app/src/main/java/com/example/Main.kt"),
        )
        val review = f.steps.first { it.requiresReview }
        val context = TaskContextBuilder.buildStepContext(
            f.project,
            f.task,
            review,
            f.steps.map { if (it.stepId == impl.stepId) completed else it },
            latestCheckpoint = null,
        )
        assertTrue(context.contains("PREVIOUS COMPLETED RESULTS"))
        assertTrue("handoff must name the files", context.contains("files:"))
        assertTrue("handoff must carry the outcome", context.contains("Implemented the domain model"))
    }
}
