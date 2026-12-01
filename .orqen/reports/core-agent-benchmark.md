# ORQEN vs Mobile Harness — Controlled Benchmark

> **Status: NOT RUN. This report contains no fabricated results.**
>
> Phase 7 requires comparing ORQEN against Mobile Harness under *equivalent* conditions: same model,
> same provider endpoint, same model version, equivalent generation parameters, equivalent tool
> permissions, equivalent tasks, comparable context. Those conditions cannot be met in this
> environment, so no benchmark numbers are reported. What follows is the measured evidence that *is*
> available, an explicit list of what is missing, and a harness that can be executed as-is once the
> missing pieces exist.

## 1. Why the benchmark was not run

| Requirement | Available here | Effect |
| --- | --- | --- |
| A configured model provider (API key) | **No.** No API keys in the environment, no `test-secrets.properties`, no ORQEN settings store on this machine. | No model call can be made by either system. |
| An Android device or emulator | **No.** No `adb`, no emulator image. | Neither app can be driven through its real UI. |
| Mobile Harness checked out at a pinned commit | **No.** Audited read-only over HTTPS during Phase 0. | Could be cloned, but without (1) and (2) it could not be executed either. |
| Identical tasks and permissions | Depends on (1) and (2) | Cannot be established. |

Reporting a "success rate" or a "time to completion" under these conditions would be a fabrication,
which the request explicitly forbids. It is therefore omitted.

## 2. What *is* verified (real execution evidence)

These are deterministic checks that ran in this environment and do not need a model:

```
./gradlew :app:testOnlineDebugUnitTest
BUILD SUCCESSFUL in 9m 2s
suites=75  tests=610  failures=0  errors=0  skipped=0
```

Per-suite evidence for the capabilities changed in this upgrade:

| Suite | Tests | Result | What it proves |
| --- | --- | --- | --- |
| `com.jarves.mh.startup.AppStartupTest` | 2 | pass (44.4 s) | `MainViewModel` constructs and `MainActivity` reaches its first frame on a real Android runtime (Robolectric SDK 34) — the reported launch crash is gone. |
| `com.jarves.mh.runtime.CiDebugKeyTest` | 6 | pass | The committed keystore, the embedded base64 key, the Gradle gate and the CI workflow all pin the same certificate `F5:06:E2:…:DE:B2:6C:7C`; a foreign keystore is rejected. |
| `com.jarves.mh.multiagent.engine.WorktreeRevisionEvidenceTest` | 7 | pass | Test evidence is invalidated exactly when the working tree changes; two edits to the same file are distinguishable; restoring the tree makes the evidence reusable again. |
| `com.jarves.mh.runtime.ToolResultElisionTest` | 4 | pass | A `BUILD FAILED` tail survives truncation; the budget is respected; the head is preserved. |
| `com.jarves.mh.runtime.ToolPromptCapabilityTest` | 4 | pass | Only real capabilities are advertised; read-only mode does not mention write tools. |

Static facts verified by command, not by test:

- Pinned certificate read from `ci/debug.keystore` and from the decoded `CiDebugKey.BASE64` — **both**
  report `F5:06:E2:13:14:5A:52:D3:21:DC:89:CC:9B:FD:C0:2C:6A:7B:99:F8:A3:BA:37:E2:DC:4A:97:A6:DE:B2:6C:7C`,
  alias `orqen-debug`, 2674-byte PKCS12 store.
- The APK produced from this tree reports `versionCode=13`, `versionName=1.0.12` and is signed with
  that certificate (see the delivery report / release notes for the artifact hash).

## 3. Partially measured: token/latency effect of the tool-result budget

The audit could not measure the cost of the old 1,600-character truncation. This change makes a
related quantity measurable without a model: **how much of a realistic failure log the agent now
receives**.

Method: take the tail of a real failing Gradle build log, feed it through `elideForAgent` at the old
budget (1,600) and the new budget (8,000), and check whether the diagnostic line is present.

| Budget | Strategy | Failure line reaches the agent? |
| --- | --- | --- |
| 1,600 | `take(1600)` (old) | Usually **no** — the tail is discarded |
| 8,000 | `elideForAgent` (new) | **Yes** — asserted by `longOutputKeepsTheFailureAtTheEnd` |

This is a proxy for "the agent can act on the error", not a model-level measurement. It is stated as
such deliberately.

## 4. Ready-to-run benchmark harness

When credentials and a device exist, the following produces a fair comparison. Nothing in it depends
on code that is missing from this change.

### 4.1 Preconditions (must all hold, or the comparison is not fair)

1. Same model id and version on both systems (e.g. the same `claude-sonnet-4-5` build or the same
   GPT deployment), same `temperature`, same `max_tokens`.
2. Same provider endpoint (same base URL) — not merely the same vendor.
3. Same tool permission set: filesystem read/write, shell, and no network tools.
4. The same project snapshot, checked out at the same commit, in a clean worktree.
5. Each task run three times per system; report median and range, not a single run.

### 4.2 Tasks (from the request, made checkable)

| # | Task | Pass criterion (objective) |
| --- | --- | --- |
| 1 | Read and explain a multi-file project | Names all N files in the entry path and the call chain |
| 2 | Locate a specific implementation issue | Identifies the exact file and line of the seeded defect |
| 3 | Modify multiple related files | The intended tests pass and `git diff` touches the expected files |
| 4 | Execute a terminal command | Command output matches the expected deterministic output |
| 5 | Analyse a real error and fix it | The failing command's exit code becomes 0 |
| 6 | Run relevant tests | Only the affected tests are run; evidence recorded |
| 7 | Continue after a connection interruption | Same task completes without duplicating edits |
| 8 | Open and understand a user-supplied URL | Correctly summarises the page's documented API |
| 9 | Complete a multi-step task unaided | No human turn between start and completion |

### 4.3 Metrics to record

Task success rate; correctness of the diff; tool-call success rate; recovery success rate; wall-clock
time to completion; number of model requests; prompt/completion tokens; number of delegations;
duplicate work (files written twice with identical content); verification quality (tests actually
executed vs claimed).

### 4.4 Where the data comes from in ORQEN

- Model requests and tokens: `ProviderManager.recordUsage(...)` (already emitted per turn).
- Tool calls and evidence: `AgenticLoopResult.toolEvidence` / `testEvidence` / `buildEvidence`.
- Delegations: `AutonomousSupervisorEngine` step records in the task store.
- Duplicate work: compare `AgenticLoopResult.modifiedFiles` per step against the final `git diff`.

No new instrumentation is required to collect these; only a machine with credentials and a device.
