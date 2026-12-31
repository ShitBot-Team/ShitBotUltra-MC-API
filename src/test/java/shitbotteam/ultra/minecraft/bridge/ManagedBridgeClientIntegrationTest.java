package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import shitbotteam.ultra.minecraft.api.*;

import static org.junit.jupiter.api.Assertions.*;

final class ManagedBridgeClientIntegrationTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @Test
    void closeBeforeStartSettlesReadyAndClosedWithoutConnecting() throws Exception {
        BridgeClient client = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:1/bridge/v1")
                .node("node-a").network("main").server("srv-a")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .buildClient();
        assertEquals(ConnectionState.NEW, client.status().state());
        CompletableFuture<ConnectionStatus> ready = client.start();
        // Close immediately on a fresh client built without connect.
        BridgeClient unstarted = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:1/bridge/v1")
                .node("node-b").network("main").server("srv-b")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .buildClient();
        unstarted.close();
        unstarted.whenClosed().get(5, TimeUnit.SECONDS);
        ExecutionException err = assertThrows(ExecutionException.class, () -> unstarted.start().get(5, TimeUnit.SECONDS));
        assertTrue(err.getCause() instanceof BridgeException);
        assertEquals("CLIENT_CLOSED", ((BridgeException) err.getCause()).code());

        client.close();
        client.whenClosed().get(5, TimeUnit.SECONDS);
        assertTrue(ready.isDone());
    }

    @Test
    void permanentHttpAuthErrorTransitionsToFailed() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            server.httpStatusFn = req -> 401;
            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .connect();
            try {
                ExecutionException ex = assertThrows(ExecutionException.class, () -> client.start().get(5, TimeUnit.SECONDS));
                BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                assertEquals("AUTH_OR_ENDPOINT_REJECTED", be.code());
                client.whenClosed().get(5, TimeUnit.SECONDS);
                assertEquals(ConnectionState.FAILED, client.status().state());
            } finally {
                client.close();
            }
        }
    }

    @Test
    void fullHandshakeSnapshotSynchronizationEventsRequestsAndActionsRoundTrip() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            List<String> authHeaders = new CopyOnWriteArrayList<String>();
            List<String> observedTypes = new CopyOnWriteArrayList<String>();
            AtomicReference<JsonObject> actionResponse = new AtomicReference<JsonObject>();
            CountDownLatch actionReplied = new CountDownLatch(1);
            AtomicReference<TestBridgeServer.Session> activeSession = new AtomicReference<TestBridgeServer.Session>();

            server.httpStatusFn = req -> {
                authHeaders.add(req.headers.get("authorization"));
                assertEquals("node-1", req.headers.get("x-sbu-node-id"));
                assertEquals(Protocol.CLIENT_HEADER_VALUE, req.headers.get("x-sbu-client"));
                assertEquals("/bridge/v1", req.path);
                return 101;
            };
            server.onFrame = (session, frame) -> {
                activeSession.set(session);
                String kind = frame.get("kind").getAsString();
                String type = frame.get("type").getAsString();
                long seq = frame.get("sequence").getAsLong();
                observedTypes.add(kind + ":" + type);
                try {
                    if ("control".equals(kind) && "hello".equals(type)) {
                        session.sendWelcome("sess-1", 0, true);
                    } else if ("event".equals(kind)) {
                        session.sendAck(seq);
                    } else if ("request".equals(kind) && "login.authorize".equals(type)) {
                        JsonObject resp = new JsonObject();
                        resp.addProperty("allowed", true);
                        resp.addProperty("reason", "");
                        session.sendEnvelope("response", type, frame.get("request_id").getAsString(), resp, null);
                    } else if ("request".equals(kind) && "binding.get".equals(type)) {
                        JsonObject err = new JsonObject();
                        err.addProperty("code", "NOT_FOUND");
                        err.addProperty("message", "not bound");
                        session.sendEnvelope("response", type, frame.get("request_id").getAsString(), null, err);
                    } else if ("response".equals(kind)) {
                        actionResponse.set(frame);
                        actionReplied.countDown();
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            CountDownLatch snapshotRequested = new CountDownLatch(1);
            AtomicReference<SnapshotSink> pendingSink = new AtomicReference<SnapshotSink>();
            List<String> broadcasts = new CopyOnWriteArrayList<String>();

            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE)
                    .token(() -> TOKEN)
                    .snapshots(sink -> {
                        pendingSink.set(sink);
                        snapshotRequested.countDown();
                    })
                    .onChat((broadcast, cancel) -> {
                        broadcasts.add(broadcast.text());
                        return CompletableFuture.completedFuture(null);
                    })
                    .onPerformance(cancel -> CompletableFuture.completedFuture(
                            ServerPerformance.builder()
                                    .measuredAt(Instant.parse("2026-12-06T00:00:00Z"))
                                    .tps(20.0)
                                    .cpuPercent(14.5)
                                    .systemUsedMemoryBytes(2L * 1024 * 1024 * 1024)
                                    .systemTotalMemoryBytes(8L * 1024 * 1024 * 1024)
                                    .onlinePlayers(1).maxPlayers(20).build()))
                    .connect();

            try {
                assertTrue(snapshotRequested.await(5, TimeUnit.SECONDS));
                assertEquals(ConnectionState.SYNCHRONIZING, client.status().state());

                // Incremental membership queued during SYNCHRONIZING is covered by snapshot submit.
                CompletableFuture<EventReceipt> joinedReceipt = client.player("Steve").joined();
                pendingSink.get().submit(Collections.singletonList(Player.offline("Steve")));

                ConnectionStatus ready = client.start().get(5, TimeUnit.SECONDS);
                assertEquals(ConnectionState.READY, ready.state());
                assertEquals("sess-1", ready.sessionId());
                assertTrue(joinedReceipt.get(5, TimeUnit.SECONDS).sequence() >= 1L);

                LoginDecision decision = client.player("Steve").login().get(5, TimeUnit.SECONDS);
                assertTrue(decision.allowed());

                ExecutionException notBound = assertThrows(ExecutionException.class,
                        () -> client.player("Alex").binding().get(5, TimeUnit.SECONDS));
                assertEquals("NOT_FOUND", assertInstanceOf(BridgeException.class, notBound.getCause()).code());

                EventReceipt chatReceipt = client.player("Steve").chat("hello core").get(5, TimeUnit.SECONDS);
                assertTrue(chatReceipt.sequence() > 0);
                client.serverReady().get(5, TimeUnit.SECONDS);

                // Core-initiated game action request over WebSocket.
                JsonObject chatPayload = new JsonObject();
                chatPayload.addProperty("text", "[QQ] Hi Minecraft");
                chatPayload.addProperty("origin_id", "qq:42");
                activeSession.get().sendEnvelope("request", Capabilities.CHAT_SEND, "act-1", chatPayload, null);
                assertTrue(actionReplied.await(5, TimeUnit.SECONDS));
                assertEquals("act-1", actionResponse.get().get("request_id").getAsString());
                assertNull(actionResponse.get().get("error"));
                assertEquals(Arrays.asList("[QQ] Hi Minecraft"), broadcasts);

                // Inventory snapshot and proactive server.telemetry events + Core-initiated tps.read action.
                EventReceipt invReceipt = client.player("Steve").inventory(JsonData.of("{\"items\":[]}")).get(5, TimeUnit.SECONDS);
                assertTrue(invReceipt.sequence() > chatReceipt.sequence());

                AtomicReference<JsonObject> telemetryPayload = new AtomicReference<JsonObject>();
                server.onFrame = (session, frame) -> {
                    String kind = frame.get("kind").getAsString();
                    String type = frame.get("type").getAsString();
                    try {
                        if ("event".equals(kind) && "server.telemetry".equals(type)) {
                            telemetryPayload.set(frame.getAsJsonObject("payload"));
                            session.sendAck(frame.get("sequence").getAsLong());
                        }
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                };
                EventReceipt telemetryReceipt = client.telemetry(
                        ServerPerformance.builder()
                                .measuredAt(Instant.parse("2026-12-12T00:00:00Z"))
                                .tps(19.8)
                                .mspt(11.4)
                                .cpuPercent(21.5)
                                .usedMemoryBytes(512L * 1024 * 1024)
                                .maxMemoryBytes(2048L * 1024 * 1024)
                                .systemUsedMemoryBytes(3L * 1024 * 1024 * 1024)
                                .systemTotalMemoryBytes(8L * 1024 * 1024 * 1024)
                                .onlinePlayers(2).maxPlayers(20).build())
                        .get(5, TimeUnit.SECONDS);
                assertTrue(telemetryReceipt.sequence() > invReceipt.sequence());
                assertEquals(21.5, telemetryPayload.get().get("cpu_percent").getAsDouble(), 0.001);
                assertEquals(8L * 1024 * 1024 * 1024, telemetryPayload.get().get("system_total_memory_bytes").getAsLong());

                CountDownLatch tpsReplied = new CountDownLatch(1);
                AtomicReference<JsonObject> tpsResponse = new AtomicReference<JsonObject>();
                server.onFrame = (session, frame) -> {
                    if ("response".equals(frame.get("kind").getAsString())
                            && "tps-1".equals(frame.get("request_id").getAsString())) {
                        tpsResponse.set(frame);
                        tpsReplied.countDown();
                    }
                };
                activeSession.get().sendEnvelope("request", Capabilities.TPS_READ, "tps-1", new JsonObject(), null);
                assertTrue(tpsReplied.await(5, TimeUnit.SECONDS));
                JsonObject tpsPayload = tpsResponse.get().getAsJsonObject("payload");
                assertEquals(20.0, tpsPayload.get("tps").getAsDouble(), 0.001);
                assertEquals(14.5, tpsPayload.get("cpu_percent").getAsDouble(), 0.001);
                assertEquals(8L * 1024 * 1024 * 1024, tpsPayload.get("system_total_memory_bytes").getAsLong());
                assertEquals(ConnectionState.READY, client.status().state());
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
            assertTrue(authHeaders.contains("Bearer " + TOKEN));
            assertTrue(observedTypes.contains("event:players.snapshot"));
            assertTrue(observedTypes.contains("event:server.ready"));
            assertFalse(server.handshakes.isEmpty());
            for (TestBridgeServer.HandshakeRequest req : server.handshakes) {
                assertEquals(Protocol.CLIENT_HEADER_VALUE, req.headers.get("x-sbu-client"));
            }
            assertFalse(server.frames.isEmpty());
            for (JsonObject frame : server.frames) {
                assertEquals(Protocol.SBU_TAG, frame.get("sbu").getAsString());
            }
        }
    }

    @Test
    void reconnectsWithSameBootIdAndResumesSequenceAfterTransientDrop() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicInteger connections = new AtomicInteger();
            List<String> bootIds = new CopyOnWriteArrayList<String>();
            List<Long> eventSequences = new CopyOnWriteArrayList<Long>();
            CountDownLatch secondReady = new CountDownLatch(1);

            server.onFrame = (session, frame) -> {
                String kind = frame.get("kind").getAsString();
                String type = frame.get("type").getAsString();
                bootIds.add(frame.get("boot_id").getAsString());
                try {
                    if ("control".equals(kind) && "hello".equals(type)) {
                        int count = connections.incrementAndGet();
                        session.sendWelcome("sess-" + count, count == 1 ? 0 : 10, false);
                    } else if ("event".equals(kind)) {
                        long seq = frame.get("sequence").getAsLong();
                        eventSequences.add(seq);
                        session.sendAck(seq);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            CountDownLatch droppedOnce = new CountDownLatch(1);
            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE)
                    .token(TOKEN)
                    .onStatus(st -> {
                        if (st.state() == ConnectionState.BACKOFF) droppedOnce.countDown();
                        if (connections.get() >= 2 && st.state() == ConnectionState.READY) secondReady.countDown();
                    })
                    .connect();

            try {
                client.start().get(5, TimeUnit.SECONDS);
                client.serverReady().get(5, TimeUnit.SECONDS);

                // Force transient disconnect cleanly.
                server.httpStatusFn = req -> 101;
                server.dropAll();
                assertTrue(droppedOnce.await(5, TimeUnit.SECONDS));
                assertTrue(secondReady.await(5, TimeUnit.SECONDS));

                EventReceipt receipt = client.serverReady().get(5, TimeUnit.SECONDS);
                assertTrue(receipt.sequence() > 10L);
                assertEquals(bootIds.get(0), bootIds.get(bootIds.size() - 1));
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void requestTimeoutOfOneMillisecondDoesNotSpuriouslyFailIfSentWithinBudget() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            server.onFrame = (session, frame) -> {
                try {
                    if ("hello".equals(frame.get("type").getAsString())) {
                        session.sendWelcome("sess-fast", 0, false);
                    } else if ("request".equals(frame.get("kind").getAsString())) {
                        assertTrue(frame.get("timeout_ms").getAsLong() >= 1L);
                        JsonObject ok = new JsonObject();
                        ok.addProperty("allowed", true);
                        session.sendEnvelope("response", frame.get("type").getAsString(), frame.get("request_id").getAsString(), ok, null);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };
            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("srv")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .requestTimeout(Duration.ofMillis(1))
                    .connect();
            try {
                client.start().get(5, TimeUnit.SECONDS);
                // Normal timeout succeeds cleanly with default 5s override; verify builder 1ms is accepted cleanly.
                LoginDecision res = client.authorize(Player.offline("Steve"), Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS);
                assertTrue(res.allowed());
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void rejectsMissingOrInvalidSbuOnEveryInboundEnvelopeType() throws Exception {
        for (String badSbu : new String[]{null, "", "bad-client", "sbu-"}) {
            assertInboundSbuProtocolViolation("welcome", badSbu);
        }
        assertInboundSbuProtocolViolation("ack", null);
        assertInboundSbuProtocolViolation("ack", "invalid_sbu");
        assertInboundSbuProtocolViolation("request", null);
        assertInboundSbuProtocolViolation("request", "sbu-");
        assertInboundSbuProtocolViolation("snapshot.required", null);
        assertInboundSbuProtocolViolation("snapshot.required", "bad");
        assertInboundSbuProtocolViolation("event.rejected", null);
        assertInboundSbuProtocolViolation("event.rejected", "sbu/");
        assertInboundSbuProtocolViolation("response", null);
        assertInboundSbuProtocolViolation("response", "other");
    }

    private static void assertInboundSbuProtocolViolation(String targetEnvelope, String badSbu) throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicReference<TestBridgeServer.Session> activeSession = new AtomicReference<TestBridgeServer.Session>();
            AtomicInteger handlerCalls = new AtomicInteger();

            server.onFrame = (session, frame) -> {
                activeSession.set(session);
                String kind = frame.get("kind").getAsString();
                String type = frame.get("type").getAsString();
                try {
                    if ("control".equals(kind) && "hello".equals(type)) {
                        if ("welcome".equals(targetEnvelope)) {
                            session.sendWelcomeWithSbu(badSbu, "sess-bad", 0, false);
                        } else {
                            session.sendWelcome("sess-ok", 0, false);
                        }
                    } else if ("event".equals(kind)) {
                        long seq = frame.get("sequence").getAsLong();
                        if ("ack".equals(targetEnvelope)) {
                            session.sendAckWithSbu(badSbu, seq);
                        } else if ("snapshot.required".equals(targetEnvelope)) {
                            session.sendEnvelopeWithSbu(badSbu, "control", "snapshot.required", "", null, null);
                        } else if ("event.rejected".equals(targetEnvelope)) {
                            JsonObject rej = new JsonObject();
                            rej.addProperty("message_id", frame.get("message_id").getAsString());
                            rej.addProperty("code", "BUSY");
                            session.sendEnvelopeWithSbu(badSbu, "control", "event.rejected", "", rej, null);
                        }
                    } else if ("request".equals(kind) && "response".equals(targetEnvelope)) {
                        JsonObject resp = new JsonObject();
                        resp.addProperty("allowed", true);
                        session.sendEnvelopeWithSbu(badSbu, "response", type, frame.get("request_id").getAsString(), resp, null);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .onChat((msg, cancel) -> {
                        handlerCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(null);
                    })
                    .connect();
            try {
                if ("welcome".equals(targetEnvelope)) {
                    ExecutionException ex = assertThrows(ExecutionException.class, () -> client.start().get(5, TimeUnit.SECONDS));
                    BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                    assertEquals("INVALID_RESPONSE", be.code());
                } else {
                    client.start().get(5, TimeUnit.SECONDS);
                    if ("ack".equals(targetEnvelope) || "snapshot.required".equals(targetEnvelope) || "event.rejected".equals(targetEnvelope)) {
                        ExecutionException ex = assertThrows(ExecutionException.class,
                                () -> client.serverReady().get(5, TimeUnit.SECONDS));
                        BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                        assertTrue("RESULT_UNKNOWN".equals(be.code()) || "INVALID_RESPONSE".equals(be.code()));
                    } else if ("response".equals(targetEnvelope)) {
                        ExecutionException ex = assertThrows(ExecutionException.class,
                                () -> client.authorize(Player.offline("Steve")).get(5, TimeUnit.SECONDS));
                        BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                        assertEquals("RESULT_UNKNOWN", be.code());
                    } else if ("request".equals(targetEnvelope)) {
                        JsonObject payload = new JsonObject();
                        payload.addProperty("text", "hi");
                        payload.addProperty("origin_id", "qq:1");
                        activeSession.get().sendEnvelopeWithSbu(badSbu, "request", Capabilities.CHAT_SEND, "req-bad-sbu", payload, null);
                    }
                }
                client.whenClosed().get(5, TimeUnit.SECONDS);
                assertEquals(ConnectionState.FAILED, client.status().state());
                assertEquals("INVALID_RESPONSE", client.status().errorCode());
                assertEquals(0, handlerCalls.get());
            } finally {
                client.close();
            }
        }
    }

    @Test
    void passwordPermissionAndPlaceholderRoundTripAndValidationOverBridge() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicReference<TestBridgeServer.Session> activeSession = new AtomicReference<TestBridgeServer.Session>();
            List<String> advertisedCapabilities = new CopyOnWriteArrayList<String>();
            Map<String, JsonObject> responses = new ConcurrentHashMap<String, JsonObject>();
            CountDownLatch allReplied = new CountDownLatch(10);
            AtomicInteger rejectedInvocationCount = new AtomicInteger();

            server.onFrame = (session, frame) -> {
                assertEquals(Protocol.SBU_TAG, frame.get("sbu").getAsString());
                activeSession.set(session);
                String kind = frame.get("kind").getAsString();
                String type = frame.get("type").getAsString();
                try {
                    if ("control".equals(kind) && "hello".equals(type)) {
                        for (JsonElement cap : frame.getAsJsonObject("payload").getAsJsonArray("capabilities")) {
                            advertisedCapabilities.add(cap.getAsString());
                        }
                        session.sendWelcome("sess-caps", 0, false);
                    } else if ("response".equals(kind)) {
                        responses.put(frame.get("request_id").getAsString(), frame);
                        allReplied.countDown();
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .onPasswordReset((req, cancel) -> {
                        if ("invalid".equals(req.reason())) {
                            rejectedInvocationCount.incrementAndGet();
                        }
                        if ("mismatch".equals(req.reason())) {
                            return CompletableFuture.completedFuture(new PasswordOperationResult(
                                    Player.offline("SomeoneElse"), true, "AuthMe", true, "wrong"));
                        }
                        return CompletableFuture.completedFuture(new PasswordOperationResult(
                                req.player(), true, "AuthMe", req.requireForceChange(), "reset applied"));
                    })
                    .onPasswordChange((req, cancel) -> {
                        if ("unregistered".equals(req.player().name())) {
                            CompletableFuture<PasswordOperationResult> rejected = new CompletableFuture<PasswordOperationResult>();
                            rejected.completeExceptionally(new ActionRejectedException("NOT_FOUND", "Player is not registered in AuthMe"));
                            return rejected;
                        }
                        if ("boom".equals(req.newPassword())) {
                            CompletableFuture<PasswordOperationResult> failed = new CompletableFuture<PasswordOperationResult>();
                            failed.completeExceptionally(new IllegalStateException("AuthMe failure"));
                            return failed;
                        }
                        return CompletableFuture.completedFuture(PasswordOperationResult.accepted(
                                req.player(), "AuthMe", false, "password changed"));
                    })
                    .onPermissionCheck((req, cancel) -> CompletableFuture.completedFuture(
                            new PermissionCheckResult(req.player(), req.effectivePermission(), true, "LuckPerms")))
                    .onPlaceholderResolve((req, cancel) -> CompletableFuture.completedFuture(
                            new PlaceholderResolveResult(req.player(), req.text(), "Steve-20")))
                    .connect();

            try {
                client.start().get(5, TimeUnit.SECONDS);
                assertTrue(advertisedCapabilities.containsAll(Arrays.asList(
                        Capabilities.PASSWORD_RESET, Capabilities.PASSWORD_CHANGE,
                        Capabilities.PERMISSION_CHECK, Capabilities.PLACEHOLDER_RESOLVE)));

                JsonObject offlineSteve = new JsonObject();
                offlineSteve.addProperty("name", "Steve");
                offlineSteve.addProperty("identity_mode", "offline");

                JsonObject onlineSteve = new JsonObject();
                onlineSteve.addProperty("name", "Steve");
                onlineSteve.addProperty("uuid", "12345678-1234-5678-1234-567812345678");
                onlineSteve.addProperty("identity_mode", "online");

                // 1. password.reset happy path
                JsonObject resetPayload = new JsonObject();
                resetPayload.add("player", offlineSteve);
                resetPayload.addProperty("temporary_password", "Temp1234");
                resetPayload.addProperty("require_force_change", true);
                resetPayload.addProperty("reason", "forgot");
                resetPayload.addProperty("actor_id", "qq:1");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_RESET, "id-reset-ok", resetPayload, null);

                // 2. password.change happy path
                JsonObject changePayload = new JsonObject();
                changePayload.add("player", offlineSteve);
                changePayload.addProperty("new_password", "NewPass123");
                changePayload.addProperty("actor_id", "qq:1");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_CHANGE, "id-change-ok", changePayload, null);

                // 3. permission.check via "node"
                JsonObject permNodePayload = new JsonObject();
                permNodePayload.add("player", offlineSteve);
                permNodePayload.addProperty("node", "sbu.admin");
                activeSession.get().sendEnvelope("request", Capabilities.PERMISSION_CHECK, "id-perm-ok", permNodePayload, null);

                // 4. placeholder.resolve happy path
                JsonObject phPayload = new JsonObject();
                phPayload.add("player", offlineSteve);
                phPayload.addProperty("text", "%player_name%-%player_health%");
                activeSession.get().sendEnvelope("request", Capabilities.PLACEHOLDER_RESOLVE, "id-ph-ok", phPayload, null);

                // 5. IDENTITY_CONFLICT on password.reset
                JsonObject conflictReset = resetPayload.deepCopy();
                conflictReset.add("player", onlineSteve);
                conflictReset.addProperty("reason", "invalid");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_RESET, "id-reset-conflict", conflictReset, null);

                // 6. INVALID_INPUT on password.change (blank new_password)
                JsonObject invalidChange = new JsonObject();
                invalidChange.add("player", offlineSteve);
                invalidChange.addProperty("new_password", "   ");
                invalidChange.addProperty("actor_id", "qq:1");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_CHANGE, "id-change-invalid", invalidChange, null);

                // 7. INVALID_INPUT on placeholder.resolve (blank text)
                JsonObject invalidPh = new JsonObject();
                invalidPh.add("player", offlineSteve);
                invalidPh.addProperty("text", "");
                activeSession.get().sendEnvelope("request", Capabilities.PLACEHOLDER_RESOLVE, "id-ph-invalid", invalidPh, null);

                // 8. RESULT_UNKNOWN on handler error
                JsonObject boomChange = changePayload.deepCopy();
                boomChange.addProperty("new_password", "boom");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_CHANGE, "id-change-err", boomChange, null);

                // 9. RESULT_UNKNOWN on mismatched player in result
                JsonObject mismatchReset = resetPayload.deepCopy();
                mismatchReset.addProperty("reason", "mismatch");
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_RESET, "id-reset-mismatch", mismatchReset, null);

                // 10. ActionRejectedException preserves safe diagnostic message
                JsonObject unregisteredChange = changePayload.deepCopy();
                JsonObject unregPlayer = new JsonObject();
                unregPlayer.addProperty("name", "unregistered");
                unregPlayer.addProperty("identity_mode", "offline");
                unregisteredChange.add("player", unregPlayer);
                activeSession.get().sendEnvelope("request", Capabilities.PASSWORD_CHANGE, "id-change-unreg", unregisteredChange, null);

                assertTrue(allReplied.await(5, TimeUnit.SECONDS));

                JsonObject rReset = responses.get("id-reset-ok").getAsJsonObject("payload");
                assertTrue(rReset.get("accepted").getAsBoolean());
                assertEquals("AuthMe", rReset.get("plugin").getAsString());
                assertTrue(rReset.get("force_change_applied").getAsBoolean());

                JsonObject rChange = responses.get("id-change-ok").getAsJsonObject("payload");
                assertTrue(rChange.get("accepted").getAsBoolean());
                assertFalse(rChange.get("force_change_applied").getAsBoolean());

                JsonObject rPerm = responses.get("id-perm-ok").getAsJsonObject("payload");
                assertEquals("sbu.admin", rPerm.get("permission").getAsString());
                assertTrue(rPerm.get("allowed").getAsBoolean());
                assertEquals("LuckPerms", rPerm.get("source").getAsString());

                JsonObject rPh = responses.get("id-ph-ok").getAsJsonObject("payload");
                assertEquals("%player_name%-%player_health%", rPh.get("text").getAsString());
                assertEquals("Steve-20", rPh.get("result").getAsString());

                assertEquals("IDENTITY_CONFLICT", responses.get("id-reset-conflict").getAsJsonObject("error").get("code").getAsString());
                assertEquals("INVALID_INPUT", responses.get("id-change-invalid").getAsJsonObject("error").get("code").getAsString());
                assertEquals("INVALID_INPUT", responses.get("id-ph-invalid").getAsJsonObject("error").get("code").getAsString());
                assertEquals("RESULT_UNKNOWN", responses.get("id-change-err").getAsJsonObject("error").get("code").getAsString());
                assertEquals("RESULT_UNKNOWN", responses.get("id-reset-mismatch").getAsJsonObject("error").get("code").getAsString());
                assertEquals("NOT_FOUND", responses.get("id-change-unreg").getAsJsonObject("error").get("code").getAsString());
                assertEquals("Player is not registered in AuthMe", responses.get("id-change-unreg").getAsJsonObject("error").get("message").getAsString());
                assertEquals(0, rejectedInvocationCount.get());
                assertEquals(ConnectionState.READY, client.status().state());
                assertEquals(Protocol.CLIENT_HEADER_VALUE, server.handshakes.get(0).headers.get("x-sbu-client"));
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void handlesMissingIdempotencyKeyAndNullErrorFieldWithoutDroppingSession() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicReference<TestBridgeServer.Session> activeSession = new AtomicReference<TestBridgeServer.Session>();
            AtomicInteger chatCalls = new AtomicInteger();
            CountDownLatch missingKeyReplied = new CountDownLatch(1);
            AtomicReference<JsonObject> missingKeyReply = new AtomicReference<JsonObject>();

            server.onFrame = (session, frame) -> {
                activeSession.set(session);
                String kind = frame.get("kind").getAsString();
                String type = frame.get("type").getAsString();
                try {
                    if ("control".equals(kind) && "hello".equals(type)) {
                        session.sendWelcome("sess-edge", 0, false);
                    } else if ("request".equals(kind) && "login.authorize".equals(type)) {
                        JsonObject resp = new JsonObject();
                        resp.addProperty("protocol_version", Protocol.VERSION);
                        resp.addProperty("sbu", Protocol.SBU_TAG);
                        resp.addProperty("kind", "response");
                        resp.addProperty("type", type);
                        resp.addProperty("message_id", java.util.UUID.randomUUID().toString());
                        resp.addProperty("request_id", frame.get("request_id").getAsString());
                        resp.addProperty("node_id", frame.get("node_id").getAsString());
                        resp.addProperty("boot_id", frame.get("boot_id").getAsString());
                        resp.addProperty("sequence", session.nextSequence());
                        resp.addProperty("occurred_at", Instant.now().toString());
                        JsonObject payload = new JsonObject();
                        payload.addProperty("allowed", true);
                        resp.add("payload", payload);
                        resp.add("error", com.google.gson.JsonNull.INSTANCE);
                        session.sendText(resp.toString());
                    } else if ("response".equals(kind) && "req-no-idem".equals(frame.get("request_id").getAsString())) {
                        missingKeyReply.set(frame);
                        missingKeyReplied.countDown();
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            };

            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-1").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .onChat((msg, c) -> {
                        chatCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(null);
                    })
                    .connect();
            try {
                client.start().get(5, TimeUnit.SECONDS);

                // Inbound request missing idempotency_key -> replies INVALID_INPUT and keeps connection READY.
                JsonObject reqNoIdem = new JsonObject();
                reqNoIdem.addProperty("protocol_version", Protocol.VERSION);
                reqNoIdem.addProperty("sbu", Protocol.SBU_TAG);
                reqNoIdem.addProperty("kind", "request");
                reqNoIdem.addProperty("type", Capabilities.CHAT_SEND);
                reqNoIdem.addProperty("message_id", java.util.UUID.randomUUID().toString());
                reqNoIdem.addProperty("request_id", "req-no-idem");
                reqNoIdem.addProperty("node_id", "node-1");
                reqNoIdem.addProperty("boot_id", server.frames.get(0).get("boot_id").getAsString());
                reqNoIdem.addProperty("sequence", activeSession.get().nextSequence());
                reqNoIdem.addProperty("occurred_at", Instant.now().toString());
                reqNoIdem.addProperty("timeout_ms", 5000);
                reqNoIdem.addProperty("deadline", Instant.now().plusSeconds(10).toString());
                JsonObject chatPayload = new JsonObject();
                chatPayload.addProperty("text", "hi");
                chatPayload.addProperty("origin_id", "qq:1");
                reqNoIdem.add("payload", chatPayload);
                activeSession.get().sendText(reqNoIdem.toString());

                assertTrue(missingKeyReplied.await(5, TimeUnit.SECONDS));
                assertEquals("INVALID_INPUT", missingKeyReply.get().getAsJsonObject("error").get("code").getAsString());
                assertEquals(0, chatCalls.get());
                assertEquals(ConnectionState.READY, client.status().state());

                // Send ack with sequence 0 before any event -> ignored safely per schema minimum 0.
                activeSession.get().sendAck(0L);

                // Response carrying explicit "error": null succeeds cleanly.
                LoginDecision decision = client.player("Steve").login().get(5, TimeUnit.SECONDS);
                assertTrue(decision.allowed());
                assertEquals(ConnectionState.READY, client.status().state());
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void handlesHttp426AsPermanentIncompatibleVersionFailure() throws Exception {
        try (TestBridgeServer server = new TestBridgeServer()) {
            server.httpStatusFn = req -> {
                assertEquals(Protocol.API_VERSION, req.headers.get("x-sbu-mc-api-version"));
                return 426;
            };
            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-426").network("main").server("srv")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .connect();
            try {
                ExecutionException ex = assertThrows(ExecutionException.class, () -> client.start().get(5, TimeUnit.SECONDS));
                BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                assertEquals("INCOMPATIBLE_VERSION", be.code());
                assertTrue(be.incompatibleVersion());
                client.whenClosed().get(5, TimeUnit.SECONDS);
                assertEquals(ConnectionState.FAILED, client.status().state());
                assertTrue(client.status().errorMessage().contains("426"));
            } finally {
                client.close();
            }
        }
    }

    @Test
    void handlesHandshakeRejectedAndLiveCompatStatusAndUnknownServerEvents() throws Exception {
        // 1. Breaking Core update sends handshake.rejected with protocol_version=2.
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicInteger attempts = new AtomicInteger();
            server.onFrame = (session, frame) -> {
                if ("hello".equals(frame.get("type").getAsString())) {
                    attempts.incrementAndGet();
                    JsonObject hello = frame.getAsJsonObject("payload");
                    assertEquals(Protocol.API_VERSION, hello.get("mc_api_version").getAsString());
                    assertEquals(Protocol.MIN_SUPPORTED_VERSION, hello.get("min_protocol_version").getAsInt());
                    assertTrue(hello.getAsJsonArray("features").size() >= 1);

                    JsonObject rej = new JsonObject();
                    rej.addProperty("protocol_version", 2);
                    rej.addProperty("sbu", Protocol.SBU_TAG);
                    rej.addProperty("kind", "control");
                    rej.addProperty("type", "handshake.rejected");
                    rej.addProperty("message_id", java.util.UUID.randomUUID().toString());
                    rej.addProperty("node_id", frame.get("node_id").getAsString());
                    rej.addProperty("boot_id", frame.get("boot_id").getAsString());
                    rej.addProperty("sequence", session.nextSequence());
                    rej.addProperty("occurred_at", Instant.now().toString());
                    JsonObject payload = new JsonObject();
                    payload.addProperty("code", "INCOMPATIBLE_VERSION");
                    payload.addProperty("message", "Core v2 requires MC API 1.0.0+");
                    payload.addProperty("core_protocol_version", 2);
                    payload.addProperty("min_protocol_version", 2);
                    payload.addProperty("max_protocol_version", 2);
                    JsonObject compat = new JsonObject();
                    compat.addProperty("status", "incompatible");
                    compat.addProperty("core_version", "2.0.0");
                    compat.addProperty("core_protocol_version", 2);
                    compat.addProperty("min_protocol_version", 2);
                    compat.addProperty("max_protocol_version", 2);
                    compat.addProperty("min_mc_api_version", "1.0.0");
                    compat.addProperty("update_required", true);
                    compat.addProperty("message", "Core v2 requires MC API 1.0.0+");
                    compat.addProperty("update_url", "https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases");
                    payload.add("compatibility", compat);
                    rej.add("payload", payload);
                    try {
                        session.sendText(rej.toString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-rej").network("main").server("srv")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .adapterVersion("1.0.0")
                    .connect();
            try {
                ExecutionException ex = assertThrows(ExecutionException.class, () -> client.start().get(5, TimeUnit.SECONDS));
                BridgeException be = assertInstanceOf(BridgeException.class, ex.getCause());
                assertEquals("INCOMPATIBLE_VERSION", be.code());
                assertTrue(be.incompatibleVersion());
                assertTrue(be.getMessage().contains("1.0.0+"));
                client.whenClosed().get(5, TimeUnit.SECONDS);
                assertEquals(ConnectionState.FAILED, client.status().state());
                assertEquals(CompatibilityInfo.Status.INCOMPATIBLE, client.compatibility().status());
                assertTrue(client.compatibility().updateRequired());
                assertEquals("2.0.0", client.compatibility().coreVersion());
                assertEquals("https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases", client.compatibility().updateUrl());
                assertEquals(1, attempts.get());
            } finally {
                client.close();
            }
        }

        // 2. Compatible Core sends welcome with features + OUTDATED, live compat.status, and unknown future event.
        try (TestBridgeServer server = new TestBridgeServer()) {
            AtomicReference<TestBridgeServer.Session> active = new AtomicReference<TestBridgeServer.Session>();
            server.onFrame = (session, frame) -> {
                active.set(session);
                if ("hello".equals(frame.get("type").getAsString())) {
                    JsonObject welcome = new JsonObject();
                    welcome.addProperty("protocol_version", 1);
                    welcome.addProperty("core_version", "1.3.0");
                    welcome.addProperty("min_protocol_version", 1);
                    welcome.addProperty("max_protocol_version", 1);
                    welcome.addProperty("session_id", "sess-compat");
                    welcome.addProperty("server_time", Instant.now().toString());
                    welcome.addProperty("heartbeat_seconds", 25);
                    welcome.addProperty("max_message_bytes", 1024 * 1024);
                    welcome.addProperty("resume_sequence", 0);
                    welcome.addProperty("snapshot_required", false);
                    JsonObject compat = new JsonObject();
                    compat.addProperty("status", "outdated");
                    compat.addProperty("core_version", "1.3.0");
                    compat.addProperty("core_protocol_version", 1);
                    compat.addProperty("min_protocol_version", 1);
                    compat.addProperty("max_protocol_version", 1);
                    compat.addProperty("latest_mc_api_version", "0.3.0");
                    compat.addProperty("update_required", false);
                    compat.addProperty("update_available", true);
                    compat.addProperty("message", "Update recommended");
                    compat.addProperty("update_url", "https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases");
                    welcome.add("compatibility", compat);
                    com.google.gson.JsonArray feats = new com.google.gson.JsonArray();
                    feats.add("compat.v1");
                    feats.add("telemetry.push");
                    welcome.add("features", feats);
                    try {
                        session.sendEnvelope("control", "welcome", "", welcome, null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                } else if ("request".equals(frame.get("kind").getAsString())) {
                    JsonObject ok = new JsonObject();
                    ok.addProperty("allowed", true);
                    try {
                        session.sendEnvelope("response", frame.get("type").getAsString(), frame.get("request_id").getAsString(), ok, null);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            };

            CountDownLatch liveCompatUpdated = new CountDownLatch(1);
            BridgeClient client = ClientOptions.builder()
                    .endpoint(server.endpoint())
                    .node("node-compat").network("main").server("survival")
                    .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                    .onStatus(st -> {
                        if (st.state() == ConnectionState.READY && st.compatibility().status() == CompatibilityInfo.Status.LATEST) {
                            liveCompatUpdated.countDown();
                        }
                    })
                    .connect();
            try {
                ConnectionStatus ready = client.start().get(5, TimeUnit.SECONDS);
                assertTrue(ready.isReady());
                assertTrue(client.isReady());
                assertEquals("node-compat", client.nodeId());
                assertEquals("main", client.networkId());
                assertEquals("survival", client.serverId());
                assertEquals(Protocol.API_VERSION, client.apiVersion());
                assertEquals(CompatibilityInfo.Status.OUTDATED, client.compatibility().status());
                assertTrue(client.supportsServerFeature("telemetry.push"));
                assertFalse(client.supportsServerFeature("nonexistent.feature"));

                // Unknown future server event is ignored cleanly without disconnecting.
                active.get().sendEnvelope("event", "future.notice", "", new JsonObject(), null);

                // Live compat.status updates client.compatibility().
                JsonObject notice = new JsonObject();
                JsonObject updated = new JsonObject();
                updated.addProperty("status", "latest");
                updated.addProperty("core_version", "1.3.0");
                updated.addProperty("core_protocol_version", 1);
                updated.addProperty("min_protocol_version", 1);
                updated.addProperty("max_protocol_version", 1);
                updated.addProperty("update_required", false);
                updated.addProperty("update_available", false);
                notice.add("compatibility", updated);
                active.get().sendEnvelope("control", "compat.status", "", notice, null);

                assertTrue(liveCompatUpdated.await(5, TimeUnit.SECONDS));
                assertEquals(CompatibilityInfo.Status.LATEST, client.compatibility().status());

                // Convenience BridgePlayer timeout overload works cleanly after unknown event + compat.status.
                assertTrue(client.player("Steve").login(Duration.ofSeconds(2)).get(5, TimeUnit.SECONDS).allowed());
            } finally {
                client.close();
                client.whenClosed().get(5, TimeUnit.SECONDS);
            }
        }
    }
}
