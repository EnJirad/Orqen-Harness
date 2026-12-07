package com.jarves.mh.runtime

import com.jarves.mh.skills.AgentSkill
import java.io.File

/**
 * Materialises the app's own skill catalogue as mountable `SKILL.md` directories.
 *
 * ORQEN stores skills as instructions inside SharedPreferences, while the token-lean delivery path
 * mounts a directory and lets the agent read `SKILL.md` on demand. Rather than asking the owner to
 * re-import everything, the existing catalogue is mirrored into `filesDir/skills/<slug>/` once, so
 * that a skill which already exists in the app becomes mountable and stops being pasted into the
 * prompt.
 *
 * Seeding is idempotent and never overwrites an imported skill: a directory that already exists is
 * left untouched, because the imported copy (which may carry scripts and resources) is the better
 * artefact.
 */
object SkillSeeding {

    private const val MAX_INSTRUCTIONS_CHARS = 200_000

    /** Returns the slugs of the skills that are now available for mounting. */
    fun materialise(root: File, skills: List<AgentSkill>): List<String> {
        if (skills.isEmpty()) return emptyList()
        if (!root.isDirectory && !root.mkdirs()) return emptyList()
        return skills.mapNotNull { skill ->
            val slug = slugOf(skill.name) ?: return@mapNotNull null
            val directory = File(root, slug)
            if (directory.isDirectory) return@mapNotNull slug
            val description = skill.description.trim().ifBlank { skill.name }.take(1_024)
            val body = skill.instructions.trim().ifBlank { return@mapNotNull null }.take(MAX_INSTRUCTIONS_CHARS)
            val front = buildString {
                appendLine("---")
                appendLine("name: $slug")
                // A YAML plain scalar may not contain a colon followed by a space; quoting is the
                // cheapest way to keep arbitrary owner-written descriptions parseable.
                appendLine("description: ${yamlQuote(description)}")
                appendLine("---")
                appendLine()
            }
            if (!directory.mkdirs()) return@mapNotNull null
            runCatching { File(directory, "SKILL.md").writeText(front + body) }.getOrNull() ?: return@mapNotNull null
            slug
        }
    }

    /**
     * Skill directory names must match `[a-z0-9]+(-[a-z0-9]+)*`, so a human title such as
     * "Frontend Design (Pro)" becomes `frontend-design-pro`; an empty result means the title carried no
     * usable identifier and the skill simply stays prompt-delivered.
     */
    internal fun slugOf(title: String): String? = title
        .lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .take(64)
        .trim('-')
        .takeIf { it.isNotEmpty() }

    private fun yamlQuote(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""
}
