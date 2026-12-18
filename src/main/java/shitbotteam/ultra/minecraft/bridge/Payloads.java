package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.*;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import shitbotteam.ultra.minecraft.api.*;

/** Typed helpers for platform adapters; public signatures do not expose Gson. */
public final class Payloads {
    private Payloads() { }

    public static JsonData playerRequest(Player player) { return Wire.data(Wire.withPlayer(player)); }
    public static Player requestedPlayer(JsonData payload) { return Wire.player(Wire.object(payload).get("player")); }
    public static JsonData players(Collection<Player> players) {
        if (players == null || players.size() > 10000) throw new IllegalArgumentException("Snapshot has more than 10000 players");
        JsonArray list = new JsonArray();
        Set<String> names = new HashSet<String>();
        for (Player player : players) {
            if (!names.add(player.name())) throw new IllegalArgumentException("Duplicate player name in snapshot");
            list.add(Wire.player(player));
        }
        JsonObject o = new JsonObject(); o.add("players", list); return Wire.data(o);
    }
    public static JsonData chat(ChatMessage message) {
        JsonObject o = Wire.withPlayer(message.player());
        o.addProperty("text", message.text());
        if (!message.originId().isEmpty()) o.addProperty("origin_id", message.originId());
        return Wire.data(o);
    }
    public static JsonData inventory(InventorySnapshot snapshot) {
        JsonObject o = Wire.withPlayer(snapshot.player());
        o.addProperty("captured_at", snapshot.capturedAt().toString());
        o.addProperty("format_version", 1);
        o.add("data", Wire.object(snapshot.data()));
        return Wire.data(o);
    }
    public static InventorySnapshot inventory(JsonData payload) {
        JsonObject o = Wire.object(payload);
        Wire.integer(o, "format_version", 1, 1);
        return new InventorySnapshot(Wire.player(o.get("player")), Wire.instant(o, "captured_at"), Wire.data(Wire.object(o.get("data"))));
    }
    public static GameBroadcast broadcast(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new GameBroadcast(Wire.string(o, "text"), Wire.string(o, "origin_id"));
    }
    public static GameKick kick(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new GameKick(Wire.player(o.get("player")), Wire.string(o, "reason"));
    }
    public static GameCommand command(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new GameCommand(Wire.string(o, "command"), Wire.string(o, "actor_id"));
    }
    public static JsonData passwordResetRequest(PasswordResetRequest request) {
        Objects.requireNonNull(request, "request");
        JsonObject o = Wire.withPlayer(request.player());
        o.addProperty("temporary_password", request.temporaryPassword());
        o.addProperty("require_force_change", request.requireForceChange());
        if (!request.reason().isEmpty()) o.addProperty("reason", request.reason());
        o.addProperty("actor_id", request.actorId());
        return Wire.data(o);
    }
    public static PasswordResetRequest passwordResetRequest(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PasswordResetRequest(
                Wire.player(o.get("player")),
                Wire.string(o, "temporary_password"),
                Wire.optionalBool(o, "require_force_change", false),
                Wire.optionalString(o, "reason"),
                Wire.string(o, "actor_id"));
    }
    public static JsonData passwordChangeRequest(PasswordChangeRequest request) {
        Objects.requireNonNull(request, "request");
        JsonObject o = Wire.withPlayer(request.player());
        o.addProperty("new_password", request.newPassword());
        o.addProperty("actor_id", request.actorId());
        return Wire.data(o);
    }
    public static PasswordChangeRequest passwordChangeRequest(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PasswordChangeRequest(
                Wire.player(o.get("player")),
                Wire.string(o, "new_password"),
                Wire.string(o, "actor_id"));
    }
    public static JsonData passwordOperationResult(PasswordOperationResult result) {
        Objects.requireNonNull(result, "result");
        JsonObject o = Wire.withPlayer(result.player());
        o.addProperty("accepted", result.accepted());
        if (!result.plugin().isEmpty()) o.addProperty("plugin", result.plugin());
        o.addProperty("force_change_applied", result.forceChangeApplied());
        if (!result.message().isEmpty()) o.addProperty("message", result.message());
        return Wire.data(o);
    }
    public static PasswordOperationResult passwordOperationResult(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PasswordOperationResult(
                Wire.player(o.get("player")),
                Wire.bool(o, "accepted"),
                Wire.optionalString(o, "plugin"),
                Wire.optionalBool(o, "force_change_applied", false),
                Wire.optionalString(o, "message"));
    }
    public static JsonData permissionCheckRequest(PermissionCheckRequest request) {
        Objects.requireNonNull(request, "request");
        JsonObject o = Wire.withPlayer(request.player());
        if (!request.permission().isEmpty()) o.addProperty("permission", request.permission());
        if (!request.node().isEmpty()) o.addProperty("node", request.node());
        return Wire.data(o);
    }
    public static PermissionCheckRequest permissionCheckRequest(JsonData payload) {
        JsonObject o = Wire.object(payload);
        String perm = o.has("permission") && !o.get("permission").isJsonNull() ? Wire.string(o, "permission") : null;
        String node = o.has("node") && !o.get("node").isJsonNull() ? Wire.string(o, "node") : null;
        if ((perm != null && perm.isEmpty()) || (node != null && node.isEmpty())) throw Wire.invalid();
        return new PermissionCheckRequest(Wire.player(o.get("player")), perm, node);
    }
    public static JsonData permissionCheckResult(PermissionCheckResult result) {
        Objects.requireNonNull(result, "result");
        JsonObject o = Wire.withPlayer(result.player());
        o.addProperty("permission", result.permission());
        o.addProperty("allowed", result.allowed());
        if (!result.source().isEmpty()) o.addProperty("source", result.source());
        return Wire.data(o);
    }
    public static PermissionCheckResult permissionCheckResult(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PermissionCheckResult(
                Wire.player(o.get("player")),
                Wire.string(o, "permission"),
                Wire.bool(o, "allowed"),
                Wire.optionalString(o, "source"));
    }
    public static JsonData placeholderResolveRequest(PlaceholderResolveRequest request) {
        Objects.requireNonNull(request, "request");
        JsonObject o = Wire.withPlayer(request.player());
        o.addProperty("text", request.text());
        return Wire.data(o);
    }
    public static PlaceholderResolveRequest placeholderResolveRequest(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PlaceholderResolveRequest(
                Wire.player(o.get("player")),
                Wire.string(o, "text"));
    }
    public static JsonData placeholderResolveResult(PlaceholderResolveResult result) {
        Objects.requireNonNull(result, "result");
        JsonObject o = Wire.withPlayer(result.player());
        if (!result.text().isEmpty()) o.addProperty("text", result.text());
        o.addProperty("result", result.result());
        return Wire.data(o);
    }
    public static PlaceholderResolveResult placeholderResolveResult(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new PlaceholderResolveResult(
                Wire.player(o.get("player")),
                Wire.optionalString(o, "text"),
                Wire.string(o, "result"));
    }
    public static JsonData performance(ServerPerformance p) {
        JsonObject o = new JsonObject();
        o.addProperty("measured_at", p.measuredAt().toString());
        if (p.tps() == null) o.add("tps", JsonNull.INSTANCE); else o.addProperty("tps", p.tps());
        if (p.tps5Minutes() != null) o.addProperty("tps_5m", p.tps5Minutes());
        if (p.tps15Minutes() != null) o.addProperty("tps_15m", p.tps15Minutes());
        if (p.mspt() != null) o.addProperty("mspt", p.mspt());
        o.addProperty("online_players", p.onlinePlayers()); o.addProperty("max_players", p.maxPlayers());
        o.addProperty("used_memory_bytes", p.usedMemoryBytes()); o.addProperty("max_memory_bytes", p.maxMemoryBytes());
        if (p.cpuPercent() != null) o.addProperty("cpu_percent", p.cpuPercent());
        if (p.systemUsedMemoryBytes() > 0 || p.systemTotalMemoryBytes() > 0) {
            o.addProperty("system_used_memory_bytes", p.systemUsedMemoryBytes());
            o.addProperty("system_total_memory_bytes", p.systemTotalMemoryBytes());
        }
        return Wire.data(o);
    }
    public static ServerPerformance performance(JsonData payload) {
        JsonObject o = Wire.object(payload);
        if (!o.has("tps")) throw Wire.invalid();
        return new ServerPerformance(Wire.instant(o, "measured_at"), metric(o, "tps"), metric(o, "tps_5m"), metric(o, "tps_15m"), metric(o, "mspt"),
            (int) Wire.integer(o, "online_players", 0, Integer.MAX_VALUE), (int) Wire.integer(o, "max_players", 0, Integer.MAX_VALUE),
            optionalNonNegativeLong(o, "used_memory_bytes"),
            optionalNonNegativeLong(o, "max_memory_bytes"),
            metric(o, "cpu_percent"),
            optionalNonNegativeLong(o, "system_used_memory_bytes"),
            optionalNonNegativeLong(o, "system_total_memory_bytes"));
    }
    private static long optionalNonNegativeLong(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) return 0L;
        return Wire.integer(o, key, 0, Long.MAX_VALUE);
    }
    private static Double metric(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) return null;
        JsonElement value = o.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw Wire.invalid();
        double n = value.getAsDouble();
        if (!Double.isFinite(n) || n < 0) throw Wire.invalid();
        return n;
    }
    static LoginDecision login(JsonData payload) {
        JsonObject o = Wire.object(payload);
        boolean allowed = Wire.bool(o, "allowed");
        String code = Wire.optionalString(o, "code");
        if (!code.isEmpty() && !code.matches("[0-9]{8}")) throw Wire.invalid();
        Instant expires = o.has("expires_at") && !o.get("expires_at").isJsonNull() ? Wire.instant(o, "expires_at") : null;
        if (!code.isEmpty() && (allowed || expires == null)) throw Wire.invalid();
        return new LoginDecision(allowed, Wire.optionalString(o, "reason"), code, expires);
    }
    static BindingStatus binding(JsonData payload) {
        JsonObject o = Wire.object(payload);
        return new BindingStatus(Wire.player(o.get("player")), Wire.bool(o, "whitelisted"), Wire.bool(o, "bound"));
    }
}
