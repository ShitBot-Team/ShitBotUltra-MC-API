package shitbotteam.ultra.minecraft.api;

import java.time.Duration;
import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import shitbotteam.ultra.minecraft.bridge.ClientOptions;

/**
 * One client per game process/node. Methods never block waiting for network I/O.
 * Completion callbacks are not game-thread callbacks. Never join/get a future on a game thread.
 */
public interface BridgeClient extends AutoCloseable {
    /** Configure once, then call connect() to create and start the embedded client. */
    static ClientOptions.Builder builder() { return ClientOptions.builder(); }
    IdentityMode identityMode();
    Duration requestTimeout();
    default String nodeId() { return ""; }
    default String networkId() { return ""; }
    default String serverId() { return ""; }
    default String apiVersion() { return Protocol.API_VERSION; }
    default CompatibilityInfo compatibility() { return status().compatibility(); }
    default boolean isReady() { return status().state() == ConnectionState.READY; }
    default boolean supportsServerFeature(String feature) {
        return feature != null && compatibility().serverFeatures().contains(feature);
    }
    /** Name-only identities are available on offline networks. UUID is required otherwise. */
    default BridgePlayer player(String name) { return player(new Player(name, "", identityMode())); }
    default BridgePlayer player(String name, UUID uuid) {
        return player(new Player(name, java.util.Objects.requireNonNull(uuid, "uuid").toString(), identityMode()));
    }
    default BridgePlayer player(Player player) {
        java.util.Objects.requireNonNull(player, "player");
        if (player.identityMode() != identityMode()) throw new IllegalArgumentException("Player mode differs from the configured network");
        return new BridgePlayer(this, player);
    }
    /** Single-use managed lifecycle. Future completes at first READY; retries continue until close. */
    CompletableFuture<ConnectionStatus> start();
    ConnectionStatus status();
    Subscription onStatus(Consumer<ConnectionStatus> listener);
    default CompletableFuture<LoginDecision> authorize(Player player) { return authorize(player, requestTimeout()); }
    CompletableFuture<LoginDecision> authorize(Player player, Duration timeout);
    default CompletableFuture<BindingStatus> binding(String playerName) { return binding(playerName, requestTimeout()); }
    CompletableFuture<BindingStatus> binding(String playerName, Duration timeout);
    /** Generic Core request (e.g. login.authorize, binding.get, or future Core extensions). */
    CompletableFuture<JsonData> request(String type, JsonData payload, Duration timeout);
    default CompletableFuture<JsonData> request(String type, JsonData payload) { return request(type, payload, requestTimeout()); }
    default CompletableFuture<EventReceipt> chat(Player player, String text) { return chat(new ChatMessage(player, text)); }
    default CompletableFuture<EventReceipt> chat(Player player, String text, String originId) { return chat(new ChatMessage(player, text, originId)); }
    CompletableFuture<EventReceipt> chat(ChatMessage message);
    CompletableFuture<EventReceipt> joined(Player player);
    CompletableFuture<EventReceipt> left(Player player);
    CompletableFuture<EventReceipt> players(Collection<Player> players);
    CompletableFuture<EventReceipt> inventory(InventorySnapshot snapshot);
    CompletableFuture<EventReceipt> telemetry(ServerPerformance performance);
    CompletableFuture<EventReceipt> serverReady();
    /** Nonblocking, idempotent cancellation. A new instance is required to restart. */
    @Override void close();
    CompletableFuture<Void> whenClosed();
}
