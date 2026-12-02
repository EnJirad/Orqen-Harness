# 09 — Remaining Issues & Device Verification Items

## P0 Open Issues
- None in Core Logic & Domain Models (all audited P0 issues fixed).

## P1 Open Issues
- None in Core Logic & Domain Models (all audited P1 issues fixed).

## Items Marked `DEVICE-VERIFICATION-REQUIRED`
1. **Physical Android 16 (Xiaomi 15T Pro 12 GB RAM) Multi-Hour Soak Test**
   - Real cellular/Wi-Fi drop and reconnect recovery.
   - Real Android Doze mode, OEM background kill, and `TaskRecoveryJobService` / `BootRecoveryReceiver` resume.
   - Live OpenCode / Anthropic / Gemini / Antigravity API sessions under real latency and rate limits.
   - Android Studio Memory Profiler & Compose recomposition/ANR inspection under sustained 4-agent load.
2. **UI-Layer Scope (Disjoint from Part 1)**
   - UI screens (`app/src/main/java/com/jarves/mh/ui/*`, `multiagent/ui/*`) were intentionally not modified by `agent-02` to preserve strict parallel part isolation.
