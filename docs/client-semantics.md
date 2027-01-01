# 连接行为、超时与资源上限

通过 `BridgeClient` 调用时，握手头和 `"sbu"` 信封标记均由库自动处理，无需手工拼装。

## 连接状态与鉴权

`buildClient()` 不联网，`connect()` 立即异步建连。首次 `start()` 启动退避重连，直到成功或调用 `close()`；重复调用不会建第二条连接。`close()` 非阻塞可重复，关闭或永久失败后需重建实例才能再连。

状态顺序为 `NEW → CONNECTING → HANDSHAKING → SYNCHRONIZING（按需）→ READY`。临时断网或 HTTP 409（同节点已有其他连接冲突）会进入 `BACKOFF` 重连；配置错误、鉴权失败、HTTP 400/401/403/404、HTTP 426（客户端版本过旧需升级）或 `handshake.rejected` 会进入 `FAILED` 停止重试。不兼容时 `ConnectionStatus.errorMessage()` 和 `compatibility()` 会给出更新提示和校验过的 `https://` 链接；只是稍旧但仍兼容（`OUTDATED`）时正常进入 `READY`。

地址须为 `ws(s)://host[:port]/bridge/v1`（拒绝 URL 凭据、查询参数和重定向），回环以外要求 `wss://` 并校验 TLS 证书。令牌只放在 `Authorization` 请求头，重连时重新调用 `Supplier`，长度为 32–4096 位不含空白的可打印 ASCII 字符。心跳支持 5–120 秒协商，单包上限取两端较小值（64 KiB–16 MiB），未知非关键事件会被忽略。

## 请求、超时与快照

普通请求仅在 `READY` 下发，默认超时 3 秒（可设 1 ms – 30 s，含排队时间）。未就绪回 `NODE_OFFLINE`，已关闭回 `CLIENT_CLOSED`，队列满回 `BUSY`。断线后不把旧队列带到新连接；发出后没收到明确答复统一报 `RESULT_UNKNOWN`，不自动重试。取消 `CompletableFuture` 只取消调用者等待，不会撤回远端操作。所有回调需快速返回，耗时操作请自行丢进异步线程池。

只有权威节点（`session_authority: true`）需要提交在线快照：在串行调度器里读完一致的玩家集合后，在同一任务里直接调用 `sink.submit(players)`，进退服事件也走同一有序队列。快照上限 10000 人、不能重名、总预算 15 秒。收到 Core 的 `ack` 只说明 Core 已受理落盘，不代表群聊已送达。

## 动作去重

参数错误回 `INVALID_INPUT`，身份模式不符回 `IDENTITY_CONFLICT`，不会进入回调。执行副作用前再查一次 `CancellationToken`。无业务返回值时返回 `JsonData.nullValue()`（`shitbotteam.ultra.minecraft.api.JsonData`），不要返回 Java `null`。`PasswordResetRequest` / `PasswordChangeRequest` 的 `toString()` 不打印明文密码，宿主也不要写入日志。

默认异常回 `RESULT_UNKNOWN`；只有确认还没产生任何副作用时才抛 `ActionRejectedException`（可选附带 ≤256 字节不含密码的提示）。库按 `idempotency_key`（防重复执行的唯一键）+ 内容 SHA-256 去重：执行中的重复请求直接回 `RESULT_UNKNOWN`，已完成结果缓存 5 分钟（上限 4096 条 / 8 MiB），进程重启或重建客户端后缓存清空。

## 资源上限

| 资源 | 上限 / 行为 |
| --- | --- |
| 单条协议消息 | 3 MiB；JSON payload 2 MiB，嵌套 64 层，拒绝重复键 |
| 协议任务队列 | 256 项；待处理接收内容最多 8 MiB |
| API 入队 | 最多 8 MiB；最多 128 个未完成通知的操作 |
| 普通待回复请求 | 64 个，总计 8 MiB |
| 上报 / 缓冲事件 | 64 个，总计 8 MiB（恢复快照另占 1 位） |
| WebSocket 待发字节 | 6 MiB，超出即断开 |
| 游戏动作 | 64 个并行等待，输入总计 8 MiB；2 个调度线程、64 个待分发位 |
| 状态订阅 | 32 个；慢订阅丢通知不卡网络，`status()` 始终最新 |
| 重连退避 | 约 1 秒起指数增长，上限 30 秒加小抖动 |
| 占位符缓存 | `ExpiringValue`（同步占位符读缓存）TTL 须在 `(0, 5 分钟]` |

以上是协议队列的字节和条数上限，不是整个 JVM 的总内存上限。
