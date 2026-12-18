package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Request from Core to resolve text placeholders for a player. */
public final class PlaceholderResolveRequest {
    private final Player player;
    private final String text;

    public PlaceholderResolveRequest(Player player, String text) {
        this.text = Protocol.plainText(text, "placeholder text", Protocol.MAX_JSON_BYTES, false);
        this.player = Objects.requireNonNull(player, "player");
    }

    public Player player() { return player; }
    public String text() { return text; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PlaceholderResolveRequest)) return false;
        PlaceholderResolveRequest o = (PlaceholderResolveRequest) other;
        return player.equals(o.player) && text.equals(o.text);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, text);
    }

    @Override
    public String toString() {
        return "PlaceholderResolveRequest[player=" + player.name() + "]";
    }
}
