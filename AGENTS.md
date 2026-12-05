# AGENTS.md

- **Repository**: `ShitBot-Team/ShitBotUltra-MC-API`
- **Artifact**: `shitbotteam.ultra:ultra-minecraft-api` (`Java 8` target via `maven.compiler.release=8`)
- **Packages**: `shitbotteam.ultra.minecraft.api`, `shitbotteam.ultra.minecraft.bridge`
- **Status**: Implemented single-module Maven library (not yet published to Maven Central; distributes via GitHub Releases / GitHub Packages).
- **License**: `AGPL-3.0-only` (`ShitBot-Team and contributors`)
- **Org Rules**: Read `../ShitBotUltra/AGENTS.md` (or upstream `ShitBot-Team/ShitBotUltra/blob/main/AGENTS.md`).

## 1. Repository Map

- `pom.xml` — Single Maven JAR build (`okhttp`, `gson`; embeds `LICENSE` & `THIRD_PARTY_NOTICES.md` into `META-INF/shitbotultra/`)
- `src/main/java/shitbotteam/ultra/minecraft/api/` — Public async client API, models, action handlers, exceptions
- `src/main/java/shitbotteam/ultra/minecraft/bridge/` — WebSocket transport (`SocketTransport`), JSON wire codec (`Wire`, `Payloads`), reconnect/heartbeat lifecycle (`ManagedBridgeClient`)
- `examples/BukkitHost.java` — Reference plugin integration & main-thread dispatch example
- `docs/{client-semantics.md,core-compatibility.md,integration.md}` — Protocol pin/checksums, lifecycle guarantees, shading/relocation guide
- `.github/workflows/{ci.yml,publish-release.yml}` — Cross-platform `mvn verify`, GitHub Release + GitHub Packages publishing

## 2. Build & Verification Commands

```bash
mvn -B -ntp verify
```

> Respect maintainer instructions if Maven/network access is unavailable in the local environment; do not report unexecuted builds as passed.

## 3. Architecture & Hard Invariants

1. **Platform-agnostic & single JAR**: Never import Bukkit, Paper, Folia, Spigot, Velocity, BungeeCord, or Nukkit APIs; keep zero direct DB/bot/rendering dependencies. Preserve the unified single-artifact layout (do not split back into multi-module `api`/`client` POMs).
2. **Thread & blocking safety**: Network/bridge operations must never block Minecraft main/region threads. Async futures report explicit offline, timeout, cancellation, or unknown execution outcomes without blind automatic retries for side-effecting actions.
3. **Protocol authority**: `ShitBotUltra/api/bridge/v1/` is the sole protocol source (`docs/core-compatibility.md` records pinned revision & SHA-256). Do not re-add Go/JSON schema duplicates or invent divergent wire formats.
4. **Shading & relocation**: Document and preserve relocation guidance (`docs/integration.md`) for host plugins shading `okhttp`/`gson`. Keep Java 8 compatibility (`--release 8`).

## 4. Git & Releases

- Follow `../ShitBotUltra/AGENTS.md` (Conventional Commits, signed commits, no AI `Co-authored-by`, link PRs to issues).
- Keep `LICENSE` and `THIRD_PARTY_NOTICES.md` accurate and packaged under `META-INF/shitbotultra/`.
