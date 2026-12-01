# ORQEN Upgrade v3.0 — Known issues

## Verified root causes fixed in this session

1. **ANR on preview tab** — `PreviewTab` resolved the entry HTML with `walkTopDown()` inside
   `remember {}` (main thread) and read the file synchronously in `AndroidView.update`. Both moved
   to `produceState` + `Dispatchers.IO`.
2. **Recomposition churn in the file browser** — `LaunchedEffect(files.map { it.path })` created a
   new key list every frame.
3. **Long paste freeze** — a Compose text field re-measures its whole content each frame; an 8k-line
   paste is now spilled to a `.md` attachment instead of living in the field.
4. **Raw Markdown shown as grey text** — extension-only detection missed README/CHANGELOG/LICENSE.
5. **Runtime setup 404** — the pinned release tag did not exist in this repository; bundles were
   resolved from any release that actually ships the asset.
6. **MCP silent disconnect** — monitor slept a full interval before the first probe; now probes
   immediately and on app resume.
7. **15-minute test/build kill** — `run_command` clamped to 900 s and the runner wrapped
   `waitFor()` in `withTimeout`, then destroyed the process. Both are completion-driven now.
8. **False review approvals** — approval was `contains("REVIEW_APPROVED")`. Now a standalone verdict
   or typed `{"status":"APPROVED"}` plus an evidence gate; timeout/error/malformed fail closed.
9. **Swarm collapsing to sequential** — adaptive limit could return 1 and batch selection ignored
   file overlap. Floored at 2 when swarm is on, overlapping files skipped, review allowed in batch.

## Open issues / limitations

1. **No build evidence.** The Android SDK/Gradle toolchain is not installable in this environment,
   so no compile, unit-test or instrumentation run backs any change here. Treat `CODE` items in
   `progress.md` as unverified until CI runs.
2. **Streaming is O(n²).** Every delta copies the whole message list and re-parses Markdown. Fixing
   it touches the central chat state, so it is deliberately sequenced after a working build.
3. **Permission modes are not enforced yet.** `AgentExecutionPermissions` exists, but there is no
   four-mode selector and no single decision point in front of `WorkspaceToolExecutor.executeTool`.
   Until that lands, do not present the setting in the UI.
4. **Git dialog only pushes.** No file selection, diff review or commit message; a push can
   currently include work the user did not review.
5. **Manager Status tab** is not proven to be driven by live supervisor events.
6. **Plan button** does not exist; the plan lives only in persistence.
7. **Camera-area live activity** is Android 16 / OEM dependent. Any implementation must fall back to
   a normal ongoing notification and must not fake a Dynamic Island overlay.
8. **Backup scopes.** SDK/NDK/runtime/downloads are not separately selectable, and a fresh-install
   restore has not been executed end to end.
9. **`.harness/` is not ignored** by git; it holds runtime artifacts and screenshots.

## Process rules for the next session

- Read the file before editing it; several files changed by 100+ lines in the last pull.
- One feature per commit, with the build result recorded in `test-results.md`.
- Never mark a phase complete because the UI exists or the project compiles.
