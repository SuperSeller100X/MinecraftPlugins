package dev.superseller.veltryx.rank;

import io.netty.buffer.Unpooled;
import io.papermc.paper.adventure.PaperAdventure;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.PlayerTeam;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftRegistry;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable-server-only probe: real packet codecs, no connected client. */
public final class RankLiveProbe extends JavaPlugin {
    private int passed;
    @Override public void onEnable() {
        if (!Boolean.getBoolean("veltryx.rank-live-smoke")) {
            getLogger().warning("Rank live probe is disabled; use only on a disposable test server.");
            return;
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> runProbe(), 20L);
    }
    private void runProbe() {
        try {
            MinecraftRankPackets bridge = new MinecraftRankPackets();
            Method teamFactory = MinecraftRankPackets.class.getDeclaredMethod("team", RankGroup.class);
            teamFactory.setAccessible(true);
            List<Rank> ranks = new ArrayList<>(List.of(Rank.values()));
            ranks.add(new Rank("VIP", "<red>VIP 😀"));
            for (Rank rank : ranks) {
                RankGroup group = RankGroup.single(rank);
                String star = rank.name().equals("PLAYER") ? "✧" : "✦";
                String badge = star + " [" + rank.displayName() + "] " + star + " ";
                PlayerTeam team = (PlayerTeam) teamFactory.invoke(bridge, group);
                team.setPlayerPrefix(PaperAdventure.asVanilla(group.prefix()));
                team.setSeeFriendlyInvisibles(false);
                team.getPlayers().add("Alex");
                var packet = ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true);
                RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), CraftRegistry.getMinecraftRegistry());
                ClientboundSetPlayerTeamPacket.STREAM_CODEC.encode(buffer, packet);
                check("head packet encoded", buffer.readableBytes() > 0);
                var decoded = ClientboundSetPlayerTeamPacket.STREAM_CODEC.decode(buffer);
                check("team id preserved", decoded.getName().equals("vxr_" + rank.name().toLowerCase(java.util.Locale.ROOT)));
                check("head player preserved", decoded.getPlayers().equals(List.of("Alex")));
                Component prefix = decoded.getParameters().orElseThrow().playerPrefix();
                check("exactly one literal head badge", prefix.getString().equals(badge));
                assertStyled(prefix, rank.displayName().codePointCount(0, rank.displayName().length()));
                buffer.release();

                UUID id = UUID.randomUUID();
                var tabName = group.prefix().append(net.kyori.adventure.text.Component.text("Alex"));
                var entry = new ClientboundPlayerInfoUpdatePacket.Entry(id, null, false, 0, GameType.DEFAULT_MODE,
                        PaperAdventure.asVanilla(tabName), false, 0, null);
                var tab = new ClientboundPlayerInfoUpdatePacket(
                        EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME), List.of(entry));
                RegistryFriendlyByteBuf tabBuffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), CraftRegistry.getMinecraftRegistry());
                ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.encode(tabBuffer, tab);
                var tabDecoded = ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.decode(tabBuffer);
                check("tab player id preserved", tabDecoded.entries().get(0).profileId().equals(id));
                Component decodedName = tabDecoded.entries().get(0).displayName();
                check("exactly one literal tab badge", decodedName.getString().equals(badge + "Alex"));
                assertStyled(decodedName, rank.displayName().codePointCount(0, rank.displayName().length()));
                tabBuffer.release();
            }
            getLogger().info("LIVE_RANK_PACKET_SERIALIZATION_PASS " + passed);
        } catch (Throwable ex) {
            getLogger().severe("LIVE_RANK_PACKET_SERIALIZATION_FAILURE " + ex);
            ex.printStackTrace();
        } finally { Bukkit.shutdown(); }
    }
    private void assertStyled(Component component, int labelLength) {
        List<Component> parts = new ArrayList<>(); collect(component, parts);
        check("gradient colors survive packet roundtrip", parts.stream().filter(c -> c.getStyle().getColor() != null)
                .map(c -> c.getStyle().getColor().getValue()).distinct().count() >= 3);
        check("bold survives packet roundtrip", parts.stream().filter(c -> c.getStyle().isBold()).count() >= labelLength);
    }
    private static void collect(Component component, List<Component> out) {
        out.add(component); for (Component child : component.getSiblings()) collect(child, out);
    }
    private void check(String message, boolean condition) { if (!condition) throw new AssertionError(message); passed++; }
}
