package com.jarves.mh.multiagent.chat

/**
 * Navigation outcomes for top-left Back arrow vs Android system Back button inside a Project Workspace.
 */
enum class ProjectBackNavigationAction {
    /** Exit directly out of the project to the outer home / projects list screen without stepping through inner history. */
    EXIT_PROJECT_TO_HOME,

    /** Step back through the in-project workspace history stack (tabs / overlays), exiting only when empty. */
    POP_WORKSPACE_BACK_STACK,
}

/**
 * Pure-Kotlin navigation policy separating the Project top-left arrow from Android's system Back button/gesture.
 *
 * Contract:
 * - Tapping the top-left arrow in Project Chat (or any main workspace tab when no overlay is open)
 *   exits directly out of the project to the home/projects screen (`EXIT_PROJECT_TO_HOME`).
 * - Tapping the top-left arrow while an in-workspace overlay (Live Logs / Team MCP Settings) is open
 *   closes that overlay (`POP_WORKSPACE_BACK_STACK`).
 * - Pressing Android system Back / gesture ALWAYS uses `POP_WORKSPACE_BACK_STACK` so existing
 *   step-by-step back navigation across tabs and overlays is preserved unchanged.
 */
object ProjectWorkspaceNavigationPolicy {

    fun resolveTopLeftArrowAction(
        liveLogsOpen: Boolean,
        mcpSettingsOpen: Boolean,
    ): ProjectBackNavigationAction {
        if (liveLogsOpen || mcpSettingsOpen) {
            return ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK
        }
        return ProjectBackNavigationAction.EXIT_PROJECT_TO_HOME
    }

    fun resolveAndroidBackAction(): ProjectBackNavigationAction =
        ProjectBackNavigationAction.POP_WORKSPACE_BACK_STACK
}
