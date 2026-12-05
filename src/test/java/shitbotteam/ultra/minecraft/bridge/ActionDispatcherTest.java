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
        final String type, id, code;
        final JsonElement result;

        Reply(long epoch, String type, String id, JsonElement result, String code) {
            this.epoch = epoch;
            this.type = type;
            this.id = id;
            this.result = result;
            this.code = code;
        }
    }

    private static JsonObject actionEnvelope(String id, String type, String key, Instant deadline, JsonElement payload) {
        JsonObject env = new JsonObject();
        env.addProperty("request_id", id);
        env.addProperty("type", type);
        env.addProperty("idempotency_key", key);
        env.addProperty("timeout_ms", 5000);
        env.addProperty("deadline", deadline.toString());
        env.add("payload", payload);
        return env;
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
            @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code) {
                replies.add(new Reply(epoch, type, requestId, result, code));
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
            assertEquals(0, chatCalls.get());
            assertEquals(0, kickCalls.get());

            CountDownLatch done = new CountDownLatch(1);
            ActionDispatcher asyncDispatcher = new ActionDispatcher(opts, timers, new ActionDispatcher.Host() {
                @Override public boolean post(Runnable action) {
                    action.run();
                    return true;
                }
                @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code) {
                    replies.add(new Reply(epoch, type, requestId, result, code));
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
                assertEquals("NOT_FOUND", replies.get(3).code);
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
            @Override public void reply(long epoch, String type, String requestId, JsonElement result, String code) {
                replies.add(new Reply(epoch, type, requestId, result, code));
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
}
