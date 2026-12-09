package com.jarves.mh.runtime

/** Full offload uses a closed local allowlist. Remote requests select a checked-in workflow. */
internal object OffloadCommandRouter {
    enum class Destination { LOCAL_LIGHTWEIGHT, REMOTE_HEAVY, BLOCKED }

    data class Route(val destination: Destination, val command: String? = null)

    private val heavy = Regex(
        """(?i)(?:^|[\s;'"`|&(/])(?:gradlew?|mvnw?|javac|kotlinc(?:-jvm)?|cmake|ninja|make|clang(?:\+\+)?|gcc|g\+\+|ctest|pytest|ruff|mypy|rustc|rustup|sdkmanager|ndk-build|adb|emulator|lint|eslint|tsc|jest|vitest|npm|pnpm|yarn|npx|bun|cargo|go|docker|pip3?|uv|poetry|tox|apt(?:-get)?|dnf|apk|brew|bundle|dotnet|composer|bazel)\b|\bpython3?\s+-m\s+(?:pytest|unittest|pip|venv|build|compileall|mypy)\b""",
    )
    private val script = Regex("""(?:(?:bash|sh)\s+)?(?:\./)?[A-Za-z0-9_./-]+\.sh(?:\s+[^\r\n]+)?""")
    private val shellSyntax = Regex("""[\r\n;&|<>`$(){}\\]""")
    private val safeToken = Regex("""[A-Za-z0-9_./+@:=,-]+""")
    private val gitCommands = setOf("status", "diff", "log", "show", "branch", "rev-parse")
    private val gitFlags = setOf(
        "--short", "--porcelain", "--branch", "--name-only", "--name-status", "--stat",
        "--cached", "--staged", "--oneline", "--show-current", "--show-toplevel", "--verify",
        "--no-ext-diff", "--no-textconv", "--", "-s", "-b", "-1", "-2", "-3", "-5", "-10",
    )

    fun route(command: String): Route {
        val text = command.trim()
        if (text.isBlank()) return Route(Destination.BLOCKED)
        if (shellSyntax.containsMatchIn(text)) {
            // A chain or substitution must be made an explicit, reviewable workflow step.
            return if (heavy.containsMatchIn(text)) Route(Destination.REMOTE_HEAVY, text) else Route(Destination.BLOCKED)
        }
        if ((heavy.containsMatchIn(text) || script.matches(text)) && !text.startsWith("git ")) {
            return Route(Destination.REMOTE_HEAVY, text)
        }
        val args = text.split(Regex("\\s+"))
        if (args.any { !safeToken.matches(it) || it.startsWith('/') || it.split('/').any { part -> part == ".." || part == ".git" } }) {
            return Route(Destination.BLOCKED)
        }
        val program = args.first()
        if (program == "git") {
            val subcommand = args.getOrNull(1)
            val rest = args.drop(2)
            if (subcommand !in gitCommands || rest.any { it.startsWith('-') && it !in gitFlags } ||
                (subcommand == "branch" && rest != listOf("--show-current"))
            ) return Route(Destination.BLOCKED)
            return Route(
                Destination.LOCAL_LIGHTWEIGHT,
                "git --no-pager -c core.fsmonitor=false -c core.hooksPath=/dev/null " +
                    if (subcommand in setOf("diff", "show", "log")) {
                        "$subcommand --no-ext-diff --no-textconv ${rest.joinToString(" ")}"
                    } else args.drop(1).joinToString(" "),
            )
        }
        if (args == listOf("pwd") || args == listOf("ls") || args == listOf("ls", "-la")) {
            return Route(Destination.LOCAL_LIGHTWEIGHT, text)
        }
        return Route(Destination.BLOCKED)
    }
}
