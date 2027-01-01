# ShitBotUltra MC API

供 Java 插件开发者内嵌的 Java 8 通信库，用来让 Bukkit、Paper、Folia 或 Velocity 插件连接 ShitBotUltra Core。库负责鉴权、请求与事件收发、断线重连和超时控制，宿主只需采集游戏事件并切回平台线程。只需要给服务器装现成插件的话，用 [ShitBotUltra-Minecraft](https://github.com/ShitBot-Team/ShitBotUltra-Minecraft)。

## 获取与打包

坐标为 `shitbotteam.ultra:ultra-minecraft-api:0.2.0-SNAPSHOT`，运行时仅依赖 `com.google.code.gson:gson`（WebSocket 为纯 Java 实现）。尚未发布到公共仓库，先安装到本地 Maven 仓库：

```bash
git clone https://github.com/ShitBot-Team/ShitBotUltra-MC-API.git
cd ShitBotUltra-MC-API
mvn clean install
```

通过 Shade / Shadow 将本库和 `gson` 重定位打进你的插件 JAR，服主无需额外安装。完整配置见 [接入说明](docs/integration.md)。

## 最小示例

```java
import shitbotteam.ultra.minecraft.api.*;

BridgeClient bridge = BridgeClient.builder()
    .endpoint("ws://127.0.0.1:17880/bridge/v1")
    .node("survival")
    .network("main")
    .server("survival")
    .identityMode(IdentityMode.OFFLINE)
    .token(nodeToken)
    .snapshots(sink -> sink.submit(currentOnlinePlayers()))
    .connect();

bridge.player("Steve").login()
    .thenAccept(decision -> {
        if (!decision.allowed()) {
            // decision.reason() / decision.code() 为拒绝原因或绑定验证码（不要写日志）
        }
    });
bridge.player("Steve").chat("你好");
bridge.player("Steve").joined();
bridge.player("Steve").left();
```

离线服可直接传名字，正版或转发服请传 `(name, uuid)`。默认请求超时 3 秒，可在 builder 上用 `.requestTimeout(Duration)` 修改，停服时调用 `bridge.close()`。

动作回调按需注册：`.onChat(...)`、`.onKick(...)`、`.onCommand(...)`、`.onInventory(...)`、`.onPerformance(...)`、`.onPasswordReset(...)`、`.onPasswordChange(...)`、`.onPermissionCheck(...)`、`.onPlaceholderResolve(...)`；也可通过 `bridge.telemetry(performance)` 主动上报性能。

## 文档与边界

- [接入与 Shade 打包](docs/integration.md) · [Bukkit 示例](examples/BukkitHost.java)
- [连接状态、超时、去重与上限](docs/client-semantics.md)
- [Core 版本对齐与审计记录](docs/core-compatibility.md)

暂未开放从游戏端直接发群消息、触发图片渲染或写入绑定。目前仅通过单元与本机回环测试，上线前请在目标服务端实测线程调度、WSS、Shade 打包和关服清理。

许可证为 [AGPL-3.0-only](LICENSE)，依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
