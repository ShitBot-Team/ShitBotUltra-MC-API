package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Request from Core to reset a player's authentication password to a temporary password. */
public final class PasswordResetRequest {
    private final Player player;
    private final String temporaryPassword;
    private final boolean requireForceChange;
    private final String reason;
    private final String actorId;

    public PasswordResetRequest(Player player, String temporaryPassword, boolean requireForceChange, String reason, String actorId) {
        this.temporaryPassword = Protocol.password(temporaryPassword, "temporary password");
        this.actorId = Protocol.actorId(actorId);
        this.reason = reason == null ? "" : Protocol.plainText(reason, "reason", 4096, true);
        this.player = Objects.requireNonNull(player, "player");
        this.requireForceChange = requireForceChange;
    }

    public Player player() { return player; }
    public String temporaryPassword() { return temporaryPassword; }
    public boolean requireForceChange() { return requireForceChange; }
    public String reason() { return reason; }
    public String actorId() { return actorId; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PasswordResetRequest)) return false;
        PasswordResetRequest o = (PasswordResetRequest) other;
        return requireForceChange == o.requireForceChange
                && player.equals(o.player)
                && temporaryPassword.equals(o.temporaryPassword)
                && reason.equals(o.reason)
                && actorId.equals(o.actorId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, temporaryPassword, requireForceChange, reason, actorId);
    }

    @Override
    public String toString() {
        return "PasswordResetRequest[player=" + player.name()
                + ", temporaryPassword=[redacted], requireForceChange=" + requireForceChange
                + ", actorId=" + actorId + "]";
    }
}
