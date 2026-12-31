package shitbotteam.ultra.minecraft.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import shitbotteam.ultra.minecraft.api.*;

/**
 * Isolates Bridge wire format adaptation per protocol major version.
 *
 * <p>To support a future protocol major version (e.g. v2) alongside v1, register
 * a new {@link Adapter} implementation in {@link #ADAPTERS} and update
 * {@link Protocol#MAX_SUPPORTED_VERSION} / {@link Protocol#SUPPORTED_VERSIONS}.
 */
final class ProtocolNegotiator {
    static final int MIN_HEARTBEAT_SECONDS = 5;
    static final int MAX_HEARTBEAT_SECONDS = 120;
    static final int MIN_MESSAGE_BYTES = 64 * 1024;
    static final int MAX_SERVER_MESSAGE_BYTES = 16 * 1024 * 1024;

    interface Adapter {
        int version();
        JsonObject buildHello(ClientOptions options, String bootId);
        NegotiatedWelcome parseWelcome(JsonObject payload, ClientOptions options);
    }

    static final class NegotiatedWelcome {
        final int protocolVersion;
        final String sessionId;
        final int heartbeatSeconds;
        final int maxMessageBytes;
        final long resumeSequence;
        final boolean snapshotRequired;
        final CompatibilityInfo compatibility;

        NegotiatedWelcome(
                int protocolVersion,
                String sessionId,
                int heartbeatSeconds,
                int maxMessageBytes,
                long resumeSequence,
                boolean snapshotRequired,
                CompatibilityInfo compatibility) {
            this.protocolVersion = protocolVersion;
            this.sessionId = sessionId;
            this.heartbeatSeconds = heartbeatSeconds;
            this.maxMessageBytes = maxMessageBytes;
            this.resumeSequence = resumeSequence;
            this.snapshotRequired = snapshotRequired;
            this.compatibility = compatibility;
        }
    }

    static final class RejectedHandshake {
        final String code;
        final String message;
        final CompatibilityInfo compatibility;

        RejectedHandshake(String code, String message, CompatibilityInfo compatibility) {
            this.code = code;
            this.message = message;
            this.compatibility = compatibility;
        }
    }

    private static final Map<Integer, Adapter> ADAPTERS;
    static {
        Map<Integer, Adapter> map = new LinkedHashMap<Integer, Adapter>();
        map.put(1, new V1Adapter());
        ADAPTERS = Collections.unmodifiableMap(map);
    }

    private ProtocolNegotiator() { }

    static boolean supports(int protocolVersion) {
        return Protocol.isSupportedProtocolVersion(protocolVersion) && ADAPTERS.containsKey(protocolVersion);
    }

    static Adapter adapterFor(int protocolVersion) {
        Adapter adapter = ADAPTERS.get(protocolVersion);
        if (adapter == null) {
            throw new IllegalArgumentException("Unsupported protocol version: " + protocolVersion);
        }
        return adapter;
    }

    static JsonObject buildHello(ClientOptions options, String bootId) {
        return adapterFor(Protocol.VERSION).buildHello(options, bootId);
    }

    static NegotiatedWelcome parseWelcome(int protocolVersion, JsonObject payload, ClientOptions options) {
        return adapterFor(protocolVersion).parseWelcome(payload, options);
    }

    static RejectedHandshake parseHandshakeRejected(JsonObject frame, String adapterVersion) {
        int frameVersion = (int) Wire.integer(frame, "protocol_version", 1, 9999);
        JsonObject payload = Wire.optionalObject(frame, "payload");
        JsonObject errObj = Wire.optionalObject(frame, "error");

        String rawCode = payload != null ? Wire.optionalLenientString(payload, "code") : "";
        if (rawCode.isEmpty() && errObj != null) rawCode = Wire.optionalLenientString(errObj, "code");
        String code = sanitizeErrorCode(rawCode, "INCOMPATIBLE_VERSION");

        CompatibilityInfo compat = null;
        if (payload != null) {
            JsonObject compatObj = Wire.optionalObject(payload, "compatibility");
            if (compatObj != null) {
                compat = parseCompatibility(compatObj, frameVersion, Protocol.API_VERSION, adapterVersion, true);
            }
        }

        String message = payload != null ? Wire.optionalLenientString(payload, "message") : "";
        if (message.isEmpty() && errObj != null) message = Wire.optionalLenientString(errObj, "message");
        if (message.isEmpty() && compat != null) message = compat.message();
        message = cleanMessage(message,
                "Core rejected this client version (protocol v" + Protocol.VERSION + ", MC API " + Protocol.API_VERSION
                        + "). Please update ShitBotUltra-MC-API and your Minecraft plugin.");

        if (compat == null) {
            int coreProto = payload != null ? safeInt(payload, "core_protocol_version", frameVersion) : frameVersion;
            int minProto = payload != null ? safeInt(payload, "min_protocol_version", coreProto) : coreProto;
            int maxProto = payload != null ? safeInt(payload, "max_protocol_version", coreProto) : coreProto;
            compat = CompatibilityInfo.incompatible(
                    "", coreProto, minProto, maxProto,
                    Protocol.VERSION, Protocol.API_VERSION, adapterVersion,
                    "", "", message, "");
        } else if (compat.status() != CompatibilityInfo.Status.INCOMPATIBLE) {
            compat = new CompatibilityInfo(
                    CompatibilityInfo.Status.INCOMPATIBLE,
                    compat.coreVersion(), compat.coreProtocolVersion(),
                    compat.minProtocolVersion(), compat.maxProtocolVersion(),
                    compat.clientProtocolVersion() == 0 ? Protocol.VERSION : compat.clientProtocolVersion(),
                    compat.clientMcApiVersion().isEmpty() ? Protocol.API_VERSION : compat.clientMcApiVersion(),
                    compat.clientAdapterVersion().isEmpty() ? adapterVersion : compat.clientAdapterVersion(),
                    compat.minMcApiVersion(), compat.latestMcApiVersion(),
                    compat.minAdapterVersion(), compat.latestAdapterVersion(),
                    true, true, message, compat.updateUrl(), compat.serverFeatures());
        }
        return new RejectedHandshake(code, message, compat);
    }

    static CompatibilityInfo incompatibleProtocolVersion(int serverVersion, String adapterVersion) {
        String message = "Core uses Bridge protocol v" + serverVersion
                + " (this MC API " + Protocol.API_VERSION + " supports v"
                + Protocol.MIN_SUPPORTED_VERSION + "-v" + Protocol.MAX_SUPPORTED_VERSION
                + "). Please update ShitBotUltra-MC-API and your Minecraft plugin.";
        return CompatibilityInfo.incompatible(
                "", serverVersion, serverVersion, serverVersion,
                Protocol.VERSION, Protocol.API_VERSION, adapterVersion,
                "", "", message, "");
    }

    static CompatibilityInfo parseCompatStatus(JsonObject payload, int negotiatedVersion, String adapterVersion) {
        JsonObject compatObj = Wire.optionalObject(payload, "compatibility");
        if (compatObj == null) {
            return CompatibilityInfo.legacyCompatible(negotiatedVersion, Protocol.API_VERSION);
        }
        return parseCompatibility(compatObj, negotiatedVersion, Protocol.API_VERSION, adapterVersion, false);
    }

    private static CompatibilityInfo parseCompatibility(
            JsonObject o,
            int fallbackProtocolVersion,
            String fallbackMcApiVersion,
            String fallbackAdapterVersion,
            boolean forceIncompatible) {
        CompatibilityInfo.Status status = forceIncompatible
                ? CompatibilityInfo.Status.INCOMPATIBLE
                : CompatibilityInfo.Status.fromWire(Wire.optionalLenientString(o, "status"));
        String coreVersion = Wire.optionalLenientString(o, "core_version");
        int coreProto = safeInt(o, "core_protocol_version", fallbackProtocolVersion);
        int minProto = safeInt(o, "min_protocol_version", coreProto);
        int maxProto = safeInt(o, "max_protocol_version", coreProto);
        int clientProto = safeInt(o, "client_protocol_version", Protocol.VERSION);
        String clientMcApi = Wire.optionalLenientString(o, "client_mc_api_version");
        if (clientMcApi.isEmpty()) clientMcApi = fallbackMcApiVersion;
        String clientAdapter = Wire.optionalLenientString(o, "client_adapter_version");
        if (clientAdapter.isEmpty()) clientAdapter = fallbackAdapterVersion;
        String minMcApi = Wire.optionalLenientString(o, "min_mc_api_version");
        String latestMcApi = Wire.optionalLenientString(o, "latest_mc_api_version");
        String minAdapter = Wire.optionalLenientString(o, "min_adapter_version");
        String latestAdapter = Wire.optionalLenientString(o, "latest_adapter_version");
        boolean updateRequired = forceIncompatible || Wire.optionalBool(o, "update_required", false);
        boolean updateAvailable = updateRequired || Wire.optionalBool(o, "update_available", false);
        String message = Wire.optionalLenientString(o, "message");
        String updateUrl = Wire.optionalLenientString(o, "update_url");
        List<String> features = Wire.optionalStringList(o, "features", 64);
        return new CompatibilityInfo(
                status, coreVersion, coreProto, minProto, maxProto,
                clientProto, clientMcApi, clientAdapter,
                minMcApi, latestMcApi, minAdapter, latestAdapter,
                updateRequired, updateAvailable, message, updateUrl, features);
    }

    private static int safeInt(JsonObject o, String key, int fallback) {
        if (!o.has(key) || o.get(key).isJsonNull()) return fallback;
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return fallback;
        try {
            int val = (int) Wire.integer(o, key, 0, 9999);
            return val;
        } catch (BridgeException ignored) {
            return fallback;
        }
    }

    private static String sanitizeErrorCode(String raw, String fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Protocol.id(raw, "error code");
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    static String cleanMessage(String raw, String fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ').trim();
        if (cleaned.length() > 512) {
            int end = 512;
            if (Character.isHighSurrogate(cleaned.charAt(end - 1))) end--;
            cleaned = cleaned.substring(0, end);
        }
        return cleaned;
    }

    private static final class V1Adapter implements Adapter {
        @Override
        public int version() { return 1; }

        @Override
        public JsonObject buildHello(ClientOptions options, String bootId) {
            JsonObject hello = new JsonObject();
            hello.addProperty("protocol_version", Protocol.VERSION);
            hello.addProperty("min_protocol_version", Protocol.MIN_SUPPORTED_VERSION);
            hello.addProperty("max_protocol_version", Protocol.MAX_SUPPORTED_VERSION);
            JsonArray versions = new JsonArray();
            for (int v : Protocol.SUPPORTED_VERSIONS) versions.add(v);
            hello.add("protocol_versions", versions);
            hello.addProperty("mc_api_version", Protocol.API_VERSION);
            hello.addProperty("adapter_version", options.adapterVersion);
            hello.addProperty("node_id", options.nodeId);
            hello.addProperty("network_id", options.networkId);
            hello.addProperty("server_id", options.serverId);
            hello.addProperty("platform", options.platform);
            hello.addProperty("minecraft_version", options.minecraftVersion);
            hello.addProperty("boot_id", bootId);
            JsonArray capabilities = new JsonArray();
            for (String capability : options.actions.keySet()) capabilities.add(capability);
            hello.add("capabilities", capabilities);
            JsonArray features = new JsonArray();
            for (String feature : Protocol.FEATURES) features.add(feature);
            hello.add("features", features);
            return hello;
        }

        @Override
        public NegotiatedWelcome parseWelcome(JsonObject value, ClientOptions options) {
            int proto = (int) Wire.integer(value, "protocol_version", 1, 1);
            int heartbeat = (int) Wire.integer(value, "heartbeat_seconds", MIN_HEARTBEAT_SECONDS, MAX_HEARTBEAT_SECONDS);
            int serverMaxBytes = (int) Wire.integer(value, "max_message_bytes", MIN_MESSAGE_BYTES, MAX_SERVER_MESSAGE_BYTES);
            Wire.instant(value, "server_time");
            String sessionId = Protocol.id(Wire.string(value, "session_id"), "session ID");
            long resumeSeq = Wire.integer(value, "resume_sequence", 0, Protocol.MAX_SEQUENCE);
            boolean snapshotRequired = Wire.bool(value, "snapshot_required");

            CompatibilityInfo compat;
            JsonObject compatObj = Wire.optionalObject(value, "compatibility");
            if (compatObj != null) {
                compat = parseCompatibility(compatObj, proto, Protocol.API_VERSION, options.adapterVersion, false);
                if (compat.serverFeatures().isEmpty()) {
                    List<String> welcomeFeatures = Wire.optionalStringList(value, "features", 64);
                    if (!welcomeFeatures.isEmpty()) {
                        compat = new CompatibilityInfo(
                                compat.status(), compat.coreVersion(), compat.coreProtocolVersion(),
                                compat.minProtocolVersion(), compat.maxProtocolVersion(),
                                compat.clientProtocolVersion(), compat.clientMcApiVersion(), compat.clientAdapterVersion(),
                                compat.minMcApiVersion(), compat.latestMcApiVersion(),
                                compat.minAdapterVersion(), compat.latestAdapterVersion(),
                                compat.updateRequired(), compat.updateAvailable(),
                                compat.message(), compat.updateUrl(), welcomeFeatures);
                    }
                }
            } else {
                String coreVersion = Wire.optionalLenientString(value, "core_version");
                List<String> welcomeFeatures = Wire.optionalStringList(value, "features", 64);
                if (coreVersion.isEmpty() && welcomeFeatures.isEmpty()) {
                    compat = CompatibilityInfo.legacyCompatible(proto, Protocol.API_VERSION);
                } else {
                    int minProto = safeInt(value, "min_protocol_version", proto);
                    int maxProto = safeInt(value, "max_protocol_version", proto);
                    compat = new CompatibilityInfo(
                            CompatibilityInfo.Status.COMPATIBLE, coreVersion, proto, minProto, maxProto,
                            Protocol.VERSION, Protocol.API_VERSION, options.adapterVersion,
                            "", "", "", "",
                            false, false, "", "", welcomeFeatures);
                }
            }

            return new NegotiatedWelcome(
                    proto, sessionId, heartbeat, Math.min(Protocol.MAX_MESSAGE_BYTES, serverMaxBytes),
                    resumeSeq, snapshotRequired, compat);
        }
    }
}
