# Core 来源与兼容边界

2026-12-12 与本地 Core 同步核对：

- Core：`ShitBot-Team/ShitBotUltra`，提交 `14114a68c1e29fe9acc79cf45dfa96e88fd0fb04`。
- MC API 基线：`fa7a42124fd48a44670c4e68ac7e7e863b28c2f5` 演进而来。
- 调用形态参考：`easybot-team/easybot-bridge`，提交 `abdc42ce8d4801043746f82337534edb647a7d4e`；未复制其实现或协议。

Bridge major 为 1，唯一来源是 Core 的 [api/bridge/v1](https://github.com/ShitBot-Team/ShitBotUltra/tree/14114a68c1e29fe9acc79cf45dfa96e88fd0fb04/api/bridge/v1)。SHA-256 基于 LF 文本，均与 Core 仓库副本一致：

| Core 文件 | SHA-256 |
| --- | --- |
| `api/bridge/v1/types.go` | `04e152be4346bf1b2c309872c188e3f6e18c4643851fc3971b7a457922cc8da7` |
| `api/bridge/v1/envelope.schema.json` | `829a8f1c5ae56ef8e12723ea849fb06db9d9d00c36c1a7ae3dbe5b54d18a4208` |

原 `protocol/` 只用于人工核对，不参与 Java 编译和运行，现已删除。删除副本不代表删除网络编解码、确认、身份校验、重连或超时。

制品版本为 `0.2.0-SNAPSHOT`。宿主使用单个 `ultra-minecraft-api` 依赖，不再使用 `ultra-minecraft-client` 或父 POM。公开 Java 包名保留；已通过本地 `--release 8` 编译与 JUnit 5 单元及回环 WebSocket 协议集成测试，宿主插件平台兼容性由实际插件环境验证。

协议与接口演进：
- `BridgeClient` 新增 `identityMode()`、`requestTimeout()` 供玩家快捷调用复用配置，并新增 `telemetry(ServerPerformance)` 主动推送 `server.telemetry` 节点遥测事件。
- `ServerPerformance` 新增可选 `cpuPercent()`、`systemUsedMemoryBytes()`、`systemTotalMemoryBytes()` 及对应 `Builder` / 12 参构造函数，原 9 参构造函数与旧 Builder 调用保持向后兼容。
