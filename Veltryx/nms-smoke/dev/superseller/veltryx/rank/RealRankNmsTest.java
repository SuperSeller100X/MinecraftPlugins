package dev.superseller.veltryx.rank;

import io.papermc.paper.adventure.PaperAdventure;
import java.lang.reflect.Method;
import java.util.List;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.world.scores.PlayerTeam;

/** Optional real Paper NMS constructors and composite team packet test, not a client. */
public final class RealRankNmsTest {
    private static int passed;
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        MinecraftRankPackets bridge = new MinecraftRankPackets();
        Method factory = MinecraftRankPackets.class.getDeclaredMethod("team", RankGroup.class); factory.setAccessible(true);
        RankGroup composite = new RankGroup(List.of(Rank.CONTRIBUTOR, Rank.MODERATOR, Rank.OG));
        PlayerTeam a = (PlayerTeam) factory.invoke(bridge, composite);
        PlayerTeam same = (PlayerTeam) factory.invoke(bridge, composite);
        PlayerTeam reversed = (PlayerTeam) factory.invoke(bridge, new RankGroup(List.of(Rank.OG, Rank.MODERATOR, Rank.CONTRIBUTOR)));
        PlayerTeam single = (PlayerTeam) factory.invoke(bridge, RankGroup.single(Rank.OG));
        check("actual composite team id fits Minecraft limits", a.getName().startsWith("vxm_") && a.getName().length() <= 16);
        check("same group has stable team id", a.getName().equals(same.getName()));
        check("different order has a different id", !a.getName().equals(reversed.getName()));
        check("single group uses original team namespace", single.getName().equals("vxr_og"));
        a.setPlayerPrefix(PaperAdventure.asVanilla(composite.prefix()));
        a.setSeeFriendlyInvisibles(false); a.getPlayers().add("Alice");
        var packet = ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(a, true);
        check("real team packet carries the composite id", packet.getName().equals(a.getName()));
        check("real team packet carries the player", packet.getPlayers().equals(List.of("Alice")));
        var parameters = packet.getParameters().orElseThrow();
        check("real team packet carries every prefix", parameters.playerPrefix().getString().equals("[Contributor] [Moderator] [OG] "));
        check("team does not reveal invisible players", !a.canSeeFriendlyInvisibles());
        net.minecraft.server.Bootstrap.STDOUT.println("Actual Paper 26.3 rank packet integration: " + passed + " passed.");
    }
    private static void check(String name, boolean condition) { if (!condition) throw new AssertionError(name); passed++; }
}
