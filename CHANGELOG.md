# CHANGELOG: ORQEN Multi-Agent Workspace

All notable changes to the ORQEN project are documented here.

## [1.0.12] - 2026-12-01

### Fixed: the app closed immediately on every launch (1.0.11 regression)
- `MainViewModel`'s `init` block starts its collectors on `Dispatchers.Main.immediate`, and
  `StateFlow.collect` emits the current value synchronously — so that code runs *during construction*,
  while Kotlin is still initialising fields in declaration order. Two fields it read,
  `devStackInstallQueue` and `pendingAndroidHealthRefreshAfterStack`, were declared far below the
  `init` block and were therefore still `null`, so `devStackInstallQueue.toList()` threw
  `NullPointerException: Parameter specified as non-null is null: … toList` on every cold start.
- Both fields are now declared **above** `init`, with a comment explaining the ordering constraint so
  it cannot silently regress.
- `AppStartupTest` (Robolectric) constructs the real `MainViewModel` and launches `MainActivity` on an
  Android runtime, so a launch crash is caught in CI instead of on the phone.

### Signing: every build uses the original key, or it fails
- The debug signing certificate is pinned by SHA-256
  (`F5:06:E2:…:DE:B2:6C:7C`) in `CiDebugKey`, in `app/build.gradle.kts` and in the CI workflow.
- `validateSigningCiDebug` now fails the build if `ci/debug.keystore` is not that exact certificate,
  and the build refuses to run on CI when the keystore is missing — previously AGP would silently
  generate a brand-new debug key, producing an APK that cannot install over the existing app.
- The workflow generated for ORQEN projects installs the embedded pinned key instead of warning,
  and never overwrites a key the project already tracks (that key is the project's update identity).

### Agent runtime correctness
- Supervised agent steps no longer read from the prompt→response cache, which could replay a
  previous step's answer, file list and tool evidence as a fresh result.
- The verification ledger is keyed on **commit + working-tree fingerprint + command** instead of the
  commit alone, so uncommitted edits invalidate old test evidence instead of a stale PASS being reused.
- Tool results now keep **both ends** when truncated (8 KB budget instead of 1.6 KB head-only), so the
  `BUILD FAILED` / failing-test part of a log reaches the agent.
- The tool prompt only advertises capabilities that exist in the current session (web tools, MCP,
  shell), instead of inviting calls that always fail.

## [1.0.11] - 2026-12-01

### Tool installs that survive a network drop
- The installer now verifies the archive header of every finished transfer. A fragment left by a
  dropped connection is deleted and the download restarts from zero (up to four attempts) instead of
  failing forever with `actual 0x… != expected 0x00001f8b` (gzip magic).
- `downloadVerified` retries cleanly on a checksum mismatch or a dropped connection, keeping the
  partial file only for a genuine resume.
- Damaged archives and zero-length leftovers are purged before extraction, so a broken `.part` from
  an older build self-heals.
- Extracted the header check into `ArchiveHeaderValidator` with regression tests.

### Tools screen
- Buttons read **Install** / **Continue install** (ติดตั้ง / ติดตั้งต่อ) instead of "Add"; the label
  is driven by `DevStackResumeState`, so an interrupted stack is recognised across restarts.
- Several toolchains can be picked at once: picks are queued (`devStackQueue`) and installed one
  after another by the single background installer, with "Queued" shown on waiting rows.
- Added **Install all missing tools**.

### Network recovery
- `MainViewModel` registers a `ConnectivityManager.NetworkCallback`; when the network returns the AI
  Team resumes work that a drop paused, and the Tools screen offers to continue an interrupted
  install. The callback is unregistered in `onCleared`, so it cannot outlive the screen.

### Chat
- When a reply only promises to "go and check" and then stops, the turn continues by itself (up to
  two follow-ups) and is prompted to deliver the actual answer; the typing indicator stays up.
  Implemented as the testable `ChatContinuationPolicy`.

### Verification
- `:app:testOnlineDebugUnitTest` — 587 tests, 0 failures, 0 errors, 0 skipped (68 suites).
- `:app:assembleOnlineDebug` — APK produced at `app/build/outputs/apk/online/debug/app-online-debug.apk`
  (sha256 `15944859a1c83d89183084d13f8d56c3d2491d4535bbbc2dc2696407f1aafeb8`).
- Note: the native build needs the `third_party/proot` and `third_party/libandroid-shmem` submodules
  initialised (`git submodule update --init --recursive`), which the CI workflow already does.

## [2.0.0] - 2026-11-24

### Brand & Identity
- Established **ORQEN** brand identity and official Squircle icon set.
- Integrated adaptive icons across `mipmap-hdpi`, `mipmap-mdpi`, `mipmap-xhdpi`, `mipmap-xxhdpi`, `mipmap-xxxhdpi`, `mipmap-anydpi-v26`, and `values/ic_launcher_background.xml`.
- Added high-resolution Play Store icon and vector artwork (`ic_orqen_mark`).

### Internationalization (i18n)
- Added full **Thai language (ภาษาไทย)** support:
  - Added `THAI` enum entry to `AppLanguage.kt`.
  - Added `<locale android:name="th"/>` to `locales_config.xml`.
  - Created complete Thai localization resources under `values-th/`:
    - `strings.xml`
    - `strings_backup.xml`
    - `strings_messages.xml`
    - `strings_runtime.xml`
    - `strings_settings.xml`
    - `strings_workspace.xml`

### Multi-Agent System (Up to 4 Agents)
- Created `com.jarves.mh.multiagent` package with support for up to 4 concurrent agents:
  - Agent 01: Team Leader / Architect / QA.
  - Agent 02: Engineer / Full-Stack Developer.
  - Agent 03: Specialist / Backend Developer / Researcher.
  - Agent 04: Independent Tester / Security & Code Reviewer.
- Enforced hard architectural cap of maximum 4 agents per team.
- Implemented independent state, provider credentials, system prompts, tool permissions, and session tracking per agent.

### Shared Project Workspace & Concurrency Control
- Implemented `FileLockManager` providing file ownership, conflict prevention, lock timeouts, and event notifications.
- Created `TeamEventBus` for real-time inter-agent communication.
- Implemented `SequentialPartPlanner` dividing projects into structured execution parts (Part 01 to Part 10).
- Implemented `GitCoordinator` with structured commits and `.agent/` GitHub coordination hub.

### Multi-Provider AI Integration
- Created modular `ProviderAdapter` architecture supporting:
  - Antigravity OAuth (Google login with `agy` CLI bridge).
  - OpenAI-Compatible API (`/v1/chat/completions`).
  - Anthropic API (`/v1/messages`).
  - Google Gemini Developer API (`generateContent`).
  - Custom API endpoints with arbitrary base URLs, custom headers, and protocol selection.
- Implemented live authenticated connection testing.
- Created Model Registry with discovery and manual entry.
- Secured API keys with Android KeyStore AES-256 GCM encryption.

### Real Provider Quota & Usage Monitor
- Implemented 3-tier quota tracking:
  - **Official Quota**: Real numbers directly from provider APIs.
  - **Estimated Usage**: Calculated from input/output tokens and model pricing tables.
  - **Local Usage**: On-device request, task, and error statistics.
- Added color-coded quota indicators (Green, Yellow, Red, Gray) and alerting.

### Continuous Autonomous Execution
- Eliminated hardcoded 1-hour session halts (`--print-timeout 60m`) with supervised execution.
- Implemented `ContinuousSupervisor` for autonomous task resumption, exponential backoff, and recovery.
- Enhanced `RuntimeExecutionService` foreground service with persistent notifications and wake lock management.

### Dashboard UI & Experience
- Added modern, mobile-first Team Dashboard featuring real-time Agent Cards and Activity Icons.
- Added Central Group Chat for user and agent team collaboration.
- Added Private Agent Chat for dedicated 1-on-1 agent inspection.
- Added Provider Management and Custom Endpoint configuration UI.
- Supported seamless Light and Dark modes.
