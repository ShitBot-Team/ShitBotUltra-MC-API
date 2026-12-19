package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Outcome reported by a game node for password.reset or password.change. */
public final class PasswordOperationResult {
    private final Player player;
    private final boolean accepted;
    private final String plugin;
    private final boolean forceChangeApplied;
    private final String message;

    public static PasswordOperationResult accepted(Player player, String plugin, boolean forceChangeApplied, String message) {
        return new PasswordOperationResult(player, true, plugin, forceChangeApplied, message);
    }

    public static PasswordOperationResult rejected(Player player, String plugin, String message) {
        return new PasswordOperationResult(player, false, plugin, false, message);
    }

    public PasswordOperationResult(Player player, boolean accepted, String plugin, boolean forceChangeApplied, String message) {
        this.player = Objects.requireNonNull(player, "player");
        this.accepted = accepted;
        this.plugin = Protocol.singleLineOptional(plugin, "plugin", 256);
        this.forceChangeApplied = forceChangeApplied;
        this.message = message == null ? "" : Protocol.plainText(message, "message", 4096, true);
    }

    public Player player() { return player; }
    public boolean accepted() { return accepted; }
    public String plugin() { return plugin; }
    public boolean forceChangeApplied() { return forceChangeApplied; }
    public String message() { return message; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PasswordOperationResult)) return false;
        PasswordOperationResult o = (PasswordOperationResult) other;
        return accepted == o.accepted
                && forceChangeApplied == o.forceChangeApplied
                && player.equals(o.player)
                && plugin.equals(o.plugin)
                && message.equals(o.message);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, accepted, plugin, forceChangeApplied, message);
    }

    @Override
    public String toString() {
        return "PasswordOperationResult[player=" + player.name()
                + ", accepted=" + accepted
                + ", plugin=" + plugin
                + ", forceChangeApplied=" + forceChangeApplied + "]";
    }
}
