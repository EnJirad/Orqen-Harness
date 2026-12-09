package com.jarves.mh.data

import android.content.Context
import com.jarves.mh.model.AgentKind
import com.jarves.mh.model.ChatMessage
import com.jarves.mh.model.ChatAttachment
import com.jarves.mh.model.Project
import com.jarves.mh.model.ProjectKind
import com.jarves.mh.model.ProjectType
import com.jarves.mh.model.AndroidTemplate
import com.jarves.mh.model.ProjectChat
import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProfile
import com.jarves.mh.model.defaultDshApiForProvider
import com.jarves.mh.model.projectSlug
import com.jarves.mh.model.providersForAgent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

class AppPreferences(private val context: Context) {
    private val preferences = context.getSharedPreferences("pocket_preferences", Context.MODE_PRIVATE)

    var onboardingComplete: Boolean
        get() = preferences.getBoolean("onboarding_complete", false)
        set(value) { preferences.edit().putBoolean("onboarding_complete", value).apply() }

    var runtimeSetupComplete: Boolean
        get() = preferences.getBoolean("runtime_setup_complete", false)
        set(value) { preferences.edit().putBoolean("runtime_setup_complete", value).apply() }

    var backgroundSetupComplete: Boolean
        get() = preferences.getBoolean("background_setup_complete", false)
        set(value) { preferences.edit().putBoolean("background_setup_complete", value).apply() }

    var initialLanguageSelected: Boolean
        get() = preferences.getBoolean("initial_language_selected", onboardingComplete || runtimeSetupComplete)
        set(value) { preferences.edit().putBoolean("initial_language_selected", value).apply() }

    /** Coding agent engine the user picked during setup. Absent = pre-agent-choice install → Claude. */
    var agentKind: String
        get() = preferences.getString("agent_kind", AgentKind.CLAUDE_CODE.stableId) ?: AgentKind.CLAUDE_CODE.stableId
        set(value) { preferences.edit().putString("agent_kind", value).apply() }

    /** Agent chosen for the initial runtime installation; used as the leading UI tab. */
    var primaryAgentKind: String
        get() = preferences.getString("primary_agent_kind", "") ?: ""
        set(value) { preferences.edit().putString("primary_agent_kind", value).apply() }

    var antigravityModel: String
        get() = preferences.getString("agent_antigravity_model", "") ?: ""
        set(value) { preferences.edit().putString("agent_antigravity_model", value).apply() }

    var antigravityEffort: String
        get() = preferences.getString("agent_antigravity_effort", "high") ?: "high"
        set(value) { preferences.edit().putString("agent_antigravity_effort", value).apply() }

    var antigravitySignedIn: Boolean
        get() = preferences.getBoolean("agent_antigravity_signed_in", false)
        set(value) { preferences.edit().putBoolean("agent_antigravity_signed_in", value).apply() }

    var antigravityAccountEmail: String
        get() = preferences.getString("agent_antigravity_account_email", "") ?: ""
        set(value) { preferences.edit().putString("agent_antigravity_account_email", value).apply() }

    /** versionCode whose "What's new" dialog the user has already seen. */
    var whatsNewSeenVersionCode: Int
        get() = preferences.getInt("whats_new_seen_code", 0)
        set(value) { preferences.edit().putInt("whats_new_seen_code", value).apply() }

    /** Whether the user has opened Backup & Restore since it was introduced (clears the "new" dot). */
    var backupFeatureSeen: Boolean
        get() = preferences.getBoolean("backup_feature_seen", false)
        set(value) { preferences.edit().putBoolean("backup_feature_seen", value).apply() }

    var githubLogin: String
        get() = preferences.getString("github_login", "") ?: ""
        set(value) { preferences.edit().putString("github_login", value).apply() }

    fun saveAgentConversation(agent: AgentKind, projectId: String, chatId: String, conversationId: String?) {
        val key = agentConversationKey(agent, projectId, chatId)
        preferences.edit().apply {
            if (conversationId.isNullOrBlank()) remove(key) else putString(key, conversationId)
        }.commit()
    }

    fun loadAgentConversation(agent: AgentKind, projectId: String, chatId: String): String? =
        preferences.getString(agentConversationKey(agent, projectId, chatId), null)

    fun clearAgentConversations(agent: AgentKind) {
        val stable = agent.stableId
        val keys = preferences.all.keys.filter { key ->
            key.startsWith("agent_conversation_${stable}_") ||
                key.startsWith("agent_conversation_v2_${stable}_")
        }
        if (keys.isEmpty()) return
        preferences.edit().apply { keys.forEach(::remove) }.apply()
    }

    private fun agentConversationKey(agent: AgentKind, projectId: String, chatId: String): String {
        // Antigravity v2 sessions are created with an explicit CLI project so
        // old default-project conversations cannot redirect writes to scratch.
        val version = if (agent == AgentKind.ANTIGRAVITY) "v2_" else ""
        return "agent_conversation_${version}${agent.stableId}_${projectId}_$chatId"
    }

    /** Pinned dsh version recorded when DeepSeek Harness was installed. */
    var dshVersion: String
        get() = preferences.getString("dsh_version", "") ?: ""
        set(value) { preferences.edit().putString("dsh_version", value).apply() }

    var themeMode: String
        get() = preferences.getString("theme_mode", "dark") ?: "dark"
        set(value) { preferences.edit().putString("theme_mode", value).apply() }

    var languageCode: String
        get() = preferences.getString("language_code", "system") ?: "system"
        set(value) { preferences.edit().putString("language_code", value).apply() }

    var legacySeededCredentialRemoved: Boolean
        get() = preferences.getBoolean("legacy_seeded_credential_removed", false)
        set(value) { preferences.edit().putBoolean("legacy_seeded_credential_removed", value).apply() }

    var testProviderDefaultsVersion: Int
        get() = preferences.getInt("test_provider_defaults_version", 0)
        set(value) { preferences.edit().putInt("test_provider_defaults_version", value).apply() }

    var lastAppUpdateCheckMillis: Long
        get() = preferences.getLong("last_app_update_check_millis", 0L)
        set(value) { preferences.edit().putLong("last_app_update_check_millis", value).apply() }

    /**
     * Debug-only manifest URL override. Empty in release builds; populated via
     * Settings → Update channel in debug builds so a local server (exposed via
     * Cloudflare Tunnel or ngrok) can be tested without publishing a release.
     */
    var debugUpdateManifestUrl: String
        get() = preferences.getString("debug_update_manifest_url", "") ?: ""
        set(value) { preferences.edit().putString("debug_update_manifest_url", value).apply() }

    /** Development stacks the user picked during onboarding (names of DevStack). */
    var selectedDevStacks: Set<String>
        get() {
            val raw = preferences.getString("selected_dev_stacks", null) ?: return emptySet()
            return runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
            }.getOrDefault(emptySet())
        }
        set(value) {
            val arr = JSONArray()
            value.sorted().forEach(arr::put)
            preferences.edit().putString("selected_dev_stacks", arr.toString()).apply()
        }

    /** When enabled, AI automatically installs missing dev stacks in the background without prompting. */
    var autoInstallMissingTools: Boolean
        get() = preferences.getBoolean("auto_install_missing_tools", false)
        set(value) { preferences.edit().putBoolean("auto_install_missing_tools", value).apply() }

    /** When enabled, keeps a lightweight foreground keep-alive notification so Android never kills/restarts ORQEN in background. */
    var keepAliveInBackground: Boolean
        get() = preferences.getBoolean("keep_alive_in_background", true)
        set(value) { preferences.edit().putBoolean("keep_alive_in_background", value).apply() }

    /**
     * When enabled, Android APKs are built by GitHub Actions (workflow `.github/workflows/gradle-build.yml`)
     * instead of on the phone. The finished APK is downloaded back into the project's `apk/` folder.
     */
    var buildApkOnGitHub: Boolean
        get() = preferences.getBoolean("build_apk_on_github", false)
        set(value) { preferences.edit().putBoolean("build_apk_on_github", value).apply() }

    var fullGitHubOffload: Boolean
        get() = preferences.getBoolean("full_github_offload", false)
        set(value) { preferences.edit().putBoolean("full_github_offload", value).apply() }

    fun fullOffloadOverrides(): Map<String, Boolean> =
        preferences.all.entries.mapNotNull { (key, value) ->
            if (key.startsWith("full_offload_project_") && value is Boolean) {
                key.removePrefix("full_offload_project_") to value
            } else null
        }.toMap()

    fun fullOffloadOverride(projectId: String): Boolean? =
        "full_offload_project_$projectId".let { key ->
            if (preferences.contains(key)) preferences.getBoolean(key, false) else null
        }

    fun setFullOffloadOverride(projectId: String, value: Boolean?) {
        val key = "full_offload_project_$projectId"
        val editor = preferences.edit()
        if (value == null) editor.remove(key) else editor.putBoolean(key, value)
        editor.apply()
    }

    /**
     * Device-level memory: remembers when an on-device Android build failed so this phone
     * automatically switches to GitHub Actions permanently for all future builds and tests.
     */
    var devicePrefersGitHubBuild: Boolean
        get() = preferences.getBoolean("device_prefers_github_build", false)
        set(value) { preferences.edit().putBoolean("device_prefers_github_build", value).apply() }

    /** Short diagnostic reason recorded when the device auto-switched to GitHub Actions. */
    var localBuildFailureReason: String
        get() = preferences.getString("local_build_failure_reason", "").orEmpty()
        set(value) { preferences.edit().putString("local_build_failure_reason", value.take(300)).apply() }


    /** Every portable setting, typed, for backups. Device-only state stays out. */
    fun exportAll(): JSONObject {
        val result = JSONObject()
        preferences.all.forEach { (key, value) ->
            if (key in DEVICE_ONLY_KEYS || value == null) return@forEach
            val (type, encoded) = when (value) {
                is Boolean -> "bool" to value
                is Int -> "int" to value
                is Long -> "long" to value
                is Float -> "float" to value.toDouble()
                is String -> "string" to value
                is Set<*> -> "set" to JSONArray(value.filterIsInstance<String>())
                else -> return@forEach
            }
            result.put(key, JSONObject().put("t", type).put("v", encoded))
        }
        return result
    }

    /** Replaces portable settings with [backup] while keeping this device's install state. */
    fun importAll(backup: JSONObject) {
        val kept = preferences.all.filterKeys { it in DEVICE_ONLY_KEYS }
        val editor = preferences.edit().clear()
        kept.forEach { (key, value) -> editor.putTyped(key, value) }
        backup.keys().forEach { key ->
            if (key in DEVICE_ONLY_KEYS) return@forEach
            val item = backup.optJSONObject(key) ?: return@forEach
            when (item.optString("t")) {
                "bool" -> editor.putBoolean(key, item.optBoolean("v"))
                "int" -> editor.putInt(key, item.optInt("v"))
                "long" -> editor.putLong(key, item.optLong("v"))
                "float" -> editor.putFloat(key, item.optDouble("v").toFloat())
                "string" -> editor.putString(key, item.optString("v"))
                "set" -> item.optJSONArray("v")?.let { array ->
                    editor.putStringSet(key, (0 until array.length()).map(array::optString).toSet())
                }
            }
        }
        editor.commit()
    }

    private fun android.content.SharedPreferences.Editor.putTyped(key: String, value: Any?) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is String -> putString(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }

    fun saveProvider(profile: ProviderProfile, agent: AgentKind? = null) {
        val editor = preferences.edit()
            .putString("provider_kind", profile.kind.name)
            .putString("provider_base_url", profile.baseUrl)
            .putString("provider_model", profile.model)
            .putString("provider_dsh_api", profile.dshApi)
            .putString("provider_openrouter_order", profile.openRouterProviderOrder)
            .putBoolean("provider_openrouter_allow_fallbacks", profile.openRouterAllowFallbacks)
        if (agent != null) {
            val prefix = providerPrefix(agent)
            editor
                .putString("${prefix}kind", profile.kind.name)
                .putString("${prefix}base_url", profile.baseUrl)
                .putString("${prefix}model", profile.model)
                .putString("${prefix}dsh_api", profile.dshApi)
                .putString("${prefix}openrouter_order", profile.openRouterProviderOrder)
                .putBoolean("${prefix}openrouter_allow_fallbacks", profile.openRouterAllowFallbacks)
        }
        editor.apply()
    }

    fun loadProvider(vault: ApiKeyVault, agent: AgentKind? = null): ProviderProfile {
        val prefix = agent?.let(::providerPrefix)
        val hasAgentProfile = prefix != null && preferences.contains("${prefix}kind")
        val sourcePrefix = if (hasAgentProfile) prefix.orEmpty() else "provider_"
        val storedKind = runCatching {
            ProviderKind.valueOf(preferences.getString("${sourcePrefix}kind", null).orEmpty())
        }.getOrNull()
        val storedBaseUrl = storedKind?.let {
            preferences.getString("${sourcePrefix}base_url", it.defaultBaseUrl) ?: it.defaultBaseUrl
        }.orEmpty()
        val storedModel = storedKind?.let {
            preferences.getString("${sourcePrefix}model", it.defaultModel) ?: it.defaultModel
        }.orEmpty()
        // Older builds copied the global Claude/Anthropic default into a new
        // DeepSeek Harness profile. Treat that untouched, keyless placeholder
        // as unconfigured so DeepSeek opens on its own official provider.
        val legacyClaudeDefaultInDeepSeek = agent == AgentKind.DEEPSEEK_HARNESS &&
            storedKind == ProviderKind.ANTHROPIC &&
            !vault.contains(ProviderKind.ANTHROPIC.name) &&
            storedBaseUrl == ProviderKind.ANTHROPIC.defaultBaseUrl &&
            storedModel == ProviderKind.ANTHROPIC.defaultModel
        val kind = when {
            agent == null -> storedKind ?: ProviderKind.ANTHROPIC
            agent == AgentKind.DEEPSEEK_HARNESS && (!hasAgentProfile || legacyClaudeDefaultInDeepSeek) -> ProviderKind.DEEPSEEK
            storedKind != null && storedKind in providersForAgent(agent) -> storedKind
            agent == AgentKind.DEEPSEEK_HARNESS -> ProviderKind.DEEPSEEK
            else -> ProviderKind.ANTHROPIC
        }
        val useStoredValues = storedKind == kind
        val savedModel = if (useStoredValues) {
            preferences.getString("${sourcePrefix}model", kind.defaultModel) ?: kind.defaultModel
        } else {
            kind.defaultModel
        }
        // DeepSeek retired its legacy alias. Migrate only DeepSeek profiles so
        // custom and gateway providers keep their independently selected model.
        val model = if (
            kind == ProviderKind.DEEPSEEK &&
            savedModel in setOf("deepseek-chat", "deepseek-reasoner")
        ) {
            kind.defaultModel.also {
                preferences.edit().putString("${sourcePrefix}model", it).apply()
            }
        } else {
            savedModel
        }
        return ProviderProfile(
            kind = kind,
            baseUrl = if (useStoredValues) {
                preferences.getString("${sourcePrefix}base_url", kind.defaultBaseUrl) ?: kind.defaultBaseUrl
            } else {
                kind.defaultBaseUrl
            },
            model = model,
            hasSecret = vault.contains(kind.name),
            dshApi = if (useStoredValues) {
                preferences.getString("${sourcePrefix}dsh_api", defaultDshApiForProvider(kind))
                    ?: defaultDshApiForProvider(kind)
            } else {
                defaultDshApiForProvider(kind)
            },
            openRouterProviderOrder = if (useStoredValues) {
                preferences.getString("${sourcePrefix}openrouter_order", "").orEmpty()
            } else {
                ""
            },
            openRouterAllowFallbacks = if (useStoredValues) {
                preferences.getBoolean("${sourcePrefix}openrouter_allow_fallbacks", true)
            } else {
                true
            },
        )
    }

    private fun providerPrefix(agent: AgentKind): String = "provider_${agent.stableId.replace('-', '_')}_"

    fun saveProjects(projects: List<Project>) {
        saveProjectsToKey("projects_json", projects)
    }

    fun saveTeamProjects(projects: List<Project>) {
        saveProjectsToKey("team_projects_json", projects)
    }

    var activeTeamProjectId: String?
        get() = preferences.getString("active_team_project_id", null)?.takeIf { it.isNotBlank() }
        set(value) {
            preferences.edit().putString("active_team_project_id", value.orEmpty()).apply()
        }

    var ownerDisplayName: String
        get() = preferences.getString("owner_display_name", "").orEmpty()
        set(value) {
            preferences.edit().putString("owner_display_name", value.trim()).apply()
        }

    fun isTeamAgentAntigravitySignedIn(slotName: String): Boolean =
        preferences.getBoolean("team_agy_signed_in_$slotName", false)

    fun setTeamAgentAntigravitySignedIn(slotName: String, signedIn: Boolean) {
        preferences.edit().putBoolean("team_agy_signed_in_$slotName", signedIn).apply()
    }

    fun getTeamAgentAntigravityEmail(slotName: String): String =
        preferences.getString("team_agy_email_$slotName", "").orEmpty()

    fun setTeamAgentAntigravityEmail(slotName: String, email: String) {
        preferences.edit().putString("team_agy_email_$slotName", email).apply()
    }

    fun loadTeamProjects(): List<Project> {
        val raw = preferences.getString("team_projects_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                Project(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    description = obj.optString("description"),
                    language = obj.optString("language", "General"),
                    slug = obj.optString("slug").ifBlank { projectSlug(obj.getString("name")) },
                    rootPath = obj.optString("rootPath"),
                    createdAtMillis = obj.optLong("createdAtMillis", obj.optLong("updatedAtMillis", System.currentTimeMillis())),
                    updatedAtMillis = obj.optLong("updatedAtMillis", System.currentTimeMillis()),
                    kind = runCatching { ProjectKind.valueOf(obj.optString("kind", ProjectKind.PROJECT.name)) }
                        .getOrDefault(ProjectKind.PROJECT),
                    type = runCatching { ProjectType.valueOf(obj.optString("type", ProjectType.GENERAL.name)) }
                        .getOrDefault(ProjectType.GENERAL),
                    workspaceKind = runCatching {
                        val rawWk = obj.optString("workspaceKind", "")
                        if (rawWk.isNotBlank()) com.jarves.mh.model.WorkspaceKind.valueOf(rawWk)
                        else {
                            val parsedType = runCatching { ProjectType.valueOf(obj.optString("type", ProjectType.GENERAL.name)) }.getOrDefault(ProjectType.GENERAL)
                            if (parsedType == ProjectType.GENERAL) com.jarves.mh.model.WorkspaceKind.FOLDER_WORKSPACE else com.jarves.mh.model.WorkspaceKind.APP_PROJECT
                        }
                    }.getOrDefault(com.jarves.mh.model.WorkspaceKind.FOLDER_WORKSPACE),
                    androidTemplate = obj.optString("androidTemplate").takeIf(String::isNotBlank)?.let {
                        runCatching { AndroidTemplate.valueOf(it) }.getOrNull()
                    },
                    iconKey = obj.optString("iconKey", ""),
                    customIconPath = obj.optString("customIconPath").takeIf(String::isNotBlank),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveProjectsToKey(key: String, projects: List<Project>) {
        val arr = JSONArray()
        projects.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("language", p.language)
                put("slug", p.slug)
                put("rootPath", p.rootPath)
                put("createdAtMillis", p.createdAtMillis)
                put("updatedAtMillis", p.updatedAtMillis)
                put("kind", p.kind.name)
                put("workspaceKind", p.workspaceKind.name)
                put("type", p.type.name)
                p.androidTemplate?.let { put("androidTemplate", it.name) }
                if (p.iconKey.isNotBlank()) put("iconKey", p.iconKey)
                p.customIconPath?.takeIf(String::isNotBlank)?.let { put("customIconPath", it) }
            })
        }
        preferences.edit().putString(key, arr.toString()).apply()
    }

    fun loadProjects(): List<Project> {
        val raw = preferences.getString("projects_json", null) ?: return emptyList()
        var needsSave = false
        val list = runCatching {
            val arr = JSONArray(raw)
            val usedSlugs = mutableSetOf<String>()
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val id = obj.getString("id")
                val name = obj.getString("name")
                val storedKind = obj.optString("kind", ProjectKind.PROJECT.name)
                if (!obj.has("kind") || storedKind == "QUICK_CHAT") needsSave = true
                val requestedSlug = obj.optString("slug").ifBlank { projectSlug(name) }
                var slug = requestedSlug
                if (!usedSlugs.add(slug)) {
                    slug = "$requestedSlug-${id.take(6)}"
                    var suffix = 2
                    while (!usedSlugs.add(slug)) slug = "$requestedSlug-${suffix++}"
                }
                if (slug != obj.optString("slug")) needsSave = true
                var millis = obj.optLong("updatedAtMillis", 0L)
                if (millis <= 0L) {
                    val workspaceDir = File(context.filesDir, "workspaces/$id")
                    millis = if (workspaceDir.exists() && workspaceDir.lastModified() > 0L) {
                        workspaceDir.lastModified()
                    } else {
                        System.currentTimeMillis() - 3600_000L
                    }
                    needsSave = true
                }
                Project(
                    id = id,
                    name = name,
                    description = obj.optString("description", ""),
                    language = obj.optString("language", ""),
                    slug = slug,
                    rootPath = obj.optString("rootPath", "").takeIf { root ->
                        root.isBlank() || (!root.startsWith('/') && !root.contains(".."))
                    } ?: "",
                    updatedAtMillis = millis,
                    createdAtMillis = obj.optLong("createdAtMillis", millis),
                    kind = when (storedKind) {
                        "QUICK_CHAT" -> ProjectKind.QUICK_PROJECT
                        else -> runCatching { ProjectKind.valueOf(storedKind) }
                            .getOrDefault(ProjectKind.PROJECT)
                    },
                    type = runCatching {
                        ProjectType.valueOf(obj.optString("type", ProjectType.GENERAL.name))
                    }.getOrDefault(ProjectType.GENERAL),
                    androidTemplate = obj.optString("androidTemplate").takeIf(String::isNotBlank)?.let {
                        runCatching { AndroidTemplate.valueOf(it) }.getOrNull()
                    },
                    iconKey = obj.optString("iconKey", ""),
                    customIconPath = obj.optString("customIconPath").takeIf(String::isNotBlank),
                )
            }
        }.getOrDefault(emptyList())

        if (needsSave && list.isNotEmpty()) {
            saveProjects(list)
        }
        return list
    }

    private val chatsDir = File(context.filesDir, "chats").also { it.mkdirs() }
    private val soloChatLock = Any()

    fun saveProjectChats(projectId: String, chats: List<ProjectChat>) {
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val arr = JSONArray()
        chats.forEach { chat ->
            arr.put(JSONObject().apply {
                put("id", chat.id)
                put("title", chat.title)
                put("createdAtMillis", chat.createdAtMillis)
                put("updatedAtMillis", chat.updatedAtMillis)
            })
        }
        File(projectDir, "index.json").writeText(arr.toString())
    }

    fun loadProjectChats(projectId: String): List<ProjectChat> {
        val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
        val index = File(projectDir, "index.json")
        if (index.exists()) {
            return runCatching {
                val arr = JSONArray(index.readText())
                (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    ProjectChat(
                        id = obj.getString("id"),
                        title = obj.optString("title", "Chat"),
                        createdAtMillis = obj.optLong("createdAtMillis", System.currentTimeMillis()),
                        updatedAtMillis = obj.optLong("updatedAtMillis", System.currentTimeMillis()),
                    )
                }.sortedByDescending { it.updatedAtMillis }
            }.getOrDefault(emptyList())
        }

        // Migrate the original one-file-per-project conversation without losing it.
        val legacy = File(chatsDir, "$projectId.json")
        val legacyMessages = loadLegacyMessages(legacy)
        val now = System.currentTimeMillis()
        val chat = ProjectChat(
            id = "main",
            title = legacyMessages.firstOrNull { it.fromUser }?.text?.toChatTitle() ?: "Main chat",
            createdAtMillis = now,
            updatedAtMillis = now,
        )
        saveProjectChats(projectId, listOf(chat))
        if (legacyMessages.isNotEmpty()) saveMessages(projectId, chat.id, legacyMessages)
        return listOf(chat)
    }

    fun saveMessages(projectId: String, chatId: String, messages: List<ChatMessage>) {
        synchronized(soloChatLock) {
            val bounded = if (messages.size > MAX_SOLO_PERSISTED_MESSAGES) {
                messages.takeLast(MAX_SOLO_PERSISTED_MESSAGES)
            } else {
                messages
            }
            val arr = JSONArray()
            bounded.forEach { m ->
                val safeText = com.jarves.mh.multiagent.chat.ChatHistoryStorageGuard.boundText(
                    m.text,
                    MAX_SOLO_MESSAGE_TEXT_CHARS,
                )
                val boundedWorkItems = if (m.workItems.size > MAX_SOLO_WORK_ITEMS_PER_MESSAGE) {
                    m.workItems.takeLast(MAX_SOLO_WORK_ITEMS_PER_MESSAGE)
                } else {
                    m.workItems
                }
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("fromUser", m.fromUser)
                    put("text", safeText)
                    put("createdAt", m.createdAt.toString())
                    put("attachments", JSONArray().apply {
                        m.attachments.forEach { attachment ->
                            put(JSONObject().apply {
                                put("id", attachment.id)
                                put("displayName", attachment.displayName)
                                put("relativePath", attachment.relativePath)
                                put("mimeType", attachment.mimeType)
                                put("sizeBytes", attachment.sizeBytes)
                            })
                        }
                    })
                    put("workedMillis", m.workedMillis)
                    put("workItems", JSONArray().apply {
                        boundedWorkItems.forEach { item ->
                            put(JSONObject().apply {
                                put("title", item.title.take(512))
                                put("detail", item.detail.take(1_024))
                                put("isComplete", item.isComplete)
                                put("isCommand", item.isCommand)
                            })
                        }
                    })
                })
            }
            val projectDir = File(chatsDir, projectId).also { it.mkdirs() }
            val destination = File(projectDir, "$chatId.json")
            val temporary = File(projectDir, ".$chatId.json.tmp")
            temporary.writeText(arr.toString())
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
        }
    }

    fun loadMessages(projectId: String, chatId: String): List<ChatMessage> {
        val file = File(File(chatsDir, projectId), "$chatId.json")
        return loadLegacyMessages(file)
    }

    fun deleteProjectChats(projectId: String) {
        File(chatsDir, projectId).deleteRecursively()
        File(chatsDir, "$projectId.json").delete()
    }

    private fun loadLegacyMessages(file: File): List<ChatMessage> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                ChatMessage(
                    id = obj.getString("id"),
                    fromUser = obj.getBoolean("fromUser"),
                    text = obj.getString("text"),
                    createdAt = runCatching { Instant.parse(obj.getString("createdAt")) }
                        .getOrDefault(Instant.now()),
                    attachments = obj.optJSONArray("attachments")?.let { attachments ->
                        (0 until attachments.length()).mapNotNull { index ->
                            runCatching {
                                attachments.getJSONObject(index).let { attachment ->
                                    ChatAttachment(
                                        id = attachment.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
                                        displayName = attachment.getString("displayName"),
                                        relativePath = attachment.getString("relativePath"),
                                        mimeType = attachment.optString("mimeType", "application/octet-stream"),
                                        sizeBytes = attachment.optLong("sizeBytes", 0L),
                                    )
                                }
                            }.getOrNull()
                        }
                    }.orEmpty(),
                    workedMillis = obj.optLong("workedMillis", 0L),
                    workItems = obj.optJSONArray("workItems")?.let { workItems ->
                        (0 until workItems.length()).mapNotNull { index ->
                            runCatching {
                                workItems.getJSONObject(index).let { item ->
                                    com.jarves.mh.model.ActivityItem(
                                        title = item.optString("title"),
                                        detail = item.optString("detail"),
                                        isComplete = item.optBoolean("isComplete", true),
                                        isCommand = item.optBoolean("isCommand", false),
                                    )
                                }
                            }.getOrNull()
                        }
                    }.orEmpty(),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun String.toChatTitle(): String {
        val clean = replace(Regex("\\s+"), " ").trim()
        return if (clean.length <= 42) clean else clean.take(39).trimEnd() + "…"
    }

    companion object {
        const val MAX_SOLO_PERSISTED_MESSAGES = 300
        const val MAX_SOLO_MESSAGE_TEXT_CHARS = 65_536
        const val MAX_SOLO_WORK_ITEMS_PER_MESSAGE = 80

        /** Install and update state that describes this phone, not the user's work. */
        val DEVICE_ONLY_KEYS = setOf(
            "runtime_setup_complete",
            "background_setup_complete",
            "last_app_update_check_millis",
            "debug_update_manifest_url",
            "test_provider_defaults_version",
            "dsh_version",
            "whats_new_seen_code",
            "backup_feature_seen",
            "device_prefers_github_build",
            "local_build_failure_reason",
        )
    }
}
