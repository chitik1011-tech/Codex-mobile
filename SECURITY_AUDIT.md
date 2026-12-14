# Security audit

Reviewed current `main` at commit `69fc658df6797c0fe5f531b7b33680a7dbfbd88e` on 2026-12-15. Relevant implementation files are listed per finding. This is a source review only: it does not verify behavior on an Android device, and no build, unit tests, or instrumentation tests were run for this audit.

## Findings

### Medium — MCP credentials remain exposed to the user-configured endpoint
The current MCP client disables HTTP and TLS redirects, then checks each network hop against the configured URL's scheme, host, and port. This prevents a redirect or injected client from forwarding the bearer token to another origin. The configured endpoint itself can still receive its own bearer token without a separate trust confirmation; HTTPS authenticates the server hostname but does not confirm that the user intended to trust that host.

**Evidence:** `integrations/src/main/kotlin/dev/codex/integrations/Mcp.kt` (`McpServer.init`, `Mcp.http`, `Mcp.request`). Add explicit host confirmation before enabling a credential-bearing server and keep credentials scoped to that confirmed origin.

### Medium — workspace path validation retains a path-based TOCTOU caveat
The workspace rejects symbolic links and paths outside its canonical root, applies blocked-name checks, and uses an atomic replace for writes. Reads/writes still operate by filesystem path after validation. If another process able to modify the project directory races the validation and file operation, the checks do not provide descriptor-relative protection against every symlink replacement window.

**Evidence:** `workspace/src/main/kotlin/dev/codex/workspace/Workspace.kt` (`resolve`, `read`, `write`). This is mitigated by app-private project storage but is not eliminated by the current path-based implementation.

### Medium — terminal execution is allowlisted but runs under the app UID
The terminal rejects shell operators, accepts only a fixed set of commands and argument forms, limits file paths to the project, clears most inherited environment variables, and enforces time and output limits. Commands still execute as the Android app process identity; there is no separate per-command OS sandbox. Device binary availability also varies, so this is not a general Linux shell/build environment.

**Evidence:** `workspace/src/main/kotlin/dev/codex/workspace/Terminal.kt` (`commands`, `ProcessBuilder`, timeout/output checks).

### Low — custom provider headers can send credentials to a changed configured origin
Provider secrets are now stored as AES/GCM ciphertext using a key generated in AndroidKeyStore. The UI/storage policy tests cover endpoint-bound retention, clearing, and transport header restrictions. However, the app permits user-configured provider URLs and custom headers; a user can intentionally or accidentally pair a sensitive custom header with another host. This review did not validate the Android Keystore behavior on-device.

**Evidence:** `app/src/main/java/dev/codex/mobile/AppStorage.kt` (`encryptSecrets`, `decryptSecrets`, `keystoreKey`, `mergeProviderSecret`); `app/src/test/java/dev/codex/mobile/ProviderSecretPolicyTest.kt`; `providers/src/main/kotlin/dev/codex/providers/ProviderEngine.kt` (custom header application). Confirm destinations and custom header contents in the UI, and verify device-specific key creation, unlock, and recovery behavior on supported Android versions.

## Verified controls and limits

- Provider API keys and custom headers are encrypted with AES/GCM in DataStore; the AES key is held in AndroidKeyStore. Unit policy tests exist, but they do not prove on-device Keystore availability, hardware backing, backup/restore behavior, or instrumentation flows.
- MCP redirects are disabled and outbound requests are pinned to the configured origin. User consent/trust confirmation for the configured endpoint is still missing.
- Workspace traversal and symlink checks, blocked sensitive filenames, bounded text reads, and size-limited atomic writes are implemented, subject to the TOCTOU limitation above.
- No claim is made here that a release APK has been installed or that runtime security properties have been exercised.
