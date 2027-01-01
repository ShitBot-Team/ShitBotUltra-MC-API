# 接入与打包

本库是内嵌依赖，不是独立插件。将本库及运行时依赖（目前仅 `gson`）一起打包重定位进你的插件 JAR，服主只需要安装你的插件。

## 本地安装与 Maven 配置

```bash
git clone https://github.com/ShitBot-Team/ShitBotUltra-MC-API.git
cd ShitBotUltra-MC-API
mvn clean install
```

在宿主 `pom.xml` 中添加普通编译依赖（不要用 `provided` 或 `compileOnly`）：

```xml
<dependency>
  <groupId>shitbotteam.ultra</groupId>
  <artifactId>ultra-minecraft-api</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
```

配置 `maven-shade-plugin` 重定位（把 `example.myplugin` 换成你自己的包名）：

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

源码里照常 `import shitbotteam.ultra.minecraft.api.*`，打包时会自动改写；记得保留 `META-INF/shitbotultra/` 里的许可和说明。Gradle + Shadow 同理（对 `shitbotteam.ultra.minecraft` 和 `com.google.gson` 做等价重定位，此处仅附 Maven 示例）。如果像 `ShitBotUltra-Minecraft` 那样直接通过 `systemPath` 引用本地 JAR，需显式补上 `com.google.code.gson:gson`。

一个 Core 节点同一时间只允许一条连接，不要让两个插件共用同一节点和 Token。

## 常用调用

入口为 `BridgeClient.builder()`，`endpoint`、`node`、`network`、`server`、`identityMode`、`token` 必填（`token` 也支持重连时重新读取的 `Supplier`）。`.connect()` 立即异步建连，`.buildClient()` 只创建对象以便先挂监听再 `.start()`。

| 调用 | 作用 |
| --- | --- |
| `bridge.player(name).login()` / `bridge.player(name, uuid).login()` | 返回 `CompletableFuture<LoginDecision>`（`allowed()`、`reason()`、`code()`、`expiresAt()`；验证码不要写日志） |
| `bridge.player(name, uuid).binding()` | 查询绑定 / 白名单状态 |
| `bridge.player(name, uuid).chat(text)` / `.chat(text, originId)` | 上报游戏聊天；来自 Core 广播的消息带上原 `originId` 防止循环转发 |
| `bridge.player(name, uuid).joined()` / `.left()` | 上报进退服 |
| `bridge.player(name, uuid).inventory(data)` | 上报背包 JSON |
| `bridge.players(players)` | 提交完整在线名单 |
| `bridge.telemetry(performance)` | 主动上报 TPS / 内存 / CPU |
| `bridge.serverReady()` | 服务器启动就绪上报 |
| `bridge.compatibility()` / `bridge.supportsServerFeature(name)` | 查看 Core 版本兼容结论与特性 |

`ONLINE` / `FORWARDED` 模式必须传 `java.util.UUID`。默认超时 3 秒，可在 builder 用 `.requestTimeout(Duration)` 统一改。

## 注册游戏端动作

只注册真实支持的能力。回调在工作线程进入，必须立即返回 `CompletionStage` 并把游戏操作切回主线程或 Folia 区域线程：

```java
import java.util.concurrent.CompletableFuture;
import shitbotteam.ultra.minecraft.api.ActionRejectedException;

BridgeClient bridge = BridgeClient.builder()
    // ... 必填配置 ...
    .onChat((broadcast, cancel) -> {
        if (cancel.isCancelled()) {
            // 仅在确定没产生任何副作用时抛 ActionRejectedException
            CompletableFuture<Void> failed = new CompletableFuture<>();
            failed.completeExceptionally(new ActionRejectedException("CANCELLED", "已超时，未发送"));
            return failed;
        }
        return runOnMainThread(() -> broadcastMessage(broadcast.text()));
    })
    .connect();
```

支持注册：`onChat`、`onKick`、`onCommand`、`onInventory`、`onPerformance`、`onPasswordReset`、`onPasswordChange`（直接调登录插件 Java API，不要拼命令或打印明文密码）、`onPermissionCheck`、`onPlaceholderResolve` 与高级 `action`。

## 示例与线程要求

完整 Bukkit 宿主写法见 [examples/BukkitHost.java](../examples/BukkitHost.java)。主线程不要等待网络，登录验证仅放在异步预登录事件里并设好超时，异常时拒绝登录。权威节点要在串行线程里读完玩家列表并立刻 `sink.submit(players)`。停服调 `close()`，不要在游戏线程阻塞等待 `whenClosed()`。

目前仅通过 Java 8 编译、JUnit 5 单元与本机回环 WebSocket 测试，上线前请在目标服务端实测。
