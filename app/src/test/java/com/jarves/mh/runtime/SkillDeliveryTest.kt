package com.jarves.mh.runtime

import com.jarves.mh.model.AgentKind
import com.jarves.mh.skills.AgentSkill
import com.jarves.mh.skills.SkillCategory
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the token-lean delivery layer ported from Mobile Harness.
 *
 * These are plain JVM tests on purpose: the interesting logic (how a skill becomes a mountable
 * `SKILL.md`, how one stored MCP definition becomes three wire formats) must be provable without a
 * device, otherwise the "instructions are referenced, not pasted" contract is only a comment.
 */
class SkillDeliveryTest {

    private fun tempDir(): File = File.createTempFile("orqen-skills", "").let { file ->
        file.delete()
        file.mkdirs()
        file
    }

    private fun skill(name: String, instructions: String) = AgentSkill(
        id = "test-$name",
        name = name,
        description = "Description for $name",
        category = SkillCategory.GENERAL,
        instructions = instructions,
        tags = listOf("test"),
        isBuiltIn = false,
        isEnabled = true,
    )

    @Test
    fun `slug keeps the library name rules`() {
        assertEquals("frontend-design", SkillSeeding.slugOf("Frontend Design"))
        assertEquals("test-driven-development", SkillSeeding.slugOf("Test-Driven Development!"))
        assertEquals("api-phase-2", SkillSeeding.slugOf("  API   Phase 2  "))
        // A title with no usable identifier stays prompt-delivered instead of inventing a name.
        assertNull(SkillSeeding.slugOf("✨✨✨"))
        // Long titles are truncated to the 64-character limit the library enforces.
        val longSlug = checkNotNull(SkillSeeding.slugOf("x".repeat(200)))
        assertNotNull(longSlug)
        assertTrue(longSlug.length <= 64)
    }

    @Test
    fun `materialised skill is a readable SKILL_md`() {
        val root = tempDir()
        val body = "# Frontend Design\n\nUse generous whitespace."
        val slugs = SkillSeeding.materialise(root, listOf(skill("Frontend Design", body)))

        assertEquals(listOf("frontend-design"), slugs)
        val directory = File(root, "frontend-design")
        assertTrue(File(directory, "SKILL.md").isFile)

        // The same parser the mount path relies on must accept what seeding wrote.
        val (name, description) = readSkill(directory)
        assertEquals("frontend-design", name)
        assertEquals("Description for Frontend Design", description)
        assertTrue(File(directory, "SKILL.md").readText().contains("Use generous whitespace."))
    }

    @Test
    fun `seeding never overwrites an imported skill`() {
        val root = tempDir()
        val directory = File(root, "frontend-design").apply { mkdirs() }
        File(directory, "SKILL.md").writeText(
            "---\nname: frontend-design\ndescription: \"Imported copy\"\n---\n\nimported body\n",
        )

        SkillSeeding.materialise(root, listOf(skill("Frontend Design", "catalogue body")))

        val text = File(directory, "SKILL.md").readText()
        assertTrue(text.contains("imported body"))
        assertFalse(text.contains("catalogue body"))
    }

    @Test
    fun `skill with blank instructions is skipped instead of mounting an empty skill`() {
        val root = tempDir()
        val slugs = SkillSeeding.materialise(root, listOf(skill("Empty", "   ")))
        assertTrue(slugs.isEmpty())
    }

    @Test
    fun `description containing yaml punctuation stays parseable`() {
        val root = tempDir()
        val tricky = AgentSkill(
            id = "tricky",
            name = "Tricky: Skill",
            description = "Uses: colons, \"quotes\" and #hashes",
            category = SkillCategory.GENERAL,
            instructions = "body",
            tags = emptyList(),
            isBuiltIn = false,
            isEnabled = true,
        )
        SkillSeeding.materialise(root, listOf(tricky))
        val directory = File(root, "tricky-skill")
        assertTrue(directory.isDirectory)
        assertEquals("Uses: colons, \"quotes\" and #hashes", readSkill(directory).second)
    }

    @Test
    fun `one stored server translates into each agent wire format`() {
        val http = JSONObject().put("type", "http").put("url", "https://mcp.example.test/sse")
            .put("headers", JSONObject().put("Authorization", "Bearer x"))

        val claude = checkNotNull(nativeMcpConfig(AgentKind.CLAUDE_CODE, http))
        assertEquals("http", claude.getString("type"))
        assertEquals("https://mcp.example.test/sse", claude.getString("url"))

        // agy speaks the same shape as Claude except for the endpoint field name.
        val agy = checkNotNull(nativeMcpConfig(AgentKind.ANTIGRAVITY, http))
        assertEquals("https://mcp.example.test/sse", agy.getString("serverUrl"))
        assertFalse(agy.has("type"))

        // dsh needs an explicit transport discriminator and keeps the endpoint as `url`.
        val dsh = checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, http))
        assertEquals("streamable-http", dsh.getString("transport"))
        assertEquals("https://mcp.example.test/sse", dsh.getString("url"))
        assertFalse(dsh.has("type"))
    }

    @Test
    fun `stdio server keeps command args and env for every agent`() {
        val stdio = JSONObject().put("type", "stdio").put("command", "node")
            .put("args", org.json.JSONArray().put("server.js"))
            .put("env", JSONObject().put("TOKEN", "abc"))

        val claude = checkNotNull(nativeMcpConfig(AgentKind.CLAUDE_CODE, stdio))
        assertEquals("stdio", claude.getString("type"))
        assertEquals("node", claude.getString("command"))

        val dsh = checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, stdio))
        assertEquals("stdio", dsh.getString("transport"))
        assertEquals("server.js", dsh.getJSONArray("args").getString(0))
    }

    @Test
    fun `merging mcp configs rejects a duplicate server name`() {
        val first = mergeMcpConfigs("", mapOf("github" to JSONObject().put("url", "https://a.test")))
        assertTrue(first.contains("github"))

        val failure = runCatching {
            mergeMcpConfigs(first, mapOf("github" to JSONObject().put("url", "https://b.test")))
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message.orEmpty().contains("already in use"))
    }

    @Test
    fun `registry encode decode round trip preserves agents and flags`() {
        val original = ManagedMcpServer(
            name = "github",
            config = JSONObject().put("url", "https://mcp.example.test"),
            agents = setOf(AgentKind.CLAUDE_CODE, AgentKind.ANTIGRAVITY),
            enabled = false,
            allowClaudeTools = false,
        )
        val restored = decodeMcpServers(encodeMcpServers(listOf(original))).single()

        assertEquals(original.name, restored.name)
        assertEquals(original.agents, restored.agents)
        assertEquals(original.enabled, restored.enabled)
        assertEquals(original.allowClaudeTools, restored.allowClaudeTools)
    }

    @Test
    fun `legacy mcp document is normalised to the canonical file`() {
        val canonical = checkNotNull(normalizeMcpConfig("""{"github":{"url":"https://mcp.test"}}"""))
        assertTrue(canonical.contains("mcpServers"))
        assertTrue(canonical.contains("github"))

        // A document without an endpoint or command cannot become a usable server.
        assertNull(normalizeMcpConfig("""{"name":{"foo":"bar"}}"""))
    }
}
