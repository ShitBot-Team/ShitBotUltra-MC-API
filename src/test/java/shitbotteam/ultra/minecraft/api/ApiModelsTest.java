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

        assertEquals("sbu-bridge-v1", Protocol.SBU_TAG);
        assertEquals("sbu-mc-api", Protocol.CLIENT_HEADER_VALUE);
        StringBuilder maxSuffix = new StringBuilder();
        for (int i = 0; i < 32; i++) maxSuffix.append('a');
        for (String valid : new String[]{"sbu", "sbu-bridge-v1", "sbu-mc-api", "sbu-test", "sbu/1.0_a-b.c", "sbu-" + maxSuffix}) {
            assertTrue(Protocol.isValidSbuTag(valid), "Expected valid sbu tag: " + valid);
        }
        for (String invalid : new String[]{null, "", "sb", "sbu-", "sbu/", "sbu_test", " sbu", "sbu ", "sbu\n", "sbu\0",
                "sbu-" + maxSuffix + "a", "sbu-bad space", "sbu@1", "other-sbu"}) {
            assertFalse(Protocol.isValidSbuTag(invalid), "Expected invalid sbu tag: " + invalid);
        }

        assertTrue(Capabilities.ALL.contains(Capabilities.PASSWORD_RESET));
        assertTrue(Capabilities.ALL.contains(Capabilities.PASSWORD_CHANGE));
        assertTrue(Capabilities.ALL.contains(Capabilities.PERMISSION_CHECK));
        assertTrue(Capabilities.ALL.contains(Capabilities.PLACEHOLDER_RESOLVE));
        assertEquals(9, Capabilities.ALL.size());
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
        assertEquals("", rejected.reason());
        ActionRejectedException detailed = new ActionRejectedException("NOT_FOUND", "Player is not registered");
        assertEquals("Player is not registered", detailed.reason());
        assertEquals("Player is not registered", detailed.getMessage());
        assertThrows(IllegalArgumentException.class, () -> new ActionRejectedException("NOT_FOUND", "   "));
        assertThrows(IllegalArgumentException.class, () -> new ActionRejectedException("NOT_FOUND", "bad\nline"));
        assertThrows(IllegalArgumentException.class, () -> new ActionRejectedException("RESULT_UNKNOWN"));

        BridgeException ex = new BridgeException("RESULT_UNKNOWN", "timed out");
        assertTrue(ex.resultUnknown());
        assertFalse(ex.incompatibleVersion());
        BridgeException incompat = new BridgeException("INCOMPATIBLE_VERSION", "please update");
        assertTrue(incompat.incompatibleVersion());
        assertTrue(new BridgeException("UPDATE_REQUIRED", "please update").incompatibleVersion());
    }

    @Test
    void versionCompatibilityAndStatusHelpersEnforceContracts() {
        assertNotNull(Protocol.API_VERSION);
        assertFalse(Protocol.API_VERSION.trim().isEmpty());
        assertFalse(Protocol.API_VERSION.contains("${"));
        assertTrue(Protocol.isSupportedProtocolVersion(Protocol.VERSION));
        assertFalse(Protocol.isSupportedProtocolVersion(0));
        assertFalse(Protocol.isSupportedProtocolVersion(999));
        assertTrue(Protocol.FEATURES.contains("compat.v1"));
        assertTrue(Protocol.FEATURES.contains("telemetry.push"));

        assertEquals("https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases",
                Protocol.safeHttpsUrl("https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases"));
        assertEquals("", Protocol.safeHttpsUrl("http://example.com/releases"));
        assertEquals("", Protocol.safeHttpsUrl("javascript:alert(1)"));
        assertEquals("", Protocol.safeHttpsUrl("https://user:pass@example.com/releases"));

        assertEquals(CompatibilityInfo.Status.UNKNOWN, CompatibilityInfo.Status.fromWire("future_status"));
        assertEquals(CompatibilityInfo.Status.OUTDATED, CompatibilityInfo.Status.fromWire("outdated"));

        CompatibilityInfo unknown = CompatibilityInfo.unknown(Protocol.API_VERSION);
        assertTrue(unknown.isCompatible());
        assertFalse(unknown.needsUpdate());
        assertEquals(CompatibilityInfo.Status.UNKNOWN, unknown.status());

        CompatibilityInfo incompat = CompatibilityInfo.incompatible(
                "2.0.0", 2, 2, 2, 1, "0.2.0", "1.0.0", "0.3.0", "0.3.0",
                "Core requires update", "https://github.com/ShitBot-Team/ShitBotUltra-MC-API/releases");
        assertFalse(incompat.isCompatible());
        assertTrue(incompat.needsUpdate());
        assertTrue(incompat.updateRequired());
        assertTrue(incompat.updateAvailable());
        assertEquals("2.0.0", incompat.coreVersion());

        ConnectionStatus legacyStatus = new ConnectionStatus(ConnectionState.READY, "s1", 0, null, "");
        assertTrue(legacyStatus.isReady());
        assertEquals("", legacyStatus.errorMessage());
        assertEquals(CompatibilityInfo.Status.UNKNOWN, legacyStatus.compatibility().status());
        assertTrue(legacyStatus.toString().contains("READY"));

        LoginDecision secretDecision = new LoginDecision(false, "bind", "12345678", Instant.now().plusSeconds(60));
        assertFalse(secretDecision.toString().contains("12345678"));
        assertTrue(secretDecision.toString().contains("hasCode=true"));

        ServerPerformance jvmPerf = ServerPerformance.builder().currentJvmMemory().onlinePlayers(0).maxPlayers(20).build();
        assertTrue(jvmPerf.maxMemoryBytes() > 0L);
        assertTrue(jvmPerf.usedMemoryBytes() >= 0L);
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

    @Test
    void passwordPermissionAndPlaceholderModelsEnforceValidationAndImmutability() {
        Player steve = Player.offline("Steve");

        PasswordResetRequest reset = new PasswordResetRequest(steve, "TempPass123", true, null, "qq\u001fglobal\u001f100");
        assertEquals(steve, reset.player());
        assertEquals("TempPass123", reset.temporaryPassword());
        assertTrue(reset.requireForceChange());
        assertEquals("", reset.reason());
        assertEquals("qq\u001fglobal\u001f100", reset.actorId());
        assertFalse(reset.toString().contains("TempPass123"));
        assertEquals(reset, new PasswordResetRequest(steve, "TempPass123", true, "", "qq\u001fglobal\u001f100"));
        assertEquals(reset.hashCode(), new PasswordResetRequest(steve, "TempPass123", true, "", "qq\u001fglobal\u001f100").hashCode());

        assertThrows(NullPointerException.class, () -> new PasswordResetRequest(null, "TempPass123", false, "", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "", false, "", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "   ", false, "", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "bad pass", false, "", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "bad\npass", false, "", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "TempPass123", false, "bad\0reason", "admin"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "TempPass123", false, "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "TempPass123", false, "", "   "));
        assertThrows(IllegalArgumentException.class, () -> new PasswordResetRequest(steve, "TempPass123", false, "", "bad\nactor"));

        PasswordChangeRequest change = new PasswordChangeRequest(steve, "NewPass123", "system");
        assertEquals(steve, change.player());
        assertEquals("NewPass123", change.newPassword());
        assertEquals("system", change.actorId());
        assertFalse(change.toString().contains("NewPass123"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordChangeRequest(steve, null, "system"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordChangeRequest(steve, " ", "system"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordChangeRequest(steve, "NewPass123", ""));

        PasswordOperationResult pwResult = new PasswordOperationResult(steve, true, "AuthMe", true, null);
        assertTrue(pwResult.accepted());
        assertEquals("AuthMe", pwResult.plugin());
        assertTrue(pwResult.forceChangeApplied());
        assertEquals("", pwResult.message());
        assertEquals(pwResult, PasswordOperationResult.accepted(steve, "AuthMe", true, null));
        PasswordOperationResult rejectedPw = PasswordOperationResult.rejected(steve, "AuthMe", "not registered");
        assertFalse(rejectedPw.accepted());
        assertFalse(rejectedPw.forceChangeApplied());
        assertEquals("not registered", rejectedPw.message());
        assertThrows(IllegalArgumentException.class, () -> new PasswordOperationResult(steve, true, "   ", false, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordOperationResult(steve, true, "AuthMe\n", false, "ok"));
        assertThrows(IllegalArgumentException.class, () -> new PasswordOperationResult(steve, true, "AuthMe", false, "bad\0msg"));

        PermissionCheckRequest permByName = new PermissionCheckRequest(steve, "sbu.admin", "");
        assertEquals("sbu.admin", permByName.permission());
        assertEquals("", permByName.node());
        assertEquals("sbu.admin", permByName.effectivePermission());

        PermissionCheckRequest permByNode = new PermissionCheckRequest(steve, "", "sbu.vip");
        assertEquals("", permByNode.permission());
        assertEquals("sbu.vip", permByNode.node());
        assertEquals("sbu.vip", permByNode.effectivePermission());

        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckRequest(steve, "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckRequest(steve, "   ", ""));
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckRequest(steve, "sbu admin", ""));
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckRequest(steve, "sbu.a", "sbu.b"));

        PermissionCheckResult permResult = new PermissionCheckResult(steve, "sbu.admin", true, "LuckPerms");
        assertTrue(permResult.allowed());
        assertEquals("LuckPerms", permResult.source());
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckResult(steve, "", true, "LuckPerms"));
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckResult(steve, "sbu admin", true, "LuckPerms"));
        assertThrows(IllegalArgumentException.class, () -> new PermissionCheckResult(steve, "sbu.admin", true, "   "));

        PlaceholderResolveRequest phReq = new PlaceholderResolveRequest(steve, "%player_name%");
        assertEquals("%player_name%", phReq.text());
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveRequest(steve, null));
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveRequest(steve, "   "));
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveRequest(steve, "a\0b"));

        PlaceholderResolveResult phRes = new PlaceholderResolveResult(steve, null, "");
        assertEquals("", phRes.text());
        assertEquals("", phRes.result());
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveResult(steve, "   ", "Steve"));
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveResult(steve, "%player_name%", null));
        assertThrows(IllegalArgumentException.class, () -> new PlaceholderResolveResult(steve, "%player_name%", "a\0b"));
    }
}
