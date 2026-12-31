# Core 来源与兼容边界

2026-12-18 与本地 Core 同步核对：

- Core：`ShitBot-Team/ShitBotUltra`，提交 `75e095e65bf116ba35f251be041c721a0dcb4c81`。
- MC API 基线：`fa7a42124fd48a44670c4e68ac7e7e863b28c2f5` 演进而来。
- 调用形态参考：`easybot-team/easybot-bridge`，提交 `abdc42ce8d4801043746f82337534edb647a7d4e`；未复制其实现或协议。

Bridge major 为 1，唯一来源是 Core 的 [api/bridge/v1](https://github.com/ShitBot-Team/ShitBotUltra/tree/75e095e65bf116ba35f251be041c721a0dcb4c81/api/bridge/v1)。SHA-256 基于 LF 文本，均与 Core 仓库副本一致：

| Core 文件 | SHA-256 |
| --- | --- |
| `api/bridge/v1/types.go` | `528dbfa43d3d4dda3f82c581c82a17fb516fa6ccfcb86979857a9aa111b827b7` |
| `api/bridge/v1/compat.go` | `dc6ed9719730c014c030c31b5558880c5e789dcd63d8d3e03da276412499cc8a` |
| `api/bridge/v1/envelope.schema.json` | `8ba9fc433ef7aae9e4d9ff0f4de86b1afea2f9455ee6574c4fc336d1b8fd9079` |

原 `protocol/` 只用于人工核对，不参与 Java 编译和运行，现已删除。删除副本不代表删除网络编解码、确认、身份校验、重连或超时。

制品版本为 `0.2.0-SNAPSHOT`。宿主使用单个 `ultra-minecraft-api` 依赖，不再使用 `ultra-minecraft-client` 或父 POM。公开 Java 包名保留；已通过本地 `--release 8` 编译与 JUnit 5 单元及回环 WebSocket 协议集成测试，宿主插件平台兼容性由实际插件环境验证。

协议与接口演进：
- `BridgeClient` 新增 `identityMode()`、`requestTimeout()` 供玩家快捷调用复用配置，并新增 `telemetry(ServerPerformance)` 主动推送 `server.telemetry` 节点遥测事件。
- `ServerPerformance` 新增可选 `cpuPercent()`、`systemUsedMemoryBytes()`、`systemTotalMemoryBytes()` 及对应 `Builder` / 12 参构造函数，原 9 参构造函数与旧 Builder 调用保持向后兼容。
- 传输与信封校验同步 Core `sbu` 规范：握手发送 `X-SBU-Client: sbu-mc-api`（`Protocol.CLIENT_HEADER_VALUE`），所有出站信封携带 `"sbu": "sbu-bridge-v1"`（`Protocol.SBU_TAG`），所有入站信封（`welcome`、`ack`、`request`、`snapshot.required`、`event.rejected`、`response`）均通过 `Protocol.isValidSbuTag`（`^sbu([-/][a-zA-Z0-9_.-]{1,32})?$`，长度 3..40）严格校验。
- 补全 Bridge v1 能力与强类型模型：`Capabilities` 新增 `PASSWORD_RESET`（`password.reset`）与 `PASSWORD_CHANGE`（`password.change`）；新增 `PasswordResetRequest`、`PasswordChangeRequest`、`PasswordOperationResult`（含 `accepted(...)` / `rejected(...)` 工厂方法）、`PermissionCheckRequest`、`PermissionCheckResult`、`PlaceholderResolveRequest`、`PlaceholderResolveResult` 及对应 `ClientOptions.Builder` 钩子 `onPasswordReset`、`onPasswordChange`、`onPermissionCheck`、`onPlaceholderResolve`。
- 2026-12-31 版本协商与前向兼容增强：
  - 新增 Maven 过滤资源 `shitbotteam/ultra/minecraft/api/mc-api.properties`（随包重定位，互不冲突），由 `Protocol.API_VERSION` 自动读取当前制品版本；`Protocol` 新增 `MIN_SUPPORTED_VERSION`、`MAX_SUPPORTED_VERSION`、`SUPPORTED_VERSIONS`、`FEATURES`、`isSupportedProtocolVersion(int)` 与 `safeHttpsUrl(String)`。
  - `hello` 新增上报 `mc_api_version`、`min_protocol_version`、`max_protocol_version`、`protocol_versions` 与 `features`；HTTP 握手附带 `X-SBU-MC-API-Version`。`adapter_version` 默认值改为 `"unknown"`，以准确区分宿主插件版本与 MC API 库版本。
  - 新增不可变模型 `CompatibilityInfo` 与内部适配器 `ProtocolNegotiator`（按协议主版本隔离编解码，便于后续并行兼容 v2+）；支持解析 Core 的 `welcome.compatibility`、`control/handshake.rejected`、`control/compat.status`、可协商的 `heartbeat_seconds`（5–120 秒）与 `max_message_bytes`（64 KiB–16 MiB，出站取两端最小值）。
  - 破坏性更新或 HTTP 426 会以永久状态 `FAILED` + `INCOMPATIBLE_VERSION` 停止重连（避免重试风暴），并通过 `ConnectionStatus.errorMessage()`、`ConnectionStatus.compatibility()` 与 `BridgeException.incompatibleVersion()` 提供可读更新提示与经校验的 `https://` 更新链接；非破坏性旧版本（`OUTDATED`）保持连接可用并提示更新；未知 `kind="event"` 服务端扩展事件安全忽略。
  - 补全常用便捷接口：`BridgeClient` 增加 `nodeId()`、`networkId()`、`serverId()`、`apiVersion()`、`compatibility()`、`isReady()`、`supportsServerFeature(String)`、`chat(Player, String, String)` 默认方法；`BridgePlayer` 增加 `login(Duration)`、`binding(Duration)`、`inventory(JsonData, Instant)`；`ServerPerformance.Builder` 增加 `currentJvmMemory()`；`LoginDecision.toString()` 脱敏隐藏验证码，`Player` / `BindingStatus` / `ConnectionStatus` / `ServerPerformance` 补充安全 `toString()`。
- 协议细节与错误处理补齐：`Wire.instant` 使用 `OffsetDateTime.parse` 兼容 RFC 3339 偏移时区（如 `+08:00`）；`tps.read` 允许省略或为 `null` 的 `payload`（按 `{}` 处理）；`ack` 允许 `sequence=0`（与 schema 最小值一致）；`ActionRejectedException` 新增可选安全诊断消息构造器 `(code, message)` 并随错误信封与幂等缓存回传；`examples/BukkitHost.java` 补充 EasyBot 风格 AuthMe API 集成参考流程（`isRegistered` → `changePassword` → 在线时可选 `forceLogout`）与版本不兼容 / 可更新状态日志示例。
