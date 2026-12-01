# ORQEN Upgrade v3.0 — Progress

Legend: DONE (verified by execution) · CODE (written, not built) · PARTIAL · TODO

## Phase 0 — Audit & preparation

| Item | State |
|---|---|
| Fetch origin/main, record SHA | DONE — base `c0f9592` |
| git status inspected, work preserved | DONE |
| ARCHITECTURE.md + reports read | DONE |
| Component → feature mapping | DONE (see implementation-plan.md) |
| `.ai/orqen-upgrade/` docs | DONE (this folder) |
| AndroidHarness reference comparison | TODO — needs the reference repo checked out |

## Phase 1 — Stability & performance

| Item | State |
|---|---|
| Preview file walk/read off Main | DONE |
| Stable LazyColumn keys in chat lists | DONE (already keyed by id) |
| Regex hoisting in activity rows | DONE |
| Long message spill to `.md` | DONE |
| Context bounded per agent turn (8 messages, 1.6k tool text) | CODE |
| Streaming batching (O(n²) deltas) | TODO — next |
| Memory-pressure integration review | PARTIAL — `AgentResourceManager` exists |

## Phase 2 — Chat experience

| Item | State |
|---|---|
| Tool disclosure collapsed by default | DONE |
| Per-agent colours | DONE |
| Markdown + language highlighting in viewer | DONE |
| Usage: provider vs estimated distinction | PARTIAL — fields exist, UI not audited |
| Streaming smoothness | TODO |
| Single voice entry point (2.7) | TODO |

## Phase 3 — Workspace / Manager

| Item | State |
|---|---|
| Active project chip in chat (3.1 partial) | DONE |
| Green running indicator on project cards | TODO |
| Context-aware start/resume button (3.3) | TODO |
| Manager status bound to supervisor snapshots (3.4–3.5) | TODO |
| Plan button in chat (3.6) | TODO |

## Phase 4 — Git & permissions

| Item | State |
|---|---|
| Push with URL/key only | EXISTS |
| Commit dialog with file selection + diff | TODO |
| Four permission modes + centralized enforcement | TODO |

## Phase 5 — Notifications & subsystems

| Item | State |
|---|---|
| Skill install from GitHub | DONE |
| MCP auto-reconnect | DONE |
| Settings grouping, provider add flow | DONE |
| Activity notifications per agent | TODO |
| Camera-area / live updates | TODO — platform dependent |

## Phase 6 — Backup & restore

| Item | State |
|---|---|
| App data + secrets backup | EXISTS |
| `.orqenbackup` encrypted archive with scopes | TODO |
| SDK/NDK/runtime/downloads scopes | TODO |
| Fresh-install restore validation | TODO — needs device test |

## Verification status

- Syntax check (kotlinc parse) on every file touched earlier: PASS, 0 syntax errors.
- Pure-logic engines executed on a JVM: ReviewProtocol 9/9, SIVE 45/45, ledger 15/15.
- **Full gate run on 2026-12-01** (JDK 17, SDK 36, NDK 28, submodules initialised):
  `:app:testOnlineDebugUnitTest` 587/587 pass (68 suites, exit 0);
  `:app:assembleOnlineDebug` BUILD SUCCESSFUL (exit 0), APK 77 MB.
  See `.ai/orqen-upgrade/test-results.md` for durations and the APK hash.
- Owner requests (continue install, install queue, network resume, chat continuation): implemented
  and covered by `ChatContinuationPolicyTest` + `ArchiveHeaderValidatorTest`.
- Still device-only: live network drop/reconnect, real multi-stack downloads, backup restore.
