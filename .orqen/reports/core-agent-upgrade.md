# ORQEN Core Agent Upgrade — Delivery Report

> Scope: the Phase 0–8 upgrade request. This report records what was actually implemented and
> verified, what was deliberately left out, and why. Where something could not be verified in this
> environment it says so instead of claiming success.
>
> Base commit at start of work: `e1049ebb500e9d8f626bcd5a09408d9484349212`.
> Environment: JDK 17, Gradle 8.14.3, Android SDK 36, build-tools 35.0.0, NDK 28.2, ARM64 aapt2.

---

## 1. Root causes discovered (all reproduced from source, then fixed)

### RC-A — The app closed immediately on every launch (1.0.11 regression)

**Symptom the Owner reported:** open the app → it closes; open again → it closes.

**Evidence:** the phone's stack trace pointed at `MainViewModel.kt:1293`:

```
java.lang.NullPointerException: Parameter specified as non-null is null:
    method kotlin.collections.CollectionsKt___CollectionsKt.toList, parameter <this>
    at com.jarves.mh.ui.MainViewModel$2$1.emit(MainViewModel.kt:1293)
    at com.jarves.mh.ui.MainViewModel.<init>(MainViewModel.kt:1266)
```

**Root cause:** `MainViewModel`'s `init` block starts collectors on `viewModelScope`, which uses
`Dispatchers.Main.immediate`. A `StateFlow.collect` emits its current value *synchronously*, so the
collector body runs **during construction**. That body read `devStackInstallQueue`, which was declared
at line 4007 — far below the `init` block at 1263–1468. Kotlin initialises properties in declaration
order, so the field was still `null` when read, and `.toList()` threw. `pendingAndroidHealthRefreshAfterStack`
was declared below `init` too and had the same hazard.

**Fix:** both fields are declared above `init`, with a comment stating the ordering constraint. An
automated scan of every class-level member touched by the first `init` block found exactly these two
(and no others).

**Proof:** `AppStartupTest` boots the real Android framework on the JVM (Robolectric), constructs
`MainViewModel` and launches `MainActivity`. Both pass:

```
com.jarves.mh.startup.AppStartupTest  tests=2 failures=0 errors=0 time=44.4s
   - mainActivityReachesFirstFrame
   - viewModelConstructsOnColdStart
```

### RC-B — A CI build could silently get a different signing key

AGP falls back to generating a fresh `~/.android/debug.keystore` per machine. A differently-signed
APK cannot install over the installed app ("App not installed"). The workflow only *warned* when
`ci/debug.keystore` was missing, and the generated workflow for ORQEN projects did the same.

**Fix:** the certificate is now pinned by SHA-256 in three places that are cross-checked by a test:

| Location | Enforcement |
| --- | --- |
| `CiDebugKey.CERT_SHA256` | `certificateSha256()` / `matchesPinnedKey()` |
| `app/build.gradle.kts` (`validateSigningCiDebug`) | build **fails** if the keystore is not that certificate |
| `app/build.gradle.kts` (configuration) | on CI, **fails** if `ci/debug.keystore` is missing instead of using a generated key |
| `.github/workflows/android-build.yml` | refuses to build when the committed key is missing (fingerprint check is in `.orqen/reports/ci-signing-key-check.patch`, see L2) |
| generated project workflow | installs the embedded pinned key, never overwrites a project's own key |

Pinned value, verified against **both** sources (committed keystore and the embedded base64):

```
SHA256: F5:06:E2:13:14:5A:52:D3:21:DC:89:CC:9B:FD:C0:2C:6A:7B:99:F8:A3:BA:37:E2:DC:4A:97:A6:DE:B2:6C:7C
```

**Proof:** `CiDebugKeyTest` 6/6, including `matchesPinnedKeyRejectsAForeignKeystore` (a keystore
without the `orqen-debug` alias is rejected) and `gradleSigningCheckPinsTheSameFingerprint`.

### RC-C — A cached agent answer could be replayed as a fresh step result (audit RC6)

`TeamAgentRunner.executeTurn` caches on `slot|provider|model|promptHash|workspaceSignature` and the
supervised path enabled it (`AIExecutionRuntime.kt:115`). In a loop, a step could therefore "complete"
by replaying a previous step's text, `modifiedFiles` and `toolEvidence` without executing anything.

**Fix:** `TeamAgentRunnerRuntimeAdapter(enableResponseCache = false)`; the supervised path no longer
uses the cache. Correctness beats the token saving.

### RC-D — Stale test evidence could be reused after uncommitted edits (audit RC7)

The verification ledger was keyed on `commit | command`. Agents edit files *without committing*, so
HEAD stayed constant while the bytes under test changed: FAIL → edit → re-run could return an earlier
PASS for a tree that never passed.

**Fix:** `GitRevision.worktreeRevision()` folds the working tree into the key:
`<sha>` when clean, `<sha>+dirty:<hash>` when dirty, `dirty:<hash>` when there is no commit. The
fingerprint hashes `git status --porcelain` **and** each changed file's size+mtime, so editing the
same file twice still invalidates evidence (bounded at 200 paths).

The build dedup key in `MainViewModel` had the same defect (`File(".git/HEAD").readText()` returns
the literal `ref: refs/heads/main` for every commit on a branch); it now uses the same helper.

**Proof:** `WorktreeRevisionEvidenceTest` 7/7, including
`twoEditsToTheSameFileAreDistinctEvenWhenStatusTextMatches` and
`ledgerDoesNotReuseAPassAcrossWorkingTreeChanges`.

### RC-E — Truncation deleted the part of the log the agent needed

`AgenticToolLoop` did `stdout.take(1600)`, keeping the *head* of a build log — dependency downloads
and Gradle progress — while `BUILD FAILED` and the compile error sit at the *end*.

**Fix:** `elideForAgent()` keeps both ends with a visible elision marker, and the budget is 8 KB.
Head gets 45%, tail 55%.

**Proof:** `ToolResultElisionTest` 4/4 (`longOutputKeepsTheFailureAtTheEnd` asserts the failure
survives and the head is still present).

### RC-F — The tool prompt advertised tools that did not exist (audit RC12)

`toolPromptInstructions` always listed `web_*`, `mcp_call`, `run_command` regardless of whether the
session had a web engine, an MCP server or a shell. The model called them, got errors, and retried
impossible actions.

**Fix:** the prompt is now capability-gated (`webEnabled`, `mcpEnabled`, `allowShell`, `readOnly`),
and the caller passes the real values (`WebIntelligenceProvider.peek() != null`,
`mcpToolInvoker != null`, installed Linux runtime).

**Proof:** `ToolPromptCapabilityTest` 4/4. Writing it found a second, pre-existing leak: the
"prefer edit_file over write_file" hint mentioned `write_file` even in read-only chat mode. Fixed.

---

## 2. Architecture changes

No new engine, no rewrite, no second orchestration layer. Every change is inside an existing class.

```
MainViewModel
  ├─ init collectors ............ reads only fields declared above `init`   [RC-A]
  ├─ build dedup key ............ GitRevision.worktreeRevision()            [RC-D]
  └─ buildAndLocateTeamAndroidApk
        └─ buildApkViaGitHub ──► GitHubApkBuildService
              ├─ renders workflow with the embedded pinned key            [RC-B]
              ├─ `gh run download` the artifact
              └─ copies APK into <project>/apk/  → chat install card

AIExecutionRuntime (team steps)
  └─ TeamAgentRunnerRuntimeAdapter(enableResponseCache = false)            [RC-C]
        └─ TeamAgentRunner.executeTurn
              └─ toolPromptInstructions(real capabilities)                [RC-F]
                    └─ AgenticToolLoop
                          ├─ verification ledger keyed on revision+dirty  [RC-D]
                          └─ elideForAgent() 8 KB head+tail               [RC-E]
```

## 3. Files modified

**Production code**

| File | Change |
| --- | --- |
| `ui/MainViewModel.kt` | field ordering fix (cold-start crash); build dedup key uses the real revision |
| `runtime/CiDebugKey.kt` | `ALIAS`, `PASSWORD`, `CERT_SHA256`, `certificateSha256()`, `matchesPinnedKey()` |
| `app/build.gradle.kts` | `validateSigningCiDebug` fingerprint gate; CI refuses to build without the key; Robolectric test deps; version 1.0.12 |
| `runtime/GitHubApkBuild.kt` | generated workflow installs/verifies the pinned key, keeps a project's own key |
| `runtime/WorkspaceToolExecutor.kt` | revision-keyed ledger; capability-gated prompt; `elideForAgent`, 8 KB budget |
| `runtime/TeamAgentRunner.kt` | passes real capabilities to the tool prompt |
| `multiagent/engine/AIExecutionRuntime.kt` | `enableResponseCache` param, off for supervised steps |
| `multiagent/engine/GitRevision.kt` | `worktreeRevision()`, `dirtyFingerprint()` |
| `.orqen/reports/ci-signing-key-check.patch` | pending workflow-level fingerprint check (see L2) |

**Tests added**

| File | Tests |
| --- | --- |
| `startup/AppStartupTest.kt` | 2 (cold start, first frame) |
| `runtime/CiDebugKeyTest.kt` | 6 |
| `runtime/ToolResultElisionTest.kt` | 4 |
| `runtime/ToolPromptCapabilityTest.kt` | 4 |
| `multiagent/engine/WorktreeRevisionEvidenceTest.kt` | 7 |

## 4. Tests executed and evidence

```
./gradlew :app:testOnlineDebugUnitTest
BUILD SUCCESSFUL in 9m 2s
suites=75  tests=610  failures=0  errors=0  skipped=0
```

(23 of those tests are new in this change; the suite previously counted 587.)

Release artifact (built from this tree, then published):

```
app-online-debug.apk -> apk/orqen-online.apk
versionCode 13, versionName 1.0.12
size      73,831,579 bytes
sha256    99aa4a067a74b650061edd5a396a91b99c97b94c7b258983bb685d897b778d68
signer    CN=ORQEN CI Debug, OU=CI, O=ORQEN, C=TH
cert SHA-256 f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
```

The certificate digest was read back from the *built APK* (`apksigner verify --print-certs`) and is
identical to the pinned value, which is the practical proof that this APK installs over 1.0.11.
Published at <https://github.com/EnJirad/Orqen-Harness/releases/tag/v1.0.12>; the updater manifest
`releases/latest/download/orqen-update.json` answers HTTP 200 with `versionCode: 13`, and the
downloaded asset hashes to the same sha256.

**CI proof of the same-key requirement.** GitHub Actions run
[46688118320](https://github.com/EnJirad/Orqen-Harness/actions/runs/46688118320) built commit
`2589415` on a clean runner and finished **success**. Its artifact was downloaded back into this
project exactly as the Owner asked (`apk/orqen-online-github.apk`), and the two APKs are signed by
the *same* certificate:

```
apk/orqen-online-github.apk   f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
apk/orqen-online.apk          f506e213145a52d321dc89cc9bfdc02c6a7b99f8a3ba37e2dc4a97a6deb26c7c
```

Their file hashes differ (build timestamps), which is expected; the certificate is what Android
compares, so either installs over 1.0.11 and over the other.

## 5. What was NOT implemented (honest status)

The request contained eight phases. Phases that need multi-day work in areas the audit ranked
*after* the correctness fixes were deliberately not attempted, because shipping half of them would
have risked the working product. They are listed here rather than implied as done.

| Item | Audit ID | Status | Why |
| --- | --- | --- | --- |
| Native `tools`/`tool_calls` in the provider protocol | P1 | **done in 1.0.13** | Implemented in `provider/core/ToolProtocol.kt` + the OpenAI/Anthropic/Gemini adapters, with the text protocol kept as a fallback. Evidence in `core-agent-capability-parity.md`. |
| Persisted transcript / stateful continuation | P2 | **not done** | Needs a new table plus migration for `agent_sessions`. |
| Route team agents through CLI drivers | P3 | **not done** | Antigravity path already does this. |
| Single permission decision point | P4 | **not done** | Needs an Owner-facing UI for four modes. |
| `git_status` / `git_diff` / `apply_patch` tools | P5 | **not done** | Must run git inside PRoot to stay within the project boundary. |
| Separate stdout/stderr from `ProotWorkspaceCommandRunner` | P0.4 (partly) | **not done** | `installer.process` exposes a single merged output file; separating needs a second descriptor end-to-end. The merged output is not lost — it is labelled `stdout` and the elision fix makes it readable. |
| Fair benchmark vs Mobile Harness | Phase 7 | **blocked** | No API credentials and no device in this environment. See `core-agent-benchmark.md`. |

## 6. Known limitations

- **L1 — Runtime behaviour is verified on Robolectric, not on a phone.** The crash fix is proven at
  the ViewModel/Activity level on a real Android runtime (SDK 34), which is exactly where the crash
  was, but no on-device launch was performed here.
- **L2 — A workflow-level fingerprint check could not be pushed.** The `gh` token available here
  has scopes `gist, read:org, repo` and lacks `workflow`, so GitHub rejects any change under
  `.github/workflows/`. The exact patch is preserved at
  `.orqen/reports/ci-signing-key-check.patch`; apply it with
  `git apply .orqen/reports/ci-signing-key-check.patch` after `gh auth refresh -s workflow`.
  This does **not** weaken the guarantee: the signing identity is enforced by
  `app/build.gradle.kts` (`validateSigningCiDebug`), which runs on every CI build regardless of the
  workflow file, and the shipped workflow still refuses to build when the key is missing.
- **L3 — Project-key behaviour in the generated workflow.** If a project already tracks its own
  `ci/debug.keystore`, ORQEN now leaves it untouched (it is that project's update identity) and only
  verifies a key that ORQEN itself installed. A project that tracks a *different* key and relies on
  AGP's default debug alias will fail the build loudly rather than ship an uninstallable APK. That is
  intentional, but it has not been exercised against a real third-party project.
- **L4 — Elision is a heuristic.** 8 KB with a 45/55 split suits Gradle/pytest output; a tool whose
  error is in the middle of a huge blob is still truncated.

## 7. Recommended next steps

1. **P1 first.** Add `tools` to `ProviderAdapter.sendChatCompletion`, emit it in the OpenAI and
   Anthropic bodies, serialize `toolCalls`/`toolCallId`, and parse streamed tool deltas; convert
   `AgenticToolLoop` to append `assistant(tool_calls)` and `tool(tool_call_id, …)` messages. Keep the
   regex parser as a fallback. This is what turns "answers" into "finishes".
2. **P2 next.** Persist the message list per task so a step continues the same conversation.
3. Then measure — with credentials — using the harness described in `core-agent-benchmark.md`.
4. Run `gh auth refresh -s workflow` and push the hardened workflow file (L2).
5. Do one on-device pass: install 1.0.12 over 1.0.11 and confirm the launch crash is gone (L1).
