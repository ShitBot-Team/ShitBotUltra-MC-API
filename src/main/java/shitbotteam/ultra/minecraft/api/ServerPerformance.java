package shitbotteam.ultra.minecraft.api;

import java.time.Instant;

/** TPS is sampled by the game platform; null means unavailable. */
public final class ServerPerformance {
    private final Instant measuredAt;
    private final Double tps;
    private final Double tps5Minutes;
    private final Double tps15Minutes;
    private final Double mspt;
    private final int onlinePlayers;
    private final int maxPlayers;
    private final long usedMemoryBytes;
    private final long maxMemoryBytes;
    private final Double cpuPercent;
    private final long systemUsedMemoryBytes;
    private final long systemTotalMemoryBytes;

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private Instant measuredAt;
        private Double tps, tps5Minutes, tps15Minutes, mspt, cpuPercent;
        private int onlinePlayers, maxPlayers;
        private long usedMemoryBytes, maxMemoryBytes, systemUsedMemoryBytes, systemTotalMemoryBytes;

        private Builder() { }

        public Builder measuredAt(Instant value) { measuredAt = java.util.Objects.requireNonNull(value); return this; }
        public Builder tps(Double value) { tps = value; return this; }
        public Builder tps5Minutes(Double value) { tps5Minutes = value; return this; }
        public Builder tps15Minutes(Double value) { tps15Minutes = value; return this; }
        public Builder mspt(Double value) { mspt = value; return this; }
        public Builder onlinePlayers(int value) { onlinePlayers = value; return this; }
        public Builder maxPlayers(int value) { maxPlayers = value; return this; }
        public Builder usedMemoryBytes(long value) { usedMemoryBytes = value; return this; }
        public Builder maxMemoryBytes(long value) { maxMemoryBytes = value; return this; }
        public Builder cpuPercent(Double value) { cpuPercent = value; return this; }
        public Builder systemUsedMemoryBytes(long value) { systemUsedMemoryBytes = value; return this; }
        public Builder systemTotalMemoryBytes(long value) { systemTotalMemoryBytes = value; return this; }
        /** Populates usedMemoryBytes and maxMemoryBytes from the current JVM heap. */
        public Builder currentJvmMemory() {
            Runtime rt = Runtime.getRuntime();
            usedMemoryBytes = Math.max(0L, rt.totalMemory() - rt.freeMemory());
            maxMemoryBytes = Math.max(0L, rt.maxMemory());
            return this;
        }

        public ServerPerformance build() {
            return new ServerPerformance(measuredAt == null ? Instant.now() : measuredAt, tps,
                    tps5Minutes, tps15Minutes, mspt, onlinePlayers, maxPlayers,
                    usedMemoryBytes, maxMemoryBytes, cpuPercent, systemUsedMemoryBytes, systemTotalMemoryBytes);
        }
    }

    public ServerPerformance(Instant measuredAt, Double tps, Double tps5Minutes, Double tps15Minutes, Double mspt,
            int onlinePlayers, int maxPlayers, long usedMemoryBytes, long maxMemoryBytes) {
        this(measuredAt, tps, tps5Minutes, tps15Minutes, mspt, onlinePlayers, maxPlayers,
                usedMemoryBytes, maxMemoryBytes, null, 0L, 0L);
    }

    public ServerPerformance(Instant measuredAt, Double tps, Double tps5Minutes, Double tps15Minutes, Double mspt,
            int onlinePlayers, int maxPlayers, long usedMemoryBytes, long maxMemoryBytes,
            Double cpuPercent, long systemUsedMemoryBytes, long systemTotalMemoryBytes) {
        java.util.Objects.requireNonNull(measuredAt, "measuredAt");
        for (Double v : new Double[]{tps, tps5Minutes, tps15Minutes, mspt, cpuPercent}) {
            if (v != null && (!Double.isFinite(v) || v < 0)) throw new IllegalArgumentException("Invalid game metric");
        }
        if (onlinePlayers < 0 || maxPlayers < 0 || usedMemoryBytes < 0 || maxMemoryBytes < 0
                || systemUsedMemoryBytes < 0 || systemTotalMemoryBytes < 0) {
            throw new IllegalArgumentException("Negative game metric");
        }
        this.measuredAt = measuredAt;
        this.tps = tps;
        this.tps5Minutes = tps5Minutes;
        this.tps15Minutes = tps15Minutes;
        this.mspt = mspt;
        this.onlinePlayers = onlinePlayers;
        this.maxPlayers = maxPlayers;
        this.usedMemoryBytes = usedMemoryBytes;
        this.maxMemoryBytes = maxMemoryBytes;
        this.cpuPercent = cpuPercent;
        this.systemUsedMemoryBytes = systemUsedMemoryBytes;
        this.systemTotalMemoryBytes = systemTotalMemoryBytes;
    }

    public Instant measuredAt() { return measuredAt; }
    public Double tps() { return tps; }
    public Double tps5Minutes() { return tps5Minutes; }
    public Double tps15Minutes() { return tps15Minutes; }
    public Double mspt() { return mspt; }
    public int onlinePlayers() { return onlinePlayers; }
    public int maxPlayers() { return maxPlayers; }
    public long usedMemoryBytes() { return usedMemoryBytes; }
    public long maxMemoryBytes() { return maxMemoryBytes; }
    public Double cpuPercent() { return cpuPercent; }
    public long systemUsedMemoryBytes() { return systemUsedMemoryBytes; }
    public long systemTotalMemoryBytes() { return systemTotalMemoryBytes; }

    @Override
    public String toString() {
        return "ServerPerformance[tps=" + tps
                + ", mspt=" + mspt
                + ", onlinePlayers=" + onlinePlayers + "/" + maxPlayers
                + ", usedMemoryBytes=" + usedMemoryBytes + "/" + maxMemoryBytes
                + ", cpuPercent=" + cpuPercent + "]";
    }
}
