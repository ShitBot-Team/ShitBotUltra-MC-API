package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Request from Core to change a player's authentication password. */
public final class PasswordChangeRequest {
    private final Player player;
    private final String newPassword;
    private final String actorId;

    public PasswordChangeRequest(Player player, String newPassword, String actorId) {
        this.newPassword = Protocol.password(newPassword, "new password");
        this.actorId = Protocol.actorId(actorId);
        this.player = Objects.requireNonNull(player, "player");
    }

    public Player player() { return player; }
    public String newPassword() { return newPassword; }
    public String actorId() { return actorId; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PasswordChangeRequest)) return false;
        PasswordChangeRequest o = (PasswordChangeRequest) other;
        return player.equals(o.player)
                && newPassword.equals(o.newPassword)
                && actorId.equals(o.actorId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, newPassword, actorId);
    }

    @Override
    public String toString() {
        return "PasswordChangeRequest[player=" + player.name()
                + ", newPassword=[redacted], actorId=" + actorId + "]";
    }
}
