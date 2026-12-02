# 06 — Security & Permission Guard Audit

## Status: FIXED

## Findings & Fixes
1. **`AgentPermissionGuard` Was Not Enforced in `WorkspaceToolExecutor` (`SharedAgentExecutionEngine.kt`, `WorkspaceToolExecutor.kt`) — P0 — FIXED**
   - **Root Cause:** `AgentPermissionGuard` was defined in `SharedAgentExecutionEngine.kt` with zero call sites in `app/src/main/java`. `WorkspaceToolExecutor.executeTool(...)` only checked `readOnly` and `allowShellCommands` booleans, omitting `allowWorkspaceTools`, `allowFileDeletion`, and `allowMcpTools`, and lacking an anti-privilege-escalation delegation guard.
   - **Fix:**
     - Added `ToolPermissionDecision`, `ToolPermissionCheckResult`, `AgentPermissionGuard.evaluateTool(permissions, toolName)`, and `AgentPermissionGuard.delegatePermissions(granter, requested)` (strict intersection: no self-escalation, Manager can only delegate within its own permissions).
     - Wired optional `permissions: AgentExecutionPermissions? = null` into `WorkspaceToolExecutor` and enforced `AgentPermissionGuard.evaluateTool(...)` at the entry of `executeTool(...)`.

2. **Unsanitized MCP Tool Output (`WorkspaceToolExecutor.kt:718`) — P1 — FIXED**
   - **Root Cause:** `mcp_call` stored raw MCP tool responses into `ToolExecutionEvidence.stdout`/`stderr` without running `SecretSanitizer.sanitize(...)`.
   - **Fix:** Wrapped MCP output in `SecretSanitizer.sanitize(rawOutput)` before truncation and persistence.

3. **Verified Existing Security Boundaries — PASS**
   - `WorkspacePathValidator.isPathInsideRoot` enforced on `read_file`, `write_file`, `edit_file`, `delete_file`, `rename_file`, `list_dir`, and `WorkspaceZipExporter`.
   - `WorkspaceToolExecutor` blocks destructive shell commands (`rm -rf /`, `mkfs.`, `dd if=.*of=/dev/`, `curl|sh`).
   - `CrossProjectRetrievalEngine` enforces owner isolation and prompt-injection neutralization.
   - Pinned debug signing key `ci/debug.keystore` untouched.

## Evidence
- `ProductionReadinessCoreTest.permissionGuardBlocksPrivilegeEscalationAndEnforcesToolPolicies`
