package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Resolved permission decision reported by a game node. */
public final class PermissionCheckResult {
    private final Player player;
    private final String permission;
    private final boolean allowed;
    private final String source;

    public PermissionCheckResult(Player player, String permission, boolean allowed, String source) {
        this.player = Objects.requireNonNull(player, "player");
        this.permission = Protocol.permissionNode(permission, "permission");
        this.allowed = allowed;
        this.source = Protocol.singleLineOptional(source, "permission source", 256);
    }

    public Player player() { return player; }
    public String permission() { return permission; }
    public boolean allowed() { return allowed; }
    public String source() { return source; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PermissionCheckResult)) return false;
        PermissionCheckResult o = (PermissionCheckResult) other;
        return allowed == o.allowed
                && player.equals(o.player)
                && permission.equals(o.permission)
                && source.equals(o.source);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, permission, allowed, source);
    }

    @Override
    public String toString() {
        return "PermissionCheckResult[player=" + player.name()
                + ", permission=" + permission
                + ", allowed=" + allowed
                + ", source=" + source + "]";
    }
}
