# ShitBotUltra MC API

供 Bukkit、Paper、Folia、Velocity 等插件内嵌的 Java 8 依赖库。宿主插件调用此库连接 Ultra Core，库负责认证、请求、事件、重连与超时；宿主负责游戏事件采集和平台线程调度。

只有一个 Maven 工程、一个制品：`shitbotteam.ultra:ultra-minecraft-api:0.2.0-SNAPSHOT`。坐标尚未发布到公共仓库。通过 Shade / Shadow 将本库和传递依赖打进你的插件，服务器只加载你的插件。见 [接入说明](docs/integration.md)。

源码在 `src/main/java`，公共接口和模型在 `shitbotteam.ultra.minecraft.api`，通信实现在 `shitbotteam.ultra.minecraft.bridge`，都属于同一个 JAR。原 `api/`、`client/` 双模块已合并；没有插件入口、平台依赖或独立启动程序。

一次配置并异步连接：

```java
BridgeClient bridge = BridgeClient.builder()
    .endpoint("ws://127.0.0.1:17880/bridge/v1")
    .node("survival")
    .network("main")
    .server("survival")
    .identityMode(IdentityMode.OFFLINE)
    .token(nodeToken)
    .snapshots(platformSnapshotProvider)
    .connect();
```

`nodeToken` 来自宿主配置；`platformSnapshotProvider` 在平台串行调度器上读取玩家列表并提交快照。节点、网络、服务器和身份模式必须与 Core 配置一致。`connect()` 启动后台连接；`bridge.start()` 返回第一次就绪的 future。就绪前调用返回离线错误，插件停用时调用 `bridge.close()`。

配置只做一次，业务调用直接使用：

```java
bridge.player("Steve").login();         // 异步登录授权
bridge.player("Steve").binding();       // 异步绑定 / 白名单查询
bridge.player("Steve").chat("你好");    // 上报原生游戏聊天
bridge.player("Steve").joined();        // 上报加入
bridge.player("Steve").left();          // 上报离开
```

以上名字示例适用于离线网络。正版或转发身份使用 `bridge.player(name, uuid)`，UUID 为 `java.util.UUID`，身份模式从配置取得。可保存 `BridgePlayer` 重复调用，它不会建立新连接或缓存游戏平台对象。默认请求超时 3 秒，通过 `.requestTimeout(Duration)` 配置一次；原显式超时接口保留。

游戏动作通过 `.onChat(...)`、`.onKick(...)`、`.onCommand(...)`、`.onInventory(...)`、`.onPerformance(...)`、`.onPasswordReset(...)`、`.onPasswordChange(...)`、`.onPermissionCheck(...)`、`.onPlaceholderResolve(...)` 注册，直接接收 / 返回 Java 模型，库负责 JSON 转换、强类型校验与 `sbu` 协议标记校验；亦可通过 `bridge.telemetry(performance)` 主动推送服务器 TPS / 内存 / CPU 遥测。只注册宿主实际支持的动作。回调收到取消令牌，游戏线程调度仍由宿主负责。

完整 Bukkit 内嵌示例见 [examples/BukkitHost.java](examples/BukkitHost.java)；打包与线程要求见 [接入说明](docs/integration.md)，协议行为见[客户端语义](docs/client-semantics.md)。

协议唯一来源是 Core；已删除 Java 不使用的 Go / JSON 副本，固定提交和摘要见 [Core 来源](docs/core-compatibility.md)。连接握手携带 `X-SBU-Client: sbu-mc-api`、`X-SBU-Node-ID` 与 `X-SBU-MC-API-Version`，`hello` 上报 `mc_api_version`、支持的协议范围与特性集合，每条信封强制校验 `sbu` 标识；Core 会展示连接版本并判定最新 / 兼容 / 可更新 / 不适配（破坏性更新时通过 `handshake.rejected` 或 HTTP 426 阻止盲目重连并提示更新）。当前完整支持 Bridge v1 登录授权、绑定查询、聊天、玩家 / 背包 / 遥测 / 就绪上报及全部游戏动作（广播、踢出、控制台命令、背包读取、TPS 采样、密码重置 / 修改、权限检查、占位符解析）。社交消息直接发送、图片渲染、绑定写入需先由 Core 开放 Bridge 接口。

本库已通过 Java 8（`--release 8`）编译、打包与 JUnit 5 单元测试及本地回环 WebSocket 协议集成测试验证（未在外部 Bukkit / Folia / Velocity 服务端集群运行负载联调）。许可证为 [AGPL-3.0-only](LICENSE)，依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
