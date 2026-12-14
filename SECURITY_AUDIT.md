# Security audit

Reviewed GitHub source branches on 2026-12-15: `main`, `feature/providers`, `feature/integrations`, `feature/interface`, and `feature/workspace`. This is a source review only; the checkout is not present in the execution workspace, so no build or tests were run. Findings describe code in those branches, not verified behavior of an installed APK.

## Findings

### High — provider secrets have no verified at-rest protection or lifecycle
The reviewed tree contains provider profile and UI code, but no Android Keystore/DataStore secret-storage implementation or app runtime that proves API keys are encrypted before persistence. The UI dispatches secrets through `Action.SaveProfile` and `Action.Secret`; persistence and redaction cannot be confirmed from the reviewed files. Do not treat stored keys as protected until an implementation and tests demonstrate encryption, deletion, and log redaction.

**Evidence:** `feature/interface:app/src/main/java/dev/codex/mobile/ui/Contract.kt` (SaveProfile, Secret actions); `feature/providers:providers/src/main/kotlin/dev/codex/providers/ProviderProfile.kt`.

### High — configured MCP URLs can target arbitrary HTTPS hosts
`McpServer` validates that a server URL uses HTTPS (or loopback), but accepts any public hostname. The MCP client then attaches the configured bearer token to that endpoint. A malicious or mistaken server URL can therefore receive the server-specific token; HTTPS alone does not establish that the endpoint is trusted. The UI allows user-added servers, and imported servers are disabled by default, which reduces accidental activation but does not validate trust when enabled.

**Evidence:** `feature/integrations:integrations/src/main/kotlin/dev/codex/integrations/Mcp.kt` (`McpServer.init`, `Mcp.request`); `PluginManager.kt` (`discover`). Add host confirmation/allowlisting and bind credentials to a confirmed origin before enabling a server.

### Medium — filesystem checks have a time-of-check/time-of-use window
`Workspace.resolve` rejects symbolic links and canonical paths outside the project. File reads and writes resolve the path again, but operations are path-based; another process with write access to the project can replace a checked directory with a symlink between validation and open/move. The app's managed project directory is the main mitigation, but the code does not use directory file descriptors or otherwise eliminate this race.

**Evidence:** `feature/workspace:workspace/src/main/kotlin/dev/codex/workspace/Workspace.kt` (`resolve`, `read`, `write`).

### Medium — the terminal is a restricted system-command runner, not an isolated shell
The implementation blocks shell metacharacters, permits a fixed executable list, clears most environment variables, constrains file arguments to the workspace, and enforces a timeout/output cap. However, the commands execute as the Android app's UID; there is no separate OS sandbox. Their behavior also depends on which binaries exist on a device. This is a real but narrow local command surface, not a Linux environment or general build toolchain.

**Evidence:** `feature/workspace:workspace/src/main/kotlin/dev/codex/workspace/Terminal.kt` (`commands`, `ProcessBuilder`, timeout).

### Low — network client avoids redirects, but custom provider headers are broad
The integration transport disables redirects and retries, and error messages avoid printing response bodies or tokens. Provider requests accept custom headers except a small set of transport-controlled names. Since configured provider URLs can be user-controlled, users should review both destination and headers; there is no code-level policy preventing an Authorization-like custom header from being sent to a different configured host.

**Evidence:** `feature/integrations:integrations/src/main/kotlin/dev/codex/integrations/Network.kt`; `feature/providers:providers/src/main/kotlin/dev/codex/providers/ProviderEngine.kt` (custom header application).

## Scope and next security gates

- No Android Keystore integration, Room/DataStore persistence, or full application runtime was located in the reviewed branch trees; those claims remain unverified.
- Run automated tests and Android lint from a real checkout; this review did not execute either.
- Before a release, verify secret-at-rest encryption and log redaction, add MCP origin consent and token scoping, and exercise path traversal/symlink cases on Android.
