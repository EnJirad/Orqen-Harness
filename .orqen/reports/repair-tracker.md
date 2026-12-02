# ORQEN — Master Repair Tracker

> **Owner:** Manager / Supervisor  
> **Base SHA:** `a6b9c44`

| ID | Phase | Issue | File(s) | Status |
| --- | --- | --- | --- | --- |
| R-01 | Phase 1 | OpenCode `x-opencode-session` missing in `ProviderApiClient` & non-tool `TeamAgentRunner` branch | `ProviderApiClient.kt`, `TeamAgentRunner.kt` | **DONE** |
| R-02 | Phase 1 / 9 | Missing `conn.disconnect()` & `BufferedReader.use` in `OpenAiCompatibleAdapter` streaming | `OpenAiCompatibleAdapter.kt` | **DONE** |
| R-03 | Phase 2 / 9 | Add `terminationReason` to `ProcessExecutionRecord` & bound completed process history in `ProcessLifecycleManager` | `ToolExecutionWatchdog.kt` | **DONE** |
| R-04 | Phase 5 | `FileBackedOrqenTaskStore` did not persist/reload `steps` across process restart | `DurableTaskRepositories.kt` | **DONE** |
| R-05 | Phase 11 | Comprehensive A–F regression test suite (`FullSystemReliabilityTest.kt`) | `FullSystemReliabilityTest.kt` | **DONE (24/24 PASS)** |
| R-06 | Phase 12 | Final report, commit & push to `origin/main` for GitHub Actions CI | `.orqen/reports/full-system-reliability-final.md` | **DONE** |
