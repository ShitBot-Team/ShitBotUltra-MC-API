package shitbotteam.ultra.minecraft.api;

import java.util.Objects;

/** Resolved placeholder output reported by a game node. */
public final class PlaceholderResolveResult {
    private final Player player;
    private final String text;
    private final String result;

    public PlaceholderResolveResult(Player player, String text, String result) {
        this.player = Objects.requireNonNull(player, "player");
        this.text = text == null || text.isEmpty() ? "" : Protocol.plainText(text, "placeholder text", Protocol.MAX_JSON_BYTES, false);
        this.result = Protocol.plainText(result, "placeholder result", Protocol.MAX_JSON_BYTES, true);
    }

    public Player player() { return player; }
    public String text() { return text; }
    public String result() { return result; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PlaceholderResolveResult)) return false;
        PlaceholderResolveResult o = (PlaceholderResolveResult) other;
        return player.equals(o.player) && text.equals(o.text) && result.equals(o.result);
    }

    @Override
    public int hashCode() {
        return Objects.hash(player, text, result);
    }

    @Override
    public String toString() {
        return "PlaceholderResolveResult[player=" + player.name() + "]";
    }
}
