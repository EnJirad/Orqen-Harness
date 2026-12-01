# ORQEN Upgrade v3.0 — Implementation Plan

Base SHA at start of this pass: `c0f9592`
Repository: EnJirad/Orqen-Harness (branch `main`)

## How this plan was produced

Every line below comes from inspecting the actual tree, not from assuming the spec's description
matches the code. Where the spec assumes a missing capability, the audit says so.

## Audit — what already exists (do not rebuild)

| Spec area | Existing implementation | State |
|---|---|---|
| 2.4 Tool presentation | `ClaudeActivityDisclosure` in `PocketDevApp.kt` | Collapsed single line, expands to per-tool rows |
| 2.6 Agent identity | `agentAccentColor()` in `CentralGroupChatScreen.kt` | Four distinct hues (indigo/amber/mint/violet) |
| 2.3 Usage reporting | `RuntimeUsage`, `AgenticLoopResult.estimated*Tokens` | Provider usage recorded; estimates marked as estimates |
| 3.1 Active project (chat) | `ChatTab(activeProjectName = …)` | Added: chip above the message list |
| 5.4 File viewer | `CodeAndMarkdownViewer.kt` | Markdown rendered, language-aware highlighting, raw/preview toggle |
| 5.5 Skills | `SkillRemoteInstaller.kt` | GitHub repo / subpath / raw URL / gist-style install |
| 5.6 MCP | `McpConnectionManager.kt` | Desired-connection persistence, watchdog, backoff, foreground poke |
| 5.7 Settings/Providers | `SettingsScreenModern.kt`, `ProviderManagementScreen.kt` | Grouped sections, recommended/custom add, quota banner removed |
| Phase 1 ANR | Several fixes this session | Preview walk/read off main, stable keys, regex hoisting, long-message spill |
| Verification | `ReviewProtocol`, `SiveVerification`, `SiveRuntime`, `VerificationLedger` | Gated approvals, bounded cycles, dedup, evidence tied to commit |

## Audit — genuine gaps

1. **4.1 Git commit/push dialog** — only a URL+key push exists (`CentralGroupChatScreen.kt:286`).
   No file selection, no diff review, no commit message, no staged-file confirmation.
2. **4.2/4.3 Permission modes** — `AgentExecutionPermissions` exists but there is no user-facing
   four-mode selector and no centralized per-tool decision surface.
3. **3.3 Resume button** — no context-aware label; the interruption case is not surfaced.
4. **3.4/3.5 Manager status** — supervisor snapshots exist, but the Status tab is not driven by
   them and there is no guaranteed real-time binding.
5. **3.6 Plan button** — no entry point from the chat to the persisted plan.
6. **2.5 Streaming** — each `AssistantDelta` copies the whole message list and re-parses markdown;
   O(n²) over a long reply.
7. **2.7 Voice button** — duplicate entry points still exist.
8. **5.1–5.3 Notifications** — generic keep-alive text, no per-agent activity, no notification actions.
9. **Phase 6 Backup** — `BackupManager` covers app data and secrets but not SDK/NDK/runtime/
   downloads as separate selectable scopes, and there is no `.orqenbackup` manifest workflow.

## Sequencing (safest first)

Each item must end with a real build + unit test run on a machine with the Android SDK. This
device cannot produce that evidence, so no item below is marked complete on code alone.

1. **2.5 streaming batching** — highest user-visible latency win, contained in `MainViewModel`.
2. **3.6 Plan button** — read-only view over the persisted plan, no new storage.
3. **3.4/3.5 Manager status binding** — map existing supervisor snapshots into the Status tab.
4. **4.1 Git dialog** — `git status --porcelain`, `git diff <path>`, `git add <paths>`, commit, push;
   never stage unrelated or secret files.
5. **4.2/4.3 Permission modes** — one centralized decision function between the agent loop and
   `WorkspaceToolExecutor.executeTool`.
6. **3.3 Resume** — derive label from persisted task state, not from the last chat message.
7. **5.1–5.3 Notifications** — update existing foreground notification from real task events.
8. **Phase 6 Backup scopes** — extend the existing archive, keep `.mhbackup` compatibility.

## Guardrails

- No second orchestration engine, task database, plan store or backup system.
- No UI-only permission enforcement.
- No fabricated token usage or progress.
- No unencrypted new archives.
- No destructive git operation without explicit confirmation of the file list.
