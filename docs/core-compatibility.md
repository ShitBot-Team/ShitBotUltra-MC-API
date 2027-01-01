# Core 版本对齐与审计记录

本页仅用于协议对齐审计，接入开发见 [integration.md](integration.md)。

2026-12-18 与本地 Core 同步基线：

- Core：`ShitBot-Team/ShitBotUltra`，提交 `75e095e65bf116ba35f251be041c721a0dcb4c81`
- MC API 基线：从 `fa7a42124fd48a44670c4e68ac7e7e863b28c2f5` 演进
- 调用形态参考：`easybot-team/easybot-bridge`（`abdc42ce8d4801043746f82337534edb647a7d4e`），未复制实现或协议

Bridge 主版本为 1，唯一协议来源为 Core 的 [api/bridge/v1](https://github.com/ShitBot-Team/ShitBotUltra/tree/75e095e65bf116ba35f251be041c721a0dcb4c81/api/bridge/v1)。SHA-256 基于 LF 文本计算，均与 Core 一致：

| Core 文件 | SHA-256 |
| --- | --- |
| `api/bridge/v1/types.go` | `528dbfa43d3d4dda3f82c581c82a17fb516fa6ccfcb86979857a9aa111b827b7` |
| `api/bridge/v1/compat.go` | `dc6ed9719730c014c030c31b5558880c5e789dcd63d8d3e03da276412499cc8a` |
| `api/bridge/v1/envelope.schema.json` | `8ba9fc433ef7aae9e4d9ff0f4de86b1afea2f9455ee6574c4fc336d1b8fd9079` |

原 `protocol/` 副本已删除，当前制品版本为 `0.2.0-SNAPSHOT`（原 `api/`、`client/` 已合并为单个 `ultra-minecraft-api`）。

主要演进：`BridgeClient` 补上 `identityMode()`、`requestTimeout()` 与 `telemetry(ServerPerformance)`；`ServerPerformance` 新增可选 `cpuPercent()`、`systemUsedMemoryBytes()`、`systemTotalMemoryBytes()`（兼容旧 9 参构造与 Builder）。自动发送 `X-SBU-Client: sbu-mc-api` 和 `"sbu": "sbu-bridge-v1"`，入站严格校验 `Protocol.isValidSbuTag`（`^sbu([-/][a-zA-Z0-9_.-]{1,32})?$`，长度 3..40）。补全 `password.reset`、`password.change`、`permission.check`、`placeholder.resolve` 强类型模型与注册钩子。

2026-12-31 版本协商与前向兼容：Maven 过滤生成 `shitbotteam/ultra/minecraft/api/mc-api.properties` 由 `Protocol.API_VERSION` 读取；`hello` 上报 `mc_api_version`、协议范围与特性，握手带 `X-SBU-MC-API-Version`。新增 `CompatibilityInfo` 与内部 `ProtocolNegotiator`，支持 `welcome.compatibility`、`control/handshake.rejected`、`control/compat.status`、心跳 5–120 秒与消息上限 64 KiB–16 MiB 协商。破坏性更新或 HTTP 426 以 `FAILED` + `INCOMPATIBLE_VERSION` 停重连并给出校验过的 `https://` 链接；非破坏性旧版（`OUTDATED`）继续可用并提示；未知非关键事件安全忽略。新增 `nodeId()`、`networkId()`、`serverId()`、`apiVersion()`、`compatibility()`、`isReady()`、`supportsServerFeature(String)`、`chat(Player, String, String)`、`login(Duration)`、`binding(Duration)`、`inventory(JsonData, Instant)`、`ServerPerformance.Builder.currentJvmMemory()` 及 `LoginDecision.toString()` 脱敏。

协议细节修复：使用 `OffsetDateTime.parse` 兼容 RFC 3339 偏移时区（如 `+08:00`）；`tps.read` 允许省略或传 `null` payload；`ack` 允许 `sequence=0`；`ActionRejectedException` 支持可选安全提示；`examples/BukkitHost.java` 补充 AuthMe 参考流程与兼容状态日志。
