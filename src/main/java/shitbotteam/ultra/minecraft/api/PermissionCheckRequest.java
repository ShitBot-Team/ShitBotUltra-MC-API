package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Request from Core to check whether a player holds a permission node. */
public final class PermissionCheckRequest {
    private final Player player;
    private final String permission;
    private final String node;

    public PermissionCheckRequest(Player player, String permission) {
        this(player, permission, "");
    }

    public PermissionCheckRequest(Player player, String permission, String node) {
        this.player = Objects.requireNonNull(player, "player");
        String normPerm = permission == null || permission.isEmpty() ? "" : Protocol.permissionNode(permission, "permission");
        String normNode = node == null || node.isEmpty() ? "" : Protocol.permissionNode(node, "permission node");
        if (normPerm.isEmpty() && normNode.isEmpty()) {
            throw new IllegalArgumentException("Missing permission");
        }
        if (!normPerm.isEmpty() && !normNode.isEmpty() && !normPerm.equals(normNode)) {
            throw new IllegalArgumentException("Conflicting permission and node");
        }
        this.permission = normPerm;
        this.node = normNode;
    }

    public Player player() { return player; }
    public String permission() { return permission; }
    public String node() { return node; }
    /** Returns {@link #permission()} when non-empty, otherwise {@link #node()}. */
    public String effectivePermission() { return permission.isEmpty() ? node : permission; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PermissionCheckRequest)) return false;
        PermissionCheckRequest o = (PermissionCheckRequest) other;
        return player.equals(o.player)
                && permission.equals(o.permission)
                && node.equals(o.node);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, permission, node);
    }

    @Override
    public String toString() {
        return "PermissionCheckRequest[player=" + player.name()
                + ", permission=" + effectivePermission() + "]";
    }
}
