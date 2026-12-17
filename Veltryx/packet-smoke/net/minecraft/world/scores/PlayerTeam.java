package net.minecraft.world.scores;
import java.util.Collection;
import java.util.LinkedHashSet;
import net.minecraft.network.chat.Component;
public final class PlayerTeam {
    public final String name;
    public Component prefix;
    public boolean seeInvisibles = true;
    private final Collection<String> players = new LinkedHashSet<>();
    public PlayerTeam(Scoreboard scoreboard, String name) { this.name = name; }
    public void setPlayerPrefix(Component prefix) { this.prefix = prefix; }
    public void setSeeFriendlyInvisibles(boolean value) { seeInvisibles = value; }
    public Collection<String> getPlayers() { return players; }
}
