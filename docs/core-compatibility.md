# Core 来源与兼容边界

2026-11-22 从 GitHub 克隆核对：

- Core：`ShitBot-Team/ShitBotUltra`，提交 `eaaaa887cd077e400695fcc6346f22750fe06a27`。
- MC API 基线：`fa7a42124fd48a44670c4e68ac7e7e863b28c2f5`，与上传 ZIP 文本一致，仅换行不同。
- 调用形态参考：`easybot-team/easybot-bridge`，提交 `abdc42ce8d4801043746f82337534edb647a7d4e`；未复制其实现或协议。

Bridge major 为 1，唯一来源是 Core 的 [api/bridge/v1](https://github.com/ShitBot-Team/ShitBotUltra/tree/eaaaa887cd077e400695fcc6346f22750fe06a27/api/bridge/v1)。SHA-256 基于 LF 文本，均与原仓库副本一致：

| Core 文件 | SHA-256 |
| --- | --- |
| `api/bridge/v1/types.go` | `8a8e430c4ef63981ecd3d2c8fdca70bfcc2bfdc6027184f9aa6ca1a1d7a60822` |
| `api/bridge/v1/envelope.schema.json` | `f8d09d604b41b5be48654d50ac8c5aa79fe310de5f354cb490b91d6159eedcbe` |

原 `protocol/` 只用于人工核对，不参与 Java 编译和运行，现已删除。删除副本不代表删除网络编解码、确认、身份校验、重连或超时。

制品版本改为 `0.2.0-SNAPSHOT`。宿主使用单个 `ultra-minecraft-api` 依赖，不再使用 `ultra-minecraft-client` 或父 POM。公开 Java 包名保留；已通过本地 `--release 8` 编译、打包与回环协议集成测试，宿主插件平台兼容性由实际插件环境验证。

`BridgeClient` 新增 `identityMode()`、`requestTimeout()` 供玩家快捷调用复用配置。使用本库的 ManagedBridgeClient 无需额外处理；如果宿主自行实现过 BridgeClient，升级时补上这两个方法。原有显式参数调用及 ClientOptions 的旧 builder 入口继续保留。
