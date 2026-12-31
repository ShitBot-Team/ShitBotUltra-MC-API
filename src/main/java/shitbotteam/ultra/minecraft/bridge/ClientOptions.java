package shitbotteam.ultra.minecraft.bridge;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import shitbotteam.ultra.minecraft.api.*;

/** Immutable per-node configuration. Token suppliers are evaluated on each connection attempt. */
public final class ClientOptions {
    final URI endpoint;
    final String nodeId, networkId, serverId, adapterVersion, platform, minecraftVersion;
    final IdentityMode identityMode;
    final Supplier<String> token;
    final Map<String, ActionHandler> actions;
    final SnapshotProvider snapshots;
    final Duration requestTimeout;
    final Consumer<ConnectionStatus> statusListener;

    private ClientOptions(Builder b) {
        endpoint = validateEndpoint(Objects.requireNonNull(b.endpoint, "endpoint"));
        nodeId = Protocol.localId(b.nodeId, "node ID");
        networkId = Protocol.localId(b.networkId, "network ID");
        serverId = Protocol.localId(b.serverId, "server ID");
        identityMode = Objects.requireNonNull(b.identityMode, "identity mode");
        adapterVersion = b.adapterVersion;
        platform = b.platform;
        minecraftVersion = b.minecraftVersion;
        token = Objects.requireNonNull(b.token, "token supplier");
        snapshots = b.snapshots;
        requestTimeout = b.requestTimeout;
        statusListener = b.statusListener;
        actions = Collections.unmodifiableMap(new LinkedHashMap<String, ActionHandler>(b.actions));
    }

    public static Builder builder() { return new Builder(); }
    public String nodeId() { return nodeId; }
    public String networkId() { return networkId; }
    public String serverId() { return serverId; }
    public String adapterVersion() { return adapterVersion; }
    public String mcApiVersion() { return Protocol.API_VERSION; }
    public String platform() { return platform; }
    public String minecraftVersion() { return minecraftVersion; }
    public IdentityMode identityMode() { return identityMode; }
    public Duration requestTimeout() { return requestTimeout; }
    public java.util.Set<String> capabilities() { return Collections.unmodifiableSet(actions.keySet()); }
    /** Retained for existing source integrations; prefer the named setters. */
    public static Builder builder(URI endpoint, String nodeId, String networkId, String serverId, IdentityMode mode) {
        return builder().endpoint(endpoint).node(nodeId).network(networkId).server(serverId).identityMode(mode);
    }

    private static URI validateEndpoint(URI endpoint) {
        String scheme = endpoint.getScheme(), host = endpoint.getHost();
        if (!("ws".equals(scheme) || "wss".equals(scheme)) || host == null || host.isEmpty()
                || !"/bridge/v1".equals(endpoint.getRawPath()) || endpoint.getRawUserInfo() != null
                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535) {
            throw new IllegalArgumentException("Expected ws(s)://host[:port]/bridge/v1 without credentials, query or fragment");
        }
        String literal = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        boolean loopback = literal.equals("localhost") || literal.equals("::1") || literal.equals("0:0:0:0:0:0:0:1")
                || literal.matches("127(?:\\.(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[0-9]{1,2})){3}");
        if ("ws".equals(scheme) && !loopback) throw new IllegalArgumentException("Remote Core connections require wss");
        return endpoint;
    }

    public static final class Builder {
        private URI endpoint;
        private String nodeId, networkId, serverId;
        private IdentityMode identityMode;
        private String adapterVersion = "unknown", platform = "custom", minecraftVersion = "unknown";
        private Supplier<String> token;
        private SnapshotProvider snapshots;
        private Duration requestTimeout = Duration.ofSeconds(3);
        private Consumer<ConnectionStatus> statusListener;
        private final Map<String, ActionHandler> actions = new LinkedHashMap<String, ActionHandler>();

        private Builder() { }
        public Builder endpoint(String value) { return endpoint(URI.create(value)); }
        public Builder endpoint(URI value) { endpoint = validateEndpoint(Objects.requireNonNull(value)); return this; }
        public Builder node(String value) { nodeId = Protocol.localId(value, "node ID"); return this; }
        public Builder network(String value) { networkId = Protocol.localId(value, "network ID"); return this; }
        public Builder server(String value) { serverId = Protocol.localId(value, "server ID"); return this; }
        /** Must match Core configuration. Online and forwarded players always require a UUID. */
        public Builder identityMode(IdentityMode value) { identityMode = Objects.requireNonNull(value); return this; }
        public Builder adapterVersion(String value) { adapterVersion = Protocol.id(value, "adapter version"); return this; }
        public Builder platform(String value) { platform = Protocol.id(value, "platform"); return this; }
        public Builder minecraftVersion(String value) { minecraftVersion = Protocol.id(value, "Minecraft version"); return this; }
        public Builder metadata(String version, String platform, String minecraft) {
            return adapterVersion(version).platform(platform).minecraftVersion(minecraft);
        }
        public Builder token(String value) {
            final String secret = Objects.requireNonNull(value, "token");
            return token(() -> secret);
        }
        /** Must be quick: keep a cached credential for file-backed token rotation. */
        public Builder token(Supplier<String> supplier) { token = Objects.requireNonNull(supplier); return this; }
        public Builder requestTimeout(Duration value) {
            Objects.requireNonNull(value, "request timeout");
            if (value.compareTo(Duration.ofMillis(1)) < 0 || value.compareTo(Duration.ofSeconds(30)) > 0) {
                throw new IllegalArgumentException("Timeout must be 1 ms to 30 seconds");
            }
            requestTimeout = value; return this;
        }
        public Builder snapshots(SnapshotProvider provider) { snapshots = Objects.requireNonNull(provider); return this; }
        public Builder onStatus(Consumer<ConnectionStatus> listener) { statusListener = Objects.requireNonNull(listener); return this; }

        public Builder onChat(GameAction<GameBroadcast, Void> handler) {
            return typed(Capabilities.CHAT_SEND, Payloads::broadcast, handler, ignored -> JsonData.nullValue());
        }
        public Builder onKick(GameAction<GameKick, Void> handler) {
            return typed(Capabilities.PLAYER_KICK, Payloads::kick, handler, ignored -> JsonData.nullValue());
        }
        /** Game console commands only; never forward to an operating-system shell. */
        public Builder onCommand(GameAction<GameCommand, Void> handler) {
            return typed(Capabilities.COMMAND_EXECUTE, Payloads::command, handler, ignored -> JsonData.nullValue());
        }
        public Builder onInventory(GameAction<Player, InventorySnapshot> handler) {
            return typed(Capabilities.INVENTORY_READ, Payloads::requestedPlayer, handler, Payloads::inventory);
        }
        public Builder onPerformance(Function<CancellationToken, CompletionStage<ServerPerformance>> handler) {
            Objects.requireNonNull(handler, "handler");
            return typed(Capabilities.TPS_READ, Function.<JsonData>identity(),
                    (ignored, cancellation) -> handler.apply(cancellation), Payloads::performance);
        }
        public Builder onPasswordReset(GameAction<PasswordResetRequest, PasswordOperationResult> handler) {
            return typed(Capabilities.PASSWORD_RESET, Payloads::passwordResetRequest, handler, Payloads::passwordOperationResult);
        }
        public Builder onPasswordChange(GameAction<PasswordChangeRequest, PasswordOperationResult> handler) {
            return typed(Capabilities.PASSWORD_CHANGE, Payloads::passwordChangeRequest, handler, Payloads::passwordOperationResult);
        }
        public Builder onPermissionCheck(GameAction<PermissionCheckRequest, PermissionCheckResult> handler) {
            return typed(Capabilities.PERMISSION_CHECK, Payloads::permissionCheckRequest, handler, Payloads::permissionCheckResult);
        }
        public Builder onPlaceholderResolve(GameAction<PlaceholderResolveRequest, PlaceholderResolveResult> handler) {
            return typed(Capabilities.PLACEHOLDER_RESOLVE, Payloads::placeholderResolveRequest, handler, Payloads::placeholderResolveResult);
        }
        private <T, R> Builder typed(String capability, Function<JsonData, T> decoder,
                GameAction<T, R> handler, Function<R, JsonData> encoder) {
            Objects.requireNonNull(handler, "handler");
            return action(capability, request -> handler.handle(decoder.apply(request.payload()), request.cancellation())
                    .thenApply(encoder));
        }
        /** Advanced escape hatch for custom JSON shapes such as permission/placeholder queries. */
        public Builder action(String capability, ActionHandler handler) {
            if (!Capabilities.ALL.contains(capability)) throw new IllegalArgumentException("Unsupported game capability");
            if (actions.containsKey(capability)) throw new IllegalArgumentException("Duplicate action handler");
            actions.put(capability, Objects.requireNonNull(handler)); return this;
        }
        public ClientOptions build() { return new ClientOptions(this); }
        /** Create without starting, e.g. to register more status subscribers before start(). */
        public BridgeClient buildClient() { return new ManagedBridgeClient(build()); }
        /** Create and start asynchronously. start() gives the first READY future. */
        public BridgeClient connect() {
            BridgeClient client = buildClient();
            client.start();
            return client;
        }
    }
}
