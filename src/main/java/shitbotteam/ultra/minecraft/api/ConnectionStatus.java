package shitbotteam.ultra.minecraft.api;

import java.time.Instant;

/** Redacted diagnostic snapshot; no token, chat, bind code or raw network exception. */
public final class ConnectionStatus {
    private final ConnectionState state;
    private final String sessionId;
    private final int attempt;
    private final Instant retryAt;
    private final String errorCode;
    private final String errorMessage;
    private final CompatibilityInfo compatibility;

    public ConnectionStatus(ConnectionState state, String sessionId, int attempt, Instant retryAt, String errorCode) {
        this(state, sessionId, attempt, retryAt, errorCode, "", CompatibilityInfo.unknown(Protocol.API_VERSION));
    }

    public ConnectionStatus(ConnectionState state, String sessionId, int attempt, Instant retryAt,
            String errorCode, String errorMessage, CompatibilityInfo compatibility) {
        this.state = java.util.Objects.requireNonNull(state, "state");
        this.sessionId = java.util.Objects.requireNonNull(sessionId, "sessionId");
        this.attempt = attempt;
        this.retryAt = retryAt;
        this.errorCode = java.util.Objects.requireNonNull(errorCode, "errorCode");
        this.errorMessage = errorMessage == null ? "" : errorMessage;
        this.compatibility = compatibility == null ? CompatibilityInfo.unknown(Protocol.API_VERSION) : compatibility;
    }

    public ConnectionState state() { return state; }
    public String sessionId() { return sessionId; }
    public int attempt() { return attempt; }
    public Instant retryAt() { return retryAt; }
    public String errorCode() { return errorCode; }
    public String errorMessage() { return errorMessage; }
    public CompatibilityInfo compatibility() { return compatibility; }
    public boolean isReady() { return state == ConnectionState.READY; }

    @Override
    public String toString() {
        return "ConnectionStatus[state=" + state
                + ", sessionId=" + sessionId
                + ", attempt=" + attempt
                + ", errorCode=" + errorCode
                + ", compatibility=" + compatibility.status().wire() + "]";
    }
}
