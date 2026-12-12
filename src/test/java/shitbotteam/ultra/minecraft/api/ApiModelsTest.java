package shitbotteam.ultra.minecraft.api;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class ApiModelsTest {
    @Test
    void protocolTextAndIdentifiersValidateUnicodeAndBounds() {
        assertEquals("node-1.main", Protocol.localId("node-1.main", "node"));
        assertEquals("ok\uD83D\uDE00", Protocol.text("ok\uD83D\uDE00", "text", 16));

        assertThrows(IllegalArgumentException.class, () -> Protocol.text("\uD83D", "bad", 16));
        assertThrows(IllegalArgumentException.class, () -> Protocol.text("\uDE00", "bad", 16));
        assertThrows(IllegalArgumentException.class, () -> Protocol.text("\uD83D\uDE00", "limit", 3));
        assertThrows(IllegalArgumentException.class, () -> Protocol.id(" leading", "id"));
        assertThrows(IllegalArgumentException.class, () -> Protocol.id("bad\nid", "id"));
        assertThrows(IllegalArgumentException.class, () -> Protocol.localId(".dot", "id"));
    }

    @Test
    void playerIdentityValidatesUuidAndCodePointLength() {
        Player offline = Player.offline("Steve");
        assertEquals("", offline.uuid());
        assertEquals(IdentityMode.OFFLINE, offline.identityMode());

        UUID uuid = UUID.fromString("12345678-1234-5678-1234-567812345678");
        Player online = Player.online("Alex", uuid);
        assertEquals(online, new Player("Alex", uuid.toString().toUpperCase(), IdentityMode.ONLINE));

        StringBuilder sixtyFour = new StringBuilder();
        for (int i = 0; i < 64; i++) sixtyFour.append('a');
        assertEquals(64, Player.offline(sixtyFour.toString()).name().length());
        assertThrows(IllegalArgumentException.class, () -> Player.offline(sixtyFour + "b"));

        assertThrows(IllegalArgumentException.class, () -> new Player("Alex", "", IdentityMode.ONLINE));
        assertThrows(IllegalArgumentException.class, () -> new Player("Alex", "", IdentityMode.FORWARDED));
        assertThrows(IllegalArgumentException.class, () -> new Player("Alex", "not-a-uuid", IdentityMode.OFFLINE));
    }

    @Test
    void identityModeAndModelsValidateInputs() {
        assertEquals(IdentityMode.FORWARDED, IdentityMode.fromWire("forwarded"));
        assertThrows(IllegalArgumentException.class, () -> IdentityMode.fromWire("unknown"));

        JsonData redacted = JsonData.of("{\"secret\":\"hidden\"}");
        assertEquals("JsonData[redacted]", redacted.toString());
        assertEquals("{}", JsonData.emptyObject().source());
        assertEquals("null", JsonData.nullValue().source());
        assertThrows(IllegalArgumentException.class, () -> JsonData.of("   "));

        ChatMessage chat = new ChatMessage(Player.offline("Steve"), "hello");
        assertEquals("", chat.originId());

        assertThrows(IllegalArgumentException.class, () -> new GameBroadcast("hi", ""));
        assertThrows(IllegalArgumentException.class, () -> new GameCommand("say hi\nrm", "discord:1"));
        assertThrows(IllegalArgumentException.class, () -> new GameCommand("say hi", ""));

        ActionRejectedException rejected = new ActionRejectedException("NOT_FOUND");
        assertEquals("NOT_FOUND", rejected.code());
        assertThrows(IllegalArgumentException.class, () -> new ActionRejectedException("RESULT_UNKNOWN"));

        BridgeException ex = new BridgeException("RESULT_UNKNOWN", "timed out");
        assertTrue(ex.resultUnknown());
    }

    @Test
    void serverPerformanceAndExpiringValueEnforceContracts() {
        ServerPerformance perf = ServerPerformance.builder()
                .measuredAt(Instant.EPOCH)
                .tps(null)
                .tps5Minutes(19.9)
                .cpuPercent(32.5)
                .systemUsedMemoryBytes(4L * 1024 * 1024 * 1024)
                .systemTotalMemoryBytes(16L * 1024 * 1024 * 1024)
                .onlinePlayers(3)
                .maxPlayers(20)
                .build();
        assertNull(perf.tps());
        assertEquals(19.9, perf.tps5Minutes());
        assertEquals(32.5, perf.cpuPercent());
        assertEquals(4L * 1024 * 1024 * 1024, perf.systemUsedMemoryBytes());
        assertEquals(16L * 1024 * 1024 * 1024, perf.systemTotalMemoryBytes());

        ServerPerformance legacy = new ServerPerformance(
                Instant.EPOCH, 20.0, null, null, null, 1, 10, 128L, 256L);
        assertNull(legacy.cpuPercent());
        assertEquals(0L, legacy.systemUsedMemoryBytes());
        assertEquals(0L, legacy.systemTotalMemoryBytes());

        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().tps(Double.NaN).build());
        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().cpuPercent(-0.1).build());
        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().cpuPercent(Double.POSITIVE_INFINITY).build());
        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().onlinePlayers(-1).build());
        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().systemUsedMemoryBytes(-1).build());
        assertThrows(IllegalArgumentException.class, () -> ServerPerformance.builder().systemTotalMemoryBytes(-1).build());

        ExpiringValue<String> cache = new ExpiringValue<String>();
        assertFalse(cache.get().isPresent());
        cache.update("cached", Duration.ofSeconds(10));
        assertEquals("cached", cache.get().orElse(null));
        cache.invalidate();
        assertFalse(cache.get().isPresent());
        assertThrows(IllegalArgumentException.class, () -> cache.update("x", Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> cache.update("x", Duration.ofMinutes(6)));
    }
}
