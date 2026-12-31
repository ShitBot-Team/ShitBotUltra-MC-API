package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import shitbotteam.ultra.minecraft.api.*;

import static org.junit.jupiter.api.Assertions.*;

final class ClientOptionsAndWireTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @Test
    void clientOptionsEnforcesEndpointTransportAndHandlerRules() {
        ClientOptions loopback = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("node-1")
                .network("main")
                .server("survival")
                .identityMode(IdentityMode.OFFLINE)
                .token(TOKEN)
                .requestTimeout(Duration.ofSeconds(5))
                .onChat((msg, cancel) -> CompletableFuture.completedFuture(null))
                .build();
        assertEquals("node-1", loopback.nodeId);
        assertEquals("node-1", loopback.nodeId());
        assertEquals("main", loopback.networkId());
        assertEquals("survival", loopback.serverId());
        assertEquals("unknown", loopback.adapterVersion());
        assertEquals(Protocol.API_VERSION, loopback.mcApiVersion());
        assertEquals(IdentityMode.OFFLINE, loopback.identityMode());
        assertTrue(loopback.capabilities().contains(Capabilities.CHAT_SEND));
        assertEquals(Duration.ofSeconds(5), loopback.requestTimeout);
        assertTrue(loopback.actions.containsKey(Capabilities.CHAT_SEND));

        ClientOptions tls = ClientOptions.builder(
                        URI.create("wss://core.example.com/bridge/v1"), "node-2", "main", "lobby", IdentityMode.ONLINE)
                .token(TOKEN)
                .build();
        assertEquals("wss", tls.endpoint.getScheme());

        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().endpoint("ws://core.example.com/bridge/v1"));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().endpoint("wss://core.example.com/wrong"));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().endpoint("wss://user:pass@core.example.com/bridge/v1"));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().endpoint("ws://127.0.0.1:17880/bridge/v1?x=1"));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().requestTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().requestTimeout(Duration.ofSeconds(31)));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder().action("unsupported.cap", r -> null));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder()
                .onChat((m, c) -> CompletableFuture.completedFuture(null))
                .onChat((m, c) -> CompletableFuture.completedFuture(null)));

        ClientOptions fullHandlers = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("node-1").network("main").server("survival")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .onPasswordReset((req, c) -> CompletableFuture.completedFuture(
                        new PasswordOperationResult(req.player(), true, "AuthMe", req.requireForceChange(), "ok")))
                .onPasswordChange((req, c) -> CompletableFuture.completedFuture(
                        new PasswordOperationResult(req.player(), true, "AuthMe", false, "ok")))
                .onPermissionCheck((req, c) -> CompletableFuture.completedFuture(
                        new PermissionCheckResult(req.player(), req.effectivePermission(), true, "LuckPerms")))
                .onPlaceholderResolve((req, c) -> CompletableFuture.completedFuture(
                        new PlaceholderResolveResult(req.player(), req.text(), "Steve")))
                .build();
        assertTrue(fullHandlers.actions.containsKey(Capabilities.PASSWORD_RESET));
        assertTrue(fullHandlers.actions.containsKey(Capabilities.PASSWORD_CHANGE));
        assertTrue(fullHandlers.actions.containsKey(Capabilities.PERMISSION_CHECK));
        assertTrue(fullHandlers.actions.containsKey(Capabilities.PLACEHOLDER_RESOLVE));

        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder()
                .onPasswordReset((r, c) -> CompletableFuture.completedFuture(null))
                .onPasswordReset((r, c) -> CompletableFuture.completedFuture(null)));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder()
                .onPasswordChange((r, c) -> CompletableFuture.completedFuture(null))
                .onPasswordChange((r, c) -> CompletableFuture.completedFuture(null)));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder()
                .onPermissionCheck((r, c) -> CompletableFuture.completedFuture(null))
                .onPermissionCheck((r, c) -> CompletableFuture.completedFuture(null)));
        assertThrows(IllegalArgumentException.class, () -> ClientOptions.builder()
                .onPlaceholderResolve((r, c) -> CompletableFuture.completedFuture(null))
                .onPlaceholderResolve((r, c) -> CompletableFuture.completedFuture(null)));
    }

    @Test
    void wireRejectsDuplicateKeysStrictTokensAndDeepNesting() {
        BridgeException dup = assertThrows(BridgeException.class, () -> Wire.parse("{\"a\":1,\"a\":2}", 1024));
        assertEquals("INVALID_RESPONSE", dup.code());

        assertThrows(BridgeException.class, () -> Wire.parse("{unquoted:1}", 1024));
        assertThrows(BridgeException.class, () -> Wire.parse("{\"a\":1} trailing", 1024));

        StringBuilder nested = new StringBuilder();
        for (int i = 0; i < 66; i++) nested.append('[');
        nested.append('1');
        for (int i = 0; i < 66; i++) nested.append(']');
        assertThrows(BridgeException.class, () -> Wire.parse(nested.toString(), 4096));

        JsonObject nullable = Wire.object(Wire.parse("{\"name\":\"Steve\",\"opt\":null}", 1024));
        assertEquals("", Wire.optionalString(nullable, "opt"));
        assertEquals("", Wire.optionalString(nullable, "missing"));

        JsonObject timestamps = Wire.object(Wire.parse(
                "{\"z\":\"2026-12-19T08:00:00Z\",\"plus8\":\"2026-12-19T16:00:00+08:00\",\"bad\":\"not-a-time\"}", 1024));
        assertEquals(Wire.instant(timestamps, "z"), Wire.instant(timestamps, "plus8"));
        assertThrows(BridgeException.class, () -> Wire.instant(timestamps, "bad"));
    }

    @Test
    void payloadsRoundTripAndValidateConstraints() {
        Player p = Player.online("Alex", UUID.fromString("12345678-1234-5678-1234-567812345678"));
        InventorySnapshot inv = InventorySnapshot.capture(p, JsonData.of("{\"items\":[{\"slot\":0}]}"));
        InventorySnapshot decodedInv = Payloads.inventory(Payloads.inventory(inv));
        assertEquals(p, decodedInv.player());
        assertEquals(inv.capturedAt(), decodedInv.capturedAt());

        ServerPerformance perf = ServerPerformance.builder()
                .measuredAt(Instant.parse("2026-12-06T00:00:00Z"))
                .tps(null)
                .tps5Minutes(19.5)
                .cpuPercent(18.25)
                .usedMemoryBytes(512L * 1024 * 1024)
                .maxMemoryBytes(2048L * 1024 * 1024)
                .systemUsedMemoryBytes(4096L * 1024 * 1024)
                .systemTotalMemoryBytes(16384L * 1024 * 1024)
                .onlinePlayers(4)
                .maxPlayers(20)
                .build();
        ServerPerformance decodedPerf = Payloads.performance(Payloads.performance(perf));
        assertNull(decodedPerf.tps());
        assertEquals(19.5, decodedPerf.tps5Minutes());
        assertEquals(18.25, decodedPerf.cpuPercent());
        assertEquals(4096L * 1024 * 1024, decodedPerf.systemUsedMemoryBytes());
        assertEquals(16384L * 1024 * 1024, decodedPerf.systemTotalMemoryBytes());
        assertEquals(4, decodedPerf.onlinePlayers());

        assertThrows(BridgeException.class, () -> Payloads.performance(JsonData.of(
                "{\"measured_at\":\"2026-12-06T00:00:00Z\",\"tps\":20.0,\"online_players\":1,\"max_players\":10,\"cpu_percent\":-1}")));
        assertThrows(BridgeException.class, () -> Payloads.performance(JsonData.of(
                "{\"measured_at\":\"2026-12-06T00:00:00Z\",\"tps\":20.0,\"online_players\":1,\"max_players\":10,\"system_used_memory_bytes\":-5}")));

        LoginDecision pending = Payloads.login(JsonData.of("{\"allowed\":false,\"reason\":\"bind\",\"code\":\"12345678\",\"expires_at\":\"2026-12-06T01:00:00Z\"}"));
        assertFalse(pending.allowed());
        assertEquals("12345678", pending.code());

        LoginDecision okWithNullExpires = Payloads.login(JsonData.of("{\"allowed\":true,\"reason\":null,\"expires_at\":null}"));
        assertTrue(okWithNullExpires.allowed());
        assertEquals("", okWithNullExpires.reason());
        assertNull(okWithNullExpires.expiresAt());

        assertThrows(BridgeException.class, () -> Payloads.login(JsonData.of("{\"allowed\":true,\"code\":\"12345678\",\"expires_at\":\"2026-12-06T01:00:00Z\"}")));
        assertThrows(IllegalArgumentException.class, () -> Payloads.players(Arrays.asList(Player.offline("Dup"), Player.offline("Dup"))));

        List<Player> tooMany = new ArrayList<Player>(10001);
        for (int i = 0; i < 10001; i++) tooMany.add(Player.offline("p" + i));
        assertThrows(IllegalArgumentException.class, () -> Payloads.players(tooMany));

        JsonObject env = Wire.envelope(
                ClientOptions.builder()
                        .endpoint("ws://127.0.0.1:17880/bridge/v1")
                        .node("n1").network("net").server("srv")
                        .identityMode(IdentityMode.OFFLINE).token(TOKEN).build(),
                "boot-1", 7L, "control", "hello", "", new JsonObject());
        assertEquals(7L, Wire.integer(env, "sequence", 1, Protocol.MAX_SEQUENCE));
        assertEquals(Protocol.SBU_TAG, Wire.string(env, "sbu"));
        assertEquals(Protocol.SBU_TAG, Wire.decodeEnvelope(env.toString(), "n1", "boot-1").get("sbu").getAsString());

        JsonObject missingSbu = env.deepCopy();
        missingSbu.remove("sbu");
        assertThrows(BridgeException.class, () -> Wire.decodeEnvelope(missingSbu.toString(), "n1", "boot-1"));

        for (String badSbu : new String[]{"", "bad", "sbu-", "sbu/", "sbu_bad", "sbu\n", " sbu"}) {
            JsonObject bad = env.deepCopy();
            bad.addProperty("sbu", badSbu);
            BridgeException err = assertThrows(BridgeException.class, () -> Wire.decodeEnvelope(bad.toString(), "n1", "boot-1"));
            assertEquals("INVALID_RESPONSE", err.code());
        }

        JsonObject huge = new JsonObject();
        char[] pad = new char[Protocol.MAX_MESSAGE_BYTES];
        Arrays.fill(pad, 'x');
        huge.addProperty("blob", new String(pad));
        assertNull(ManagedBridgeClient.encodeFrame(huge));
    }

    @Test
    void passwordPermissionAndPlaceholderPayloadsRoundTripAndRejectInvalidShapes() {
        Player p = Player.online("Alex", UUID.fromString("12345678-1234-5678-1234-567812345678"));

        PasswordResetRequest resetReq = new PasswordResetRequest(p, "Temp1234", true, "forgot", "qq:1");
        PasswordResetRequest decodedReset = Payloads.passwordResetRequest(Payloads.passwordResetRequest(resetReq));
        assertEquals(resetReq, decodedReset);
        assertEquals("Temp1234", decodedReset.temporaryPassword());
        assertTrue(decodedReset.requireForceChange());

        PasswordResetRequest minimalReset = Payloads.passwordResetRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"uuid\":\"12345678-1234-5678-1234-567812345678\",\"identity_mode\":\"online\"},\"temporary_password\":\"Temp1234\",\"actor_id\":\"system\"}"));
        assertFalse(minimalReset.requireForceChange());
        assertEquals("", minimalReset.reason());

        assertThrows(BridgeException.class, () -> Payloads.passwordResetRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"actor_id\":\"system\"}")));
        assertThrows(IllegalArgumentException.class, () -> Payloads.passwordResetRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"temporary_password\":\"   \",\"actor_id\":\"system\"}")));
        assertThrows(BridgeException.class, () -> Payloads.passwordResetRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"temporary_password\":\"Temp1234\",\"require_force_change\":\"yes\",\"actor_id\":\"system\"}")));

        PasswordChangeRequest changeReq = new PasswordChangeRequest(p, "NewPass123", "qq:1");
        assertEquals(changeReq, Payloads.passwordChangeRequest(Payloads.passwordChangeRequest(changeReq)));
        assertThrows(IllegalArgumentException.class, () -> Payloads.passwordChangeRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"new_password\":\"\",\"actor_id\":\"qq:1\"}")));

        PasswordOperationResult opRes = new PasswordOperationResult(p, true, "AuthMe", true, "ok");
        assertEquals(opRes, Payloads.passwordOperationResult(Payloads.passwordOperationResult(opRes)));
        PasswordOperationResult minOp = Payloads.passwordOperationResult(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"accepted\":false}"));
        assertFalse(minOp.accepted());
        assertEquals("", minOp.plugin());
        assertFalse(minOp.forceChangeApplied());
        assertThrows(BridgeException.class, () -> Payloads.passwordOperationResult(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"}}")));

        PermissionCheckRequest permByPerm = new PermissionCheckRequest(p, "sbu.admin", "");
        assertEquals(permByPerm, Payloads.permissionCheckRequest(Payloads.permissionCheckRequest(permByPerm)));
        PermissionCheckRequest permByNode = new PermissionCheckRequest(p, "", "sbu.vip");
        assertEquals(permByNode, Payloads.permissionCheckRequest(Payloads.permissionCheckRequest(permByNode)));
        assertThrows(IllegalArgumentException.class, () -> Payloads.permissionCheckRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"}}")));
        assertThrows(IllegalArgumentException.class, () -> Payloads.permissionCheckRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"permission\":\"a.b\",\"node\":\"c.d\"}")));
        assertThrows(BridgeException.class, () -> Payloads.permissionCheckRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"permission\":\"\",\"node\":\"sbu.vip\"}")));

        PermissionCheckResult permRes = new PermissionCheckResult(p, "sbu.admin", true, "LuckPerms");
        assertEquals(permRes, Payloads.permissionCheckResult(Payloads.permissionCheckResult(permRes)));
        assertThrows(BridgeException.class, () -> Payloads.permissionCheckResult(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"permission\":\"sbu.admin\"}")));

        PlaceholderResolveRequest phReq = new PlaceholderResolveRequest(p, "%player_name%");
        assertEquals(phReq, Payloads.placeholderResolveRequest(Payloads.placeholderResolveRequest(phReq)));
        assertThrows(IllegalArgumentException.class, () -> Payloads.placeholderResolveRequest(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"text\":\"   \"}")));

        PlaceholderResolveResult phRes = new PlaceholderResolveResult(p, "%player_name%", "Alex");
        assertEquals(phRes, Payloads.placeholderResolveResult(Payloads.placeholderResolveResult(phRes)));
        PlaceholderResolveResult emptyPhRes = Payloads.placeholderResolveResult(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"result\":\"\"}"));
        assertEquals("", emptyPhRes.text());
        assertEquals("", emptyPhRes.result());
        assertThrows(BridgeException.class, () -> Payloads.placeholderResolveResult(JsonData.of(
                "{\"player\":{\"name\":\"Alex\",\"identity_mode\":\"offline\"},\"text\":\"%player_name%\"}")));
    }

    @Test
    void protocolNegotiatorBuildsVersionedHelloAndParsesCompatEnvelopes() {
        ClientOptions opts = ClientOptions.builder()
                .endpoint("ws://127.0.0.1:17880/bridge/v1")
                .node("n1").network("main").server("srv")
                .identityMode(IdentityMode.OFFLINE).token(TOKEN)
                .adapterVersion("1.2.3").platform("paper").minecraftVersion("1.21.4")
                .onChat((m, c) -> CompletableFuture.completedFuture(null))
                .build();

        JsonObject hello = ProtocolNegotiator.buildHello(opts, "boot-1");
        assertEquals(Protocol.API_VERSION, hello.get("mc_api_version").getAsString());
        assertEquals("1.2.3", hello.get("adapter_version").getAsString());
        assertEquals(Protocol.MIN_SUPPORTED_VERSION, hello.get("min_protocol_version").getAsInt());
        assertEquals(Protocol.MAX_SUPPORTED_VERSION, hello.get("max_protocol_version").getAsInt());
        assertTrue(hello.getAsJsonArray("protocol_versions").size() >= 1);
        assertTrue(hello.getAsJsonArray("features").size() >= 1);

        // Legacy welcome (without compatibility fields) stays compatible.
        JsonObject legacyWelcome = new JsonObject();
        legacyWelcome.addProperty("protocol_version", 1);
        legacyWelcome.addProperty("session_id", "sess-legacy");
        legacyWelcome.addProperty("server_time", Instant.now().toString());
        legacyWelcome.addProperty("heartbeat_seconds", 20);
        legacyWelcome.addProperty("max_message_bytes", Protocol.MAX_MESSAGE_BYTES);
        legacyWelcome.addProperty("resume_sequence", 0);
        legacyWelcome.addProperty("snapshot_required", false);
        ProtocolNegotiator.NegotiatedWelcome parsedLegacy = ProtocolNegotiator.parseWelcome(1, legacyWelcome, opts);
        assertEquals(CompatibilityInfo.Status.COMPATIBLE, parsedLegacy.compatibility.status());
        assertEquals(Protocol.MAX_MESSAGE_BYTES, parsedLegacy.maxMessageBytes);

        // Newer additive welcome with flexible heartbeat, larger server limit, and outdated notice.
        JsonObject modernWelcome = legacyWelcome.deepCopy();
        modernWelcome.addProperty("heartbeat_seconds", 30);
        modernWelcome.addProperty("max_message_bytes", 8 * 1024 * 1024);
        modernWelcome.addProperty("future_optional_field", "ignored");
        JsonObject compat = new JsonObject();
        compat.addProperty("status", "outdated");
        compat.addProperty("core_version", "1.5.0");
        compat.addProperty("core_protocol_version", 1);
        compat.addProperty("min_protocol_version", 1);
        compat.addProperty("max_protocol_version", 2);
        compat.addProperty("latest_mc_api_version", "0.3.0");
        compat.addProperty("update_required", false);
        compat.addProperty("update_available", true);
        compat.addProperty("message", "Update available");
        compat.addProperty("update_url", "https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases");
        modernWelcome.add("compatibility", compat);
        ProtocolNegotiator.NegotiatedWelcome parsedModern = ProtocolNegotiator.parseWelcome(1, modernWelcome, opts);
        assertEquals(30, parsedModern.heartbeatSeconds);
        assertEquals(Protocol.MAX_MESSAGE_BYTES, parsedModern.maxMessageBytes);
        assertEquals(CompatibilityInfo.Status.OUTDATED, parsedModern.compatibility.status());
        assertTrue(parsedModern.compatibility.updateAvailable());
        assertEquals("0.3.0", parsedModern.compatibility.latestMcApiVersion());

        // handshake.rejected envelope with future protocol_version = 2 parses cleanly.
        JsonObject rejFrame = new JsonObject();
        rejFrame.addProperty("protocol_version", 2);
        JsonObject rejPayload = new JsonObject();
        rejPayload.addProperty("code", "INCOMPATIBLE_VERSION");
        rejPayload.addProperty("message", "Core requires v2");
        rejPayload.addProperty("core_protocol_version", 2);
        rejPayload.addProperty("min_protocol_version", 2);
        rejPayload.addProperty("max_protocol_version", 2);
        JsonObject rejCompat = new JsonObject();
        rejCompat.addProperty("status", "incompatible");
        rejCompat.addProperty("core_version", "2.0.0");
        rejCompat.addProperty("core_protocol_version", 2);
        rejCompat.addProperty("min_protocol_version", 2);
        rejCompat.addProperty("max_protocol_version", 2);
        rejCompat.addProperty("min_mc_api_version", "1.0.0");
        rejCompat.addProperty("update_required", true);
        rejCompat.addProperty("update_url", "http://insecure.example.com");
        rejPayload.add("compatibility", rejCompat);
        rejFrame.add("payload", rejPayload);
        ProtocolNegotiator.RejectedHandshake rejected = ProtocolNegotiator.parseHandshakeRejected(rejFrame, "1.2.3");
        assertEquals("INCOMPATIBLE_VERSION", rejected.code);
        assertEquals(CompatibilityInfo.Status.INCOMPATIBLE, rejected.compatibility.status());
        assertTrue(rejected.compatibility.updateRequired());
        assertEquals("", rejected.compatibility.updateUrl());
    }
}
