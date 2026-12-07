# Bringing the Mobile-Harness messaging / token-economy system into ORQEN

Status: **Phase 1 verified locally** — `:app:compileOnlineDebugKotlin` is clean and
`SkillDeliveryTest` is 10/10 green. Phases 2–3 below are not implemented yet.
Reference upstream: `https://github.com/techjarves/Mobile-Harness.git` @ `60e1172`
Target: ORQEN (`com.orqen.app`, package `com.jarves.mh`) @ `d770edd`

---

## 0. What was actually measured before changing anything

ORQEN is a **direct descendant** of Mobile Harness: same package (`com.jarves.mh`), same bridges,
same `RuntimeBridge`/`LocalFormatGateway`/`BoundedFileReads` code, same
`recentWithinCharacterBudget()` history budget. Upstream ships **90** Kotlin files; ORQEN ships
**337**. A file-by-file diff was run in both directions:

| Direction | Count |
| --- | --- |
| Files only in ORQEN | 182 |
| Files only in upstream | 17 |
| Shared files, byte-identical | 8 |

Every one of the 17 upstream-only files was inspected and mapped:

| Upstream file | ORQEN equivalent | Verdict |
| --- | --- | --- |
| `runtime/SkillLibrary.kt` | `skills/SkillManager.kt` (SharedPreferences JSON) | **upstream is the token-lean design** → ported |
| `runtime/AgentSkillSession.kt` | *(none)* | **ported** |
| `network/SkillDirectory.kt` | *(none)* | **ported** |
| `runtime/ManagedMcpServers.kt` | `mcp/McpStore.kt` (rich, but never reaches a CLI) | **ported** |
| `runtime/McpConnectionTest.kt` | `mcp/McpConnectionManager.kt` (API lane only) | **ported** |
| `runtime/RuntimeBundleStorage.kt` | *(none)* | **ported** |
| `CrashGuard.kt` | *(none)* | **ported** |
| `ui/RecoveryScreen.kt`, `ui/SkillsScreen.kt`, `ui/McpServersScreen.kt`, `ui/ProjectChatsSheet.kt`, `ui/SyntaxHighlighter.kt`, `ui/WorkspaceGitUi.kt`, `runtime/WorkspaceGit.kt` | ORQEN has richer equivalents (`SkillManagementScreen`, `McpManagementScreen`, multi-session chat, `CodeAndMarkdownViewer`, `LocalFirstGitEngine`) | **not replaced** — ORQEN's version is a superset |
| `network/ReaCompanionClient.kt`, `runtime/OnDeviceRea.kt`, `ui/ReaWorkspace.kt` + `assets/rea/*` | *(none)* | **Phase 3** (separate artifact-analysis product feature, not messaging) |

### The conclusion that drove the plan

Upstream is **not** a more token-efficient app overall. Its multi-agent/API lane has no context
engine at all; ORQEN's `context/` package (adaptive per-model budget, economic tiers, `reuse_of`
tool-result dedupe, durable task state) is strictly more advanced and has benchmarks attached
(`docs/CONTEXT_ENGINE.md`).

What upstream *does* have — and ORQEN completely lacks — is the **delivery half** of the messaging
system: **how standing instructions (skills, MCP servers) reach an agent without being pasted into
the prompt.** That is the real, measurable difference, and it is what this port brings over.

| Mechanism | Mobile Harness | ORQEN before this change | Tokens per turn |
| --- | --- | --- | --- |
| Skill delivery | skill directory **bind-mounted** at the CLI's own skills path; prompt carries only `Read /…/SKILL.md` | instruction body **inlined** up to 4 × 900 chars into `runtimePrompt` | 0 → ~3.6 K chars saved |
| MCP delivery | native config file / argv (`--mcp-config`, `--allowedTools`, `--patch dsh-mcp.yaml`, bind-mounted `mcp_config.json`) | *no delivery to the CLI lanes at all*; MCP described as **text** (`mcpPromptBlock`) for the API lane | prompt text → 0 |
| Skill catalog | `skills.sh` search/browse (`SkillDirectory`) | none | – |
| Crash loop recovery | `CrashGuard` + recovery screen | none | – |
| Bundle staging | `RuntimeBundleStorage` (survives cache trim) | inline in installer | – |

Token accounting for the skill change alone: `SkillManager.buildSkillsPromptSection` emits
`maxSkills = 4` × `skill.instructions.take(900)` ≈ 3.6 K characters (~900 tokens) **on every turn**
of every solo chat. Replacing it with a mount + a one-line pointer removes that from the prompt
entirely; the agent reads the file only in the turns that need it.

---

## 1. Design decisions

1. **Additive, never destructive.** ORQEN's `context/`, `mcp/`, `skills/` and multi-agent engine are
   kept. Upstream files are ported as *new* modules under `runtime/` + `network/`, and wired into the
   request path.
2. **One delivery path for every lane.** The skill/MCP session is prepared inside each CLI bridge
   (`ClaudeRuntimeBridge`, `DshRuntimeBridge`, `AntigravityRuntimeBridge`), so solo chat, team chat
   and the swarm all get the same behaviour instead of three ad-hoc implementations.
3. **Transport stays a capability, not a branch.** `AgentSkillSession` translates one stored MCP
   definition into each agent's native wire format (`nativeMcpConfig`), which is what removes the
   per-agent `if` blocks from the bridges.
4. **No new network surface for skills.** Import still goes through the existing
   `SkillRemoteInstaller`/GitHub paths; `SkillDirectory` only *lists* the public `skills.sh` catalog
   and every response is byte-capped at 256 KB, 20 rows.
5. **Nothing in the prompt that can be a file.** Skills → mount; MCP → config; attachments →
   workspace path; tool results → `reuse_of` reference (already present).

---

## 2. Phase 1 — delivered in this change

### 2.1 New modules (ported from upstream, adapted to ORQEN)

| File | Purpose |
| --- | --- |
| `skills/SkillLibrary.kt` | File-backed `SKILL.md` library (`filesDir/skills/<name>/`), ZIP + GitHub import, per-project enable, archive limits (32 MiB / 64 MiB / 10 000 entries), symlink policy. |
| `network/SkillDirectory.kt` | `skills.sh` search + leaderboard browser, response caps. |
| `runtime/ManagedMcpServers.kt` | Vault-encrypted MCP registry + `nativeMcpConfig()` translation into Claude / DSH / Antigravity wire formats. |
| `runtime/McpConnectionTest.kt` | Probe a stored MCP server before enabling it. |
| `runtime/AgentSkillSession.kt` | Builds the per-session skill mount set + MCP argv/config and returns the **reference prompt** (`Read <path>/SKILL.md`) instead of the skill body. |
| `runtime/RuntimeBundleStorage.kt` | Download staging outside `cache/` so a cache trim cannot corrupt a half-downloaded runtime bundle. |
| `CrashGuard.kt` | Launch/crash-loop detection, last-crash report, chat quarantine. |

### 2.2 Plumbing

- `RuntimeInstaller.process()` gains `extraBinds: List<Pair<File, String>>` so a skill directory can
  be mounted at `/root/.claude/skills`, `/root/.agents/skills`, `/root/.gemini/config/skills`.
- `RuntimeBridge.startSession()` gains `selectedSkill: String? = null` (defaulted, so every existing
  caller keeps compiling and behaving identically).
- `ClaudeRuntimeBridge`, `DshRuntimeBridge`, `AntigravityRuntimeBridge` prepare an `AgentSkillSession`
  per turn, pass `session.prompt(...)` as the request text, append `session.arguments` to argv and
  `session.binds` to the mount list.

### 2.3 Behaviour change in solo chat

`MainViewModel.startPrompt()` no longer prepends `<active_skills>` bodies. The skills block becomes a
single pointer line produced by the skill session; the agent reads `SKILL.md` when the step needs it.

---

## 3. Phase 2 — next (not in this change)

1. `RuntimeLaunchConfigBuilder`/`buildContextPrompt` hoist: Claude and DSH carry a copy-pasted
   `buildContextPrompt` that has already drifted (DSH gates the Android toolchain paragraph on
   `isStackInstalled`, Claude always emits ~600 chars of it). Hoist to one shared, budget-aware
   builder.
2. Drop empty work-block messages (`text = ""`) from the serialized transcript — they currently
   serialize as bare `Assistant:` lines.
3. Real conversation compaction for the solo lane: `HierarchicalMemoryManager.compactConversationIfNeeded`
   exists but has **no production call site**; wire it, or route the solo transcript through
   `AgentContextManager.govern()` so the solo lane finally gets the context engine.
4. Antigravity-style resume for Claude/DSH (`--resume` / session ids) — the single largest remaining
   payload win (O(n) → O(1) per turn). Requires validating that the bundled CLI builds support it.
5. Retention: `agent_messages` / `task_events` are never deleted.

---

## 4. Phase 3 — REA parity

`OnDeviceRea`, `ReaCompanionClient`, `ReaWorkspace` and `assets/rea/*` are a self-contained artifact
analysis product feature (APK/archive/SQLite/HAR inspection) that also registers an MCP server. It is
not part of the messaging pipeline and needs `dist/` packaging plus `BuildConfig` additions, so it is
tracked separately.

---

## 5. Verification

- `gradle :app:compileOnlineDebugKotlin` — must stay green.
- Unit tests (JVM, no Android): skill-name/metadata validation, `nativeMcpConfig` translation for all
  three agents, `AgentSkillSession.prompt()` shape (reference, never body), MCP registry encode/decode
  round-trip, `decodeMcpServers` tolerance.
- Manual: install a GitHub skill → confirm `<active_skills>` bodies disappear from the prompt and the
  directory appears under the agent's skills path; add an MCP server → confirm `--mcp-config` /
  `--patch` appears in argv rather than prompt text.
