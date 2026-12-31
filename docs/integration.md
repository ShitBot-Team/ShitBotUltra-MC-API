# 内嵌到你的插件

本项目是库。服务器加载你的 Bukkit / Paper / Velocity 等插件，宿主把本库及传递依赖打入自己的 JAR，创建并关闭自己的客户端。

## Maven 依赖与打包

在宿主 POM 中添加普通编译依赖，不使用 provided / compileOnly：

```xml
<dependency>
  <groupId>shitbotteam.ultra</groupId>
  <artifactId>ultra-minecraft-api</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
```

这个版本尚未发布到公共仓库；先由维护者安装到本地仓库或发布到自己的 Maven 仓库，再由宿主解析。这里不提供虚构的远程仓库地址，也不使用会丢失传递依赖的 systemPath。

宿主使用 Shade / Shadow 一次完成打包与重定位。例如，以下插件段加入宿主现有的 `build/plugins`，将 `example.myplugin` 换成自己的唯一包名：

```xml
<plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-shade-plugin</artifactId>
  <version>3.6.2</version>
  <executions>
    <execution>
      <phase>package</phase>
      <goals><goal>shade</goal></goals>
      <configuration>
        <createDependencyReducedPom>false</createDependencyReducedPom>
        <minimizeJar>false</minimizeJar>
        <relocations>
          <relocation><pattern>shitbotteam.ultra.minecraft</pattern><shadedPattern>example.myplugin.internal.ultra</shadedPattern></relocation>
          <relocation><pattern>com.google.gson</pattern><shadedPattern>example.myplugin.internal.gson</shadedPattern></relocation>
          <relocation><pattern>okhttp3</pattern><shadedPattern>example.myplugin.internal.okhttp3</shadedPattern></relocation>
          <relocation><pattern>okio</pattern><shadedPattern>example.myplugin.internal.okio</shadedPattern></relocation>
          <relocation><pattern>kotlin</pattern><shadedPattern>example.myplugin.internal.kotlin</shadedPattern></relocation>
        </relocations>
        <filters>
          <filter>
            <artifact>*:*</artifact>
            <excludes>
              <exclude>META-INF/*.SF</exclude>
              <exclude>META-INF/*.RSA</exclude>
              <exclude>META-INF/*.DSA</exclude>
              <exclude>module-info.class</exclude>
              <exclude>META-INF/versions/**/module-info.class</exclude>
            </excludes>
          </filter>
        </filters>
        <transformers>
          <transformer implementation="org.apache.maven.plugins.shade.resource.ServicesResourceTransformer"/>
          <transformer implementation="org.apache.maven.plugins.shade.resource.ApacheNoticeResourceTransformer"/>
        </transformers>
      </configuration>
    </execution>
  </executions>
</plugin>
```

打包规则依据 Maven 官方的[类重定位](https://maven.apache.org/plugins/maven-shade-plugin/examples/class-relocation.html)与[资源合并](https://maven.apache.org/plugins/maven-shade-plugin/examples/resource-transformers.html)说明。库的 LICENSE 和来源说明保存在 `META-INF/shitbotultra/`，宿主保留所有适用的第三方许可及通知。不要只复制本库类而遗漏 Gson、OkHttp、Okio、Kotlin 的传递依赖。宿主自己的 Bukkit 等平台 API 仍按其平台规则使用 provided / compileOnly。

Java 源码仍正常 import 原包名，重定位由打包过程改写引用。库本身不放进 `plugins/`，也不用写进 `plugin.yml` 的 `depend`；`plugin.yml` 只声明你自己的宿主插件。若用 Gradle，使用 implementation 并配置 Shadow 的等价重定位和服务资源合并。

一个 Core 节点只能同时有一个连接。每个宿主可以内嵌私有依赖，但不同宿主独立连接时应各自配置 Core 节点和 Token。不要为不同插件临时生成节点，也不要让多个插件争抢同一节点。希望复用连接的扩展应调用宿主另行设计的公共服务，不能把各自私有重定位后的 BridgeClient 当作相同类型交换。

## 一次配置，直接调用

入口为 `BridgeClient.builder()`，每个配置方法接收一个值。端点、node、network、server、identityMode、token 必填，不隐式猜测服务器身份。token 可传字符串或返回缓存凭据的 Supplier；后者在重连时重新读取。

`.connect()` 创建并异步启动客户端；`.buildClient()` 只创建，适合先登记订阅再 `.start()`。`.start()` 返回首次 READY，重复调用复用已有连接。网络未就绪时业务调用明确失败，库不会离线积攒聊天。

| 常用调用 | 对应操作 |
| --- | --- |
| `bridge.player(name).login()` / `.login(timeout)` | 离线网络登录授权 |
| `bridge.player(name, uuid).login()` / `.login(timeout)` | 使用配置中的身份模式和该 UUID 授权 |
| `bridge.player(name, uuid).binding()` / `.binding(timeout)` | 查询该网络内的绑定 / 白名单 |
| `bridge.player(name, uuid).chat(text)` | 转发原生游戏聊天 |
| `bridge.player(name, uuid).chat(text, originId)` | 保留 Core 消息来源以防回环 |
| `bridge.player(name, uuid).joined()` / `.left()` | 上报玩家进退 |
| `bridge.player(name, uuid).inventory(data)` / `.inventory(data, capturedAt)` | 上报刚采集的 JSON 背包数据 |
| `bridge.players(players)` | 提交完整在线快照 |
| `bridge.telemetry(performance)` | 主动上报当前服务器 TPS / 内存 / CPU 遥测（`server.telemetry` 事件） |
| `bridge.serverReady()` | 平台实际就绪后上报 |
| `bridge.compatibility()` / `bridge.supportsServerFeature(name)` | 查看 Core 返回的版本兼容性结论、更新提示与服务端特性 |

这些返回 CompletableFuture，不会同步等待网络。名字单参数仅限 OFFLINE；ONLINE / FORWARDED 缺少 UUID 会立即拒绝。不会自动把名字推导成正版 UUID。快照可用 `bridge.player(name, uuid).identity()` 取得平台中立 Player。

普通请求超时默认 3 秒，可通过 `.requestTimeout(Duration.ofSeconds(5))` 配置一次。仍可使用 `authorize(player, timeout)`、`binding(name, timeout)`、`request(type, payload, timeout)` 覆盖单次预算。

## 注册游戏能力

| 注册方法 | 回调参数 / 返回值 |
| --- | --- |
| `onChat` | GameBroadcast、CancellationToken → CompletionStage<Void> |
| `onKick` | GameKick、CancellationToken → CompletionStage<Void> |
| `onCommand` | GameCommand、CancellationToken → CompletionStage<Void> |
| `onInventory` | Player、CancellationToken → CompletionStage<InventorySnapshot> |
| `onPerformance` | CancellationToken → CompletionStage<ServerPerformance> |
| `onPasswordReset` | PasswordResetRequest、CancellationToken → CompletionStage<PasswordOperationResult> |
| `onPasswordChange` | PasswordChangeRequest、CancellationToken → CompletionStage<PasswordOperationResult> |
| `onPermissionCheck` | PermissionCheckRequest、CancellationToken → CompletionStage<PermissionCheckResult> |
| `onPlaceholderResolve` | PlaceholderResolveRequest、CancellationToken → CompletionStage<PlaceholderResolveResult> |
| `action` | 高级 ActionRequest → CompletionStage<JsonData> |

库负责标准 JSON 编解码，Void 成功结果自动写为协议 null。背包、密码操作、权限检查与占位符解析响应必须属于请求的同一 Player（且权限 / 占位符原文匹配）；TPS 来自游戏平台，无法测量时保持 null。`ServerPerformance.builder().currentJvmMemory().tps(...).cpuPercent(...).onlinePlayers(...).maxPlayers(...).systemUsedMemoryBytes(...).systemTotalMemoryBytes(...).build()` 可按需只填能采集的指标（`currentJvmMemory()` 会自动读取当前 JVM 堆使用量与上限）。

`password.reset` / `password.change` 应直接调用登录插件原生 Java API（不要通过控制台命令或日志明文传递密码）；`permission.check` 支持 Core 传入 `permission` 或 `node`（通过 `effectivePermission()` 统一读取），`placeholder.resolve` 应返回 `PlaceholderResolveResult`。高级 `action` 仅用于自定义扩展，同样会经过严格信封与结果校验。不要用成功空值冒充实际不支持的能力。不注册的能力不会对 Core 宣称支持。

回调在库工作线程进入，必须立即返回 stage，并将游戏操作调度到 Bukkit 主线程或对应的 Folia 实体 / 区域线程；在真正执行前检查取消令牌。只有确定没有执行任何副作用时才用 ActionRejectedException；执行过程中出错保留 RESULT_UNKNOWN。控制台命令只能传给游戏命令 API。

## Bukkit 示例与登录

[完整 Bukkit 宿主示例](../examples/BukkitHost.java)展示配置读取、快照、聊天 / 玩家事件、广播 / 踢人 / 命令和关闭。示例属于你的插件代码，不会作为本库源码或平台入口被打包；需宿主自行提供插件描述和 Bukkit 依赖。其调度方式适用于普通 Bukkit / Spigot / Paper，Folia 和代理平台使用自己的调度器。

示例仅在 Bukkit 的异步预登录事件中做有上限等待，以便事件结束前写回登录决策；游戏主线程绝不等待网络。若平台提供挂起登录机制则优先使用异步完成。错误时明确拒绝登录，不将网络异常变成允许；验证码只显示给对应玩家，不写日志。

SnapshotProvider、快照提交与 joined / left 必须使用同一个有序发布器。Bukkit 示例统一使用主线程：读取当前玩家集合后在同一任务内立即 sink.submit，再按序发送增量。权威节点必须提供快照；非权威节点不应发布玩家会话事件。Core 中的 session_authority、login_gate 与宿主职责对应配置。

同步占位符只读取有期限缓存，例如 ExpiringValue，由独立异步流程更新；不在占位符回调中等待网络。停用插件调用 close，不在游戏线程等待 whenClosed。重连会要求新鲜快照，不自动重放旧聊天或结果未知的动作。

## 验证范围

已通过 Java 8（`--release 8`）编译、JUnit 5 单元测试与纯 Java 回环 WebSocket 集成测试（`ApiModelsTest`、`ActionDispatcherTest`、`ClientOptionsAndWireTest`、`ManagedBridgeClientIntegrationTest`，覆盖 `server.telemetry` 与扩展 `ServerPerformance` 往返及异常处理）。真实 Bukkit / Paper / Folia / Velocity 平台线程、远程 WSS、Token 轮换、Shade 重定位与线上关服清理仍需宿主插件在真实游戏服务端实测。
