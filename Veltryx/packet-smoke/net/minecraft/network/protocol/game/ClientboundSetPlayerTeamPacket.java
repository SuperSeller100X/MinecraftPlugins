package net.minecraft.network.protocol.game;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.scores.PlayerTeam;
public record ClientboundSetPlayerTeamPacket(String name, String operation, Component prefix,
        boolean seeInvisibles, List<String> players) implements Packet {
    public enum Action { ADD, REMOVE }
    public static ClientboundSetPlayerTeamPacket createAddOrModifyPacket(PlayerTeam team, boolean create) {
        return new ClientboundSetPlayerTeamPacket(team.name, create ? "create" : "modify", team.prefix,
                team.seeInvisibles, List.copyOf(team.getPlayers()));
    }
    public static ClientboundSetPlayerTeamPacket createRemovePacket(PlayerTeam team) {
        return new ClientboundSetPlayerTeamPacket(team.name, "remove-team", null, false, List.of());
    }
    public static ClientboundSetPlayerTeamPacket createPlayerPacket(PlayerTeam team, String entry, Action action) {
        return new ClientboundSetPlayerTeamPacket(team.name, action.name(), null, false, List.of(entry));
    }
}
