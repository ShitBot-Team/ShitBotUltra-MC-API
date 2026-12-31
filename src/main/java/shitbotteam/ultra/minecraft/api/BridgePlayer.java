package shitbotteam.ultra.minecraft.api;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/** Lightweight player-bound calls. No player cache, game object or extra connection is retained. */
public final class BridgePlayer {
    private final BridgeClient client;
    private final Player identity;

    BridgePlayer(BridgeClient client, Player identity) {
        this.client = client;
        this.identity = identity;
    }

    public Player identity() { return identity; }
    public CompletableFuture<LoginDecision> login() { return client.authorize(identity); }
    public CompletableFuture<LoginDecision> login(Duration timeout) { return client.authorize(identity, timeout); }
    public CompletableFuture<BindingStatus> binding() { return client.binding(identity.name()); }
    public CompletableFuture<BindingStatus> binding(Duration timeout) { return client.binding(identity.name(), timeout); }
    /** Native game chat: Core may forward it to configured destinations. */
    public CompletableFuture<EventReceipt> chat(String text) { return client.chat(identity, text); }
    /** Preserve a Core broadcast's origin ID when reporting an echoed game event. */
    public CompletableFuture<EventReceipt> chat(String text, String originId) {
        return client.chat(new ChatMessage(identity, text, originId));
    }
    public CompletableFuture<EventReceipt> joined() { return client.joined(identity); }
    public CompletableFuture<EventReceipt> left() { return client.left(identity); }
    /** Call immediately after collecting a consistent inventory on the platform thread. */
    public CompletableFuture<EventReceipt> inventory(JsonData data) {
        return client.inventory(InventorySnapshot.capture(identity, data));
    }
    public CompletableFuture<EventReceipt> inventory(JsonData data, Instant capturedAt) {
        return client.inventory(new InventorySnapshot(identity, capturedAt, data));
    }
}
