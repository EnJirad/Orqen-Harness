package com.jarves.mh.runtime

import android.content.Context
import com.jarves.mh.model.AgentKind
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-turn delivery of standing instructions to a coding agent.
 *
 * ## Why this exists
 *
 * ORQEN used to deliver skills by *pasting their instructions into the prompt*
 * (`SkillManager.buildSkillsPromptSection`: up to 4 skills × 900 characters on every single turn).
 * That is the most expensive possible way to ship a standing instruction: the model pays for the
 * full text on turn 1, turn 2, … turn N, whether or not the current step has anything to do with it,
 * and it also crowds out the actual task context.
 *
 * Mobile Harness solved it differently and this class is that solution, ported:
 *
 *  * an installed skill is a **directory** (`SKILL.md` + optional scripts/resources),
 *  * the directory is **bind-mounted** into the guest at the path the CLI already scans for skills
 *    (`/root/.claude/skills`, `/root/.agents/skills`, `/root/.gemini/config/skills`),
 *  * the prompt gains **one line** — `Read <path>/SKILL.md and follow its relevant instructions`,
 *  * MCP servers travel as a **native config file / argv flag**, never as prompt prose.
 *
 * Cost of a skill in the prompt therefore drops from ~900 characters per skill per turn to a single
 * path sentence per selected skill, and MCP tool descriptions stop being re-tokenised every turn.
 */
internal class AgentSkillSession private constructor(
    private val staging: File,
    private val skills: Map<String, String>,
    val binds: List<Pair<File, String>>,
    val arguments: List<String>,
) : AutoCloseable {

    /** The request text as the agent should see it: a pointer, not the instruction body. */
    fun prompt(request: String, selected: String?): String {
        if (selected == null) return request
        val path = checkNotNull(skills[selected]) { "The selected skill is unavailable in this project." }
        return "$request\n\nUse the selected skill. Read $path/SKILL.md and follow its relevant instructions."
    }

    override fun close() {
        staging.deleteRecursively()
    }

    companion object {
        private const val sessionPath = "/opt/orqen-skills-session"

        /**
         * Prepares the skill mounts and MCP wiring for one agent turn.
         *
         * Returns `null` when the agent has nothing to be told (no enabled skills, nothing selected
         * and no MCP servers) — in that case the bridges must not add any argument or mount at all.
         */
        suspend fun prepare(
            context: Context,
            runtime: InstalledRuntime,
            kind: AgentKind,
            projectId: String,
            workspace: File,
            guestWorkspace: String,
            selected: String?,
        ): AgentSkillSession? {
            val enabled = SkillLibrary(context).enabled(projectId)
            val managed = ManagedMcpServers(context).list().filter { it.enabled && kind in it.agents }
            if (enabled.isEmpty() && selected == null && managed.isEmpty()) return null
            val staging = Files.createTempDirectory(context.cacheDir.toPath(), "agent-skills-").toFile()
            try {
                val binds = mutableListOf(staging to sessionPath)
                val paths = mutableMapOf<String, String>()
                // Where each CLI already looks for skills, so the loader — not the prompt — does the work.
                val personal = when (kind) {
                    AgentKind.CLAUDE_CODE -> "/root/.claude/skills"
                    AgentKind.DEEPSEEK_HARNESS -> "/root/.agents/skills"
                    AgentKind.ANTIGRAVITY -> "/root/.gemini/config/skills"
                }
                val competing = when (kind) {
                    AgentKind.CLAUDE_CODE -> listOf(".claude/skills")
                    AgentKind.DEEPSEEK_HARNESS -> listOf(".agents/skills", ".dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf(".agents/skills", ".agent/skills")
                }
                val legacyPersonal = when (kind) {
                    AgentKind.CLAUDE_CODE -> emptyList()
                    AgentKind.DEEPSEEK_HARNESS -> listOf("root/.dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf("root/.gemini/antigravity-cli/skills", "root/.gemini/skills")
                }
                for (skill in enabled) {
                    val target = "$personal/${skill.name}"
                    // A skill that already exists in the rootfs or the workspace would be mounted
                    // twice; the agent's own loader already sees it, so adding it would only
                    // duplicate instructions.
                    if (File(runtime.rootfs, target.removePrefix("/")).exists() ||
                        competing.any { File(workspace, "$it/${skill.name}").exists() } ||
                        legacyPersonal.any { File(runtime.rootfs, "$it/${skill.name}").exists() }
                    ) {
                        check(skill.name != selected) { "The selected skill conflicts with an existing agent skill." }
                        continue
                    }
                    val copy = File(staging, "skills/${skill.name}")
                    copySkillDirectory(skill.directory, copy)
                    binds += copy to target
                    paths[skill.name] = target
                }
                check(selected == null || paths.containsKey(selected)) {
                    "The selected skill is unavailable in this project."
                }
                val servers = managed.mapNotNull { server ->
                    nativeMcpConfig(kind, server.config)?.let { server.name to it }
                }.toMap().toMutableMap()
                val arguments = if (servers.isEmpty()) emptyList() else when (kind) {
                    AgentKind.CLAUDE_CODE -> {
                        File(staging, "mcp.json").writeText(mergeMcpConfigs("", servers))
                        val rules = managed.filter { it.allowClaudeTools && it.name in servers }
                            .map { "mcp__${it.name}__*" }
                        buildList {
                            addAll(listOf("--mcp-config", "$sessionPath/mcp.json"))
                            if (rules.isNotEmpty()) addAll(listOf("--allowedTools", rules.joinToString(",")))
                        }
                    }
                    AgentKind.ANTIGRAVITY -> {
                        val existing = File(runtime.rootfs, agyMcpPath.removePrefix("/"))
                            .takeIf(File::isFile)?.readText().orEmpty()
                        val file = File(staging, "mcp.json").apply {
                            writeText(mergeMcpConfigs(existing, servers))
                        }
                        binds += file to agyMcpPath
                        emptyList()
                    }
                    AgentKind.DEEPSEEK_HARNESS -> {
                        File(staging, "dsh-mcp.yaml").writeText(deepSeekMcpOverlay(servers))
                        listOf("--patch", "$sessionPath/dsh-mcp.yaml")
                    }
                }
                return AgentSkillSession(staging, paths, binds, arguments)
            } catch (failure: Exception) {
                staging.deleteRecursively()
                throw failure
            }
        }

        private const val agyMcpPath = "/root/.gemini/config/mcp_config.json"
    }
}

internal fun mergeSkillMcp(existing: String, name: String, server: JSONObject): String =
    mergeMcpConfigs(existing, mapOf(name to server))

/**
 * Merges extra servers into an existing `{"mcpServers": {...}}` document.
 *
 * Duplicate names are rejected instead of overwritten: silently replacing a server the user already
 * configured would change which tools an agent can call without any visible action.
 */
internal fun mergeMcpConfigs(existing: String, incoming: Map<String, JSONObject>): String {
    val config = if (existing.isBlank()) JSONObject() else JSONObject(existing)
    val servers = if (config.has("mcpServers")) config.getJSONObject("mcpServers") else JSONObject()
    for ((name, server) in incoming) {
        check(!servers.has(name)) { "The MCP server name $name is already in use." }
        servers.put(name, server)
    }
    return config.put("mcpServers", servers).toString()
}

internal fun deepSeekSkillMcp(name: String, server: JSONObject): String =
    deepSeekMcpOverlay(mapOf(name to checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, server))))
