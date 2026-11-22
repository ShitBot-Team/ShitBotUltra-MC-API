# ShitBotUltra MC API

供 Bukkit、Paper、Folia、Velocity 等插件内嵌的 Java 8 依赖库。宿主插件调用此库连接 Ultra Core，库负责认证、请求、事件、重连与超时；宿主负责游戏事件采集和平台线程调度。

只有一个 Maven 工程、一个制品：`shitbotteam.ultra:ultra-minecraft-api:0.2.0-SNAPSHOT`。坐标尚未发布到公共仓库。通过 Shade / Shadow 将本库和传递依赖打进你的插件，服务器只加载你的插件。见 [接入说明](docs/integration.md)。

源码在 `src/main/java`，公共接口和模型在 `shitbotteam.ultra.minecraft.api`，通信实现在 `shitbotteam.ultra.minecraft.bridge`，都属于同一个 JAR。原 `api/`、`client/` 双模块已合并；没有插件入口、平台依赖或独立启动程序。

当前支持登录授权、绑定查询、聊天和玩家 / 背包 / 就绪上报，以及平台明确注册的游戏动作。调用异步返回，不能在游戏线程等待 future。见 [接入示例](examples/PlatformBridge.java)及[客户端语义](docs/client-semantics.md)。

协议唯一来源是 Core；已删除 Java 不使用的 Go / JSON 副本，固定提交和摘要见 [Core 来源](docs/core-compatibility.md)。社交消息发送、图片渲染、绑定写入需先由 Core 开放 Bridge 接口。

**当前交付经过源码静态 review，未编译、运行测试或联调。** 许可证为 [AGPL-3.0-only](LICENSE)，依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
