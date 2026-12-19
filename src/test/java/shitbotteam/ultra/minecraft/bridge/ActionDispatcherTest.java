package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import shitbotteam.ultra.minecraft.api.*;

import static org.junit.jupiter.api.Assertions.*;

final class ActionDispatcherTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private static final class Reply {
        final long epoch;
        final String type, id, code, message;
        final JsonElement result;

        Reply(long epoch, String type, String id, JsonElement result, String code, String message) {
            this.epoch = epoch;
            this.type = type;
            this.id = id;
            this.result = result;
            this.code = code;
            this.message = message;
        }
    }

    private static JsonObject actionEnvelope(String id, String type, String key, Instant deadline, JsonElement payload) {
        JsonObject env = new JsonObject();
        env.addProperty("protocol_version", Protocol.VERSION);
        env.addProperty("sbu", Protocol.SBU_TAG);
        env.addProperty("kind", "request");
        env.addProperty("message_id", "msg-" + id);
        env.addProperty("request_id", id);
        env.addProperty("type", type);
        env.addProperty("node_id", "n1");
        env.addProperty("boot_id", "boot-1");
        env.addProperty("sequence", 1);
        env.addProperty("occurred_at", Instant.now().toString());
        env.addProperty("idempotency_key", key);
        env.addProperty("timeout_ms", 5000);
        env.addProperty("deadline", deadline.toString());
        env.add("payload", payload);
        return env;
    }

    private static JsonObject playerJson(String name, String uuid, String mode) {
        JsonObject p = new JsonObject();
        p.addProperty("name", name);
        if (uuid != null && !uuid.isEmpty()) p.addProperty("uuid", uuid);
        p.addProperty("identity_mode", mode);
        return p;
    }

    @Test
    void validatesCapabilityDeadlineIdentityAndPreExecutionErrors() throws Exception {
        ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(1);
        List<Reply> replies = new CopyOnWriteArrayList<Reply>();
        AtomicInteger chatCalls = new AtomicInteger();
        AtomicInteger kickCalls = new AtomicInteger();

        ClientOptions opts = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("n1").network("main").server("srv")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .onChat((msg, c) -> {
                    chatCalls.incrementAndGet();
                    return CompletableFuture.completedFuture(null);
                })
                .onKick((kick, c) -> {
                    kickCalls.incrementAndGet();
                    CompletableFuture<Void> failed = new CompletableFuture<Void>();
                    failed.completeExceptionally(new ActionRejectedException("NOT_FOUND"));
                    return failed;
                })
                .build();

        ActionDispatcher dispatcher = new ActionDispatcher(opts, timers, new ActionDispatcher.Host() {
            @Override public boolean post(Runnable action) {
                action.run();
                return true;
            }
            @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code, String message) {
                replies.add(new Reply(epoch, type, requestId, result, code, message));
            }
        });

        try {
            JsonObject chatBody = new JsonObject();
            chatBody.addProperty("text", "hi");
            chatBody.addProperty("origin_id", "discord:1");

            dispatcher.receive(1L, actionEnvelope("r1", Capabilities.TPS_READ, "k-unsup", Instant.now().plusSeconds(10), new JsonObject()));
            dispatcher.receive(1L, actionEnvelope("r2", Capabilities.CHAT_SEND, "k-exp", Instant.now().minusSeconds(35), chatBody));

            JsonObject onlineKick = new JsonObject();
            JsonObject player = new JsonObject();
            player.addProperty("name", "Alex");
            player.addProperty("uuid", "12345678-1234-5678-1234-567812345678");
            player.addProperty("identity_mode", "online");
            onlineKick.add("player", player);
            onlineKick.addProperty("reason", "bye");
            dispatcher.receive(1L, actionEnvelope("r3", Capabilities.PLAYER_KICK, "k-mode", Instant.now().plusSeconds(10), onlineKick));

            assertEquals("UNSUPPORTED_CAPABILITY", replies.get(0).code);
            assertEquals("DEADLINE_EXCEEDED", replies.get(1).code);
            assertEquals("IDENTITY_CONFLICT", replies.get(2).code);

            JsonObject missingKey = actionEnvelope("r-missing-key", Capabilities.CHAT_SEND, "ignored", Instant.now().plusSeconds(10), chatBody);
            missingKey.remove("idempotency_key");
            dispatcher.receive(1L, missingKey);

            JsonObject nullKey = actionEnvelope("r-null-key", Capabilities.CHAT_SEND, "ignored", Instant.now().plusSeconds(10), chatBody);
            nullKey.add("idempotency_key", com.google.gson.JsonNull.INSTANCE);
            dispatcher.receive(1L, nullKey);

            JsonObject blankKey = actionEnvelope("r-blank-key", Capabilities.CHAT_SEND, "   ", Instant.now().plusSeconds(10), chatBody);
            dispatcher.receive(1L, blankKey);

            JsonObject badTimeout = actionEnvelope("r-bad-timeout", Capabilities.CHAT_SEND, "k-bad-to", Instant.now().plusSeconds(10), chatBody);
            badTimeout.addProperty("timeout_ms", 0);
            dispatcher.receive(1L, badTimeout);

            assertEquals("INVALID_INPUT", findReply(replies, "r-missing-key").code);
            assertEquals("INVALID_INPUT", findReply(replies, "r-null-key").code);
            assertEquals("INVALID_INPUT", findReply(replies, "r-blank-key").code);
            assertEquals("INVALID_INPUT", findReply(replies, "r-bad-timeout").code);
            assertEquals(0, chatCalls.get());
            assertEquals(0, kickCalls.get());

            CountDownLatch done = new CountDownLatch(1);
            ActionDispatcher asyncDispatcher = new ActionDispatcher(opts, timers, new ActionDispatcher.Host() {
                @Override public boolean post(Runnable action) {
                    action.run();
                    return true;
                }
                @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code, String message) {
                    replies.add(new Reply(epoch, type, requestId, result, code, message));
                    done.countDown();
                }
            });
            try {
                JsonObject offlineKick = new JsonObject();
                JsonObject offP = new JsonObject();
                offP.addProperty("name", "Steve");
                offP.addProperty("identity_mode", "offline");
                offlineKick.add("player", offP);
                offlineKick.addProperty("reason", "kick");
                asyncDispatcher.receive(1L, actionEnvelope("r4", Capabilities.PLAYER_KICK, "k-kick", Instant.now().plusSeconds(10), offlineKick));
                assertTrue(done.await(3, TimeUnit.SECONDS));
                assertEquals("NOT_FOUND", findReply(replies, "r4").code);
            } finally {
                asyncDispatcher.close();
            }
        } finally {
            dispatcher.close();
            timers.shutdownNow();
        }
    }

    @Test
    void deduplicatesCompletedAndInFlightIdempotencyKeys() throws Exception {
        ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(1);
        List<Reply> replies = new CopyOnWriteArrayList<Reply>();
        AtomicInteger invocations = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CompletableFuture<Void> gate = new CompletableFuture<Void>();

        ClientOptions opts = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("n1").network("main").server("srv")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .onChat((msg, cancel) -> {
                    invocations.incrementAndGet();
                    entered.countDown();
                    return gate;
                })
                .build();

        CountDownLatch finished = new CountDownLatch(2);
        ActionDispatcher dispatcher = new ActionDispatcher(opts, timers, new ActionDispatcher.Host() {
            @Override public boolean post(Runnable action) {
                action.run();
                return true;
            }
            @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code, String message) {
                replies.add(new Reply(epoch, type, requestId, result, code, message));
                finished.countDown();
            }
        });

        try {
            JsonObject chatBody = new JsonObject();
            chatBody.addProperty("text", "broadcast");
            chatBody.addProperty("origin_id", "qq:1");
            Instant dl = Instant.now().plusSeconds(10);

            dispatcher.receive(1L, actionEnvelope("req-1", Capabilities.CHAT_SEND, "key-same", dl, chatBody));
            assertTrue(entered.await(3, TimeUnit.SECONDS));

            // Concurrent duplicate gets RESULT_UNKNOWN without second execution.
            dispatcher.receive(1L, actionEnvelope("req-2", Capabilities.CHAT_SEND, "key-same", dl, chatBody));
            gate.complete(null);
            assertTrue(finished.await(3, TimeUnit.SECONDS));

            assertEquals("req-2", replies.get(0).id);
            assertEquals("RESULT_UNKNOWN", replies.get(0).code);
            assertEquals("req-1", replies.get(1).id);
            assertNull(replies.get(1).code);

            // Replay after completion returns cached result without calling handler again.
            dispatcher.receive(1L, actionEnvelope("req-3", Capabilities.CHAT_SEND, "key-same", dl, chatBody));
            assertEquals("req-3", replies.get(2).id);
            assertNull(replies.get(2).code);
            assertEquals(1, invocations.get());

            // Same idempotency key with mutated payload fails with IDENTITY_CONFLICT.
            JsonObject mutated = new JsonObject();
            mutated.addProperty("text", "other");
            mutated.addProperty("origin_id", "qq:1");
            dispatcher.receive(1L, actionEnvelope("req-4", Capabilities.CHAT_SEND, "key-same", dl, mutated));
            assertEquals("IDENTITY_CONFLICT", replies.get(3).code);
        } finally {
            dispatcher.close();
            timers.shutdownNow();
        }
    }

    @Test
    void dispatchesPasswordPermissionAndPlaceholderAndEnforcesResultValidation() throws Exception {
        ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(1);
        List<Reply> replies = new CopyOnWriteArrayList<Reply>();
        AtomicInteger handlerCalls = new AtomicInteger();
        AtomicInteger resetCalls = new AtomicInteger();

        ClientOptions opts = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("n1").network("main").server("srv")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .onPasswordReset((req, c) -> {
                    handlerCalls.incrementAndGet();
                    int call = resetCalls.incrementAndGet();
                    if (call == 2) {
                        // Wrong player returned -> must fail with RESULT_UNKNOWN.
                        return CompletableFuture.completedFuture(new PasswordOperationResult(
                                Player.offline("Other"), true, "AuthMe", true, "wrong player"));
                    }
                    if (call == 3) {
                        CompletableFuture<PasswordOperationResult> failed = new CompletableFuture<PasswordOperationResult>();
                        failed.completeExceptionally(new IllegalStateException("AuthMe DB error"));
                        return failed;
                    }
                    return CompletableFuture.completedFuture(new PasswordOperationResult(
                            req.player(), true, "AuthMe", req.requireForceChange(), "reset ok"));
                })
                .onPasswordChange((req, c) -> {
                    handlerCalls.incrementAndGet();
                    if ("notfound".equals(req.player().name())) {
                        CompletableFuture<PasswordOperationResult> rejected = new CompletableFuture<PasswordOperationResult>();
                        rejected.completeExceptionally(new ActionRejectedException("NOT_FOUND", "Player is not registered in AuthMe"));
                        return rejected;
                    }
                    return CompletableFuture.completedFuture(PasswordOperationResult.accepted(
                            req.player(), "AuthMe", false, "changed"));
                })
                .onPermissionCheck((req, c) -> {
                    handlerCalls.incrementAndGet();
                    if ("wrong.perm".equals(req.effectivePermission())) {
                        return CompletableFuture.completedFuture(new PermissionCheckResult(
                                req.player(), "different.perm", true, "LuckPerms"));
                    }
                    return CompletableFuture.completedFuture(new PermissionCheckResult(
                            req.player(), req.effectivePermission(), true, "LuckPerms"));
                })
                .onPlaceholderResolve((req, c) -> {
                    handlerCalls.incrementAndGet();
                    if ("%mismatch%".equals(req.text())) {
                        return CompletableFuture.completedFuture(new PlaceholderResolveResult(
                                req.player(), "%other%", "x"));
                    }
                    return CompletableFuture.completedFuture(new PlaceholderResolveResult(
                            req.player(), req.text(), "Steve"));
                })
                .onPerformance(c -> CompletableFuture.completedFuture(ServerPerformance.builder()
                        .measuredAt(Instant.parse("2026-12-19T00:00:00Z"))
                        .tps(20.0)
                        .onlinePlayers(0).maxPlayers(20)
                        .build()))
                .build();

        CountDownLatch expectedReplies = new CountDownLatch(17);
        ActionDispatcher dispatcher = new ActionDispatcher(opts, timers, new ActionDispatcher.Host() {
            @Override public boolean post(Runnable action) {
                action.run();
                return true;
            }
            @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code, String message) {
                replies.add(new Reply(epoch, type, requestId, result, code, message));
                expectedReplies.countDown();
            }
        });

        try {
            Instant dl = Instant.now().plusSeconds(10);

            // 1. Happy password.reset + idempotent replay
            JsonObject resetBody = new JsonObject();
            resetBody.add("player", playerJson("Steve", "", "offline"));
            resetBody.addProperty("temporary_password", "Temp1234");
            resetBody.addProperty("require_force_change", true);
            resetBody.addProperty("reason", "forgot");
            resetBody.addProperty("actor_id", "qq:1");
            dispatcher.receive(1L, actionEnvelope("pw-1", Capabilities.PASSWORD_RESET, "k-pw-1", dl, resetBody));

            // 2. Happy password.change
            JsonObject changeBody = new JsonObject();
            changeBody.add("player", playerJson("Steve", "", "offline"));
            changeBody.addProperty("new_password", "NewPass123");
            changeBody.addProperty("actor_id", "qq:1");
            dispatcher.receive(1L, actionEnvelope("pw-2", Capabilities.PASSWORD_CHANGE, "k-pw-2", dl, changeBody));

            // 3. Happy permission.check via "node"
            JsonObject permNodeBody = new JsonObject();
            permNodeBody.add("player", playerJson("Steve", "", "offline"));
            permNodeBody.addProperty("node", "sbu.admin");
            dispatcher.receive(1L, actionEnvelope("perm-1", Capabilities.PERMISSION_CHECK, "k-perm-1", dl, permNodeBody));

            // 4. Happy placeholder.resolve
            JsonObject phBody = new JsonObject();
            phBody.add("player", playerJson("Steve", "", "offline"));
            phBody.addProperty("text", "%player_name%");
            dispatcher.receive(1L, actionEnvelope("ph-1", Capabilities.PLACEHOLDER_RESOLVE, "k-ph-1", dl, phBody));

            // 5-8. Invalid inputs & identity conflicts (must never enter handlers)
            JsonObject badPwReset = resetBody.deepCopy();
            badPwReset.addProperty("temporary_password", "   ");
            dispatcher.receive(1L, actionEnvelope("bad-1", Capabilities.PASSWORD_RESET, "k-bad-1", dl, badPwReset));

            JsonObject conflictPwChange = changeBody.deepCopy();
            conflictPwChange.add("player", playerJson("Steve", "12345678-1234-5678-1234-567812345678", "online"));
            dispatcher.receive(1L, actionEnvelope("bad-2", Capabilities.PASSWORD_CHANGE, "k-bad-2", dl, conflictPwChange));

            JsonObject badPerm = new JsonObject();
            badPerm.add("player", playerJson("Steve", "", "offline"));
            dispatcher.receive(1L, actionEnvelope("bad-3", Capabilities.PERMISSION_CHECK, "k-bad-3", dl, badPerm));

            JsonObject badPh = new JsonObject();
            badPh.add("player", playerJson("Steve", "", "offline"));
            badPh.addProperty("text", "");
            dispatcher.receive(1L, actionEnvelope("bad-4", Capabilities.PLACEHOLDER_RESOLVE, "k-bad-4", dl, badPh));

            // 9. Pre-execution rejection (NOT_FOUND)
            JsonObject notFoundChange = changeBody.deepCopy();
            notFoundChange.add("player", playerJson("notfound", "", "offline"));
            dispatcher.receive(1L, actionEnvelope("rej-1", Capabilities.PASSWORD_CHANGE, "k-rej-1", dl, notFoundChange));

            // 10-13. Result validation & runtime error -> RESULT_UNKNOWN
            JsonObject resetWrongPlayer = resetBody.deepCopy();
            resetWrongPlayer.addProperty("reason", "r2");
            dispatcher.receive(1L, actionEnvelope("unk-1", Capabilities.PASSWORD_RESET, "k-unk-1", dl, resetWrongPlayer));

            JsonObject resetThrows = resetBody.deepCopy();
            resetThrows.addProperty("reason", "r3");
            dispatcher.receive(1L, actionEnvelope("unk-2", Capabilities.PASSWORD_RESET, "k-unk-2", dl, resetThrows));

            JsonObject wrongPerm = new JsonObject();
            wrongPerm.add("player", playerJson("Steve", "", "offline"));
            wrongPerm.addProperty("permission", "wrong.perm");
            dispatcher.receive(1L, actionEnvelope("unk-3", Capabilities.PERMISSION_CHECK, "k-unk-3", dl, wrongPerm));

            JsonObject mismatchPh = new JsonObject();
            mismatchPh.add("player", playerJson("Steve", "", "offline"));
            mismatchPh.addProperty("text", "%mismatch%");
            dispatcher.receive(1L, actionEnvelope("unk-4", Capabilities.PLACEHOLDER_RESOLVE, "k-unk-4", dl, mismatchPh));

            // 14. Idempotent replay of pw-1 and rejected rej-1 (no extra handler invocation)
            Thread.sleep(50);
            dispatcher.receive(1L, actionEnvelope("pw-1-dup", Capabilities.PASSWORD_RESET, "k-pw-1", dl, resetBody));
            dispatcher.receive(1L, actionEnvelope("rej-1-dup", Capabilities.PASSWORD_CHANGE, "k-rej-1", dl, notFoundChange));

            // 15-16. tps.read allows omitted and null payload
            JsonObject tpsOmitted = actionEnvelope("tps-omitted", Capabilities.TPS_READ, "k-tps-omitted", dl, new JsonObject());
            tpsOmitted.remove("payload");
            dispatcher.receive(1L, tpsOmitted);

            JsonObject tpsNull = actionEnvelope("tps-null", Capabilities.TPS_READ, "k-tps-null", dl, com.google.gson.JsonNull.INSTANCE);
            dispatcher.receive(1L, tpsNull);

            assertTrue(expectedReplies.await(5, TimeUnit.SECONDS));

            Reply pw1 = findReply(replies, "pw-1");
            assertNull(pw1.code);
            assertTrue(pw1.result.getAsJsonObject().get("accepted").getAsBoolean());
            assertTrue(pw1.result.getAsJsonObject().get("force_change_applied").getAsBoolean());

            Reply pw2 = findReply(replies, "pw-2");
            assertNull(pw2.code);
            assertEquals("AuthMe", pw2.result.getAsJsonObject().get("plugin").getAsString());

            Reply perm1 = findReply(replies, "perm-1");
            assertNull(perm1.code);
            assertEquals("sbu.admin", perm1.result.getAsJsonObject().get("permission").getAsString());
            assertTrue(perm1.result.getAsJsonObject().get("allowed").getAsBoolean());

            Reply ph1 = findReply(replies, "ph-1");
            assertNull(ph1.code);
            assertEquals("Steve", ph1.result.getAsJsonObject().get("result").getAsString());

            assertEquals("INVALID_INPUT", findReply(replies, "bad-1").code);
            assertEquals("IDENTITY_CONFLICT", findReply(replies, "bad-2").code);
            assertEquals("INVALID_INPUT", findReply(replies, "bad-3").code);
            assertEquals("INVALID_INPUT", findReply(replies, "bad-4").code);
            assertEquals("NOT_FOUND", findReply(replies, "rej-1").code);
            assertEquals("Player is not registered in AuthMe", findReply(replies, "rej-1").message);
            assertEquals("NOT_FOUND", findReply(replies, "rej-1-dup").code);
            assertEquals("Player is not registered in AuthMe", findReply(replies, "rej-1-dup").message);

            assertNull(findReply(replies, "tps-omitted").code);
            assertEquals(20.0, findReply(replies, "tps-omitted").result.getAsJsonObject().get("tps").getAsDouble(), 0.001);
            assertNull(findReply(replies, "tps-null").code);
            assertEquals(20.0, findReply(replies, "tps-null").result.getAsJsonObject().get("tps").getAsDouble(), 0.001);

            assertEquals("RESULT_UNKNOWN", findReply(replies, "unk-1").code);
            assertEquals("RESULT_UNKNOWN", findReply(replies, "unk-2").code);
            assertEquals("RESULT_UNKNOWN", findReply(replies, "unk-3").code);
            assertEquals("RESULT_UNKNOWN", findReply(replies, "unk-4").code);

            Reply pw1Dup = findReply(replies, "pw-1-dup");
            assertNull(pw1Dup.code);
            assertEquals("reset ok", pw1Dup.result.getAsJsonObject().get("message").getAsString());
            assertEquals(9, handlerCalls.get());
        } finally {
            dispatcher.close();
            timers.shutdownNow();
        }
    }

    private static Reply findReply(List<Reply> replies, String id) {
        for (Reply r : replies) {
            if (id.equals(r.id)) return r;
        }
        fail("Missing reply for request_id=" + id);
        return null;
    }
}
