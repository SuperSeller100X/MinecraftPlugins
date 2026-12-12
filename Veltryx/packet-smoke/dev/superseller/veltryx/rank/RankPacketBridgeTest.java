package dev.superseller.veltryx.rank;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.entity.Player;

/** Reflection bridge tested against a 26.3-shaped packet runtime, not a live Minecraft server. */
public final class RankPacketBridgeTest {
    public interface HandleCarrier { ServerPlayer getHandle(); }
    private static int passed;
    public static void main(String[] args) throws Exception {
        MinecraftRankPackets bridge = new MinecraftRankPackets(HandleCarrier.class);
        ServerPlayer first = new ServerPlayer(), second = new ServerPlayer();
        Player alice = player(first), bob = player(second);
        int rankIndex = 0;
        for (Rank rank : Rank.values()) {
            bridge.createTeam(alice, RankGroup.single(rank), List.of("Alice", "Bob"));
            ClientboundSetPlayerTeamPacket packet = (ClientboundSetPlayerTeamPacket) first.connection.sent.get(rankIndex++);
            eq("team operation", packet.operation(), "create");
            eq("short unique team identifier", packet.name(), "vxr_" + rank.name().toLowerCase(java.util.Locale.ROOT));
            check("team id fits vanilla length", packet.name().length() <= 16);
            eq("head prefix contains exactly one decorated rank", text(packet.prefix().adventure()), badge(rank));
            eq("team packet has initial members", packet.players(), List.of("Alice", "Bob"));
            check("same-rank invisibility does not leak", !packet.seeInvisibles());
        }
        bridge.removeEntry(alice, RankGroup.single(Rank.PLAYER), "Bob");
        bridge.addEntry(alice, RankGroup.single(Rank.ADMIN), "Bob");
        ClientboundSetPlayerTeamPacket remove = (ClientboundSetPlayerTeamPacket) first.connection.sent.get(Rank.values().length);
        ClientboundSetPlayerTeamPacket add = (ClientboundSetPlayerTeamPacket) first.connection.sent.get(Rank.values().length + 1);
        eq("old membership is removed", remove.operation(), "REMOVE");
        eq("new membership is added", add.operation(), "ADD");
        eq("new membership targets right team", add.name(), "vxr_admin");
        eq("membership uses player name", add.players(), List.of("Bob"));
        UUID target = UUID.randomUUID();
        bridge.tabName(bob, target, Component.text("[Admin] Bob"));
        check("packets are sent only to their viewer", first.connection.sent.size() == Rank.values().length + 2 && second.connection.sent.size() == 1);
        ClientboundPlayerInfoUpdatePacket tab = (ClientboundPlayerInfoUpdatePacket) second.connection.sent.get(0);
        check("only display-name action is sent", tab.actions().equals(java.util.EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME)));
        eq("tab entry uses target UUID", tab.entries().get(0).profileId(), target);
        eq("tab entry carries full label", text(tab.entries().get(0).displayName().adventure()), "[Admin] Bob");
        check("unused player profile is not required", tab.entries().get(0).profile() == null);
        bridge.tabName(bob, target, null);
        ClientboundPlayerInfoUpdatePacket reset = (ClientboundPlayerInfoUpdatePacket) second.connection.sent.get(1);
        check("null tab name restores vanilla formatting", reset.entries().get(0).displayName() == null);
        bridge.removeTeam(alice, RankGroup.single(Rank.ADMIN));
        eq("team cleanup packet", ((ClientboundSetPlayerTeamPacket) first.connection.sent.get(Rank.values().length + 2)).operation(), "remove-team");

        int n = 100;
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            var a = executor.submit(() -> { go.await(); for (int i = 0; i < n; i++) bridge.addEntry(alice, RankGroup.single(Rank.OWNER), "A" + i); return null; });
            var b = executor.submit(() -> { go.await(); for (int i = 0; i < n; i++) bridge.tabName(bob, target, Component.text("T" + i)); return null; });
            go.countDown(); a.get(10, TimeUnit.SECONDS); b.get(10, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
        eq("concurrent viewers have isolated team packets", first.connection.sent.size(), Rank.values().length + 3 + n);
        eq("concurrent viewers have isolated tab packets", second.connection.sent.size(), 2 + n);
        RankGroup group = RankGroup.single(Rank.OG);
        int firstIndex = first.connection.sent.size(), secondIndex = second.connection.sent.size();
        bridge.createTeam(alice, group, List.of("Alice")); bridge.createTeam(bob, group, List.of("Alice"));
        ClientboundSetPlayerTeamPacket single = (ClientboundSetPlayerTeamPacket) first.connection.sent.get(firstIndex);
        ClientboundSetPlayerTeamPacket sameGroup = (ClientboundSetPlayerTeamPacket) second.connection.sent.get(secondIndex);
        eq("single team has a stable short ID", single.name(), "vxr_og");
        eq("same rank uses the same ID across viewers", sameGroup.name(), single.name());
        eq("team prefix contains only the selected rank", text(single.prefix().adventure()), badge(Rank.OG));
        first.connection = null;
        boolean failed = false;
        try { bridge.createTeam(alice, RankGroup.single(Rank.PLAYER), List.of()); } catch (IllegalStateException expected) { failed = true; }
        check("a missing connection is not recorded as a successful send", failed);
        System.out.println("Rank packet reflection doubles: " + passed + " passed.");
    }
    private static Player player(ServerPlayer handle) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class, HandleCarrier.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getHandle" -> handle;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                });
    }
    private static String badge(Rank rank) {
        String star = rank.name().equals("PLAYER") ? "✧" : "✦";
        return star + " [" + rank.displayName() + "] " + star + " ";
    }
    private static String text(Component value) { return ((StubComponent) value).content; }
    private static void check(String name, boolean condition) { if (!condition) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, java.util.Objects.equals(actual, expected));
    }
}
