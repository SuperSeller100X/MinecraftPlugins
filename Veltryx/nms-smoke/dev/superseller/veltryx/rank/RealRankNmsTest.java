package dev.superseller.veltryx.rank;

import io.papermc.paper.adventure.PaperAdventure;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.world.scores.PlayerTeam;

/** Optional real Paper NMS constructors and single-rank team packet test, not a client. */
public final class RealRankNmsTest {
    private static int passed;
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        MinecraftRankPackets bridge = new MinecraftRankPackets();
        Method factory = MinecraftRankPackets.class.getDeclaredMethod("team", RankGroup.class); factory.setAccessible(true);
        RankGroup group = RankGroup.single(Rank.CONTRIBUTOR);
        PlayerTeam team = (PlayerTeam) factory.invoke(bridge, group);
        PlayerTeam same = (PlayerTeam) factory.invoke(bridge, group);
        PlayerTeam other = (PlayerTeam) factory.invoke(bridge, RankGroup.single(Rank.OG));
        check("actual single-rank team id fits Minecraft limits", team.getName().equals("vxr_contributor") && team.getName().length() <= 16);
        check("same rank has stable team id", team.getName().equals(same.getName()));
        check("different ranks have different ids", other.getName().equals("vxr_og") && !team.getName().equals(other.getName()));
        team.setPlayerPrefix(PaperAdventure.asVanilla(group.prefix()));
        team.setSeeFriendlyInvisibles(false); team.getPlayers().add("Alice");
        var packet = ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true);
        check("real team packet carries the selected rank id", packet.getName().equals(team.getName()));
        check("real team packet carries the player", packet.getPlayers().equals(List.of("Alice")));
        var parameters = packet.getParameters().orElseThrow();
        Component prefix = parameters.playerPrefix();
        check("real team packet carries one decorative badge", prefix.getString().equals("✦ [Contributor] ✦ "));
        // Paper wraps Adventure components lazily; deep NMS conversion needs a
        // live server's registry. Inspect the component carried by the packet.
        List<net.kyori.adventure.text.Component> pieces = new ArrayList<>();
        collect(PaperAdventure.asAdventure(prefix), pieces);
        check("Paper packet wrapper retains multiple gradient colors", pieces.stream().filter(c -> c.color() != null)
                .map(c -> c.color().value()).distinct().count() >= 3);
        check("Paper packet wrapper retains bold label styling", pieces.stream()
                .anyMatch(c -> c.decoration(net.kyori.adventure.text.format.TextDecoration.BOLD)
                        == net.kyori.adventure.text.format.TextDecoration.State.TRUE));
        check("team does not reveal invisible players", !team.canSeeFriendlyInvisibles());
        net.minecraft.server.Bootstrap.STDOUT.println("Actual Paper 26.3 rank packet integration: " + passed + " passed.");
    }
    private static void collect(net.kyori.adventure.text.Component component, List<net.kyori.adventure.text.Component> out) {
        out.add(component);
        for (net.kyori.adventure.text.Component child : component.children()) collect(child, out);
    }
    private static void check(String name, boolean condition) { if (!condition) throw new AssertionError(name); passed++; }
}
