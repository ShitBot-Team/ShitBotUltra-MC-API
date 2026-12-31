package shitbotteam.ultra.minecraft.api;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Immutable version compatibility verdict reported by Core during Bridge handshake. */
public final class CompatibilityInfo {
    public enum Status {
        UNKNOWN("unknown"),
        LATEST("latest"),
        COMPATIBLE("compatible"),
        OUTDATED("outdated"),
        AHEAD("ahead"),
        INCOMPATIBLE("incompatible");

        private final String wire;
        Status(String wire) { this.wire = wire; }
        public String wire() { return wire; }

        /** Unknown future statuses fall back to {@link #UNKNOWN} for forward compatibility. */
        public static Status fromWire(String value) {
            if (value == null) return UNKNOWN;
            for (Status s : values()) {
                if (s.wire.equals(value)) return s;
            }
            return UNKNOWN;
        }
    }

    private final Status status;
    private final String coreVersion;
    private final int coreProtocolVersion;
    private final int minProtocolVersion;
    private final int maxProtocolVersion;
    private final int clientProtocolVersion;
    private final String clientMcApiVersion;
    private final String clientAdapterVersion;
    private final String minMcApiVersion;
    private final String latestMcApiVersion;
    private final String minAdapterVersion;
    private final String latestAdapterVersion;
    private final boolean updateRequired;
    private final boolean updateAvailable;
    private final String message;
    private final String updateUrl;
    private final Set<String> serverFeatures;

    public static CompatibilityInfo unknown(String clientMcApiVersion) {
        String safeClient = clientMcApiVersion == null ? "" : clientMcApiVersion;
        return new CompatibilityInfo(
                Status.UNKNOWN, "", Protocol.VERSION,
                Protocol.MIN_SUPPORTED_VERSION, Protocol.MAX_SUPPORTED_VERSION,
                Protocol.VERSION, safeClient, "",
                "", "", "", "",
                false, false, "", "", Collections.<String>emptySet());
    }

    public static CompatibilityInfo legacyCompatible(int protocolVersion, String clientMcApiVersion) {
        String safeClient = clientMcApiVersion == null ? "" : clientMcApiVersion;
        return new CompatibilityInfo(
                Status.COMPATIBLE, "", protocolVersion,
                protocolVersion, protocolVersion,
                protocolVersion, safeClient, "",
                "", "", "", "",
                false, false, "Connected to a Core server without compatibility metadata",
                "", Collections.<String>emptySet());
    }

    public static CompatibilityInfo incompatible(
            String coreVersion,
            int coreProtocolVersion,
            int minProtocolVersion,
            int maxProtocolVersion,
            int clientProtocolVersion,
            String clientMcApiVersion,
            String clientAdapterVersion,
            String minMcApiVersion,
            String latestMcApiVersion,
            String message,
            String updateUrl) {
        return new CompatibilityInfo(
                Status.INCOMPATIBLE, coreVersion, coreProtocolVersion,
                minProtocolVersion, maxProtocolVersion,
                clientProtocolVersion, clientMcApiVersion, clientAdapterVersion,
                minMcApiVersion, latestMcApiVersion, "", "",
                true, true, message, updateUrl, Collections.<String>emptySet());
    }

    public CompatibilityInfo(
            Status status,
            String coreVersion,
            int coreProtocolVersion,
            int minProtocolVersion,
            int maxProtocolVersion,
            int clientProtocolVersion,
            String clientMcApiVersion,
            String clientAdapterVersion,
            String minMcApiVersion,
            String latestMcApiVersion,
            String minAdapterVersion,
            String latestAdapterVersion,
            boolean updateRequired,
            boolean updateAvailable,
            String message,
            String updateUrl,
            Collection<String> serverFeatures) {
        this.status = status == null ? Status.UNKNOWN : status;
        this.coreVersion = cleanOptional(coreVersion, 64);
        this.coreProtocolVersion = Math.max(0, coreProtocolVersion);
        this.minProtocolVersion = Math.max(0, minProtocolVersion);
        this.maxProtocolVersion = Math.max(0, maxProtocolVersion);
        this.clientProtocolVersion = Math.max(0, clientProtocolVersion);
        this.clientMcApiVersion = cleanOptional(clientMcApiVersion, 64);
        this.clientAdapterVersion = cleanOptional(clientAdapterVersion, 64);
        this.minMcApiVersion = cleanOptional(minMcApiVersion, 64);
        this.latestMcApiVersion = cleanOptional(latestMcApiVersion, 64);
        this.minAdapterVersion = cleanOptional(minAdapterVersion, 64);
        this.latestAdapterVersion = cleanOptional(latestAdapterVersion, 64);
        this.updateRequired = updateRequired || this.status == Status.INCOMPATIBLE;
        this.updateAvailable = updateAvailable || this.updateRequired || this.status == Status.OUTDATED;
        this.message = cleanOptional(message, 512);
        this.updateUrl = Protocol.safeHttpsUrl(updateUrl);
        if (serverFeatures == null || serverFeatures.isEmpty()) {
            this.serverFeatures = Collections.emptySet();
        } else {
            LinkedHashSet<String> copy = new LinkedHashSet<String>();
            for (String f : serverFeatures) {
                if (f != null && !f.isEmpty() && copy.size() < 64) {
                    copy.add(f);
                }
            }
            this.serverFeatures = Collections.unmodifiableSet(copy);
        }
    }

    private static String cleanOptional(String value, int maxBytes) {
        if (value == null || value.isEmpty()) return "";
        String sanitized = value.replace('\r', ' ').replace('\n', ' ').replace('\0', ' ').trim();
        if (sanitized.length() > maxBytes) {
            int end = maxBytes;
            if (Character.isHighSurrogate(sanitized.charAt(end - 1))) end--;
            sanitized = sanitized.substring(0, end);
        }
        return sanitized;
    }

    public Status status() { return status; }
    public String coreVersion() { return coreVersion; }
    public int coreProtocolVersion() { return coreProtocolVersion; }
    public int minProtocolVersion() { return minProtocolVersion; }
    public int maxProtocolVersion() { return maxProtocolVersion; }
    public int clientProtocolVersion() { return clientProtocolVersion; }
    public String clientMcApiVersion() { return clientMcApiVersion; }
    public String clientAdapterVersion() { return clientAdapterVersion; }
    public String minMcApiVersion() { return minMcApiVersion; }
    public String latestMcApiVersion() { return latestMcApiVersion; }
    public String minAdapterVersion() { return minAdapterVersion; }
    public String latestAdapterVersion() { return latestAdapterVersion; }
    public boolean updateRequired() { return updateRequired; }
    public boolean updateAvailable() { return updateAvailable; }
    public String message() { return message; }
    public String updateUrl() { return updateUrl; }
    public Set<String> serverFeatures() { return serverFeatures; }

    public boolean isCompatible() { return status != Status.INCOMPATIBLE; }
    public boolean needsUpdate() { return updateRequired || updateAvailable; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof CompatibilityInfo)) return false;
        CompatibilityInfo o = (CompatibilityInfo) other;
        return coreProtocolVersion == o.coreProtocolVersion
                && minProtocolVersion == o.minProtocolVersion
                && maxProtocolVersion == o.maxProtocolVersion
                && clientProtocolVersion == o.clientProtocolVersion
                && updateRequired == o.updateRequired
                && updateAvailable == o.updateAvailable
                && status == o.status
                && coreVersion.equals(o.coreVersion)
                && clientMcApiVersion.equals(o.clientMcApiVersion)
                && clientAdapterVersion.equals(o.clientAdapterVersion)
                && minMcApiVersion.equals(o.minMcApiVersion)
                && latestMcApiVersion.equals(o.latestMcApiVersion)
                && minAdapterVersion.equals(o.minAdapterVersion)
                && latestAdapterVersion.equals(o.latestAdapterVersion)
                && message.equals(o.message)
                && updateUrl.equals(o.updateUrl)
                && serverFeatures.equals(o.serverFeatures);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, coreVersion, coreProtocolVersion, minProtocolVersion, maxProtocolVersion,
                clientProtocolVersion, clientMcApiVersion, clientAdapterVersion, minMcApiVersion, latestMcApiVersion,
                minAdapterVersion, latestAdapterVersion, updateRequired, updateAvailable, message, updateUrl, serverFeatures);
    }

    @Override
    public String toString() {
        return "CompatibilityInfo[status=" + status.wire()
                + ", coreVersion=" + (coreVersion.isEmpty() ? "unknown" : coreVersion)
                + ", coreProtocol=" + coreProtocolVersion
                + ", clientProtocol=" + clientProtocolVersion
                + ", clientMcApi=" + (clientMcApiVersion.isEmpty() ? "unknown" : clientMcApiVersion)
                + ", updateRequired=" + updateRequired
                + ", updateAvailable=" + updateAvailable + "]";
    }
}
