# Handoff — remaining Owner requests (not implemented yet)

Everything below is **not done**. Each entry lists the exact code to touch so the next session can
start immediately without re-auditing.

## 1. "Continue install" state for an interrupted tool stack

Owner request: when an install was interrupted (network drop, app killed), the button must read
"ติดตั้งต่อ" (continue) instead of "ติดตั้ง" (install), and pressing it must resume that stack.

- `app/src/main/res/values-th/strings.xml`, `values/strings.xml` — add `action_continue_install`.
- `ui/MainViewModel.kt` — `devStackInstalling` currently only holds the *active* stack. Add a
  persisted map `stackInstallState: Map<DevStack, InstallState>` (NONE / PARTIAL / FAILED / DONE)
  written when an install starts and when it fails, and restored on init.
- `ui/SettingsScreenModern.kt:575` — the Add button renders `action_add`. Choose the label from
  `stackInstallState`: DONE → hide, PARTIAL/FAILED → `action_continue_install`, else `action_add`.

## 2. Install several stacks at once (queue)

Owner request: allow selecting and starting multiple installs; they run one after another.

- `runtime/ToolInstallPermissionReceiver.kt` / `DevStackInstallController` — a single
  `activeStack` currently blocks a second request (`enabled = state.devStackInstalling == null`).
- Replace it with a FIFO queue: `pendingStacks: ArrayDeque<DevStack>`, a worker coroutine that pops
  one item at a time, and a per-stack state map (see item 1).
- `ui/SettingsScreenModern.kt:575` — enable the button for every not-yet-installed stack; show a
  "queued" chip for stacks waiting in the queue.

## 3. Automatic agent resume when the network returns

Owner request: after a connection drop, agents continue the work they were doing.

- `multiagent/recovery/ProcessRecoveryCoordinator.kt` and
  `multiagent/engine/ExecutionRecoverySupervisor.kt` already own recovery; they are currently
  triggered only by explicit retry / app restart.
- Add a `ConnectivityManager.NetworkCallback` (registered from `MainViewModel.init`, unregistered in
  `onCleared`) that calls the existing recovery entry point on `onAvailable`.
- Must be idempotent: recovery already deduplicates by task id, keep that guard and cap attempts
  with the existing `RecoveryPolicy.maxRecoveryAttempts`.

## 4. Continuation turn when the model stops mid-answer

Owner request: if the model says "let me check…" and then stops, ORQEN should keep the conversation
going by itself (and show a thinking indicator), instead of waiting for the Owner to prompt again.

- `multiagent/engine/RuntimeStepExecutionAdapter.kt` — the loop ends when a reply contains no tool
  call. Add a bounded continuation: if the step is not complete and the reply has no tool call and
  no final answer marker, send one follow-up turn ("continue; give the final answer") up to
  `maxContinuations = 2`.
- `supervisor/AutonomousSupervisorEngine.kt` — surface a `THINKING` phase between the two turns so
  the UI shows activity instead of appearing idle.
- Guard against infinite loops: reuse `VerificationCycleBudget` style counters; never continue when
  the previous two replies are identical.

## What is already shipped (verified by CI)

- Completion-driven builds/tests, no 15-minute kill (`VerificationLedger`, `run_command` timeout 0).
- Review integrity: structured verdict + evidence gate; timeout/error never approve.
- Tool-call parsing accepts `[TOOL_CALL name=… args=…]`, `[TOOL_CALL args=…]`, `[TOOL_CALL =…]`;
  DSML markup and raw markers are stripped from the chat bubble.
- `Build APK on GitHub` is exclusive: `BuildModePolicy` blocks local Gradle for agents.
- CI workflow (`.github/workflows/android-build.yml`) builds + tests every push and uploads the APK.
- Stable CI signing key committed at `ci/debug.keystore`, enforced by the workflow.
- Corrupt partial runtime downloads are cleaned so a failed install can be retried.

## Verification rules for the next session

Run `./gradlew testOnlineDebugUnitTest assembleOnlineDebug` (or push and read the CI run) before
claiming any of the four items complete. The last time a parser change was made without a test run,
two existing suites broke.
