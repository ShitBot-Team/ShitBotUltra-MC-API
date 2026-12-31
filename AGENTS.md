# AGENTS.md

- **Repository**: `ShitBot-Team/ShitBotUltra-MC-API`
- **Artifact**: `shitbotteam.ultra:ultra-minecraft-api` (`Java 8` target via `maven.compiler.release=8`)
- **Packages**: `shitbotteam.ultra.minecraft.api`, `shitbotteam.ultra.minecraft.bridge`
- **Status**: Implemented single-module Maven library (not yet published to Maven Central; distributes via GitHub Releases / GitHub Packages).
- **License**: `AGPL-3.0-only` (`ShitBot-Team and contributors`)
- **Org Rules**: Read `../ShitBotUltra/AGENTS.md` (or upstream `ShitBot-Team/ShitBotUltra/blob/main/AGENTS.md`). `AGENTS.md` is the single agent instruction file; do not recreate `agent.md`.

## 1. Repository Map

- `pom.xml` — Single Maven JAR build (`okhttp`, `gson`, JUnit 5 test scope; filters `mc-api.properties`; embeds `LICENSE` & `THIRD_PARTY_NOTICES.md` into `META-INF/shitbotultra/`)
- `src/main/resources/shitbotteam/ultra/minecraft/api/mc-api.properties` — Filtered `${project.version}` and protocol bounds loaded by `Protocol.API_VERSION` (co-located with the package so Shade relocations isolate multiple plugins)
- `src/main/java/shitbotteam/ultra/minecraft/api/` — Public async client API (`BridgeClient`, `BridgePlayer`), models (`CompatibilityInfo`, `ConnectionStatus`, `ServerPerformance`, password/permission/placeholder DTOs), `Protocol`, `Capabilities`, action handlers, exceptions
- `src/main/java/shitbotteam/ultra/minecraft/bridge/` — WebSocket transport (`SocketTransport`), versioned adapter registry (`ProtocolNegotiator`), strict JSON wire codec (`Wire`, `Payloads`), action dedupe/dispatch (`ActionDispatcher`), reconnect/heartbeat lifecycle (`ManagedBridgeClient`)
- `src/test/java/shitbotteam/ultra/minecraft/` — JUnit 5 unit tests (`ApiModelsTest`, `ActionDispatcherTest`, `ClientOptionsAndWireTest`) and pure-Java RFC 6455 loopback WebSocket integration tests (`ManagedBridgeClientIntegrationTest`, `TestBridgeServer`)
- `examples/BukkitHost.java` — Reference plugin integration, main-thread dispatch, AuthMe API reference flow, and version compatibility logging example
- `docs/{client-semantics.md,core-compatibility.md,integration.md}` — Protocol pin/checksums, lifecycle guarantees, shading/relocation guide
- `.github/workflows/{ci.yml,publish-release.yml}` — Cross-platform `mvn verify`, `versions:set` + GitHub Release + GitHub Packages publishing

## 2. Build & Verification Commands

```bash
mvn -B -ntp verify
```

Confirm the packaged JAR contains `META-INF/shitbotultra/LICENSE`, `META-INF/shitbotultra/THIRD_PARTY_NOTICES.md`, and `shitbotteam/ultra/minecraft/api/mc-api.properties`.

> Respect maintainer instructions if Maven/network access is unavailable in the local environment; do not report unexecuted builds as passed.

## 3. Architecture & Hard Invariants

1. **Platform-agnostic & single JAR**: Never import Bukkit, Paper, Folia, Spigot, Velocity, BungeeCord, or Nukkit APIs; keep zero direct DB/bot/rendering dependencies. Preserve the unified single-artifact layout (do not split back into multi-module `api`/`client` POMs).
2. **Thread & blocking safety**: Network/bridge operations must never block Minecraft main/region threads. Async futures report explicit offline, timeout, cancellation, or unknown execution outcomes without blind automatic retries for side-effecting actions.
3. **Protocol authority & `sbu` enforcement**: `../ShitBotUltra/api/bridge/v1/` (`types.go`, `compat.go`, `envelope.schema.json`) is the sole protocol source; keep LF SHA-256 digests in `docs/core-compatibility.md` synchronized whenever Core's contract changes. Do not re-add Go/JSON schema duplicates. Send `X-SBU-Client: sbu-mc-api`, `X-SBU-Node-ID`, and `X-SBU-MC-API-Version` on handshake; include `"sbu"` on every outbound envelope and validate `Protocol.isValidSbuTag` on every inbound envelope (including `welcome`, `handshake.rejected`, and `compat.status`).
4. **Versioning, compatibility & forward compatibility**:
   - Keep `mc_api_version` (from `Protocol.API_VERSION`) distinct from host `adapter_version` (default `"unknown"`). Never hardcode the library version in Java source outside the fallback constant.
   - To add a future protocol major version (e.g. v2), register a new `ProtocolNegotiator.Adapter` and update `Protocol.{MIN_SUPPORTED_VERSION,MAX_SUPPORTED_VERSION,SUPPORTED_VERSIONS}`.
   - Treat HTTP `426`, `control/handshake.rejected`, and unsupported `welcome.protocol_version` as permanent `FAILED` + `INCOMPATIBLE_VERSION` (never retry-loop), surfacing safe diagnostics in `ConnectionStatus.errorMessage()` and `CompatibilityInfo`. Keep `OUTDATED` sessions `READY` with update advisories.
   - Negotiate `heartbeat_seconds` (5–120 s) and `max_message_bytes` (64 KiB–16 MiB, outbound capped at `min(local, server)`), process live `control/compat.status` updates without dropping sessions, and safely ignore unknown non-critical `kind="event"` frames.
5. **Backward compatibility & secret redaction**: Preserve existing public constructors and signatures (e.g. 5-arg `ConnectionStatus`, 9-arg `ServerPerformance`, `default` methods for new `BridgeClient` accessors). Never print tokens, passwords (`PasswordResetRequest`/`PasswordChangeRequest`), one-time bind codes (`LoginDecision.toString()`), or raw `JsonData` in `toString()`, exceptions, or logs; validate `updateUrl` via `Protocol.safeHttpsUrl` (`https://` only, no userinfo).
6. **Shading & relocation**: Keep `mc-api.properties` under `shitbotteam/ultra/minecraft/api/`, preserve relocation guidance (`docs/integration.md`) for host plugins shading `okhttp`/`gson`/`okio`/`kotlin`, and maintain Java 8 compatibility (`--release 8`).

## 4. Git & Releases

- Follow `../ShitBotUltra/AGENTS.md` (Conventional Commits, signed commits, no AI `Co-authored-by`, link PRs to issues).
- Keep `LICENSE` and `THIRD_PARTY_NOTICES.md` accurate and packaged under `META-INF/shitbotultra/`.
