# Core 来源与兼容边界

2026-12-18 与本地 Core 同步核对：

- Core：`ShitBot-Team/ShitBotUltra`，提交 `75e095e65bf116ba35f251be041c721a0dcb4c81`。
- MC API 基线：`fa7a42124fd48a44670c4e68ac7e7e863b28c2f5` 演进而来。
- 调用形态参考：`easybot-team/easybot-bridge`，提交 `abdc42ce8d4801043746f82337534edb647a7d4e`；未复制其实现或协议。

Bridge major 为 1，唯一来源是 Core 的 [api/bridge/v1](https://github.com/ShitBot-Team/ShitBotUltra/tree/75e095e65bf116ba35f251be041c721a0dcb4c81/api/bridge/v1)。SHA-256 基于 LF 文本，均与 Core 仓库副本一致：

| Core 文件 | SHA-256 |
| --- | --- |
| `api/bridge/v1/types.go` | `7dfa0d3a99dcceac51d429300bc0e3f1f6f26765b65a63689517a87ce1badea5` |
| `api/bridge/v1/envelope.schema.json` | `31a401d2a3072c6c016d2db6b3b22477b1cebe517edec8ac85beb01445936b70` |

原 `protocol/` 只用于人工核对，不参与 Java 编译和运行，现已删除。删除副本不代表删除网络编解码、确认、身份校验、重连或超时。

制品版本为 `0.2.0-SNAPSHOT`。宿主使用单个 `ultra-minecraft-api` 依赖，不再使用 `ultra-minecraft-client` 或父 POM。公开 Java 包名保留；已通过本地 `--release 8` 编译与 JUnit 5 单元及回环 WebSocket 协议集成测试，宿主插件平台兼容性由实际插件环境验证。

协议与接口演进：
- `BridgeClient` 新增 `identityMode()`、`requestTimeout()` 供玩家快捷调用复用配置，并新增 `telemetry(ServerPerformance)` 主动推送 `server.telemetry` 节点遥测事件。
- `ServerPerformance` 新增可选 `cpuPercent()`、`systemUsedMemoryBytes()`、`systemTotalMemoryBytes()` 及对应 `Builder` / 12 参构造函数，原 9 参构造函数与旧 Builder 调用保持向后兼容。
- 传输与信封校验同步 Core `sbu` 规范：握手发送 `X-SBU-Client: sbu-mc-api`（`Protocol.CLIENT_HEADER_VALUE`），所有出站信封携带 `"sbu": "sbu-bridge-v1"`（`Protocol.SBU_TAG`），所有入站信封（`welcome`、`ack`、`request`、`snapshot.required`、`event.rejected`、`response`）均通过 `Protocol.isValidSbuTag`（`^sbu([-/][a-zA-Z0-9_.-]{1,32})?$`，长度 3..40）严格校验。
- 补全 Bridge v1 能力与强类型模型：`Capabilities` 新增 `PASSWORD_RESET`（`password.reset`）与 `PASSWORD_CHANGE`（`password.change`）；新增 `PasswordResetRequest`、`PasswordChangeRequest`、`PasswordOperationResult`（含 `accepted(...)` / `rejected(...)` 工厂方法）、`PermissionCheckRequest`、`PermissionCheckResult`、`PlaceholderResolveRequest`、`PlaceholderResolveResult` 及对应 `ClientOptions.Builder` 钩子 `onPasswordReset`、`onPasswordChange`、`onPermissionCheck`、`onPlaceholderResolve`。
- 协议细节与错误处理补齐：`Wire.instant` 使用 `OffsetDateTime.parse` 兼容 RFC 3339 偏移时区（如 `+08:00`）；`tps.read` 允许省略或为 `null` 的 `payload`（按 `{}` 处理）；`ack` 允许 `sequence=0`（与 schema 最小值一致）；`ActionRejectedException` 新增可选安全诊断消息构造器 `(code, message)` 并随错误信封与幂等缓存回传；`examples/BukkitHost.java` 补充 EasyBot 风格 AuthMe API 集成参考流程（`isRegistered` → `changePassword` → 在线时可选 `forceLogout`）。
