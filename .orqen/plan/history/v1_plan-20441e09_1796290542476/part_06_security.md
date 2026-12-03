# Part 06: Security & Permission Guard

- **Scope:** `AgentPermissionGuard` enforcement at tool execution boundary, anti-privilege-escalation delegation, workspace path traversal defense, MCP secret sanitization.
- **Assigned Agent:** `agent-02`
- **Dependencies:** `part_05_provider_tooling.md`

## Implementation
- `SharedAgentExecutionEngine.kt` (`AgentPermissionGuard`): added `ToolPermissionDecision`, `ToolPermissionCheckResult`, `evaluateTool(permissions, toolName)`, and `delegatePermissions(granter, requested)` enforcing strict capability intersection so no agent can self-escalate and no Manager can grant permissions it does not possess.
- `WorkspaceToolExecutor.kt`: wired `permissions: AgentExecutionPermissions? = null` into `executeTool(...)` via `AgentPermissionGuard.evaluateTool(...)` before any tool runs; sanitized `mcp_call` output via `SecretSanitizer.sanitize(...)`.

## Verification
- `ProductionReadinessCoreTest.permissionGuardBlocksPrivilegeEscalationAndEnforcesToolPolicies`
