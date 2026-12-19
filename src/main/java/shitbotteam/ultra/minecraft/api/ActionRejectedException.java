package shitbotteam.ultra.minecraft.api;

import java.util.Arrays;

/**
 * Explicit platform assertion that an action was rejected BEFORE any side effect.
 * Never use this after partial/unknown execution; ordinary failures become RESULT_UNKNOWN.
 */
public final class ActionRejectedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final String code;
    private final String reason;
    public ActionRejectedException(String code) {
        this(code, "");
    }
    /** Safe, password-free diagnostic reason sent back when rejected before execution. */
    public ActionRejectedException(String code, String message) {
        super(normalizeMessage(message));
        if (!Arrays.asList("FORBIDDEN", "INVALID_INPUT", "NOT_FOUND", "BUSY", "UNSUPPORTED_CAPABILITY", "DEADLINE_EXCEEDED", "CANCELED").contains(code)) {
            throw new IllegalArgumentException("Unsupported pre-execution rejection code");
        }
        this.code = code;
        this.reason = message == null || message.isEmpty() ? "" : Protocol.singleLineOptional(message, "rejection message", 256);
    }
    private static String normalizeMessage(String message) {
        if (message == null || message.isEmpty()) return "Game action rejected before execution";
        return Protocol.singleLineOptional(message, "rejection message", 256);
    }
    public String code() { return code; }
    public String reason() { return reason; }
}
