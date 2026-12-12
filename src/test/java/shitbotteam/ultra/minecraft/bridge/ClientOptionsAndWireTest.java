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

        JsonElement env = Wire.envelope(
                ClientOptions.builder()
                        .endpoint("ws://127.0.0.1:17880/bridge/v1")
                        .node("n1").network("net").server("srv")
                        .identityMode(IdentityMode.OFFLINE).token(TOKEN).build(),
                "boot-1", 7L, "control", "hello", "", new JsonObject());
        assertEquals(7L, Wire.integer(env.getAsJsonObject(), "sequence", 1, Protocol.MAX_SEQUENCE));

        JsonObject huge = new JsonObject();
        char[] pad = new char[Protocol.MAX_MESSAGE_BYTES];
        Arrays.fill(pad, 'x');
        huge.addProperty("blob", new String(pad));
        assertNull(ManagedBridgeClient.encodeFrame(huge));
    }
}
